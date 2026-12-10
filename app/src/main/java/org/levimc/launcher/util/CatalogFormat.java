package org.levimc.launcher.util;

import android.content.Context;
import android.content.res.Resources;

import org.levimc.launcher.R;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DateFormat;
import java.text.NumberFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Numbers and dates of the Marketplace and CurseForge pages, as every LeviMC client shows them: compact counts
 * (Intl.NumberFormat's compact notation with at most one decimal), full counts with grouping, relative times
 * (Intl.RelativeTimeFormat with numeric "auto") and localized dates.
 */
public final class CatalogFormat {
    private CatalogFormat() {
    }

    // #region Numbers

    private static final long[] EN_UNITS = {1_000L, 1_000_000L, 1_000_000_000L, 1_000_000_000_000L};
    private static final String[] EN_SUFFIXES = {"K", "M", "B", "T"};
    private static final long[] ZH_UNITS = {10_000L, 100_000_000L, 1_000_000_000_000L};
    private static final String[] ZH_SUFFIXES = {"万", "亿", "万亿"};

    /**
     * n in compact notation: English 999, 1.2K, 3.4M, 1B; Chinese (chinese) below 10 000 the plain number, then 万
     * and 亿. At most one decimal without a trailing ".0", rounded half away from zero, carried into the next unit
     * (999 950 is "1M" and "100万").
     */
    public static String compact(long n, boolean chinese) {
        if (n < 0) return "-" + compact(-n, chinese);
        long[] units = chinese ? ZH_UNITS : EN_UNITS;
        String[] suffixes = chinese ? ZH_SUFFIXES : EN_SUFFIXES;
        int u = -1;
        for (int i = 0; i < units.length; i++) if (n >= units[i]) u = i;
        if (u < 0) return Long.toString(n);
        BigDecimal v = BigDecimal.valueOf(n).divide(BigDecimal.valueOf(units[u])).setScale(1, RoundingMode.HALF_UP);
        if (u + 1 < units.length && v.compareTo(BigDecimal.valueOf(units[u + 1] / units[u])) >= 0) {
            u++;
            v = BigDecimal.valueOf(n).divide(BigDecimal.valueOf(units[u])).setScale(1, RoundingMode.HALF_UP);
        }
        return v.stripTrailingZeros().toPlainString() + suffixes[u];
    }

    /** n in compact notation in the language of the app's strings. */
    public static String compact(Context ctx, long n) {
        String out = compact(n, isChinese(ctx));
        // Traditional Chinese strings (zh-TW) write the units 萬 and 億.
        return isChinese(ctx) && Locale.forLanguageTag(ctx.getString(R.string.pkg_content_locale)).getCountry().equals("TW")
                ? out.replace('万', '萬').replace('亿', '億') : out;
    }

    /** n in full with the locale's grouping (for detail pages). */
    public static String full(Context ctx, long n) {
        return NumberFormat.getIntegerInstance(locale(ctx)).format(n);
    }

    /** Whether the app's strings are Chinese (R.string.pkg_content_locale), not the device's language. */
    static boolean isChinese(Context ctx) {
        return Locale.forLanguageTag(ctx.getString(R.string.pkg_content_locale)).getLanguage().equals("zh");
    }

    private static Locale locale(Context ctx) {
        return ctx.getResources().getConfiguration().getLocales().get(0);
    }

    // #endregion

    // #region Dates

    /** A relative time's unit. */
    public enum Unit {NOW, MINUTE, HOUR, DAY, WEEK, MONTH, YEAR}

    /** A time ago as a whole number of one unit. */
    public static final class Ago {
        public final Unit unit;
        public final long value;

        Ago(Unit unit, long value) {
            this.unit = unit;
            this.value = value;
        }

        @Override
        public String toString() {
            return value + " " + unit;
        }
    }

    private static final long MINUTE = 60_000L, HOUR = 60 * MINUTE, DAY = 24 * HOUR;

    /**
     * How long ago thenMs was at nowMs in the largest unit it fills (year = 365 days, month = 30 days, week = 7 days,
     * day, hour, minute), truncated; under a minute (or in the future) is "now".
     */
    public static Ago ago(long nowMs, long thenMs) {
        long d = Math.max(0, nowMs - thenMs);
        if (d >= 365 * DAY) return new Ago(Unit.YEAR, d / (365 * DAY));
        if (d >= 30 * DAY) return new Ago(Unit.MONTH, d / (30 * DAY));
        if (d >= 7 * DAY) return new Ago(Unit.WEEK, d / (7 * DAY));
        if (d >= DAY) return new Ago(Unit.DAY, d / DAY);
        if (d >= HOUR) return new Ago(Unit.HOUR, d / HOUR);
        if (d >= MINUTE) return new Ago(Unit.MINUTE, d / MINUTE);
        return new Ago(Unit.NOW, 0);
    }

    /** epochMs relative to now ("3 days ago", "yesterday", "now"); "" when unknown (0 or less). */
    public static String relative(Context ctx, long epochMs) {
        if (epochMs <= 0) return "";
        Ago a = ago(System.currentTimeMillis(), epochMs);
        Resources r = ctx.getResources();
        int n = (int) Math.min(Integer.MAX_VALUE, a.value);
        switch (a.unit) {
            case YEAR:
                return n == 1 ? r.getString(R.string.time_ago_last_year) : r.getQuantityString(R.plurals.time_ago_years, n, n);
            case MONTH:
                return n == 1 ? r.getString(R.string.time_ago_last_month) : r.getQuantityString(R.plurals.time_ago_months, n, n);
            case WEEK:
                return n == 1 ? r.getString(R.string.time_ago_last_week) : r.getQuantityString(R.plurals.time_ago_weeks, n, n);
            case DAY:
                if (n == 1) return r.getString(R.string.time_ago_yesterday);
                if (n == 2) return r.getString(R.string.time_ago_two_days);
                return r.getQuantityString(R.plurals.time_ago_days, n, n);
            case HOUR:
                return r.getQuantityString(R.plurals.time_ago_hours, n, n);
            case MINUTE:
                return r.getQuantityString(R.plurals.time_ago_minutes, n, n);
            default:
                return r.getString(R.string.time_ago_now);
        }
    }

    /** epochMs as a localized date ("Mar 5, 2026", "2026年3月5日"); "" when unknown (0 or less). */
    public static String date(Context ctx, long epochMs) {
        if (epochMs <= 0) return "";
        return DateFormat.getDateInstance(DateFormat.MEDIUM, locale(ctx)).format(new Date(epochMs));
    }

    // #endregion
}
