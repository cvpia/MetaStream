package app.metastream.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import org.junit.Test;

/** Pure JVM tests for SRT / ASS / VTT cue parsing shared by mobile and TV players. */
public class SubtitleParserTest {

    @Test
    public void toSec_parsesTimecodes() {
        assertEquals(62.5, SubtitleParser.toSec("00:01:02.5"), 1e-9);
        assertEquals(62.345, SubtitleParser.toSec("00:01:02.345"), 1e-9);
        assertEquals(62.05, SubtitleParser.toSec("00:01:02.05"), 1e-9);
        assertEquals(3723.0, SubtitleParser.toSec("01:02:03"), 1e-9);
        assertEquals(5.25, SubtitleParser.toSec("0:00:05,250"), 1e-9);
        assertEquals(36000.0, SubtitleParser.toSec("10:00:00.000"), 1e-9);
        assertEquals(1.5, SubtitleParser.toSec(" 0:0:1.5 "), 1e-9);
        assertEquals(0.0, SubtitleParser.toSec("abc"), 1e-9);
        assertEquals(0.0, SubtitleParser.toSec(""), 1e-9);
        assertEquals(0.0, SubtitleParser.toSec(null), 1e-9);
    }

    @Test
    public void stripAssTags_removesOverridesAndEscapesHtml() {
        assertEquals("Hello world", SubtitleParser.stripAssTags("{\\an8}Hello{\\i1} world"));
        assertEquals("A\nB\nC D", SubtitleParser.stripAssTags("A\\NB\\nC\\hD"));
        assertEquals("5 &lt; 6 &amp; 7 &gt; 4", SubtitleParser.stripAssTags("5 < 6 & 7 > 4"));
        assertEquals("line1\nline2", SubtitleParser.stripAssTags("line1  \nline2"));
        assertEquals("", SubtitleParser.stripAssTags(null));
        assertEquals("", SubtitleParser.stripAssTags("{\\an8}"));
    }

    @Test
    public void parseSrt_handlesBomCrlfTagsAndMultipleLines() {
        String srt = "\uFEFF1\r\n00:00:01,000 --> 00:00:03,500\r\nHello <i>World</i>\r\nSecond line\r\n\r\n"
                + "2\r\n00:00:04,000 --> 00:00:06,000\r\nBye\r\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parseCues(srt, "movie.srt");
        assertEquals(2, cues.size());
        assertEquals(1.0, cues.get(0).s, 1e-9);
        assertEquals(3.5, cues.get(0).e, 1e-9);
        assertEquals("Hello <i>World</i>\nSecond line", cues.get(0).text);
        assertEquals(4.0, cues.get(1).s, 1e-9);
        assertEquals(6.0, cues.get(1).e, 1e-9);
        assertEquals("Bye", cues.get(1).text);
    }

    @Test
    public void parseSrt_sortsCuesByStartAndDropsInvalidOnes() {
        String srt = ""
                + "1\n00:00:10,000 --> 00:00:12,000\nLater\n\n"
                + "2\n00:00:05,000 --> 00:00:05,000\nZero duration\n\n"
                + "3\n00:00:20,000 --> 00:00:22,000\n\n\n\n"
                + "4\n00:00:02,000 --> 00:00:04,000\nEarlier\n\n"
                + "garbage block without timing\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parseCues(srt, "x.srt");
        assertEquals(2, cues.size());
        assertEquals("Earlier", cues.get(0).text);
        assertEquals(2.0, cues.get(0).s, 1e-9);
        assertEquals("Later", cues.get(1).text);
        assertEquals(10.0, cues.get(1).s, 1e-9);
    }

    @Test
    public void parseSrt_returnsEmptyForNullAndGarbage() {
        assertTrue(SubtitleParser.parseCues(null, "a.srt").isEmpty());
        assertTrue(SubtitleParser.parseCues("no subtitles here", "a.srt").isEmpty());
        assertTrue(SubtitleParser.parseCues("", "a.srt").isEmpty());
    }

