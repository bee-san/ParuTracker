package exports

import (
	"encoding/json"
	"encoding/xml"
	"fmt"
	"strconv"
	"time"
)

func encodeArtifact(job ClaimedJob, data Data, generatedAt time.Time) ([]byte, error) {
	switch job.Format {
	case "json":
		return encodeJSON(job, data, generatedAt)
	case "geojson":
		return encodeGeoJSON(job, data, generatedAt)
	case "gpx":
		return encodeGPX(job, data, generatedAt)
	default:
		return nil, ErrValidation
	}
}

func encodeJSON(job ClaimedJob, data Data, generatedAt time.Time) ([]byte, error) {
	datasets := make(map[string]any, len(job.Datasets))
	for _, name := range job.Datasets {
		switch name {
		case "raw_samples":
			datasets[name] = nonNil(data.Samples)
		case "tracks":
			datasets[name] = nonNil(data.Tracks)
		case "visits":
			datasets[name] = nonNil(data.Visits)
		case "places":
			datasets[name] = nonNil(data.Places)
		case "corrections":
			datasets[name] = nonNil(data.Corrections)
		}
	}
	return json.MarshalIndent(map[string]any{
		"format":       "parutracker-export-v1",
		"generated_at": generatedAt,
		"datasets":     datasets,
	}, "", "  ")
}

type geoJSONFeature struct {
	Type       string         `json:"type"`
	ID         string         `json:"id"`
	Geometry   any            `json:"geometry"`
	Properties map[string]any `json:"properties"`
}

func encodeGeoJSON(job ClaimedJob, data Data, generatedAt time.Time) ([]byte, error) {
	features := make([]geoJSONFeature, 0, len(data.Samples)+len(data.Tracks)+len(data.Visits)+len(data.Places)+len(data.Corrections))
	selected := selectedDatasets(job.Datasets)
	if selected["raw_samples"] {
		for _, sample := range data.Samples {
			properties := structToMap(sample)
			delete(properties, "longitude")
			delete(properties, "latitude")
			features = append(features, geoJSONFeature{
				Type: "Feature", ID: sample.ID,
				Geometry: map[string]any{
					"type": "Point", "coordinates": []float64{sample.Longitude, sample.Latitude},
				},
				Properties: withDataset(properties, "raw_samples"),
			})
		}
	}
	if selected["tracks"] {
		for _, track := range data.Tracks {
			var geometry any
			if err := json.Unmarshal(track.Geometry, &geometry); err != nil {
				return nil, fmt.Errorf("decode track geometry: %w", err)
			}
			properties := structToMap(track)
			delete(properties, "geometry")
			features = append(features, geoJSONFeature{
				Type: "Feature", ID: track.ID, Geometry: geometry,
				Properties: withDataset(properties, "tracks"),
			})
		}
	}
	if selected["visits"] {
		for _, visit := range data.Visits {
			properties := structToMap(visit)
			delete(properties, "longitude")
			delete(properties, "latitude")
			features = append(features, geoJSONFeature{
				Type: "Feature", ID: visit.ID,
				Geometry: map[string]any{
					"type": "Point", "coordinates": []float64{visit.Longitude, visit.Latitude},
				},
				Properties: withDataset(properties, "visits"),
			})
		}
	}
	if selected["places"] {
		for _, place := range data.Places {
			properties := structToMap(place)
			delete(properties, "longitude")
			delete(properties, "latitude")
			features = append(features, geoJSONFeature{
				Type: "Feature", ID: place.ID,
				Geometry: map[string]any{
					"type": "Point", "coordinates": []float64{place.Longitude, place.Latitude},
				},
				Properties: withDataset(properties, "places"),
			})
		}
	}
	if selected["corrections"] {
		for _, correction := range data.Corrections {
			features = append(features, geoJSONFeature{
				Type: "Feature", ID: correction.ID, Geometry: nil,
				Properties: withDataset(structToMap(correction), "corrections"),
			})
		}
	}
	return json.MarshalIndent(map[string]any{
		"type":         "FeatureCollection",
		"generated_at": generatedAt,
		"datasets":     job.Datasets,
		"features":     features,
	}, "", "  ")
}

type gpxDocument struct {
	XMLName    xml.Name      `xml:"gpx"`
	Version    string        `xml:"version,attr"`
	Creator    string        `xml:"creator,attr"`
	XMLNS      string        `xml:"xmlns,attr"`
	ParuXMLNS  string        `xml:"xmlns:paru,attr"`
	Metadata   gpxMetadata   `xml:"metadata"`
	Waypoints  []gpxWaypoint `xml:"wpt"`
	Tracks     []gpxTrack    `xml:"trk"`
	Extensions gpxExtensions `xml:"extensions"`
}

type gpxMetadata struct {
	Time time.Time `xml:"time"`
}

type gpxWaypoint struct {
	Latitude   string           `xml:"lat,attr"`
	Longitude  string           `xml:"lon,attr"`
	Time       *time.Time       `xml:"time,omitempty"`
	Name       string           `xml:"name,omitempty"`
	Type       string           `xml:"type"`
	Extensions gpxItemExtension `xml:"extensions"`
}

