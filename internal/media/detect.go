package media

import (
	"context"
	"encoding/json"
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"strconv"
	"strings"
	"time"

	"meta/internal/store"
)

// FindFFmpeg resolves ffmpeg/ffprobe paths. The built-in binaries embedded in
// the program come first; then config, FFMPEG_PATH, PATH and common dirs.
func FindFFmpeg(cfgFFmpeg, cfgFFprobe string) (string, string) {
	bFF, bFP := BundledPaths()
	ffmpeg := bFF
	if ffmpeg == "" {
		ffmpeg = strings.TrimSpace(cfgFFmpeg)
	}
	if ffmpeg == "" {
		if v := strings.TrimSpace(os.Getenv("FFMPEG_PATH")); v != "" {
			ffmpeg = v
		}
	}
	if ffmpeg == "" {
		if p, err := exec.LookPath("ffmpeg"); err == nil {
			ffmpeg = p
		}
	}
	if ffmpeg == "" {
		ffmpeg = searchCommonDirs("ffmpeg")
	}
	ffprobe := bFP
	if ffprobe == "" {
		ffprobe = strings.TrimSpace(cfgFFprobe)
	}
	if ffprobe == "" && ffmpeg != "" {
		dir := filepath.Dir(ffmpeg)
		base := "ffprobe"
		if strings.HasSuffix(strings.ToLower(ffmpeg), ".exe") {
			base = "ffprobe.exe"
		}
		cand := filepath.Join(dir, base)
		if _, err := os.Stat(cand); err == nil {
			ffprobe = cand
		}
	}
	if ffprobe == "" {
		if p, err := exec.LookPath("ffprobe"); err == nil {
			ffprobe = p
		}
	}
	if ffprobe == "" {
		ffprobe = searchCommonDirs("ffprobe")
	}
	return ffmpeg, ffprobe
}

func searchCommonDirs(bin string) string {
	name := bin
	if runtime.GOOS == "windows" {
		name += ".exe"
	}
	roots := []string{}
	if home, err := os.UserHomeDir(); err == nil {
		roots = append(roots, filepath.Join(home, "tools"), filepath.Join(home, "ffmpeg"), filepath.Join(home, "scoop", "apps"))
	}
	roots = append(roots,
		`C:\ffmpeg`, `C:\tools`, `D:\ffmpeg`, `D:\tools`, `/usr/local/bin`, `/opt/ffmpeg`,
	)
	cwd, _ := os.Getwd()
	roots = append(roots, filepath.Join(cwd, "ffmpeg"), filepath.Join(cwd, "tools"), filepath.Join(cwd, "bin"))
	for _, root := range roots {
		if p := walkFind(root, name, 3); p != "" {
			return p
		}
	}
	return ""
}

func walkFind(root, name string, depth int) string {
	if depth < 0 {
		return ""
	}
	entries, err := os.ReadDir(root)
	if err != nil {
		return ""
	}
	// direct hit first
	for _, e := range entries {
		if e.IsDir() {
			continue
		}
		if strings.EqualFold(e.Name(), name) {
			return filepath.Join(root, e.Name())
		}
	}
	for _, e := range entries {
		if !e.IsDir() || strings.HasPrefix(e.Name(), ".") {
			continue
		}
		if p := walkFind(filepath.Join(root, e.Name()), name, depth-1); p != "" {
			return p
		}
	}
	return ""
}

// runBounded starts a short-lived process and gives up after timeout without
// blocking forever on Wait (a wedged GPU driver can leave NVENC init stuck).
func runBounded(timeout time.Duration, bin string, args ...string) bool {
	cmd := exec.Command(bin, args...)
	cmd.Env = CleanEnv()
	if err := cmd.Start(); err != nil {
		return false
	}
	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	select {
	case err := <-done:
		return err == nil
	case <-time.After(timeout):
		_ = cmd.Process.Kill()
		return false
	}
}

func runOut(timeout time.Duration, bin string, args ...string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), timeout)
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, args...)
	cmd.Env = CleanEnv()
	b, err := cmd.CombinedOutput()
	return string(b), err
}

