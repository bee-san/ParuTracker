package realtime

import (
	"bufio"
	"context"
	"crypto/sha1"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"io"
	"net"
	"net/http"
	"regexp"
	"strings"
	"sync"
	"time"

	"github.com/go-chi/chi/v5"

	"github.com/bee-san/ParuTracker/server/internal/apiutil"
	"github.com/bee-san/ParuTracker/server/internal/auth"
)

var (
	resumeIDPattern = regexp.MustCompile(`^[A-Za-z0-9._~-]{1,128}$`)
	uuidPattern     = regexp.MustCompile(`^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$`)
)

type HTTPHandler struct {
	hub *Hub
}

func NewHTTPHandler(hub *Hub) *HTTPHandler {
	return &HTTPHandler{hub: hub}
}

func (h *HTTPHandler) Mount(router chi.Router) {
	router.Get("/api/v1/realtime", h.connect)
}

func (h *HTTPHandler) connect(w http.ResponseWriter, r *http.Request) {
	if !headerContains(r.Header, "Connection", "upgrade") ||
		!strings.EqualFold(r.Header.Get("Upgrade"), "websocket") {
		apiutil.WriteError(w, http.StatusUpgradeRequired, "upgrade_required", "A WebSocket upgrade is required.")
		return
	}
	if r.Header.Get("Sec-WebSocket-Version") != "13" {
		w.Header().Set("Sec-WebSocket-Version", "13")
		apiutil.WriteError(w, http.StatusBadRequest, "unsupported_websocket_version", "WebSocket version 13 is required.")
		return
	}
	if !headerContains(r.Header, "Sec-WebSocket-Protocol", Subprotocol) {
		apiutil.WriteError(w, http.StatusBadRequest, "subprotocol_required", "The parutracker.realtime.v1 subprotocol is required.")
		return
	}
	key := strings.TrimSpace(r.Header.Get("Sec-WebSocket-Key"))
	decodedKey, err := base64.StdEncoding.DecodeString(key)
	if err != nil || len(decodedKey) != 16 {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_websocket_key", "Sec-WebSocket-Key is invalid.")
		return
	}
	circleID := r.URL.Query().Get("circle_id")
	if !uuidPattern.MatchString(circleID) {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_circle_id", "circle_id must be a UUID.")
		return
	}
	since := r.URL.Query().Get("since_event_id")
	if since != "" && !resumeIDPattern.MatchString(since) {
		apiutil.WriteError(w, http.StatusBadRequest, "invalid_event_id", "since_event_id is invalid.")
		return
	}
	subscription, err := h.hub.Subscribe(r.Context(), auth.RequirePrincipal(r), circleID, since)
	if err != nil {
		switch {
		case errors.Is(err, ErrForbidden):
			apiutil.WriteError(w, http.StatusForbidden, "forbidden", "Active circle membership is required.")
		case errors.Is(err, ErrCapacity):
			w.Header().Set("Retry-After", "5")
			apiutil.WriteError(w, http.StatusTooManyRequests, "realtime_capacity", "Realtime connection capacity is reached.")
		default:
			apiutil.WriteError(w, http.StatusInternalServerError, "internal_error", "Realtime authorization failed.")
		}
		return
	}
	defer subscription.Close()

	hijacker, ok := w.(http.Hijacker)
	if !ok {
		apiutil.WriteError(w, http.StatusInternalServerError, "upgrade_unavailable", "WebSocket upgrades are unavailable.")
		return
	}
	conn, readWriter, err := hijacker.Hijack()
	if err != nil {
		return
	}
	defer conn.Close()
	accept := websocketAccept(key)
	_, _ = readWriter.WriteString(
		"HTTP/1.1 101 Switching Protocols\r\n" +
			"Upgrade: websocket\r\n" +
			"Connection: Upgrade\r\n" +
			"Sec-WebSocket-Accept: " + accept + "\r\n" +
			"Sec-WebSocket-Protocol: " + Subprotocol + "\r\n\r\n",
	)
	if err := readWriter.Flush(); err != nil {
		return
	}
	runWebSocket(r.Context(), conn, readWriter, subscription.Events)
}