type gpxTrack struct {
	Name       string            `xml:"name"`
	Type       string            `xml:"type"`
	Segments   []gpxTrackSegment `xml:"trkseg"`
	Extensions gpxItemExtension  `xml:"extensions"`
}

type gpxTrackSegment struct {
	Points []gpxTrackPoint `xml:"trkpt"`
}

type gpxTrackPoint struct {
	Latitude  string     `xml:"lat,attr"`
	Longitude string     `xml:"lon,attr"`
	Time      *time.Time `xml:"time,omitempty"`
}

type gpxItemExtension struct {
	ID string `xml:"paru:id,omitempty"`
}

type gpxExtensions struct {
	Datasets    []string        `xml:"paru:dataset"`
	Corrections []gpxCorrection `xml:"paru:correction"`
}

type gpxCorrection struct {
	ID       string    `xml:"id,attr"`
	Activity string    `xml:"activity,attr"`
	From     time.Time `xml:"from,attr"`
	To       time.Time `xml:"to,attr"`
}

func encodeGPX(job ClaimedJob, data Data, generatedAt time.Time) ([]byte, error) {
	document := gpxDocument{
		Version: "1.1", Creator: "ParuTracker",
		XMLNS:      "http://www.topografix.com/GPX/1/1",
		ParuXMLNS:  "https://parutracker.app/xmlns/export/1",
		Metadata:   gpxMetadata{Time: generatedAt},
		Extensions: gpxExtensions{Datasets: append([]string(nil), job.Datasets...)},
	}
	selected := selectedDatasets(job.Datasets)
	if selected["raw_samples"] && len(data.Samples) > 0 {
		segment := gpxTrackSegment{Points: make([]gpxTrackPoint, 0, len(data.Samples))}
		for _, sample := range data.Samples {
			capturedAt := sample.CapturedAt
			segment.Points = append(segment.Points, gpxTrackPoint{
				Latitude: coordinate(sample.Latitude), Longitude: coordinate(sample.Longitude),
				Time: &capturedAt,
			})
		}
		document.Tracks = append(document.Tracks, gpxTrack{
			Name: "Raw samples", Type: "raw_samples",
			Segments: []gpxTrackSegment{segment},
		})
	}
	if selected["tracks"] {
		for _, track := range data.Tracks {
			var geometry struct {
				Coordinates [][]float64 `json:"coordinates"`
			}
			if err := json.Unmarshal(track.Geometry, &geometry); err != nil {
				return nil, fmt.Errorf("decode GPX track geometry: %w", err)
			}
			segment := gpxTrackSegment{}
			for _, position := range geometry.Coordinates {
				if len(position) < 2 {
					continue
				}
				segment.Points = append(segment.Points, gpxTrackPoint{
					Latitude: coordinate(position[1]), Longitude: coordinate(position[0]),
				})
			}
			document.Tracks = append(document.Tracks, gpxTrack{
				Name: track.DominantActivity, Type: "tracks",
				Segments:   []gpxTrackSegment{segment},
				Extensions: gpxItemExtension{ID: track.ID},
			})
		}
	}
	if selected["visits"] {
		for _, visit := range data.Visits {
			startedAt := visit.StartedAt
			name := "Visit"
			if visit.Name != nil {
				name = *visit.Name
			}
			document.Waypoints = append(document.Waypoints, gpxWaypoint{
				Latitude: coordinate(visit.Latitude), Longitude: coordinate(visit.Longitude),
				Time: &startedAt, Name: name, Type: "visits",
				Extensions: gpxItemExtension{ID: visit.ID},
			})
		}
	}
	if selected["places"] {
		for _, place := range data.Places {
			name := "Place"
			if place.Name != nil {
				name = *place.Name
			}
			document.Waypoints = append(document.Waypoints, gpxWaypoint{
				Latitude: coordinate(place.Latitude), Longitude: coordinate(place.Longitude),
				Name: name, Type: "places", Extensions: gpxItemExtension{ID: place.ID},
			})
		}
	}
	if selected["corrections"] {
		for _, correction := range data.Corrections {
			document.Extensions.Corrections = append(document.Extensions.Corrections, gpxCorrection{
				ID: correction.ID, Activity: correction.CorrectedActivity,
				From: correction.SegmentStartedAt, To: correction.SegmentEndedAt,
			})
		}
	}
	body, err := xml.MarshalIndent(document, "", "  ")
	if err != nil {
		return nil, err
	}
	return append([]byte(xml.Header), body...), nil
}

func selectedDatasets(datasets []string) map[string]bool {
	result := make(map[string]bool, len(datasets))
	for _, dataset := range datasets {
		result[dataset] = true
	}
	return result
}

func structToMap(value any) map[string]any {
	encoded, _ := json.Marshal(value)
	var result map[string]any
	_ = json.Unmarshal(encoded, &result)
	return result
}

func withDataset(properties map[string]any, dataset string) map[string]any {
	properties["dataset"] = dataset
	return properties
}

func coordinate(value float64) string {
	return strconv.FormatFloat(value, 'f', 7, 64)
}

func nonNil[T any](items []T) []T {
	if items == nil {
		return []T{}
	}
	return items
}
