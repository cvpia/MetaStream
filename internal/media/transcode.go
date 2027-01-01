package media

import (
	"fmt"
	"runtime"
	"strconv"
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
	case "vaapi":
		return "h264_vaapi"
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
	case "vaapi":
		return "VAAPI (Intel/AMD 核显)"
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
	Mode       string // remux | transcode
	Input      string
	Start      float64
	Remote     bool
	UserAgent  string
	Probe      *ProbeInfo
	Encoder    string // resolved key
	Quality    string // original | 1080 | 720 | 480
	ISO        bool
	HwDecode   bool
	AudioIndex int      // selected audio stream index (0-based)
	PreInput   []string // extra input options placed right before -i (e.g. -f dvdvideo)
	QSVDevice  string   // Linux render node (e.g. /dev/dri/renderD128) for explicit VAAPI->QSV hwupload pipeline
	VAAPIDevice string  // Linux render node for the pure VAAPI pipeline (CPU decode -> hwupload -> h264_vaapi)
	// ToneMapEngine selects the HDR→SDR filter chain: "" / "libplacebo" uses
	// GPU Vulkan tone mapping (handles Dolby Vision incl. Profile 5, fast),
	// "zscale" keeps the legacy CPU zscale+tonemap chain as a fallback.
	ToneMapEngine string
}

func hwDecodeName(encoder string) string {
	switch encoder {
	case "nvenc":
		return "cuda"
	case "qsv":
		return "qsv"
	case "amf":
		if runtime.GOOS != "windows" {
			return "vaapi"
		}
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
		// -q:v (qscale/CQP) instead of -global_quality (ICQ): on Intel oneVPL /
		// Jasper Lake (N6005) + ffmpeg 6.1 libvpl builds, -global_quality 23 fails
		// MFXVideoENCODE_Init with MFX_ERR_INVALID_VIDEO_PARAM (-15), while -q:v 23
		// with -preset medium -profile:v high is verified to initialize cleanly.
		return []string{"-c:v", "h264_qsv", "-preset", "medium", "-q:v", "23", "-profile:v", "high"}
	case "amf":
		return []string{"-c:v", "h264_amf", "-quality", "balanced", "-rc", "cqp", "-qp_i", "22", "-qp_p", "24",
			"-profile:v", "high", "-pix_fmt", "yuv420p"}
	case "vaapi":
		// h264_vaapi only accepts hardware frames (hwupload feeds them), uses
		// QP rate control like QSV's verified -q:v path.
		return []string{"-c:v", "h264_vaapi", "-qp", "23", "-profile:v", "high"}
	case "videotoolbox":
		return []string{"-c:v", "h264_videotoolbox", "-b:v", "8000k", "-maxrate", "10000k", "-pix_fmt", "yuv420p"}
	default:
		return []string{"-c:v", "libx264", "-preset", "veryfast", "-crf", "23", "-profile:v", "high", "-pix_fmt", "yuv420p"}
	}
}