func runWebSocket(ctx context.Context, conn net.Conn, rw *bufio.ReadWriter, events <-chan Event) {
	socket := &webSocketConn{conn: conn, reader: rw.Reader, writer: rw.Writer}
	done := make(chan struct{})
	go func() {
		defer close(done)
		ticker := time.NewTicker(25 * time.Second)
		defer ticker.Stop()
		for {
			select {
			case event, ok := <-events:
				if !ok {
					_ = socket.writeFrame(8, []byte{})
					return
				}
				payload, err := json.Marshal(event)
				if err != nil || socket.writeFrame(1, payload) != nil {
					return
				}
			case <-ticker.C:
				if socket.writeFrame(9, nil) != nil {
					return
				}
			case <-ctx.Done():
				return
			}
		}
	}()

	_ = conn.SetReadDeadline(time.Now().Add(60 * time.Second))
	for {
		opcode, payload, err := socket.readFrame()
		if err != nil {
			break
		}
		switch opcode {
		case 8:
			_ = socket.writeFrame(8, payload)
			return
		case 9:
			if socket.writeFrame(10, payload) != nil {
				return
			}
		case 10:
			_ = conn.SetReadDeadline(time.Now().Add(60 * time.Second))
		default:
			_ = socket.writeFrame(8, []byte{0x03, 0xea})
			return
		}
		select {
		case <-done:
			return
		default:
		}
	}
}

type webSocketConn struct {
	conn   net.Conn
	reader *bufio.Reader
	writer *bufio.Writer
	mu     sync.Mutex
}

func (c *webSocketConn) readFrame() (byte, []byte, error) {
	var header [2]byte
	if _, err := io.ReadFull(c.reader, header[:]); err != nil {
		return 0, nil, err
	}
	if header[0]&0x80 == 0 || header[0]&0x70 != 0 || header[1]&0x80 == 0 {
		return 0, nil, errors.New("invalid websocket frame")
	}
	opcode := header[0] & 0x0f
	length := uint64(header[1] & 0x7f)
	switch length {
	case 126:
		var extended [2]byte
		if _, err := io.ReadFull(c.reader, extended[:]); err != nil {
			return 0, nil, err
		}
		length = uint64(binary.BigEndian.Uint16(extended[:]))
	case 127:
		var extended [8]byte
		if _, err := io.ReadFull(c.reader, extended[:]); err != nil {
			return 0, nil, err
		}
		length = binary.BigEndian.Uint64(extended[:])
	}
	if length > 64<<10 || (opcode >= 8 && length > 125) {
		return 0, nil, errors.New("websocket frame too large")
	}
	var mask [4]byte
	if _, err := io.ReadFull(c.reader, mask[:]); err != nil {
		return 0, nil, err
	}
	payload := make([]byte, length)
	if _, err := io.ReadFull(c.reader, payload); err != nil {
		return 0, nil, err
	}
	for index := range payload {
		payload[index] ^= mask[index%4]
	}
	return opcode, payload, nil
}

func (c *webSocketConn) writeFrame(opcode byte, payload []byte) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	if err := c.writer.WriteByte(0x80 | opcode); err != nil {
		return err
	}
	switch {
	case len(payload) < 126:
		if err := c.writer.WriteByte(byte(len(payload))); err != nil {
			return err
		}
	case len(payload) <= 65535:
		if err := c.writer.WriteByte(126); err != nil {
			return err
		}
		var size [2]byte
		binary.BigEndian.PutUint16(size[:], uint16(len(payload)))
		if _, err := c.writer.Write(size[:]); err != nil {
			return err
		}
	default:
		if err := c.writer.WriteByte(127); err != nil {
			return err
		}
		var size [8]byte
		binary.BigEndian.PutUint64(size[:], uint64(len(payload)))
		if _, err := c.writer.Write(size[:]); err != nil {
			return err
		}
	}
	if _, err := c.writer.Write(payload); err != nil {
		return err
	}
	return c.writer.Flush()
}

func websocketAccept(key string) string {
	hash := sha1.Sum([]byte(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"))
	return base64.StdEncoding.EncodeToString(hash[:])
}

func headerContains(header http.Header, name, value string) bool {
	for _, line := range header.Values(name) {
		for _, token := range strings.Split(line, ",") {
			if strings.EqualFold(strings.TrimSpace(token), value) {
				return true
			}
		}
	}
	return false
}
