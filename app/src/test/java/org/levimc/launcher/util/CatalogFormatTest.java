// Compact counts and relative times as every LeviMC client shows them: the expected values are what
// Intl.NumberFormat(locale, {notation: "compact", maximumFractionDigits: 1}) and the Intl.RelativeTimeFormat
// units give in en and zh-CN.
package org.levimc.launcher.util;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class CatalogFormatTest {
    @Test
    public void testCompactEnglish() {
        long[] in = {0, 7, 999, 1000, 1050, 1250, 9999, 10000, 12345, 15702, 55912, 99950, 999950, 1234567,
                999999999, 1000000000, 1500000000000L};
        String[] want = {"0", "7", "999", "1K", "1.1K", "1.3K", "10K", "10K", "12.3K", "15.7K", "55.9K", "100K", "1M",
                "1.2M", "1B", "1B", "1.5T"};
        for (int i = 0; i < in.length; i++) {
            assertEquals(String.valueOf(in[i]), want[i], CatalogFormat.compact(in[i], false));
        }
    }

    @Test
    public void testCompactChinese() {
        long[] in = {0, 999, 1000, 1250, 9999, 10000, 12345, 15702, 55912, 99950, 999950, 1234567, 99999999,
                999999999, 1000000000, 1500000000000L};
        String[] want = {"0", "999", "1000", "1250", "9999", "1万", "1.2万", "1.6万", "5.6万", "10万", "100万", "123.5万",
                "1亿", "10亿", "10亿", "1.5万亿"};
        for (int i = 0; i < in.length; i++) {
            assertEquals(String.valueOf(in[i]), want[i], CatalogFormat.compact(in[i], true));
        }
    }

    private static final long MIN = 60_000L, HOUR = 60 * MIN, DAY = 24 * HOUR;

    private static String ago(long ms) {
        return CatalogFormat.ago(10_000 * DAY, 10_000 * DAY - ms).toString();
    }

    @Test
    public void testAgo() {
        assertEquals("0 NOW", ago(59_999));
        assertEquals("in the future: now", "0 NOW", ago(-5 * DAY));
        assertEquals("1 MINUTE", ago(MIN));
        assertEquals("59 MINUTE", ago(HOUR - 1));
        assertEquals("1 HOUR", ago(HOUR));
        assertEquals("23 HOUR", ago(DAY - 1));
        assertEquals("1 DAY", ago(DAY));
        assertEquals("6 DAY", ago(7 * DAY - 1));
        assertEquals("1 WEEK", ago(7 * DAY));
        assertEquals("4 WEEK", ago(30 * DAY - 1));
        assertEquals("1 MONTH", ago(30 * DAY));
        assertEquals("12 MONTH", ago(365 * DAY - 1));
        assertEquals("1 YEAR", ago(365 * DAY));
        assertEquals("2 YEAR", ago(800 * DAY));
    }
}