// Detect inspects ffmpeg capabilities, available hardware encoders and GPUs.
func Detect(ctx context.Context, ffmpegPath string) *store.HWCache {
	hw := &store.HWCache{
		CheckedAt:    time.Now(),
		FFmpegPath:   ffmpegPath,
		Encoders:     map[string]bool{},
		EncodersHEVC: map[string]bool{},
		GPUs:         []store.GPU{},
		Platform:     runtime.GOOS,
	}
	if runtime.GOOS == "linux" {
		hw.DRINodes = driRenderNodes("/dev/dri")
	}
	if ffmpegPath == "" {
		hw.Message = "未找到 ffmpeg，请安装后在设置中填写 ffmpeg 路径"
		return hw
	}
	ver, err := runOut(10*time.Second, ffmpegPath, "-hide_banner", "-version")
	if err != nil {
		detail := strings.TrimSpace(ver)
		if len(detail) > 300 {
			detail = detail[len(detail)-300:]
		}
		if detail != "" {
			hw.Message = "ffmpeg 无法执行: " + err.Error() + " (" + detail + ")"
		} else {
			hw.Message = "ffmpeg 无法执行: " + err.Error()
		}
		return hw
	}
	hw.FFmpegOK = true
	if i := strings.Index(ver, "\n"); i > 0 {
		ver = ver[:i]
	}
	hw.FFmpegVersion = strings.TrimSpace(ver)

	// hardware acceleration methods
	if out, err := runOut(10*time.Second, ffmpegPath, "-hide_banner", "-hwaccels"); err == nil {
		for _, line := range strings.Split(out, "\n") {
			line = strings.TrimSpace(line)
			if line != "" && !strings.HasPrefix(line, "Hardware") {
				hw.HWAccels = append(hw.HWAccels, line)
			}
		}
	}
	// encoders list
	encList := ""
	if out, err := runOut(10*time.Second, ffmpegPath, "-hide_banner", "-encoders"); err == nil {
		encList = out
	}
	hasEnc := func(name string) bool { return strings.Contains(encList, " "+name+" ") }

	// GPUs
	hw.GPUs = detectGPUs()

	// functional tests run the exact encoder flags used by BuildStreamArgs
	// (videoEncodeArgs): a bare encoder test without -q:v / -preset / -profile
	// can pass while real transcode sessions fail encoder init (MFX -15).
	test := func(key string) bool {
		pixFmt := "yuv420p"
		if key == "qsv" {
			// h264_qsv native software pixel format is nv12 (and qsv hw
			// surfaces), never yuv420p — forcing yuv420p breaks the probe.
			pixFmt = "nv12"
		}
		args := []string{"-hide_banner", "-loglevel", "error", "-nostdin", "-f", "lavfi", "-i", "testsrc=size=256x144:rate=5", "-t", "0.3"}
		args = append(args, videoEncodeArgs(key)...)
		args = append(args, "-pix_fmt", pixFmt, "-f", "null", "-")
		return runBounded(5*time.Second, ffmpegPath, args...)
	}
	// testQSVUpload verifies explicit VAAPI -> QSV device init with software
	// decode + hwupload, which works reliably on Linux oneVPL builds where a
	// bare MFXInit session fails to find the GPU.
	testQSVUpload := func(node string) bool {
		args := []string{
			"-hide_banner", "-loglevel", "error", "-nostdin",
			"-init_hw_device", "vaapi=qsvva:" + node,
			"-init_hw_device", "qsv=qsvs@qsvva",
			"-filter_hw_device", "qsvs",
			"-f", "lavfi", "-i", "testsrc=size=256x144:rate=5",
			"-t", "0.3", "-vf", "format=nv12,hwupload",
		}
		args = append(args, videoEncodeArgs("qsv")...)
		args = append(args, "-f", "null", "-")
		return runBounded(6*time.Second, ffmpegPath, args...)
	}
	// testVAAPIUpload verifies the pure VAAPI pipeline: CPU decode -> format=nv12
	// -> hwupload -> h264_vaapi on an explicit render node. This is the fallback
	// for Intel iGPUs whose oneVPL/QSV session cannot init (common on fnOS and
	// other NAS distros shipping ffmpeg without working QSV).
	testVAAPIUpload := func(node string) bool {
		args := []string{
			"-hide_banner", "-loglevel", "error", "-nostdin",
			"-init_hw_device", "vaapi=va:" + node,
			"-filter_hw_device", "va",
			"-f", "lavfi", "-i", "testsrc=size=256x144:rate=5",
			"-t", "0.3", "-vf", "format=nv12,hwupload",
		}
		args = append(args, videoEncodeArgs("vaapi")...)
		args = append(args, "-f", "null", "-")
		return runBounded(6*time.Second, ffmpegPath, args...)
	}
	type cand struct{ key, enc, hevc string }
	cands := []cand{
		{"nvenc", "h264_nvenc", "hevc_nvenc"},
		{"qsv", "h264_qsv", "hevc_qsv"},
		{"vaapi", "h264_vaapi", "hevc_vaapi"},
		{"amf", "h264_amf", "hevc_amf"},
		{"videotoolbox", "h264_videotoolbox", "hevc_videotoolbox"},
	}
	for _, c := range cands {
		if !hasEnc(c.enc) {
			continue
		}
		if c.key == "vaapi" {
			// Pure VAAPI always needs an explicit render node; test each one.
			for _, node := range hw.DRINodes {
				if testVAAPIUpload(node) {
					hw.Encoders["vaapi"] = true
					hw.EncodersHEVC["vaapi"] = hasEnc(c.hevc)
					hw.VAAPIDevice = node
					break
				}
			}
			continue
		}
		if test(c.key) {
			hw.Encoders[c.key] = true
			hw.EncodersHEVC[c.key] = hasEnc(c.hevc)
			continue
		}
		if c.key == "qsv" {
			for _, node := range hw.DRINodes {
				if testQSVUpload(node) {
					hw.Encoders["qsv"] = true
					hw.EncodersHEVC["qsv"] = hasEnc(c.hevc)
					hw.QSVDevice = node
					break
				}
			}
		}
	}
	hw.Encoders["software"] = hasEnc("libx264") || hasEnc("h264")
	if hasEnc("libx265") {
		hw.EncodersHEVC["software"] = true
	}

	// recommended: prefer discrete NVIDIA, then Intel QSV, then AMD AMF.
	vendorHas := func(v string) bool {
		for _, g := range hw.GPUs {
			if g.Vendor == v {
				return true
			}
		}
		return false
	}
	switch {
	case hw.Encoders["nvenc"] && vendorHas("nvidia"):
		hw.Recommended = "nvenc"
	case hw.Encoders["qsv"] && vendorHas("intel"):
		hw.Recommended = "qsv"
	case hw.Encoders["vaapi"] && vendorHas("intel"):
		// QSV failed / unavailable but the VAAPI encoder works on the same iGPU.
		hw.Recommended = "vaapi"
	case hw.Encoders["amf"] && vendorHas("amd"):
		hw.Recommended = "amf"
	case hw.Encoders["videotoolbox"]:
		hw.Recommended = "videotoolbox"
	case hw.Encoders["nvenc"]:
		hw.Recommended = "nvenc"
	case hw.Encoders["qsv"]:
		hw.Recommended = "qsv"
	case hw.Encoders["vaapi"]:
		hw.Recommended = "vaapi"
	case hw.Encoders["amf"]:
		hw.Recommended = "amf"
	case hw.Encoders["software"]:
		hw.Recommended = "software"
	default:
		hw.Message = "没有可用的 H.264 编码器"
	}
	return hw
}

