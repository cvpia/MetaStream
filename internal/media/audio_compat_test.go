package media

import (
	"strings"
	"testing"
)

func TestAudioCanCopyOnlyAAC(t *testing.T) {
	p := &ProbeInfo{Audios: []StreamInfo{
		{CodecName: "eac3"}, {CodecName: "aac"}, {CodecName: "mp3"}, {CodecName: "ac3"},
	}}
	if !AudioCanCopyAt(p, 1) {
		t.Fatal("aac should be copied in remux")
	}
	for _, idx := range []int{0, 2, 3} {
		if AudioCanCopyAt(p, idx) {
			t.Fatalf("audio index %d (%s) should be transcoded to AAC, not copied", idx, p.Audios[idx].CodecName)
		}
	}
}

func TestAudioDecodableDefaultAndFallback(t *testing.T) {
	for _, bad := range []string{"", "none", "unknown", "av3a", "AV3A"} {
		if AudioDecodableByFFmpeg(StreamInfo{CodecName: bad}) {
			t.Fatalf("codec %q must not be treated as decodable by ffmpeg", bad)
		}
	}
	if !AudioDecodableByFFmpeg(StreamInfo{CodecName: "dts"}) || !AudioDecodableByFFmpeg(StreamInfo{CodecName: "truehd"}) {
		t.Fatal("dts/truehd are decodable by ffmpeg (converted to AAC for browser)")
	}

	// Track 0 is AV3A (undecodable), track 1 is DTS, track 2 is AAC.
	p := &ProbeInfo{Audios: []StreamInfo{{CodecName: "none"}, {CodecName: "dts"}, {CodecName: "aac"}}}
	if got := DefaultAudioIndex(p); got != 2 {
		t.Fatalf("DefaultAudioIndex with AV3A first = %d, want AAC index 2", got)
	}
	if got := FallbackAudioIndex(p, 0); got != 2 {
		t.Fatalf("FallbackAudioIndex from AV3A = %d, want 2", got)
	}
	// Track 0 AV3A, track 1 AV3A, track 2 DTS: fallback must pick decodable DTS, not AV3A.
	p2 := &ProbeInfo{Audios: []StreamInfo{{CodecName: "av3a"}, {CodecName: ""}, {CodecName: "dts"}}}
	if got := FallbackAudioIndex(p2, 0); got != 2 {
		t.Fatalf("FallbackAudioIndex must skip undecodable tracks, got %d want 2", got)
	}
}

func TestAudioDirectCompatibleAndDecoderError(t *testing.T) {
	for _, bad := range []string{"eac3", "ac3", "dts", "truehd", "av3a", "none", ""} {
		p := &ProbeInfo{Audios: []StreamInfo{{CodecName: bad}}}
		if AudioDirectCompatible(p) {
			t.Fatalf("audio %q must not be considered browser-direct compatible", bad)
		}
	}
	for _, ok := range []string{"aac", "mp3"} {
		if !AudioDirectCompatible(&ProbeInfo{Audios: []StreamInfo{{CodecName: ok}}}) {
			t.Fatalf("audio %q should be direct compatible", ok)
		}
	}
	if !IsAudioDecoderError("Decoder (codec av3a) not found for input stream #0:1") ||
		!IsAudioDecoderError("[mov,mp4] no decoder found for stream 2") ||
		!IsAudioDecoderError("Failed to find decoder for codec") {
		t.Fatal("expected ffmpeg decoder-missing stderr messages to match")
	}
	if IsAudioDecoderError("Could not open encoder 'h264_nvenc'") {
		t.Fatal("encoder errors must not trigger audio track switching")
	}
}

func TestBuildStreamArgsStrictAudioMapAndCodec(t *testing.T) {
	p := &ProbeInfo{
		Video:  &StreamInfo{CodecName: "hevc"},
		Audios: []StreamInfo{{CodecName: "eac3"}, {CodecName: "aac"}},
	}
	remux := strings.Join(BuildStreamArgs(StreamOptions{
		Mode: ModeRemux, Input: "https://cdn/x.mkv", Probe: p, AudioIndex: 0,
	}), " ")
	if !strings.Contains(remux, "-map 0:a:0 -sn") {
		t.Fatalf("known audio track must be mapped without optional ?: %s", remux)
	}
	if !strings.Contains(remux, "-c:a aac") {
		t.Fatalf("eac3 must be transcoded to aac in remux: %s", remux)
	}
	// MP3 is transcoded to AAC as well.
	pMp3 := &ProbeInfo{Video: p.Video, Audios: []StreamInfo{{CodecName: "mp3"}}}
	if m := strings.Join(BuildStreamArgs(StreamOptions{Mode: ModeRemux, Input: "in.mp4", Probe: pMp3}), " "); strings.Contains(m, "-c:a copy") {
		t.Fatalf("mp3 should not be copied into fMP4: %s", m)
	}
	// Out-of-range index keeps optional mapping so video-only files still play.
	outOfRange := strings.Join(BuildStreamArgs(StreamOptions{Mode: ModeRemux, Input: "in.mp4", Probe: p, AudioIndex: 9}), " ")
	if !strings.Contains(outOfRange, "0:a:9?") {
		t.Fatalf("out-of-range index should keep optional mapping: %s", outOfRange)
	}
}
