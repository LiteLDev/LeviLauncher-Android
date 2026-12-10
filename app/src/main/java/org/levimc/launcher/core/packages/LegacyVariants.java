package org.levimc.launcher.core.packages;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

/**
 * Legacy client variants. A release read from a tooth.json (format 3 and older) keeps its server build in
 * the variant "" and its client build in "client", or in "client_&lt;y&gt;" next to "&lt;y&gt;"; a release read
 * from a lip.toml (format 4) has both builds in "" (or "&lt;y&gt;"). Version 5 of the catalogue
 * (levimc.org/api/v5/mods) folds them, as levimc.org/mods shows them; version 4 does not. The app folds a
 * catalogue document either way ({@link #fold}), never shows a legacy client variant ({@link #displayIdentity}),
 * and asks the package engine for it when it installs (PackageService.Request), since that is where a
 * tooth.json keeps the client build.
 */
public final class LegacyVariants {
    private LegacyVariants() {
    }

    static final String CLIENT = "client";
    private static final Pattern VARIANT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
    /** The "format" of a version read from a lip.toml. */
    private static final int TOML_FORMAT = 4;

    /** The variant a legacy client variant stands for ("client" to "", "client_lua" to "lua"); null for any other name. */
    public static String base(String name) {
        if (name == null) return null;
        if (name.equals(CLIENT)) return "";
        if (name.startsWith(CLIENT + "_")) {
            String rest = name.substring(CLIENT.length() + 1);
            if (VARIANT.matcher(rest).matches()) return rest;
        }
        return null;
    }

    /** A variant name as the app shows it: a legacy client variant as its base. */
    public static String foldName(String name) {
        String b = base(name);
        return b != null ? b : name == null ? "" : name;
    }

    /** Whether two variant names are the same variant once legacy client variants are folded. */
    public static boolean same(String a, String b) {
        return foldName(a == null ? "" : a.trim()).equalsIgnoreCase(foldName(b == null ? "" : b.trim()));
    }

    /** The legacy client variant of a variant ("" to "client", "lua" to "client_lua"). */
    public static String legacy(String variant) {
        return variant == null || variant.isEmpty() ? CLIENT : CLIENT + "_" + variant;
    }

    /** The prefix of the content packages of the launcher, which the app never shows. */
    private static final Pattern INTERNAL = Pattern.compile(Pattern.quote(ContentPackages.INTERNAL), Pattern.CASE_INSENSITIVE);

    /**
     * An identity or dependency key ("&lt;id&gt;[#&lt;variant&gt;]") as the app shows it: "&lt;id&gt;#client" as
     * "&lt;id&gt;", "&lt;id&gt;#client_&lt;y&gt;" as "&lt;id&gt;#&lt;y&gt;", and a content package without
     * "levimc.internal/" ("mcpack/&lt;uuid&gt;"). The identity itself is never rewritten.
     */
    public static String displayIdentity(String identity) {
        if (identity == null) return "";
        if (ContentPackages.isContent(identity)) identity = identity.trim().substring(ContentPackages.INTERNAL.length());
        int hash = identity.indexOf('#');
        if (hash < 0) return identity;
        String b = base(identity.substring(hash + 1));
        if (b == null) return identity;
        return b.isEmpty() ? identity.substring(0, hash) : identity.substring(0, hash + 1) + b;
    }

    /** A message as the app shows it: every "levimc.internal/" left out (the ids of content packages). */
    public static String displayText(String message) {
        return message == null ? null : INTERNAL.matcher(message).replaceAll("");
    }

    private static boolean isClient(CatalogModels.Detail.Entry e) {
        return e != null && CLIENT.equalsIgnoreCase(e.side == null ? "" : e.side.trim());
    }

    private static String platformKey(CatalogModels.Detail.Entry e) {
        return e.platform == null ? "" : e.platform.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * A version's variants with its legacy client variants folded: for a version read from a tooth.json,
     * "client" (or "client_&lt;y&gt;") with a client entry is part of "" (or "&lt;y&gt;"), its client entries
     * taking the place of the base's on their platforms, its server entries left out. One without a client
     * entry stays; a lip.toml version, or one already folded, is as it is.
     */
    static Map<String, List<CatalogModels.Detail.Entry>> fold(Integer format, Map<String, List<CatalogModels.Detail.Entry>> variants) {
        if (variants == null || (format != null && format >= TOML_FORMAT)) return variants;
        Map<String, List<CatalogModels.Detail.Entry>> out = new LinkedHashMap<>(variants);
        for (String name : new TreeSet<>(variants.keySet())) {
            String b = base(name);
            List<CatalogModels.Detail.Entry> entries = CatalogModels.Detail.list(variants.get(name));
            List<CatalogModels.Detail.Entry> client = new ArrayList<>();
            for (CatalogModels.Detail.Entry e : entries) if (isClient(e)) client.add(e);
            if (b == null || client.isEmpty()) continue;
            Set<String> platforms = new HashSet<>();
            for (CatalogModels.Detail.Entry e : client) platforms.add(platformKey(e));
            List<CatalogModels.Detail.Entry> merged = new ArrayList<>();
            for (CatalogModels.Detail.Entry e : CatalogModels.Detail.list(out.get(b))) {
                if (!(isClient(e) && platforms.contains(platformKey(e)))) merged.add(e);
            }
            merged.addAll(client);
            out.put(b, merged);
            out.remove(name);
        }
        return out;
    }
}
