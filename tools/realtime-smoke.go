package main

import (
	"bufio"
	"bytes"
	"context"
	"crypto/rand"
	"crypto/tls"
	"encoding/base64"
	"encoding/binary"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/url"
	"os"
	"strings"
	"time"
)

type configuration struct {
	baseURL       *url.URL
	viewerToken   string
	uploaderToken string
	circleID      string
	memberID      string
}

func main() {
	if err := run(); err != nil {
		_, _ = fmt.Fprintln(os.Stderr, "realtime smoke test failed:", err)
		os.Exit(1)
	}
	_, _ = fmt.Fprintln(os.Stdout, "ParuTracker realtime smoke test passed")
}

func run() error {
	cfg, err := loadConfiguration()
	if err != nil {
		return err
	}
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	connection, reader, err := connect(ctx, cfg)
	if err != nil {
		return err
	}
	defer connection.Close()

	sampleID, err := uploadSample(ctx, cfg)
	if err != nil {
		return err
	}
	event, err := readEvent(connection, reader)
	if err != nil {
		return err
	}
	if event.Type != "location.updated" || event.CircleID != cfg.circleID ||
		event.MemberID != cfg.memberID {
		return fmt.Errorf("unexpected event envelope: %#v", event)
	}
	var payload struct {
		SampleID string `json:"sample_id"`
	}
	if err := json.Unmarshal(event.Payload, &payload); err != nil {
		return fmt.Errorf("decode location payload: %w", err)
	}
	if payload.SampleID != sampleID {
		return fmt.Errorf("event sample %q does not match uploaded sample %q", payload.SampleID, sampleID)
	}

	if err := setSharing(ctx, cfg, false); err != nil {
		return err
	}
	if err := expectSharingEvent(connection, reader, cfg, false); err != nil {
		return err
	}
	if err := setSharing(ctx, cfg, true); err != nil {
		return err
	}
	if err := expectSharingEvent(connection, reader, cfg, true); err != nil {
		return err
	}
	return nil
}

func loadConfiguration() (configuration, error) {
	rawURL := requiredEnvironment("PARUTRACKER_BASE_URL")
	parsed, err := url.Parse(rawURL)
	if err != nil || parsed.Host == "" || (parsed.Scheme != "http" && parsed.Scheme != "https") {
		return configuration{}, errors.New("PARUTRACKER_BASE_URL must be an HTTP(S) URL")
	}
	cfg := configuration{
		baseURL:       parsed,
		viewerToken:   requiredEnvironment("PARUTRACKER_VIEWER_TOKEN"),
		uploaderToken: requiredEnvironment("PARUTRACKER_UPLOADER_TOKEN"),
		circleID:      requiredEnvironment("PARUTRACKER_CIRCLE_ID"),
		memberID:      requiredEnvironment("PARUTRACKER_MEMBER_ID"),
	}
	if cfg.viewerToken == "" || cfg.uploaderToken == "" || cfg.circleID == "" || cfg.memberID == "" {
		return configuration{}, errors.New("realtime smoke test environment is incomplete")
	}
	return cfg, nil
}

func requiredEnvironment(name string) string {
	return strings.TrimSpace(os.Getenv(name))
}

