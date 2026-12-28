package jying

import (
	"regexp"
	"strconv"
	"strings"
)

var (
	reRes2160  = regexp.MustCompile(`(?i)(4k|2160p?|uhd)`)
	reRes1080  = regexp.MustCompile(`(?i)(1080p?|1080i|fhd)`)
	reRes720   = regexp.MustCompile(`(?i)(720p?|hd)`)
	reFmt      = regexp.MustCompile(`(?i)\b(iso|mkv|mp4|ts|m2ts|avi|wmv|rmvb|mov|flv|webm)\b`)
	reAudioTag = regexp.MustCompile(`(?i)(dts[\s-]?hd\s*ma|dts[\s-]?hd|truehd|atmos|dts[\s-]?x|eac3|dd\+|ddp|dolby\s*digital|ac3|flac|lpcm|dts|aac|opus|国语|粤语|中字|双语)`)
	reDiscTag  = regexp.MustCompile(`(?i)(原盘|bdmv|bluray|blu-ray|蓝光|remux|web-dl|webdl|hdtv|bdrip|dvdrip)`)
	reExtraTag = regexp.MustCompile(`(?i)(杜比视界|dolby\s*vision|\bdv\b|hdr10\+|hdr|中字|国粤|双语|全景声|imax|3d)`)
	reSizeNum  = regexp.MustCompile(`([0-9]+(?:\.[0-9]+)?)\s*(TB|GB|MB|KB|B)`)
)

// DetectPriority extracts resolution, container format, disc type, audio codec
// and extra tags from a resource description / filename and returns a base
// quality score (higher is better).
func DetectPriority(text string) *PriorityInfo {
	p := &PriorityInfo{}
	lower := strings.ToLower(text)
	switch {
	case reRes2160.MatchString(text):
		p.Resolution, p.Score = "4K", 40
	case reRes1080.MatchString(text):
		p.Resolution, p.Score = "1080P", 30
	case reRes720.MatchString(text):
		p.Resolution, p.Score = "720P", 20
	default:
		p.Resolution, p.Score = "未知", 5
	}
	if m := reFmt.FindString(text); m != "" {
		p.Format = strings.ToUpper(m)
	}
	if m := reDiscTag.FindString(lower); m != "" {
		d := strings.ToLower(m)
		switch {
		case strings.Contains(d, "原盘") || strings.Contains(d, "bdmv") || strings.Contains(d, "bluray") || strings.Contains(d, "blu-ray") || strings.Contains(d, "蓝光"):
			p.Disc, p.Score = "原盘", p.Score+18
		case strings.Contains(d, "remux"):
			p.Disc, p.Score = "REMUX", p.Score+14
		case strings.Contains(d, "web"):
			p.Disc, p.Score = "WEB", p.Score+6
		case strings.Contains(d, "hdtv"):
			p.Disc, p.Score = "HDTV", p.Score+3
		default:
			p.Disc = "压制"
		}
	}
	if p.Format == "ISO" {
		p.Disc, p.Score = "原盘", p.Score+18
	}
	if found := reAudioTag.FindAllString(text, -1); len(found) > 0 {
		seen := map[string]bool{}
		var auds []string
		for _, a := range found {
			k := strings.ToLower(strings.Join(strings.Fields(a), ""))
			if seen[k] {
				continue
			}
			seen[k] = true
			auds = append(auds, strings.ToUpper(strings.TrimSpace(a)))
		}
		p.Audio = strings.Join(auds[:minInt(2, len(auds))], " / ")
		al := strings.ToLower(p.Audio)
		switch {
		case strings.Contains(al, "atmos") || strings.Contains(al, "truehd") || strings.Contains(al, "dts-hd"):
			p.Score += 12
		case strings.Contains(al, "dts") || strings.Contains(al, "eac3") || strings.Contains(al, "dd"):
			p.Score += 8
		case strings.Contains(al, "flac") || strings.Contains(al, "lpcm"):
			p.Score += 6
		}
	}
	if found := reExtraTag.FindAllString(text, -1); len(found) > 0 {
		seen := map[string]bool{}
		for _, t := range found {
			k := strings.ToLower(strings.TrimSpace(t))
			if seen[k] {
				continue
			}
			seen[k] = true
			p.Tags = append(p.Tags, strings.TrimSpace(t))
			if strings.Contains(k, "杜比视界") || strings.Contains(k, "dolby") || strings.Contains(k, "hdr") {
				p.Score += 4
			}
		}
	}
	if p.Format == "MKV" || p.Format == "MP4" {
		p.Score += 2
	}
	return p
}

// ParseFileSize converts human-readable sizes like "58.2 GB" into bytes.
func ParseFileSize(s string) int64 {
	m := reSizeNum.FindStringSubmatch(strings.ToUpper(s))
	if len(m) != 3 {
		return 0
	}
	v, err := strconv.ParseFloat(m[1], 64)
	if err != nil {
		return 0
	}
	unit := m[2]
	switch unit {
	case "TB":
		v *= 1024 * 1024 * 1024 * 1024
	case "GB":
		v *= 1024 * 1024 * 1024
	case "MB":
		v *= 1024 * 1024
	case "KB":
		v *= 1024
	}
	return int64(v)
}

func minInt(a, b int) int {
	if a < b {
		return a
	}
	return b
}
