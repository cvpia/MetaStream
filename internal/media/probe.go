package media

import (
	"context"
	"encoding/json"
	"fmt"
	"os/exec"
	"strconv"
	"strings"
	"time"
)

// StreamInfo describes one audio/video/subtitle stream.
type StreamInfo struct {
	Index         int     `json:"index"`
	CodecType     string  `json:"codecType"`
	CodecName     string  `json:"codecName"`
	Profile       string  `json:"profile,omitempty"`
	Width         int     `json:"width,omitempty"`
	Height        int     `json:"height,omitempty"`
	PixFmt        string  `json:"pixFmt,omitempty"`
	BitDepth      int     `json:"bitDepth,omitempty"`
	FPS           float64 `json:"fps,omitempty"`
	Channels      int     `json:"channels,omitempty"`
	ChannelLayout string  `json:"channelLayout,omitempty"`
	Language      string  `json:"language,omitempty"`
	Title         string  `json:"title,omitempty"`
}

// ProbeInfo is the ffprobe result.
type ProbeInfo struct {
	Duration  float64      `json:"duration"`
	Format    string       `json:"format"`
	FormatLong string      `json:"formatLong,omitempty"`
	Size      int64        `json:"size"`
	BitRate   int64        `json:"bitRate"`
	Video     *StreamInfo  `json:"video,omitempty"`
	Audios    []StreamInfo `json:"audios,omitempty"`
	Subtitles []StreamInfo `json:"subtitles,omitempty"`
}

// Play modes.
const (
	ModeDirect    = "direct"    // browser-native file, 302 redirect to 115 CDN
	ModeRemux     = "remux"     // container only, ffmpeg stream copy -> fMP4
	ModeTranscode = "transcode" // full transcode with hardware acceleration
)

// ProbeURL inspects a remote or local media file with ffprobe.
func ProbeURL(ctx context.Context, ffprobe, input, userAgent string, timeout time.Duration) (*ProbeInfo, error) {
	if ffprobe == "" {
		return nil, fmt.Errorf("未找到 ffprobe")
	}
	if timeout <= 0 {
		timeout = 25 * time.Second
	}
	cctx, cancel := context.WithTimeout(ctx, timeout)
	defer cancel()
	args := []string{"-v", "error", "-print_format", "json", "-show_format", "-show_streams"}
	if userAgent != "" && (strings.HasPrefix(input, "http://") || strings.HasPrefix(input, "https://")) {
		args = append(args, "-user_agent", userAgent)
	}
	args = append(args, "-analyzeduration", "12M", "-probesize", "12M", input)
	cmd := exec.CommandContext(cctx, ffprobe, args...)
	out, err := cmd.Output()
	if err != nil {
		if ee, ok := err.(*exec.ExitError); ok {
			msg := strings.TrimSpace(string(ee.Stderr))
			if msg != "" {
				return nil, fmt.Errorf("ffprobe: %s", msg)
			}
		}
		return nil, fmt.Errorf("ffprobe 执行失败: %w", err)
	}
	var raw struct {
		Format struct {
			FormatName string `json:"format_name"`
			FormatLong string `json:"format_long_name"`
			Duration   string `json:"duration"`
			Size       string `json:"size"`
			BitRate    string `json:"bit_rate"`
		} `json:"format"`
		Streams []struct {
			Index         int    `json:"index"`
			CodecType     string `json:"codec_type"`
			CodecName     string `json:"codec_name"`
			Profile       string `json:"profile"`
			Width         int    `json:"width"`
			Height        int    `json:"height"`
			PixFmt        string `json:"pix_fmt"`
			BitsPerRaw    int    `json:"bits_per_raw_sample"`
			BitsPerSample int    `json:"bits_per_sample"`
			AvgFrameRate  string `json:"avg_frame_rate"`
			Channels      int    `json:"channels"`
			ChannelLayout string `json:"channel_layout"`
			Tags          struct {
				Language string `json:"language"`
				Title    string `json:"title"`
			} `json:"tags"`
			Duration string `json:"duration"`
		} `json:"streams"`
	}
	if err := json.Unmarshal(out, &raw); err != nil {
		return nil, fmt.Errorf("ffprobe 输出解析失败: %w", err)
	}
	p := &ProbeInfo{
		Format:     raw.Format.FormatName,
		FormatLong: raw.Format.FormatLong,
		Audios:     []StreamInfo{},
		Subtitles:  []StreamInfo{},
	}
	p.Duration, _ = strconv.ParseFloat(raw.Format.Duration, 64)
	p.Size, _ = strconv.ParseInt(raw.Format.Size, 10, 64)
	p.BitRate, _ = strconv.ParseInt(raw.Format.BitRate, 10, 64)
	for _, s := range raw.Streams {
		si := StreamInfo{
			Index: s.Index, CodecType: s.CodecType, CodecName: s.CodecName, Profile: s.Profile,
			Width: s.Width, Height: s.Height, PixFmt: s.PixFmt, Channels: s.Channels,
			ChannelLayout: s.ChannelLayout, Language: s.Tags.Language, Title: s.Tags.Title,
		}
		if s.BitsPerRaw != 0 {
			si.BitDepth = s.BitsPerRaw
		} else if s.BitsPerSample != 0 {
			si.BitDepth = s.BitsPerSample
		}
		if f := parseFPS(s.AvgFrameRate); f > 0 {
			si.FPS = f
		}
		switch s.CodecType {
		case "video":
			if p.Video == nil && !strings.Contains(strings.ToLower(s.CodecName), "mjpeg") && !strings.Contains(strings.ToLower(s.CodecName), "png") {
				v := si
				p.Video = &v
			}
		case "audio":
			p.Audios = append(p.Audios, si)
		case "subtitle":
			p.Subtitles = append(p.Subtitles, si)
		}
	}
	if p.Duration == 0 {
		// fall back to stream duration
		for _, s := range raw.Streams {
			if d, err := strconv.ParseFloat(s.Duration, 64); err == nil && d > p.Duration {
				p.Duration = d
			}
		}
	}
	if p.Video == nil {
		return nil, fmt.Errorf("未发现视频流")
	}
	return p, nil
}

