package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import org.junit.Test;

/** Static playback strategy helpers mirroring web/player-core.js. */
public class PlayerPolicyTest {

    private static Models.StreamInfo audio(String codec) {
        Models.StreamInfo a = new Models.StreamInfo();
        a.codecName = codec;
        return a;
    }

    private static Models.PlayInfo info(boolean iso, boolean toneMap, String playMode) {
        Models.PlayInfo p = new Models.PlayInfo();
        p.iso = iso;
        p.toneMap = toneMap;
        p.playMode = playMode;
        return p;
    }

    @Test
    public void audioTrackDecodable_rejectsMissingPlaceholderAndAv3a() {
        assertFalse(PlayerController.audioTrackDecodable(null));
        assertFalse(PlayerController.audioTrackDecodable(audio(null)));
        assertFalse(PlayerController.audioTrackDecodable(audio("")));
        assertFalse(PlayerController.audioTrackDecodable(audio("  ")));
        assertFalse(PlayerController.audioTrackDecodable(audio("none")));
        assertFalse(PlayerController.audioTrackDecodable(audio("None")));
        assertFalse(PlayerController.audioTrackDecodable(audio("unknown")));
        assertFalse(PlayerController.audioTrackDecodable(audio("av3a")));
        assertFalse(PlayerController.audioTrackDecodable(audio("AV3A-1")));

        assertTrue(PlayerController.audioTrackDecodable(audio("aac")));
        assertTrue(PlayerController.audioTrackDecodable(audio(" AC3 ")));
        assertTrue(PlayerController.audioTrackDecodable(audio("eac3")));
        assertTrue(PlayerController.audioTrackDecodable(audio("truehd")));
        assertTrue(PlayerController.audioTrackDecodable(audio("dts")));
        assertTrue(PlayerController.audioTrackDecodable(audio("flac")));
    }

    @Test
    public void preferredAudioIdx_respectsHintThenDecodableThenAac() {
        assertEquals(0, PlayerController.preferredAudioIdx(null, 0));
        Models.ProbeInfo empty = new Models.ProbeInfo();
        assertEquals(0, PlayerController.preferredAudioIdx(empty, 3));

        Models.ProbeInfo probe = new Models.ProbeInfo();
        probe.audios = new ArrayList<>(Arrays.asList(audio("truehd"), audio("aac"), audio("ac3")));

        // valid decodable hint wins
        assertEquals(2, PlayerController.preferredAudioIdx(probe, 2));
        // out-of-range hint falls back to index 0 when decodable
        assertEquals(0, PlayerController.preferredAudioIdx(probe, 9));
        assertEquals(0, PlayerController.preferredAudioIdx(probe, -1));

        // index 0 not decodable -> first aac
        Models.ProbeInfo noZero = new Models.ProbeInfo();
        noZero.audios = new ArrayList<>(Arrays.asList(audio("av3a"), audio("ac3"), audio("aac")));
        assertEquals(2, PlayerController.preferredAudioIdx(noZero, 0));

        // no aac -> first decodable after index 0
        Models.ProbeInfo noAac = new Models.ProbeInfo();
        noAac.audios = new ArrayList<>(Arrays.asList(audio("av3a"), audio("dts"), audio("ac3")));
        assertEquals(1, PlayerController.preferredAudioIdx(noAac, -1));

        // all undecodable -> 0
        Models.ProbeInfo none = new Models.ProbeInfo();
        none.audios = new ArrayList<>(Arrays.asList(audio("av3a"), audio("unknown")));
        assertEquals(0, PlayerController.preferredAudioIdx(none, 1));

        // hint itself is undecodable, index 0 decodable
        Models.ProbeInfo hintBad = new Models.ProbeInfo();
        hintBad.audios = new ArrayList<>(Arrays.asList(audio("aac"), audio("av3a")));
        assertEquals(0, PlayerController.preferredAudioIdx(hintBad, 1));
    }

    @Test
    public void useDirectFirst_isoUsesClientPlanWithoutRelay() {
        Models.PlayInfo p = info(true, false, "302");
        assertFalse(PlayerController.useDirectFirst(p, false, false, ""));
        p.canDirect = true;
        p.isoPlanUrl = "/api/play/disc/iso/plan";
        assertTrue(PlayerController.useDirectFirst(p, false, false, ""));
        assertFalse(PlayerController.useDirectFirst(p, true, false, "software"));
    }

    @Test
    public void useDirectFirst_matchesWebDirectFirstRule() {
        assertFalse(PlayerController.useDirectFirst(null, false, false, null));

        assertTrue(PlayerController.useDirectFirst(info(false, false, "302"), false, false, null));
        assertTrue(PlayerController.useDirectFirst(info(false, false, "302"), true, false, null));
        assertTrue(PlayerController.useDirectFirst(info(false, true, "302"), true, false, null));

        // ISO always needs the stream endpoint
        assertFalse(PlayerController.useDirectFirst(info(true, false, "302"), false, false, null));
        assertFalse(PlayerController.useDirectFirst(info(true, false, "relay"), true, false, null));

        // explicit encoder override forces transcode/stream
        assertFalse(PlayerController.useDirectFirst(info(false, false, "302"), false, false, "software"));
        assertFalse(PlayerController.useDirectFirst(info(false, false, "302"), false, false, "nvenc"));
        assertTrue(PlayerController.useDirectFirst(info(false, false, "302"), false, false, ""));

        // relay-only accounts must not hit 302 directly
        assertFalse(PlayerController.useDirectFirst(info(false, false, "relay"), true, false, null));
        assertTrue(PlayerController.useDirectFirst(info(false, false, "relay"), false, false, null));

        // HDR tone-map correction with relay requires server-side transcode
        assertFalse(PlayerController.useDirectFirst(info(false, true, "302"), true, true, null));
        assertTrue(PlayerController.useDirectFirst(info(false, true, "302"), true, false, null));
        assertTrue(PlayerController.useDirectFirst(info(false, true, "302"), false, true, null));
        assertTrue(PlayerController.useDirectFirst(info(false, true, "relay"), false, true, null));
    }
}
