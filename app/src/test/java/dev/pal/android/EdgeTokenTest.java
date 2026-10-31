package dev.pal.android;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
public class EdgeTokenTest {
    @Test public void matchesUpstreamProtocolVectors() {
        assertEquals("52BC7A17B50DFEC9-28C4394775C8751CD2F6859C030C06DB1489ACAB3B3A7651831FC26895177ED6",EdgeToken.generate(0L));
        assertEquals("2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",EdgeToken.generate(1700000000L));
        assertEquals("52D3692104B9C690-8F1B995C22CC0E861D0244E67AA5CD3A76237AFF8C915C6A9D544579123D9A48",EdgeToken.generate(1793461500L));
    }
    @Test public void usesFiveMinuteWindows() {
        assertEquals(EdgeToken.generate(1700000100L),EdgeToken.generate(1700000399L));
    }
}
