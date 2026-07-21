package geocode

import (
	"context"
	"encoding/json"
	"fmt"
	"io"
	"net/http"
	"net/url"
	"strings"
	"time"
)

const maxProviderResponse = 1 << 20

type HTTPProvider struct {
	kind        string
	endpoint    *url.URL
	userAgent   string
	attribution string
	client      *http.Client
}

func NewPhoton(rawURL, userAgent string, client *http.Client) (*HTTPProvider, error) {
	return newHTTPProvider(
		"photon", rawURL, userAgent, "© OpenStreetMap contributors", client,
	)
}

func NewNominatim(rawURL, userAgent string, client *http.Client) (*HTTPProvider, error) {
	return newHTTPProvider(
		"nominatim", rawURL, userAgent, "© OpenStreetMap contributors", client,
	)
}

func newHTTPProvider(
	kind, rawURL, userAgent, attribution string,
	client *http.Client,
) (*HTTPProvider, error) {
	endpoint, err := url.Parse(strings.TrimSpace(rawURL))
	if err != nil || endpoint.Scheme == "" || endpoint.Host == "" ||
		(endpoint.Scheme != "http" && endpoint.Scheme != "https") ||
		strings.TrimSpace(userAgent) == "" || len(userAgent) > 256 {
		return nil, ErrInvalid
	}
	if !strings.HasSuffix(strings.TrimRight(endpoint.Path, "/"), "/reverse") {
		endpoint.Path = strings.TrimRight(endpoint.Path, "/") + "/reverse"
	}
	if client == nil {
		client = &http.Client{Timeout: 10 * time.Second}
	}
	return &HTTPProvider{
		kind: kind, endpoint: endpoint, userAgent: userAgent,
		attribution: attribution, client: client,
	}, nil
}

func (p *HTTPProvider) Name() string {
	return p.kind
}

func (p *HTTPProvider) Attribution() string {
	return p.attribution
}

func (p *HTTPProvider) Reverse(ctx context.Context, point Point) (Result, error) {
	if !point.valid() {
		return Result{}, ErrInvalid
	}
	endpoint := *p.endpoint
	query := endpoint.Query()
	query.Set("lat", fmt.Sprintf("%.7f", point.Latitude))
	query.Set("lon", fmt.Sprintf("%.7f", point.Longitude))
	if p.kind == "nominatim" {
		query.Set("format", "jsonv2")
		query.Set("addressdetails", "1")
	}
	endpoint.RawQuery = query.Encode()
	request, err := http.NewRequestWithContext(ctx, http.MethodGet, endpoint.String(), nil)
	if err != nil {
		return Result{}, safeContextError(ctx, ErrUpstream)
	}
	request.Header.Set("Accept", "application/json")
	request.Header.Set("User-Agent", p.userAgent)
	response, err := p.client.Do(request)
	if err != nil {
		return Result{}, safeContextError(ctx, ErrUpstream)
	}
	defer response.Body.Close()
	if response.StatusCode == http.StatusTooManyRequests {
		_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, maxProviderResponse))
		return Result{}, ErrRateLimit
	}
	if response.StatusCode < 200 || response.StatusCode >= 300 {
		_, _ = io.Copy(io.Discard, io.LimitReader(response.Body, maxProviderResponse))
		if response.StatusCode >= 400 && response.StatusCode < 500 {
			return Result{}, ErrInvalid
		}
		return Result{}, fmt.Errorf("%w: HTTP %d", ErrUpstream, response.StatusCode)
	}
	body, err := io.ReadAll(io.LimitReader(response.Body, maxProviderResponse+1))
	if err != nil {
		return Result{}, safeContextError(ctx, ErrUpstream)
	}
	if len(body) > maxProviderResponse {
		return Result{}, fmt.Errorf("%w: response too large", ErrUpstream)
	}
	if p.kind == "photon" {
		return normalizePhoton(body, p.attribution)
	}
	return normalizeNominatim(body, p.attribution)
}