// BuildStreamArgs builds ffmpeg arguments that output fragmented MP4 to stdout.
func BuildStreamArgs(o StreamOptions) []string {
	args := []string{"-hide_banner", "-loglevel", "error", "-nostdin"}
	toneMap := o.Mode == ModeTranscode && o.Probe != nil && NeedsToneMap(o.Probe)
	usePlacebo := toneMap && o.ToneMapEngine != "zscale"
	// linuxQSVUpload is the verified VAAPI->QSV pipeline for Linux builds whose
	// QSV session cannot auto-init from software frames. It decodes on CPU,
	// runs CPU filters (scale / zscale), then uploads to a QSV hw device ctx.
	// libplacebo uses its own Vulkan device so it is left to the default path
	// (and falls back to zscale on failure, which lands here).
	linuxQSVUpload := o.Mode == ModeTranscode && o.Encoder == "qsv" &&
		strings.HasPrefix(o.QSVDevice, "/dev/dri/") && !usePlacebo
	// vaapiUpload is the pure VAAPI pipeline: CPU decode -> software filters
	// (scale / zscale / libplacebo) -> hwupload -> h264_vaapi. Unlike QSV it
	// also tolerates libplacebo on top (placebo emits software frames which
	// hwupload accepts), so no special-casing of the tone-map engine is needed.
	vaapiUpload := o.Mode == ModeTranscode && o.Encoder == "vaapi" &&
		strings.HasPrefix(o.VAAPIDevice, "/dev/dri/")
	if vaapiUpload {
		args = append(args,
			"-init_hw_device", "vaapi=va:"+o.VAAPIDevice,
			"-filter_hw_device", "va",
		)
	}
	if linuxQSVUpload {
		args = append(args,
			"-init_hw_device", "vaapi=qsvva:"+o.QSVDevice,
			"-init_hw_device", "qsv=qsvs@qsvva",
			"-filter_hw_device", "qsvs",
		)
	}
	// qsvGPU is the pure-GPU QSV pipeline: QSV hwaccel decode feeds QSV filters
	// (scale_qsv) and/or h264_qsv directly as qsv hardware surfaces. It is only
	// used when no software filter is in the chain: on ffmpeg 6.1 + oneVPL,
	// -hwaccel qsv emits qsv surfaces which software scale/zscale cannot read
	// ("Function not implemented") and libplacebo cannot ingest directly.
	qsvGPU := o.Mode == ModeTranscode && o.Encoder == "qsv" && o.HwDecode && !o.ISO &&
		!linuxQSVUpload && !toneMap && o.Start <= 0.05
	// When seeking into a remote stream (-ss > 0) or tone mapping on QSV,
	// decode on CPU so software filters (scale / libplacebo / zscale) get
	// software frames, then upload/encode via h264_qsv. Other hardware
	// encoders keep the legacy hwaccel rules (incl. libplacebo on NVENC).
	if o.Mode == ModeTranscode && o.HwDecode && !o.ISO && o.Encoder != "software" && !linuxQSVUpload {
		if qsvGPU || (o.Encoder != "qsv" && (usePlacebo || (!toneMap && o.Start <= 0.05))) {
			if dec := hwDecodeName(o.Encoder); dec != "" {
				args = append(args, "-hwaccel", dec)
			}
		}
	}
	if o.Start > 0.05 {
		args = append(args, "-ss", fmt.Sprintf("%.3f", o.Start))
	}
	if o.Remote || o.ISO {
		probesize, analyzeduration := "8M", "6M"
		if o.Mode == ModeRemux && o.Remote {
			// Remux copies streams and already has cached probe info (or only
			// needs the container headers), so a big analysis buffer just adds
			// CDN round-trips before the first fragment is emitted.
			probesize, analyzeduration = "512K", "512K"
			if o.Start > 0.05 {
				args = append(args, "-noaccurate_seek")
			}
		} else if o.Start > 0.05 && o.Remote {
			// Fast keyframe seek on remote 115 CDN instead of scanning 32MB.
			// Hardware decoders choke on mid-GOP starts ("PPS id out of range"),
			// so keep accurate keyframe seeking for the GPU tone-map path.
			probesize, analyzeduration = "4M", "4M"
			if !usePlacebo {
				args = append(args, "-noaccurate_seek")
			}
		}
		args = append(args, "-probesize", probesize, "-analyzeduration", analyzeduration)
	}
	if o.Remote && o.UserAgent != "" {
		args = append(args, "-user_agent", o.UserAgent)
	}
	args = append(args, o.PreInput...)
	args = append(args, "-i", o.Input)
	// Optional audio mapping (`?`) silently drops the audio stream and outputs a
	// video-only MP4 (picture plays, zero sound) when the map index is invalid.
	// Once probe confirms audio exists, map it strictly so failure triggers fallback.
	audioSuffix := "?"
	if o.Probe != nil && o.AudioIndex >= 0 && o.AudioIndex < len(o.Probe.Audios) {
		audioSuffix = ""
	}
	audioMap := "0:a:0" + audioSuffix
	if o.AudioIndex > 0 {
		audioMap = fmt.Sprintf("0:a:%d%s", o.AudioIndex, audioSuffix)
	}
	args = append(args, "-map", "0:v:0", "-map", audioMap, "-sn", "-dn")

	if o.Mode == ModeRemux {
		args = append(args, "-c:v", "copy")
		// Without probe info the audio codec is unknown; transcode audio to AAC
		// so the browser can always decode it (video is still a lossless copy).
		if o.Probe != nil && AudioCanCopyAt(o.Probe, o.AudioIndex) {
			args = append(args, "-c:a", "copy")
		} else {
			args = append(args, "-c:a", "aac", "-b:a", "192k", "-ac", "2")
		}
	} else {
		args = append(args, videoEncodeArgs(o.Encoder)...)
		// Short GOP so the fragmented MP4 muxer flushes the first fragment
		// within ~1s of content (24-30 frames) instead of waiting for NVENC's
		// default ~250-frame GOP: the browser can only start playing once the
		// first moof+mdat fragment is complete.
		gop := 30
		if o.Probe != nil && o.Probe.Video != nil && o.Probe.Video.FPS >= 20 {
			g := int(o.Probe.Video.FPS + 0.5)
			if g < 24 {
				g = 24
			}
			if g > 30 {
				g = 30
			}
			gop = g
		}
		args = append(args, "-g", strconv.Itoa(gop))
		var vf []string
		if toneMap {
			if usePlacebo {
				capFPS := o.Probe.Video != nil && o.Probe.Video.FPS > 30.5
				vf = append(vf, LibplaceboToneMapFilter(o.Probe, o.Quality, capFPS))
			} else {
				vf = append(vf, ToneMapFilter(o.Probe))
			}
		}
		scaleH := 0
		if o.Probe != nil && o.Probe.Video != nil && !usePlacebo {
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
				scaleH = capHeight
			} else if o.Probe.Video.Width > 3840 || o.Probe.Video.Height > 2160 {
				scaleH = 2160
			}
		}
		if scaleH > 0 {
			if qsvGPU {
				// GPU-side scaling keeps qsv surfaces on the GPU (verified on
				// N6005: 4K->1080p scale_qsv + h264_qsv ~112fps at ~0.5 CPU cores).
				w, h := qsvScaledSize(o.Probe.Video, scaleH)
				vf = append(vf, fmt.Sprintf("scale_qsv=w=%d:h=%d", w, h))
			} else {
				vf = append(vf, fmt.Sprintf("scale=-2:%d", scaleH))
			}
		}
		if linuxQSVUpload {
			vf = append(vf, "format=nv12", "hwupload")
		}
		if vaapiUpload {
			vf = append(vf, "format=nv12", "hwupload")
		}
		if len(vf) > 0 {
			args = append(args, "-vf", strings.Join(vf, ","))
		}
		if toneMap {
			args = append(args, "-color_primaries", "bt709", "-color_trc", "bt709", "-colorspace", "bt709", "-color_range", "tv")
		}
		args = append(args, "-c:a", "aac", "-b:a", "192k", "-ac", "2")
	}
	args = append(args, "-movflags", "frag_keyframe+empty_moov+default_base_moof", "-f", "mp4", "pipe:1")
	return args
}

// qsvScaledSize computes an explicit even target resolution for scale_qsv at
// capHeight preserving source aspect ratio (avoids scale_qsv -2 rounding quirks
// and odd H.264 macroblock widths).
func qsvScaledSize(v *StreamInfo, capH int) (int, int) {
	w, h := 2, capH
	if v != nil && v.Width > 0 && v.Height > 0 {
		w = int(float64(v.Width)*float64(capH)/float64(v.Height) + 0.5)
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
