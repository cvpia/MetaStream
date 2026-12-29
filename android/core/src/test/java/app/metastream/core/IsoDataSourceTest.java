package app.metastream.core;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class IsoDataSourceTest {
    @Test
    public void rangeAt_handlesFragmentsBoundariesAndHoles() {
        List<Models.ISOPlanRange> ranges = new ArrayList<>();
        ranges.addAll(IsoDataSource.singleRange(0, 4096, 100));
        Models.ISOPlanRange hole = new Models.ISOPlanRange();
        hole.virtualOffset = 100;
        hole.isoOffset = -1;
        hole.length = 50;
        hole.hole = true;
        ranges.add(hole);
        ranges.addAll(IsoDataSource.singleRange(150, 65536, 200));

        assertEquals(-1, IsoDataSource.rangeAt(ranges, -1));
        assertEquals(0, IsoDataSource.rangeAt(ranges, 0));
        assertEquals(0, IsoDataSource.rangeAt(ranges, 99));
        assertEquals(1, IsoDataSource.rangeAt(ranges, 100));
        assertEquals(1, IsoDataSource.rangeAt(ranges, 149));
        assertEquals(2, IsoDataSource.rangeAt(ranges, 150));
        assertEquals(2, IsoDataSource.rangeAt(ranges, 349));
        assertEquals(-1, IsoDataSource.rangeAt(ranges, 350));
    }
}
