package cuegateway

import (
	"net/url"
	"strings"
)

// RequestStats counts outbound calls to the Cue search gateway.
type RequestStats struct {
	Search    int `json:"search"`
	Resources int `json:"resources"`
	Access    int `json:"access"`
	Login     int `json:"login"`
}

func (r RequestStats) Total() int { return r.Search + r.Resources + r.Access + r.Login }

func DiffStats(a, b RequestStats) RequestStats {
	return RequestStats{
		Search:    b.Search - a.Search,
		Resources: b.Resources - a.Resources,
		Access:    b.Access - a.Access,
		Login:     b.Login - a.Login,
	}
}

// Movie carries the title metadata of a matched candidate.
type Movie struct {
	ID            int      `json:"id"`
	Title         string   `json:"title"`
	Description   string   `json:"description"`
	Cover         string   `json:"cover"`
	BackdropURL   string   `json:"backdrop_url"`
	MovieType     string   `json:"movie_type"`
	MovieTypeDisp string   `json:"movie_type_display"`
	TMDBID        string   `json:"tmdb_id"`
	TMDBMediaType string   `json:"tmdb_media_type"`
	ReleaseYear   int      `json:"release_year"`
	Year          int      `json:"year"`
	ResourceCount int      `json:"resource_count"`
	NetdiskCount  int      `json:"netdisk_count"`
	Director      string   `json:"director,omitempty"`
	Actors        string   `json:"actors,omitempty"`
	Region        string   `json:"region,omitempty"`
	Category      string   `json:"category,omitempty"`
	CategoryName  string   `json:"category_name,omitempty"`
	CategorySlug  string   `json:"category_slug,omitempty"`
	Tags          []string `json:"tags,omitempty"`
	TagNames      []string `json:"tag_names,omitempty"`
	Views         int      `json:"views,omitempty"`
	CreatedAt     string   `json:"created_at,omitempty"`
}

// Resource is one magnet resource returned by the Cue gateway. AccessTicket
// holds the opaque gateway ref and is resolved lazily on user action.
type Resource struct {
	ID               int           `json:"id"`
	ResourceType     string        `json:"resource_type"`
	ResourceTypeDisp string        `json:"resource_type_display"`
	ShareLink        string        `json:"share_link"`
	ExtractionCode   string        `json:"extraction_code"`
	AccessCode       string        `json:"access_code,omitempty"`
	Description      string        `json:"description"`
	ResourceDesc     string        `json:"resource_description,omitempty"`
	FileSize         string        `json:"file_size"`
	Resolution       string        `json:"resolution"`
	LinkExposed      bool          `json:"link_exposed"`
	LinkHiddenReason string        `json:"link_hidden_reason"`
	AccessTicket     string        `json:"access_ticket,omitempty"`
	AccessMode       string        `json:"access_mode,omitempty"`
	AccessEndpoint   string        `json:"access_endpoint,omitempty"`
	AddedBy          string        `json:"added_by"`
	AddedAt          string        `json:"added_at"`
	// Source marks which search backend produced this resource so the UI can
	// group them: "cue" (Cue 网关), "pansou", "bt" (BT 索引器).
	Source           string        `json:"source,omitempty"`
	// Year is the release year reported by the backend (0 = unknown); used by
	// the TMDB-based relevance calibration.
	Year             int           `json:"year,omitempty"`
	InLibrary        bool          `json:"in_library,omitempty"`
	InLibraryExact   bool          `json:"in_library_exact,omitempty"`
	InLibraryNote    string        `json:"in_library_note,omitempty"`
	Priority         *PriorityInfo `json:"priority,omitempty"`
}

type PriorityInfo struct {
	Resolution string   `json:"resolution,omitempty"`
	Format     string   `json:"format,omitempty"`
	Disc       string   `json:"disc,omitempty"`
	Audio      string   `json:"audio,omitempty"`
	Tags       []string `json:"tags,omitempty"`
	Score      int      `json:"score,omitempty"`
}

func (r Resource) IsMagnet() bool {
	if strings.HasPrefix(strings.ToLower(strings.TrimSpace(r.ShareLink)), "magnet:") {
		return true
	}
	t := strings.ToLower(r.ResourceType + " " + r.ResourceTypeDisp)
	return strings.Contains(t, "magnet") || strings.Contains(t, "磁力")
}

func (r Resource) IsED2K() bool {
	if strings.HasPrefix(strings.ToLower(strings.TrimSpace(r.ShareLink)), "ed2k://") {
		return true
	}
	t := strings.ToLower(r.ResourceType + " " + r.ResourceTypeDisp)
	return strings.Contains(t, "ed2k") || strings.Contains(t, "电驴") || strings.Contains(t, "emule")
}

func (r Resource) IsCloudDownload() bool { return r.IsMagnet() || r.IsED2K() }

func (r Resource) Is115() bool {
	if r.IsMagnet() || r.IsED2K() {
		return false
	}
	t := strings.ToLower(r.ResourceType + " " + r.ResourceTypeDisp + " " + r.ShareLink)
	if strings.Contains(t, "115") {
		return true
	}
	u, err := url.Parse(r.ShareLink)
	if err == nil {
		h := strings.ToLower(u.Hostname())
		return h == "115.com" || strings.HasSuffix(h, ".115.com") || h == "115cdn.com" || strings.HasSuffix(h, ".115cdn.com")
	}
	return false
}

type Candidate struct {
	Movie       Movie      `json:"movie"`
	Score       float64    `json:"score"`
	Resources   []Resource `json:"resources"`
	AllCount    int        `json:"allCount"`
	Total115    int        `json:"total115"`
	TotalMagnet int        `json:"totalMagnet"`
	TotalED2K   int        `json:"totalEd2k"`
	More115     int        `json:"more115"`
	Checked     bool       `json:"checked"`
}

type FindResult struct {
	Title      string       `json:"title"`
	Query      string       `json:"query"`
	Candidates []Candidate  `json:"candidates"`
	First115   int          `json:"firstResourceId"`
	Requests   RequestStats `json:"requests"`
	Cached     bool         `json:"cached"`
	// SieveFiltered counts ad / sample candidates hidden by the content sieve.
	SieveFiltered int `json:"sieveFiltered,omitempty"`
}