    @Test
    public void parseVtt_stripsHeaderAndPreservesBasicTags() {
        String vtt = "WEBVTT - test\n\n"
                + "cue1\n00:00:01.000 --> 00:00:02.000 align:start\n<i>Hi</i> & <b>there</b>\n\n"
                + "00:00:03.000 --> 00:00:04.000\n<b>Bold</b>\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parseCues(vtt, "movie.vtt");
        assertEquals(2, cues.size());
        assertEquals(1.0, cues.get(0).s, 1e-9);
        assertEquals(2.0, cues.get(0).e, 1e-9);
        assertEquals("<i>Hi</i> &amp; <b>there</b>", cues.get(0).text);
        assertEquals(3.0, cues.get(1).s, 1e-9);
        assertEquals(4.0, cues.get(1).e, 1e-9);
        assertEquals("<b>Bold</b>", cues.get(1).text);
    }

    @Test
    public void parseAss_byExtensionAndByContent() {
        String ass = "[Script Info]\nTitle: test\n\n[Events]\n"
                + "Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n"
                + "Dialogue: 0,0:00:01.00,0:00:03.50,Default,,0,0,0,,{\\an8}Hello, world\\Nsecond\n"
                + "Dialogue: 0,0:00:04.00,0:00:05.00,Default,,0,0,0,,Plain\n";
        List<SubtitleParser.Cue> byExt = SubtitleParser.parseCues(ass, "Movie.ASS");
        assertEquals(2, byExt.size());
        assertEquals(1.0, byExt.get(0).s, 1e-9);
        assertEquals(3.5, byExt.get(0).e, 1e-9);
        assertEquals("Hello, world\nsecond", byExt.get(0).text);
        assertEquals(4.0, byExt.get(1).s, 1e-9);
        assertEquals("Plain", byExt.get(1).text);

        List<SubtitleParser.Cue> byContent = SubtitleParser.parseCues(ass, "");
        assertEquals(2, byContent.size());
        assertEquals("Hello, world\nsecond", byContent.get(0).text);

        List<SubtitleParser.Cue> ssa = SubtitleParser.parseCues(ass, "old.ssa");
        assertEquals(2, ssa.size());
    }

    @Test
    public void parseAss_respectsCustomFormatColumnOrder() {
        String ass = "[Events]\n"
                + "Format: Start, End, Text\n"
                + "Dialogue: 0:00:02.00,0:00:04.00,Custom, with comma\n";
        List<SubtitleParser.Cue> cues = SubtitleParser.parseCues(ass, "custom.ass");
        assertEquals(1, cues.size());
        assertEquals(2.0, cues.get(0).s, 1e-9);
        assertEquals(4.0, cues.get(0).e, 1e-9);
        assertEquals("Custom, with comma", cues.get(0).text);
    }

    @Test
    public void activeText_matchesInclusiveBoundsAndGaps() {
        List<SubtitleParser.Cue> cues = Arrays.asList(
                new SubtitleParser.Cue(1.0, 2.0, "one"),
                new SubtitleParser.Cue(4.0, 5.0, "two"));

        assertNull(SubtitleParser.activeText(null, 1.0));
        assertNull(SubtitleParser.activeText(Collections.emptyList(), 1.0));
        assertNull(SubtitleParser.activeText(cues, 0.5));
        assertEquals("one", SubtitleParser.activeText(cues, 1.0));
        assertEquals("one", SubtitleParser.activeText(cues, 1.5));
        assertEquals("one", SubtitleParser.activeText(cues, 2.0));
        assertNull(SubtitleParser.activeText(cues, 2.5));
        assertEquals("two", SubtitleParser.activeText(cues, 4.0));
        assertEquals("two", SubtitleParser.activeText(cues, 5.0));
        assertNull(SubtitleParser.activeText(cues, 5.1));
        assertNotNull(SubtitleParser.activeText(cues, 4.2));
    }
}