func connect(ctx context.Context, cfg configuration) (net.Conn, *bufio.Reader, error) {
	address := cfg.baseURL.Host
	if !strings.Contains(address, ":") {
		if cfg.baseURL.Scheme == "https" {
			address += ":443"
		} else {
			address += ":80"
		}
	}
	dialer := net.Dialer{Timeout: 5 * time.Second}
	var connection net.Conn
	var err error
	if cfg.baseURL.Scheme == "https" {
		connection, err = tls.DialWithDialer(
			&dialer, "tcp", address, &tls.Config{
				MinVersion: tls.VersionTLS12,
				ServerName: cfg.baseURL.Hostname(),
			},
		)
	} else {
		connection, err = dialer.DialContext(ctx, "tcp", address)
	}
	if err != nil {
		return nil, nil, fmt.Errorf("dial websocket: %w", err)
	}
	_ = connection.SetDeadline(time.Now().Add(10 * time.Second))

	randomKey := make([]byte, 16)
	if _, err := rand.Read(randomKey); err != nil {
		connection.Close()
		return nil, nil, err
	}
	websocketURL := *cfg.baseURL
	websocketURL.Path = strings.TrimRight(websocketURL.Path, "/") + "/api/v1/realtime"
	query := websocketURL.Query()
	query.Set("circle_id", cfg.circleID)
	websocketURL.RawQuery = query.Encode()
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, websocketURL.String(), nil)
	if err != nil {
		connection.Close()
		return nil, nil, err
	}
	request.Header.Set("Authorization", "Bearer "+cfg.viewerToken)
	request.Header.Set("Connection", "Upgrade")
	request.Header.Set("Upgrade", "websocket")
	request.Header.Set("Sec-WebSocket-Version", "13")
	request.Header.Set("Sec-WebSocket-Key", base64.StdEncoding.EncodeToString(randomKey))
	request.Header.Set("Sec-WebSocket-Protocol", "parutracker.realtime.v1")
	if err := request.Write(connection); err != nil {
		connection.Close()
		return nil, nil, fmt.Errorf("write websocket handshake: %w", err)
	}
	reader := bufio.NewReader(connection)
	response, err := http.ReadResponse(reader, request)
	if err != nil {
		connection.Close()
		return nil, nil, fmt.Errorf("read websocket handshake: %w", err)
	}
	if response.StatusCode != http.StatusSwitchingProtocols {
		body, _ := io.ReadAll(io.LimitReader(response.Body, 4096))
		response.Body.Close()
		connection.Close()
		return nil, nil, fmt.Errorf("websocket handshake returned %s: %s", response.Status, body)
	}
	if response.Header.Get("Sec-WebSocket-Protocol") != "parutracker.realtime.v1" {
		connection.Close()
		return nil, nil, errors.New("server did not negotiate the realtime subprotocol")
	}
	return connection, reader, nil
}

func uploadSample(ctx context.Context, cfg configuration) (string, error) {
	sampleID, err := randomUUID()
	if err != nil {
		return "", err
	}
	body, err := json.Marshal(map[string]any{
		"samples": []any{map[string]any{
			"id":              sampleID,
			"sequence_number": time.Now().Unix() + 1000,
			"captured_at":     time.Now().UTC().Add(5 * time.Second).Format(time.RFC3339Nano),
			"latitude":        51.501,
			"longitude":       -0.123,
			"accuracy_m":      4.5,
			"speed_mps":       1.4,
			"is_mock":         false,
			"provider":        "fused",
		}},
	})
	if err != nil {
		return "", err
	}
	endpoint := *cfg.baseURL
	endpoint.Path = strings.TrimRight(endpoint.Path, "/") + "/api/v1/samples:batch"
	request, err := http.NewRequestWithContext(
		ctx, http.MethodPost, endpoint.String(), bytes.NewReader(body),
	)
	if err != nil {
		return "", err
	}
	request.Header.Set("Authorization", "Bearer "+cfg.uploaderToken)
	request.Header.Set("Content-Type", "application/json")
	request.Header.Set("Idempotency-Key", "realtime-smoke-"+strings.ReplaceAll(sampleID, "-", ""))
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		return "", fmt.Errorf("upload realtime sample: %w", err)
	}
	defer response.Body.Close()
	responseBody, _ := io.ReadAll(io.LimitReader(response.Body, 1<<20))
	if response.StatusCode != http.StatusOK {
		return "", fmt.Errorf("sample upload returned %s: %s", response.Status, responseBody)
	}
	var result struct {
		AcceptedIDs []string `json:"accepted_ids"`
	}
	if err := json.Unmarshal(responseBody, &result); err != nil {
		return "", err
	}
	if len(result.AcceptedIDs) != 1 || result.AcceptedIDs[0] != sampleID {
		return "", fmt.Errorf("sample was not accepted: %s", responseBody)
	}
	return sampleID, nil
}