func normalizePhoton(body []byte, attribution string) (Result, error) {
	var payload struct {
		Features []struct {
			Properties struct {
				Name     string `json:"name"`
				Street   string `json:"street"`
				City     string `json:"city"`
				State    string `json:"state"`
				Country  string `json:"country"`
				OSMKey   string `json:"osm_key"`
				OSMValue string `json:"osm_value"`
			} `json:"properties"`
		} `json:"features"`
	}
	if err := json.Unmarshal(body, &payload); err != nil {
		return Result{}, ErrUpstream
	}
	if len(payload.Features) == 0 {
		return Result{}, ErrNoResult
	}
	properties := payload.Features[0].Properties
	name := firstNonEmpty(properties.Name, properties.Street, properties.City, properties.State, properties.Country)
	if name == "" {
		return Result{}, ErrNoResult
	}
	display := joinNonEmpty(
		properties.Name, properties.Street, properties.City,
		properties.State, properties.Country,
	)
	return Result{
		Name: name, DisplayName: display,
		Category: mapCategory(properties.OSMKey, properties.OSMValue),
		Provider: "photon", Attribution: attribution,
		Payload: append([]byte(nil), body...),
	}, nil
}

func normalizeNominatim(body []byte, attribution string) (Result, error) {
	var payload struct {
		Name        string `json:"name"`
		DisplayName string `json:"display_name"`
		Category    string `json:"category"`
		Type        string `json:"type"`
		Licence     string `json:"licence"`
		Address     struct {
			HouseNumber   string `json:"house_number"`
			Road          string `json:"road"`
			Neighbourhood string `json:"neighbourhood"`
			City          string `json:"city"`
			Town          string `json:"town"`
			Village       string `json:"village"`
			State         string `json:"state"`
			Country       string `json:"country"`
		} `json:"address"`
	}
	if err := json.Unmarshal(body, &payload); err != nil {
		return Result{}, ErrUpstream
	}
	name := firstNonEmpty(
		payload.Name, payload.Address.Road, payload.Address.Neighbourhood,
		payload.Address.City, payload.Address.Town, payload.Address.Village,
		payload.Address.State, payload.Address.Country,
	)
	if name == "" {
		return Result{}, ErrNoResult
	}
	if payload.DisplayName == "" {
		payload.DisplayName = joinNonEmpty(
			payload.Name, payload.Address.Road, payload.Address.City,
			payload.Address.State, payload.Address.Country,
		)
	}
	if payload.Licence != "" {
		attribution = payload.Licence
	}
	return Result{
		Name: name, DisplayName: payload.DisplayName,
		Category: mapCategory(payload.Category, payload.Type),
		Provider: "nominatim", Attribution: attribution,
		Payload: append([]byte(nil), body...),
	}, nil
}

func mapCategory(key, value string) string {
	combined := strings.ToLower(key + " " + value)
	switch {
	case containsAny(combined, "restaurant", "cafe", "fast_food", "food"):
		return "food"
	case containsAny(combined, "shop", "supermarket", "mall", "retail"):
		return "shopping"
	case containsAny(combined, "hospital", "clinic", "doctor", "pharmacy", "health"):
		return "health"
	case containsAny(combined, "office", "commercial", "industrial"):
		return "work"
	case containsAny(combined, "station", "airport", "hotel", "travel"):
		return "travel"
	case containsAny(combined, "house", "residential", "apartment"):
		return "home"
	default:
		return "other"
	}
}

func containsAny(value string, candidates ...string) bool {
	for _, candidate := range candidates {
		if strings.Contains(value, candidate) {
			return true
		}
	}
	return false
}

func firstNonEmpty(values ...string) string {
	for _, value := range values {
		if value = strings.TrimSpace(value); value != "" {
			return value
		}
	}
	return ""
}

func joinNonEmpty(values ...string) string {
	result := make([]string, 0, len(values))
	seen := make(map[string]bool, len(values))
	for _, value := range values {
		value = strings.TrimSpace(value)
		if value != "" && !seen[value] {
			result = append(result, value)
			seen[value] = true
		}
	}
	return strings.Join(result, ", ")
}
