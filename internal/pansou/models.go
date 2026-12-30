package pansou

import "time"

// Link is one netdisk link inside a PanSou search result message.
type Link struct {
	Type      string    `json:"type"`
	URL       string    `json:"url"`
	Password  string    `json:"password"`
	Datetime  time.Time `json:"datetime,omitempty"`
	WorkTitle string    `json:"work_title,omitempty"`
}

// SearchResult is one aggregated result message when res=all / results.
type SearchResult struct {
	MessageID string    `json:"message_id"`
	UniqueID  string    `json:"unique_id"`
	Channel   string    `json:"channel"`
	Datetime  time.Time `json:"datetime"`
	Title     string    `json:"title"`
	Content   string    `json:"content"`
	Links     []Link    `json:"links"`
	Tags      []string  `json:"tags,omitempty"`
}

// MergedLink is one link grouped by netdisk type when res=merge.
type MergedLink struct {
	URL      string    `json:"url"`
	Password string    `json:"password"`
	Note     string    `json:"note"`
	Datetime time.Time `json:"datetime"`
	Source   string    `json:"source,omitempty"`
	Images   []string  `json:"images,omitempty"`
}

// SearchResponse covers both the bare response and the {code,message,data} envelope.
type SearchResponse struct {
	Total        int                     `json:"total"`
	Results      []SearchResult          `json:"results,omitempty"`
	MergedByType map[string][]MergedLink `json:"merged_by_type,omitempty"`
	Code         int                     `json:"code,omitempty"`
	Message      string                  `json:"message,omitempty"`
	Data         *SearchResponse         `json:"data,omitempty"`
}

// Item is a normalized 115 share link returned by PanSou.
type Item struct {
	URL      string
	Password string
	Note     string
	Source   string
	Datetime time.Time
}