func parseFPS(s string) float64 {
	parts := strings.Split(s, "/")
	if len(parts) == 2 {
		a, _ := strconv.ParseFloat(parts[0], 64)
		b, _ := strconv.ParseFloat(parts[1], 64)
		if b != 0 {
			return a / b
		}
		return 0
	}
	f, _ := strconv.ParseFloat(s, 64)
	return f
}

// ContainerExt returns the lower-case extension without dot.
func ContainerExt(name string) string {
	i := strings.LastIndex(name, ".")
	if i < 0 || i == len(name)-1 {
		return ""
	}
	ext := strings.ToLower(strings.TrimSpace(name[i+1:]))
	if j := strings.IndexAny(ext, "?#"); j >= 0 {
		ext = ext[:j]
	}
	return ext
}

// IsISO reports whether the file is a disc image.
func IsISO(name string) bool {
	switch ContainerExt(name) {
	case "iso", "img":
		return true
	}
	return false
}

// IsVideoFile reports whether the file extension is a playable video container.
func IsVideoFile(name string) bool {
	switch ContainerExt(name) {
	case "mp4", "m4v", "mkv", "ts", "m2ts", "mts", "avi", "mov", "wmv", "flv", "webm",
		"rmvb", "rm", "mpg", "mpeg", "vob", "iso", "img", "3gp", "asf", "f4v", "divx", "ogm":
		return true
	}
	return false
}

func videoDirectCompatible(codec, container string) bool {
	codec = strings.ToLower(codec)
	switch codec {
	case "h264":
		switch container {
		case "mp4", "m4v", "mov":
			return true
		}
	case "vp8", "vp9", "av1":
		return container == "webm"
	}
	return false
}

func audioDirectCompatible(codec string) bool {
	switch strings.ToLower(codec) {
	case "aac", "mp3", "opus", "vorbis":
		return true
	}
	return false
}

// DecideMode picks the most efficient playback strategy for a probed file.
func DecideMode(p *ProbeInfo, fileName string) (mode string, reason string) {
	if p == nil || p.Video == nil {
		return ModeTranscode, "无法读取媒体信息，尝试转码"
	}
	ext := ContainerExt(fileName)
	if IsISO(fileName) {
		return ModeTranscode, "ISO 光盘镜像：需先缓存到本地再由 ffmpeg 读取并硬件转码"
	}
	vcodec := strings.ToLower(p.Video.CodecName)
	acodec := ""
	if len(p.Audios) > 0 {
		acodec = strings.ToLower(p.Audios[0].CodecName)
	}
	if videoDirectCompatible(vcodec, ext) && (acodec == "" || audioDirectCompatible(acodec)) {
		return ModeDirect, "浏览器原生支持，直接 302 跳转播放"
	}
	if vcodec == "h264" {
		if acodec == "" || acodec == "aac" {
			return ModeRemux, "视频 H.264、音频 AAC：仅转封装为 fMP4，无损直出"
		}
		if acodec == "mp3" {
			return ModeRemux, "视频 H.264：仅转封装并转换音频为 AAC"
		}
		return ModeRemux, "视频 H.264，音频 " + strings.ToUpper(acodec) + "：转封装并转码音频"
	}
	return ModeTranscode, fmt.Sprintf("视频 %s / 音频 %s 浏览器不兼容，使用硬件加速转码为 H.264 + AAC", strings.ToUpper(vcodec), strings.ToUpper(acodec))
}

// AudioCanCopy reports whether the first audio stream can be stream-copied in remux mode.
func AudioCanCopy(p *ProbeInfo) bool {
	return p != nil && (len(p.Audios) == 0 || strings.ToLower(p.Audios[0].CodecName) == "aac")
}
