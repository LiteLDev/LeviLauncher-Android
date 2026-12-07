package org.levimc.launcher.core.packages;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * lip's popularity of the catalogue's packages, which every LeviMC client computes the same way, over the whole
 * catalogue index (before any side, platform, search or filter).
 * <p>
 * For a package, aboveS is how many packages have more stars and aboveD how many have more downloads (a missing count
 * is 0); k = max(aboveS, aboveD) and the percentile p = k / N. The heat value shown is
 * round(sqrt((S[k] + 1) * (D[k] + 1))) - 1, with S and D the stars and downloads sorted in descending order.
 */
public final class Popularity {
    private Popularity() {
    }

    /** One index entry. */
    public static final class Entry {
        public final String id;
        public final double stars;
        public final double downloads;

        public Entry(String id, double stars, double downloads) {
            this.id = id;
            this.stars = clean(stars);
            this.downloads = clean(downloads);
        }

        private static double clean(double v) {
            return Double.isNaN(v) || v < 0 ? 0 : v;
        }
    }

    /** A package's rank. */
    public static final class Stat {
        public final int k;
        public final double percentile;
        public final long heat;

        Stat(int k, double percentile, long heat) {
            this.k = k;
            this.percentile = percentile;
            this.heat = heat;
        }
    }

    /** The rank of every entry by id (an id listed twice keeps its first entry's). */
    public static Map<String, Stat> compute(List<Entry> entries) {
        int n = entries.size();
        double[] s = new double[n];
        double[] d = new double[n];
        for (int i = 0; i < n; i++) {
            s[i] = entries.get(i).stars;
            d[i] = entries.get(i).downloads;
        }
        Arrays.sort(s);
        Arrays.sort(d);
        Map<String, Stat> out = new HashMap<>();
        for (Entry e : entries) {
            if (out.containsKey(e.id)) continue;
            int k = Math.max(above(s, e.stars), above(d, e.downloads));
            // S[k] and D[k] in descending order are the ascending arrays' n-1-k.
            double sk = s[n - 1 - k], dk = d[n - 1 - k];
            long heat = Math.round(Math.sqrt((sk + 1.0) * (dk + 1.0))) - 1;
            out.put(e.id, new Stat(k, (double) k / n, heat));
        }
        return out;
    }

    /** How many values of ascending are greater than v. */
    private static int above(double[] ascending, double v) {
        int lo = 0, hi = ascending.length;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (ascending[mid] <= v) lo = mid + 1;
            else hi = mid;
        }
        return ascending.length - lo;
    }

    /**
     * Sets the percentile and heat of the details that have none (a catalogue copy of an older launcher) from the
     * details' own counts, the closest to the whole index there is without it.
     */
    static void fillMissing(List<CatalogModels.Detail> details) {
        boolean missing = false;
        for (CatalogModels.Detail x : details) {
            if (x != null && (x.catalogPercentile == null || x.catalogHeat == null)) {
                missing = true;
                break;
            }
        }
        if (!missing) return;
        List<Entry> entries = new ArrayList<>();
        for (CatalogModels.Detail x : details) {
            if (x != null) entries.add(new Entry(PackageService.trim(x.id), x.stars, x.downloads));
        }
        Map<String, Stat> stats = compute(entries);
        for (CatalogModels.Detail x : details) {
            if (x == null || x.catalogPercentile != null && x.catalogHeat != null) continue;
            Stat st = stats.get(PackageService.trim(x.id));
            if (st != null) {
                x.catalogPercentile = st.percentile;
                x.catalogHeat = st.heat;
            }
        }
    }
}
