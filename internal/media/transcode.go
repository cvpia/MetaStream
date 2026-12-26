package media

import (
	"fmt"
	"strings"

	"meta/internal/store"
)

// EncoderName maps an encoder key to the ffmpeg encoder name.
func EncoderName(key string) string {
	switch key {
	case "nvenc":
		return "h264_nvenc"
	case "qsv":
		return "h264_qsv"
	case "amf":
		return "h264_amf"
	case "videotoolbox":
		return "h264_videotoolbox"
	default:
		return "libx264"
	}
}

// EncoderLabel returns the display name of an encoder key.
func EncoderLabel(key string) string {
	switch key {
	case "nvenc":
		return "NVIDIA NVENC"
	case "qsv":
		return "Intel Quick Sync (QSV)"
	case "amf":
		return "AMD AMF"
	case "videotoolbox":
		return "Apple VideoToolbox"
	default:
		return "软件编码 x264"
	}
}

// ResolveEncoder resolves the effective encoder key from preference + hardware info.
func ResolveEncoder(hw *store.HWCache, pref string) string {
	pref = strings.TrimSpace(strings.ToLower(pref))
	if pref == "" || pref == "auto" {
		if hw != nil && hw.Recommended != "" {
			return hw.Recommended
		}
		return "software"
	}
	if pref == "software" {
		return "software"
	}
	if hw != nil && hw.Encoders != nil && hw.Encoders[pref] {
		return pref
	}
	if hw != nil && hw.Recommended != "" {
		return hw.Recommended
	}
	return "software"
}

// StreamOptions describes one ffmpeg streaming job.
type StreamOptions struct {
	Mode      string // remux | transcode
	Input     string
	Start     float64
	Remote    bool
	UserAgent string
	Probe     *ProbeInfo
	Encoder   string // resolved key
	Quality   string // original | 1080 | 720 | 480
	ISO       bool
	HwDecode  bool
	PreInput  []string // extra input options placed right before -i (e.g. -f dvdvideo)
}

func hwDecodeName(encoder string) string {
	switch encoder {
	case "nvenc":
		return "cuda"
	case "qsv":
		return "qsv"
	case "amf":
		return "d3d11va"
	case "videotoolbox":
		return "videotoolbox"
	}
	return ""
}

func videoEncodeArgs(encoder string) []string {
	switch encoder {
	case "nvenc":
		return []string{"-c:v", "h264_nvenc", "-preset", "p4", "-tune", "hq", "-rc", "vbr", "-cq", "23",
			"-b:v", "0", "-maxrate", "12M", "-bufsize", "24M", "-profile:v", "high", "-pix_fmt", "yuv420p"}
	case "qsv":
		return []string{"-c:v", "h264_qsv", "-preset", "medium", "-global_quality", "23", "-profile:v", "high"}
	case "amf":
		return []string{"-c:v", "h264_amf", "-quality", "balanced", "-rc", "cqp", "-qp_i", "22", "-qp_p", "24",
			"-profile:v", "high", "-pix_fmt", "yuv420p"}
	case "videotoolbox":
		return []string{"-c:v", "h264_videotoolbox", "-b:v", "8000k", "-maxrate", "10000k", "-pix_fmt", "yuv420p"}
	default:
		return []string{"-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-profile:v", "high", "-pix_fmt", "yuv420p"}
	}
}

// BuildStreamArgs builds ffmpeg arguments that output fragmented MP4 to stdout.
func BuildStreamArgs(o StreamOptions) []string {
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin"}
	// When seeking into a remote stream (-ss > 0), hardware decode often fails
	// on mid-GOP parameter sets ("PPS id out of range" / 10-bit HEVC), so use
	// software decode + hardware encode for seeked playback.
	if o.Mode == ModeTranscode && o.HwDecode && !o.ISO && o.Start <= 0.05 {
		if dec := hwDecodeName(o.Encoder); dec != "" && o.Encoder != "software" {
			args = append(args, "-hwaccel", dec)
		}
	}
	if o.Start > 0.05 {
		args = append(args, "-ss", fmt.Sprintf("%.3f", o.Start))
	}
	if o.Remote || o.ISO {
		args = append(args, "-probesize", "32M", "-analyzeduration", "32M")
	}
	if o.Remote && o.UserAgent != "" {
		args = append(args, "-user_agent", o.UserAgent)
	}
	args = append(args, o.PreInput...)
	args = append(args, "-i", o.Input)
	args = append(args, "-map", "0:v:0", "-map", "0:a:0?", "-sn", "-dn")

	if o.Mode == ModeRemux {
		args = append(args, "-c:v", "copy")
		if AudioCanCopy(o.Probe) {
			args = append(args, "-c:a", "copy")
		} else {
			args = append(args, "-c:a", "aac", "-b:a", "192k", "-ac", "2")
		}
	} else {
		args = append(args, videoEncodeArgs(o.Encoder)...)
		if o.Probe != nil && o.Probe.Video != nil {
			capHeight := 0
			switch o.Quality {
			case "1080":
				capHeight = 1080
			case "720":
				capHeight = 720
			case "480":
				capHeight = 480
			}
			if capHeight > 0 && o.Probe.Video.Height > capHeight {
				args = append(args, "-vf", fmt.Sprintf("scale=-2:%d", capHeight))
			} else if o.Probe.Video.Width > 3840 || o.Probe.Video.Height > 2160 {
				args = append(args, "-vf", "scale=-2:2160")
			}
		}
		args = append(args, "-c:a", "aac", "-b:a", "192k", "-ac", "2")
	}
	args = append(args, "-movflags", "frag_keyframe+empty_moov+default_base_moof", "-f", "mp4", "pipe:1")
	return args
}
