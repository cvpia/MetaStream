package media

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func writeFakePCIDev(t *testing.T, root, slot, cls, vendor, dev, driver string) {
	t.Helper()
	d := filepath.Join(root, strings.ReplaceAll(slot, ":", "_"))
	if err := os.MkdirAll(d, 0o755); err != nil {
		t.Fatal(err)
	}
	for name, val := range map[string]string{"class": cls, "vendor": vendor, "device": dev} {
		if err := os.WriteFile(filepath.Join(d, name), []byte(val+"\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
	if driver != "" {
		if err := os.WriteFile(filepath.Join(d, "uevent"), []byte("DRIVER="+driver+"\n"), 0o644); err != nil {
			t.Fatal(err)
		}
	}
}

func TestDetectLinuxGPUsFrom_N6005AndFilters(t *testing.T) {
	root := t.TempDir()
	// N6005 Jasper Lake UHD 32EU (8086:4e71) on i915
	writeFakePCIDev(t, root, "0000:00:02.0", "0x030000", "0x8086", "0x4e71", "i915")
	// ASPEED BMC VGA (must be ignored)
	writeFakePCIDev(t, root, "0000:04:00.0", "0x030000", "0x1a03", "0x2000", "")
	// SATA controller (non-display class, must be ignored)
	writeFakePCIDev(t, root, "0000:00:17.0", "0x010601", "0x8086", "0x51d2", "")
	// Unknown Intel GPU falls back to lspci name
	writeFakePCIDev(t, root, "0000:00:03.0", "0x030200", "0x8086", "0x9bc5", "i915")

	got := detectLinuxGPUsFrom(root, map[string]string{
		"0000_00_03.0": "Intel Corporation CoffeeLake-S GT2 [UHD Graphics 630]",
	})
	if len(got) != 2 {
		t.Fatalf("expected 2 GPUs, got %d: %+v", len(got), got)
	}
	if got[0].Vendor != "intel" || got[0].Kind != "核显" || got[0].Driver != "i915" {
		t.Fatalf("unexpected first GPU: %+v", got[0])
	}
	if !strings.Contains(got[0].Name, "Jasper Lake") {
		t.Fatalf("unexpected model name: %s", got[0].Name)
	}
	if got[1].Name != "Intel Corporation CoffeeLake-S GT2 [UHD Graphics 630]" {
		t.Fatalf("lspci fallback name not used: %s", got[1].Name)
	}
}

func TestDRIRenderNodes(t *testing.T) {
	dir := t.TempDir()
	for _, f := range []string{"renderD129", "renderD128", "card0", "renderDabc"} {
		if err := os.WriteFile(filepath.Join(dir, f), nil, 0o644); err != nil {
			t.Fatal(err)
		}
	}
	got := driRenderNodes(dir)
	want := []string{filepath.Join(dir, "renderD128"), filepath.Join(dir, "renderD129")}
	if len(got) != 2 || got[0] != want[0] || got[1] != want[1] {
		t.Fatalf("driRenderNodes = %v, want %v", got, want)
	}
}

func TestBuildStreamArgs_QSVUploadPipeline(t *testing.T) {
	probe := &ProbeInfo{Video: &StreamInfo{CodecName: "hevc", Width: 1920, Height: 1080, FPS: 24}}
	o := StreamOptions{
		Mode: ModeTranscode, Input: "/tmp/a.mp4", Encoder: "qsv", Quality: "720",
		Probe: probe, HwDecode: true, QSVDevice: "/dev/dri/renderD128",
	}
	args := BuildStreamArgs(o)
	s := strings.Join(args, " ")
	if !strings.Contains(s, "-init_hw_device vaapi=qsvva:/dev/dri/renderD128 -init_hw_device qsv=qsvs@qsvva -filter_hw_device qsvs") {
		t.Fatalf("missing explicit qsv init args: %s", s)
	}
	if strings.Contains(s, "-hwaccel") {
		t.Fatalf("explicit upload pipeline should decode on CPU, got: %s", s)
	}
	if !strings.Contains(s, "-vf scale=-2:720,format=nv12,hwupload") {
		t.Fatalf("unexpected vf chain: %s", s)
	}
	iIdx := strings.Index(s, " -i ")
	if strings.Index(s, "-filter_hw_device qsvs") > iIdx {
		t.Fatalf("-filter_hw_device must be placed before -i: %s", s)
	}
	if !strings.Contains(s, "-c:v h264_qsv") {
		t.Fatalf("missing h264_qsv encoder: %s", s)
	}

	// zscale fallback on HDR also uses explicit QSV upload
	hdr := &ProbeInfo{Video: &StreamInfo{CodecName: "hevc", Width: 3840, Height: 2160, FPS: 24, ColorTransfer: "smpte2084"}}
	ot := o
	ot.Probe = hdr
	ot.ToneMapEngine = "zscale"
	ta := BuildStreamArgs(ot)
	vf := ""
	for i, a := range ta {
		if a == "-vf" && i+1 < len(ta) {
			vf = ta[i+1]
		}
	}
	if !strings.Contains(vf, "tonemap") || !strings.HasSuffix(vf, ",format=nv12,hwupload") {
		t.Fatalf("zscale+upload chain wrong: %s", vf)
	}

	// libplacebo path must NOT set a QSV filter_hw_device (libplacebo needs Vulkan)
	op := o
	op.Probe = hdr
	sp := strings.Join(BuildStreamArgs(op), " ")
	if strings.Contains(sp, "-filter_hw_device qsvs") || !strings.Contains(sp, "libplacebo") {
		t.Fatalf("libplacebo path should not bind qsv filter device: %s", sp)
	}

	// Without QSVDevice, plain QSV with scale uses GPU scale_qsv (no software scale)
	ou := o
	ou.QSVDevice = ""
	su := strings.Join(BuildStreamArgs(ou), " ")
	if strings.Contains(su, "init_hw_device") || !strings.Contains(su, "-hwaccel qsv") {
		t.Fatalf("plain QSV path missing qsv hwaccel: %s", su)
	}
	if !strings.Contains(su, "-vf scale_qsv=w=1280:h=720") || strings.Contains(su, "scale=-2:") {
		t.Fatalf("plain QSV scaled path should use GPU scale_qsv only: %s", su)
	}
}

func TestBuildStreamArgs_QSVEncoderAndPipelines(t *testing.T) {
	sdr4K := &ProbeInfo{Video: &StreamInfo{CodecName: "hevc", Width: 3840, Height: 2160, FPS: 24}}
	sdr1080 := &ProbeInfo{Video: &StreamInfo{CodecName: "h264", Width: 1920, Height: 1080, FPS: 24}}
	hdr4K := &ProbeInfo{Video: &StreamInfo{CodecName: "hevc", Width: 3840, Height: 2160, FPS: 24, ColorTransfer: "smpte2084"}}

	// 1. Encoder flags must use -q:v 23 and never -global_quality (-15 on oneVPL N6005)
	enc := strings.Join(videoEncodeArgs("qsv"), " ")
	if !strings.Contains(enc, "-q:v 23") || strings.Contains(enc, "-global_quality") {
		t.Fatalf("qsv encode args wrong: %s", enc)
	}

	vfOf := func(args []string) string {
		for i, a := range args {
			if a == "-vf" && i+1 < len(args) {
				return args[i+1]
			}
		}
		return ""
	}

	// 2. Pure GPU decode+encode without filters: -hwaccel qsv, no -vf, h264_qsv -q:v 23
	o := StreamOptions{Mode: ModeTranscode, Input: "/tmp/a.mp4", Encoder: "qsv", Quality: "original", Probe: sdr1080, HwDecode: true}
	a := BuildStreamArgs(o)
	s := strings.Join(a, " ")
	if !strings.Contains(s, "-hwaccel qsv") || strings.Index(s, "-hwaccel qsv") > strings.Index(s, " -i ") {
		t.Fatalf("expected -hwaccel qsv before -i: %s", s)
	}
	if vfOf(a) != "" || !strings.Contains(s, "-c:v h264_qsv -preset medium -q:v 23 -profile:v high") {
		t.Fatalf("unexpected no-filter QSV args: %s", s)
	}

	// 3. Pure GPU scale_qsv for 4K->1080p (no software scale filter mixed in)
	o2 := o
	o2.Probe, o2.Quality = sdr4K, "1080"
	a2 := BuildStreamArgs(o2)
	s2 := strings.Join(a2, " ")
	if !strings.Contains(s2, "-hwaccel qsv") || vfOf(a2) != "scale_qsv=w=1920:h=1080" {
		t.Fatalf("expected GPU scale_qsv pipeline: %s", s2)
	}

	// 4. Seeking (-ss > 0) and HwDecode=false use CPU decode + software scale + h264_qsv
	for _, mod := range []func(*StreamOptions){
		func(x *StreamOptions) { x.Start = 60 },
		func(x *StreamOptions) { x.HwDecode = false },
	} {
		os := o2
		mod(&os)
		as := BuildStreamArgs(os)
		ss := strings.Join(as, " ")
		if strings.Contains(ss, "-hwaccel") || vfOf(as) != "scale=-2:1080" || !strings.Contains(ss, "-c:v h264_qsv") {
			t.Fatalf("expected CPU decode + sw scale + QSV encode: %s", ss)
		}
	}

	// 5. Tone mapping (both libplacebo and zscale) must never pass -hwaccel qsv
	for _, engine := range []string{"", "zscale"} {
		ot := o2
		ot.Probe, ot.ToneMapEngine = hdr4K, engine
		at := BuildStreamArgs(ot)
		st := strings.Join(at, " ")
		if strings.Contains(st, "-hwaccel") {
			t.Fatalf("QSV tone-map (engine=%q) must decode on CPU: %s", engine, st)
		}
		if !strings.Contains(st, "-c:v h264_qsv") || !strings.Contains(st, "-q:v 23") {
			t.Fatalf("QSV tone-map should still hardware-encode: %s", st)
		}
		if engine == "" && !strings.Contains(st, "libplacebo") {
			t.Fatalf("default tone-map should use libplacebo: %s", st)
		}
	}

	// 6. Non-QSV encoders keep existing hwaccel behavior (e.g. NVENC + libplacebo)
	on := o2
	on.Encoder, on.Probe = "nvenc", hdr4K
	if sn := strings.Join(BuildStreamArgs(on), " "); !strings.Contains(sn, "-hwaccel cuda") {
		t.Fatalf("NVENC libplacebo path should keep -hwaccel cuda: %s", sn)
	}

	// 7. Odd aspect ratio scaling produces even target dimensions
	if w, h := qsvScaledSize(&StreamInfo{Width: 1921, Height: 1080}, 720); w%2 != 0 || h != 720 || w < 1278 {
		t.Fatalf("qsvScaledSize odd input = %dx%d", w, h)
	}
}
