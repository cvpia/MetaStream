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

// flexInt accepts both JSON numbers and numeric strings: newer ffprobe
// versions emit bits_per_raw_sample / bits_per_sample as strings.
type flexInt int

func (f *flexInt) UnmarshalJSON(b []byte) error {
	s := strings.Trim(strings.TrimSpace(string(b)), "\"")
	if s == "" || s == "null" || s == "N/A" {
		*f = 0
		return nil
	}
	if v, err := strconv.ParseFloat(s, 64); err == nil {
		*f = flexInt(v)
	}
	return nil
}

// StreamInfo describes one audio/video/subtitle stream.
type StreamInfo struct {
	Index          int     `json:"index"`
	CodecType      string  `json:"codecType"`
	CodecName      string  `json:"codecName"`
	CodecTag       string  `json:"codecTag,omitempty"`
	Profile        string  `json:"profile,omitempty"`
	Width          int     `json:"width,omitempty"`
	Height         int     `json:"height,omitempty"`
	PixFmt         string  `json:"pixFmt,omitempty"`
	BitDepth       int     `json:"bitDepth,omitempty"`
	FPS            float64 `json:"fps,omitempty"`
	Channels       int     `json:"channels,omitempty"`
	ChannelLayout  string  `json:"channelLayout,omitempty"`
	Language       string  `json:"language,omitempty"`
	Title          string  `json:"title,omitempty"`
	ColorPrimaries string  `json:"colorPrimaries,omitempty"`
	ColorTransfer  string  `json:"colorTransfer,omitempty"`
	ColorSpace     string  `json:"colorSpace,omitempty"`
	ColorRange     string  `json:"colorRange,omitempty"`
	HDRType        string  `json:"hdrType,omitempty"`
	DVProfile      int     `json:"dvProfile,omitempty"`
	DVBlCompatID   int     `json:"dvBlCompatId,omitempty"`
}