func detectGPUs() []store.GPU {
	out := []store.GPU{}
	if runtime.GOOS == "linux" {
		return detectLinuxGPUs()
	}
	if runtime.GOOS != "windows" {
		return out
	}
	ps := `Get-CimInstance Win32_VideoController | Select-Object Name,AdapterRAM,DriverVersion | ConvertTo-Json -Compress`
	raw, err := runOut(15*time.Second, "powershell", "-NoProfile", "-NonInteractive", "-Command", ps)
	if err != nil {
		return out
	}
	raw = strings.TrimSpace(raw)
	if raw == "" {
		return out
	}
	type winGPU struct {
		Name          string `json:"Name"`
		AdapterRAM    any    `json:"AdapterRAM"`
		DriverVersion string `json:"DriverVersion"`
	}
	var list []winGPU
	if strings.HasPrefix(raw, "[") {
		if json.Unmarshal([]byte(raw), &list) != nil {
			return out
		}
	} else {
		var one winGPU
		if json.Unmarshal([]byte(raw), &one) != nil {
			return out
		}
		list = append(list, one)
	}
	for _, g := range list {
		name := strings.TrimSpace(g.Name)
		lower := strings.ToLower(name)
		if name == "" || strings.HasPrefix(lower, "microsoft basic") || strings.Contains(lower, "virtual") || strings.Contains(lower, "todesk") || strings.Contains(lower, "parsec") || strings.Contains(lower, "spacedesk") || strings.Contains(lower, "remote display") || strings.Contains(lower, "idd") {
			continue
		}
		vendor := "other"
		switch {
		case strings.Contains(lower, "nvidia") || strings.Contains(lower, "geforce") || strings.Contains(lower, "quadro") || strings.Contains(lower, "rtx"):
			vendor = "nvidia"
		case strings.Contains(lower, "amd") || strings.Contains(lower, "radeon") || strings.Contains(lower, "ati "):
			vendor = "amd"
		case strings.Contains(lower, "intel"):
			vendor = "intel"
		}
		kind := "独显"
		switch vendor {
		case "nvidia":
			kind = "独显"
		case "intel":
			if strings.Contains(lower, "arc") && !strings.Contains(lower, "graphics") {
				kind = "独显"
			} else {
				kind = "核显"
			}
		case "amd":
			if strings.Contains(lower, "rx ") || strings.Contains(lower, "firepro") || strings.Contains(lower, "radeon pro") {
				kind = "独显"
			} else {
				kind = "核显"
			}
		}
		var vram int64
		switch v := g.AdapterRAM.(type) {
		case float64:
			vram = int64(v)
		case string:
			if f, err := strconv.ParseFloat(strings.TrimSpace(v), 64); err == nil {
				vram = int64(f)
			}
		}
		out = append(out, store.GPU{Name: name, Vendor: vendor, Kind: kind, VRAM: vram, Driver: g.DriverVersion})
	}
	return out
}