func setSharing(ctx context.Context, cfg configuration, enabled bool) error {
	body, err := json.Marshal(map[string]bool{"sharing_enabled": enabled})
	if err != nil {
		return err
	}
	endpoint := *cfg.baseURL
	endpoint.Path = strings.TrimRight(endpoint.Path, "/") +
		"/api/v1/circles/" + cfg.circleID + "/sharing"
	request, err := http.NewRequestWithContext(
		ctx, http.MethodPatch, endpoint.String(), bytes.NewReader(body),
	)
	if err != nil {
		return err
	}
	request.Header.Set("Authorization", "Bearer "+cfg.uploaderToken)
	request.Header.Set("Content-Type", "application/merge-patch+json")
	response, err := http.DefaultClient.Do(request)
	if err != nil {
		return fmt.Errorf("update sharing: %w", err)
	}
	defer response.Body.Close()
	responseBody, _ := io.ReadAll(io.LimitReader(response.Body, 1<<20))
	if response.StatusCode != http.StatusOK {
		return fmt.Errorf("sharing update returned %s: %s", response.Status, responseBody)
	}
	return nil
}

func expectSharingEvent(
	connection net.Conn,
	reader *bufio.Reader,
	cfg configuration,
	enabled bool,
) error {
	value, err := readEvent(connection, reader)
	if err != nil {
		return err
	}
	if value.Type != "sharing.changed" || value.CircleID != cfg.circleID ||
		value.MemberID != cfg.memberID {
		return fmt.Errorf("unexpected sharing event envelope: %#v", value)
	}
	var payload struct {
		SharingEnabled bool `json:"sharing_enabled"`
	}
	if err := json.Unmarshal(value.Payload, &payload); err != nil {
		return fmt.Errorf("decode sharing payload: %w", err)
	}
	if payload.SharingEnabled != enabled {
		return fmt.Errorf(
			"sharing event enabled=%t, want %t", payload.SharingEnabled, enabled,
		)
	}
	return nil
}

type event struct {
	EventID  string          `json:"event_id"`
	Type     string          `json:"type"`
	CircleID string          `json:"circle_id"`
	MemberID string          `json:"member_id"`
	Payload  json.RawMessage `json:"payload"`
}

func readEvent(connection net.Conn, reader *bufio.Reader) (event, error) {
	_ = connection.SetReadDeadline(time.Now().Add(5 * time.Second))
	header := make([]byte, 2)
	if _, err := io.ReadFull(reader, header); err != nil {
		return event{}, fmt.Errorf("read websocket frame: %w", err)
	}
	if header[0]&0x0f != 1 || header[1]&0x80 != 0 {
		return event{}, errors.New("expected an unmasked text websocket frame")
	}
	length := uint64(header[1] & 0x7f)
	switch length {
	case 126:
		extended := make([]byte, 2)
		if _, err := io.ReadFull(reader, extended); err != nil {
			return event{}, err
		}
		length = uint64(binary.BigEndian.Uint16(extended))
	case 127:
		extended := make([]byte, 8)
		if _, err := io.ReadFull(reader, extended); err != nil {
			return event{}, err
		}
		length = binary.BigEndian.Uint64(extended)
	}
	if length > 1<<20 {
		return event{}, errors.New("websocket event exceeds 1 MiB")
	}
	payload := make([]byte, length)
	if _, err := io.ReadFull(reader, payload); err != nil {
		return event{}, err
	}
	var value event
	if err := json.Unmarshal(payload, &value); err != nil {
		return event{}, fmt.Errorf("decode websocket event: %w", err)
	}
	if value.EventID == "" {
		return event{}, errors.New("websocket event has no event_id")
	}
	return value, nil
}

func randomUUID() (string, error) {
	var value [16]byte
	if _, err := rand.Read(value[:]); err != nil {
		return "", err
	}
	value[6] = (value[6] & 0x0f) | 0x40
	value[8] = (value[8] & 0x3f) | 0x80
	return fmt.Sprintf(
		"%08x-%04x-%04x-%04x-%012x",
		value[0:4], value[4:6], value[6:8], value[8:10], value[10:16],
	), nil
}