// ProbeInfo is the ffprobe result.
type ProbeInfo struct {
	Duration   float64      `json:"duration"`
	Format     string       `json:"format"`
	FormatLong string       `json:"formatLong,omitempty"`
	Size       int64        `json:"size"`
	BitRate    int64        `json:"bitRate"`
	Video      *StreamInfo  `json:"video,omitempty"`
	Audios     []StreamInfo `json:"audios,omitempty"`
	Subtitles  []StreamInfo `json:"subtitles,omitempty"`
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
	args = append(args, "-analyzeduration", "5M", "-probesize", "6M", input)
	cmd := exec.CommandContext(cctx, ffprobe, args...)
	cmd.Env = CleanEnv()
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
			Index         int     `json:"index"`
			CodecType     string  `json:"codec_type"`
			CodecName     string  `json:"codec_name"`
			CodecTagStr   string  `json:"codec_tag_string"`
			Profile       string  `json:"profile"`
			Width         int     `json:"width"`
			Height        int     `json:"height"`
			PixFmt        string  `json:"pix_fmt"`
			BitsPerRaw    flexInt `json:"bits_per_raw_sample"`
			BitsPerSample flexInt `json:"bits_per_sample"`
			AvgFrameRate  string  `json:"avg_frame_rate"`
			Channels      int     `json:"channels"`
			ChannelLayout string  `json:"channel_layout"`
			Tags          struct {
				Language string `json:"language"`
				Title    string `json:"title"`
			} `json:"tags"`
			Duration       string `json:"duration"`
			ColorPrimaries string `json:"color_primaries"`
			ColorTransfer  string `json:"color_transfer"`
			ColorSpace     string `json:"color_space"`
			ColorRange     string `json:"color_range"`
			SideDataList   []struct {
				SideDataType string `json:"side_data_type"`
				DVProfile    int    `json:"dv_profile"`
				DVBlCompatID int    `json:"dv_bl_signal_compatibility_id"`
			} `json:"side_data_list"`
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
			Index: s.Index, CodecType: s.CodecType, CodecName: s.CodecName, CodecTag: s.CodecTagStr, Profile: s.Profile,
			Width: s.Width, Height: s.Height, PixFmt: s.PixFmt, Channels: s.Channels,
			ChannelLayout: s.ChannelLayout, Language: s.Tags.Language, Title: s.Tags.Title,
			ColorPrimaries: s.ColorPrimaries, ColorTransfer: s.ColorTransfer,
			ColorSpace: s.ColorSpace, ColorRange: s.ColorRange,
		}
		for _, sd := range s.SideDataList {
			t := strings.ToLower(sd.SideDataType)
			switch {
			case strings.Contains(t, "dovi") || strings.Contains(t, "dolby vision"):
				si.HDRType = "Dolby Vision"
				si.DVProfile = sd.DVProfile
				si.DVBlCompatID = sd.DVBlCompatID
			case strings.Contains(t, "hdr10+") && si.HDRType == "":
				si.HDRType = "HDR10+"
			case strings.Contains(t, "hdr") && si.HDRType == "":
				si.HDRType = "HDR"
			}
		}
		if s.BitsPerRaw != 0 {
			si.BitDepth = int(s.BitsPerRaw)
		} else if s.BitsPerSample != 0 {
			si.BitDepth = int(s.BitsPerSample)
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
	case "h264", "hevc":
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

// HDRDescription reports the detected HDR / wide-gamut format, or "" for SDR.
func HDRDescription(p *ProbeInfo) string {
	if p == nil || p.Video == nil {
		return ""
	}
	v := p.Video
	tr := strings.ToLower(v.ColorTransfer)
	pr := strings.ToLower(v.ColorPrimaries)
	sp := strings.ToLower(v.ColorSpace)
	prof := strings.ToLower(v.Profile)
	if v.HDRType != "" {
		if v.HDRType == "Dolby Vision" && v.DVProfile > 0 {
			return fmt.Sprintf("Dolby Vision Profile %d", v.DVProfile)
		}
		return v.HDRType
	}
	if strings.Contains(prof, "dolby vision") || strings.Contains(prof, "dovi") {
		return "Dolby Vision"
	}
	switch {
	case strings.Contains(tr, "smpte2084"):
		return "HDR10 (PQ)"
	case strings.Contains(tr, "arib-std-b67"):
		return "HLG"
	case strings.Contains(pr, "bt2020") || strings.Contains(pr, "smpte2020") || strings.Contains(sp, "bt2020"):
		return "BT.2020 广色域"
	}
	return ""
}

// NeedsToneMap reports whether the file has HDR / Dolby Vision / BT.2020 color
// metadata that browsers do not tone-map correctly (washed out / green / purple).
func NeedsToneMap(p *ProbeInfo) bool {
	return HDRDescription(p) != ""
}

// ToneMapFilter converts HDR10 / HLG / Dolby Vision / BT.2020 to SDR BT.709
// using zscale + tonemap (Hable) so browsers display consistent colors.
func ToneMapFilter(p *ProbeInfo) string {
	if p == nil || p.Video == nil {
		return ""
	}
	tr := strings.ToLower(p.Video.ColorTransfer)
	pr := strings.ToLower(p.Video.ColorPrimaries)
	sp := strings.ToLower(p.Video.ColorSpace)
	if strings.Contains(tr, "arib-std-b67") {
		return "setparams=color_primaries=bt2020:color_trc=arib-std-b67:colorspace=bt2020nc," +
			"zscale=t=linear:npl=1000,format=gbrpf32le,zscale=p=bt709," +
			"tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"
	}
	if pr == "" || pr == "unknown" {
		pr = "bt2020"
	}
	if sp == "" || sp == "unknown" {
		sp = "bt2020nc"
	}
	if tr == "" || tr == "unknown" {
		tr = "smpte2084"
	}
	return "setparams=color_primaries=" + pr + ":color_trc=" + tr + ":colorspace=" + sp + "," +
		"zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709," +
		"tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"
}

// ToneMapOutputSize picks the tone-mapped output dimensions. GPU tone mapping
// of 4K HDR is far slower than real time on consumer cards, so the output is
// capped at 1080p (or the user-selected smaller quality) regardless of source.
func ToneMapOutputSize(p *ProbeInfo, quality string) (w, h int) {
	if p == nil || p.Video == nil || p.Video.Width <= 0 || p.Video.Height <= 0 {
		return 0, 0
	}
	sw, sh := p.Video.Width, p.Video.Height
	capH := 1080
	switch quality {
	case "720":
		capH = 720
	case "480":
		capH = 480
	}
	if sh > capH {
		h = capH
		w = int(float64(sw)*float64(capH)/float64(sh) + 0.5)
	} else {
		w, h = sw, sh
	}
	w &^= 1
	h &^= 1
	if w < 2 {
		w = 2
	}
	if h < 2 {
		h = 2
	}
	return w, h
}

// LibplaceboToneMapFilter builds a GPU (Vulkan) tone-mapping filter chain.
// Unlike zscale+tonemap it understands Dolby Vision metadata (including
// Profile 5 whose base layer is ICtCp / IPT and has no HDR10 fallback), so it
// fixes both the green/purple colour cast and the CPU-bound stutter.
// capFPS drops high-frame-rate sources to 30fps before filtering so the GPU
// can keep up with 4K 60fps HDR/DV material in real time.
func LibplaceboToneMapFilter(p *ProbeInfo, quality string, capFPS bool) string {
	w, h := ToneMapOutputSize(p, quality)
	parts := make([]string, 0, 2)
	if capFPS {
		parts = append(parts, "fps=30")
	}
	parts = append(parts, fmt.Sprintf(
		"libplacebo=w=%d:h=%d:apply_dolbyvision=true:tonemapping=bt.2390:colorspace=bt709:color_primaries=bt709:color_trc=bt709:range=tv:format=yuv420p",
		w, h))
	return strings.Join(parts, ",")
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
	aidx := DefaultAudioIndex(p)
	acodec := ""
	if len(p.Audios) > 0 {
		acodec = strings.ToLower(p.Audios[aidx].CodecName)
	}
	// 首音轨无解码器（如 AV3A，codecName 为空/none/av3a）时不做原文件 302 直通，避免浏览器
	// 默认选中该音轨后无声；改走 remux 以显式映射兼容音轨。
	unknownDefaultAudio := len(p.Audios) > 0 && !AudioDecodableByFFmpeg(p.Audios[0])
	// 原画直通优先：不重新编码。HDR/DV 也原样输出（保留 HDR/DV 元数据），
	// 由浏览器/系统自带的硬件解码负责显示；只有浏览器确实播放失败时，
	// 前端才回退到 GPU（libplacebo）色调映射转码。
	hdr := HDRDescription(p)
	if !unknownDefaultAudio && videoDirectCompatible(vcodec, ext) && (acodec == "" || audioDirectCompatible(acodec)) {
		if hdr != "" {
			return ModeDirect, hdr + " 原画直通：直接 302 跳转 115 直链，由浏览器硬件解码"
		}
		return ModeDirect, "浏览器原生支持，直接 302 跳转播放"
	}
	if vcodec == "h264" || vcodec == "hevc" {
		audioNote := ""
		if unknownDefaultAudio {
			audioNote = "，首音轨无解码器已切换兼容音轨"
		} else if acodec != "" && acodec != "aac" {
			audioNote = "，音频转 AAC"
		}
		label := "H.264"
		if vcodec == "hevc" {
			label = "H.265"
		}
		if hdr != "" {
			return ModeRemux, hdr + " 原画直通：仅无损转封装为 fMP4" + audioNote + "，不重新编码、秒开可拖进度；浏览器若无法解码将自动切换 GPU 色调映射转码"
		}
		return ModeRemux, "视频 " + label + "：无损转封装为 fMP4" + audioNote + "，不重新编码"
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
func AudioCanCopy(p *ProbeInfo) bool { return AudioCanCopyAt(p, 0) }

// AudioCanCopyAt reports whether the selected audio stream can be copied into fMP4.
// Only AAC is copied: MP3-in-fMP4 is not reliably decoded on Safari/TV WebViews and
// Chrome silently drops AC3/EAC3/DTS audio, so everything else is converted to AAC.
func AudioCanCopyAt(p *ProbeInfo, idx int) bool {
	if p == nil {
		// Unknown codec without probe info: transcode audio to AAC instead of
		// blindly copying (e.g. TrueHD cannot be decoded by browsers in MP4).
		return false
	}
	if len(p.Audios) == 0 {
		return true
	}
	if idx < 0 || idx >= len(p.Audios) {
		idx = 0
	}
	return strings.ToLower(strings.TrimSpace(p.Audios[idx].CodecName)) == "aac"
}

// AudioDecodableByFFmpeg reports whether ffmpeg can decode this audio track.
// AV3A tracks often surface with an empty/"none"/"av3a" codecName while the
// bundled ffmpeg build has no AV3A decoder.
func AudioDecodableByFFmpeg(a StreamInfo) bool {
	c := strings.ToLower(strings.TrimSpace(a.CodecName))
	if c == "" || c == "none" || c == "unknown" {
		return false
	}
	return !strings.HasPrefix(c, "av3a")
}

// IsAudioDecoderError matches ffmpeg stderr messages indicating that no decoder
// exists for the selected audio stream (as opposed to encoder/network failures).
func IsAudioDecoderError(msg string) bool {
	m := strings.ToLower(msg)
	if strings.Contains(m, "no decoder found") || strings.Contains(m, "no such decoder") ||
		strings.Contains(m, "failed to find decoder") || strings.Contains(m, "cannot find a decoder") {
		return true
	}
	return strings.Contains(m, "decoder") && strings.Contains(m, "not found for input stream")
}

// AudioDirectCompatible reports whether the container's default (first) audio
// track is natively decodable by desktop Chromium browsers in 302 direct mode.
func AudioDirectCompatible(p *ProbeInfo) bool {
	if p == nil || len(p.Audios) == 0 {
		return true
	}
	if !AudioDecodableByFFmpeg(p.Audios[0]) {
		return false
	}
	switch strings.ToLower(strings.TrimSpace(p.Audios[0].CodecName)) {
	case "aac", "mp3":
		return true
	}
	return false
}

// DefaultAudioIndex picks the default audio track index. Tracks without an ffmpeg
// decoder (e.g. AV3A with empty/none/av3a codecName) are skipped in favour of AAC
// first, then the first ffmpeg-decodable track.
func DefaultAudioIndex(p *ProbeInfo) int {
	if p == nil || len(p.Audios) == 0 {
		return 0
	}
	if AudioDecodableByFFmpeg(p.Audios[0]) {
		return 0
	}
	for i, a := range p.Audios {
		if strings.ToLower(strings.TrimSpace(a.CodecName)) == "aac" && AudioDecodableByFFmpeg(a) {
			return i
		}
	}
	for i, a := range p.Audios {
		if AudioDecodableByFFmpeg(a) {
			return i
		}
	}
	return 0
}

// FallbackAudioIndex returns a browser-friendly alternative audio track index
// (AAC preferred, then MP3, then any ffmpeg-decodable track) other than cur,
// or -1 when no alternative exists. Used when the selected audio track cannot
// be decoded by the active ffmpeg build. Non-AAC codecs are fine because remux
// and transcode both convert them to AAC for the browser.
func FallbackAudioIndex(p *ProbeInfo, cur int) int {
	if p == nil || len(p.Audios) < 2 {
		return -1
	}
	pick := func(match func(StreamInfo, string) bool) int {
		for i, a := range p.Audios {
			if i == cur || !AudioDecodableByFFmpeg(a) {
				continue
			}
			if match(a, strings.ToLower(strings.TrimSpace(a.CodecName))) {
				return i
			}
		}
		return -1
	}
	if i := pick(func(_ StreamInfo, c string) bool { return c == "aac" }); i >= 0 {
		return i
	}
	if i := pick(func(_ StreamInfo, c string) bool { return c == "mp3" }); i >= 0 {
		return i
	}
	return pick(func(_ StreamInfo, _ string) bool { return true })
}
