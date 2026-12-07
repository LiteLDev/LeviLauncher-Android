package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/**
 * The schema documents of one file, and the references between them. A document is loaded once, through
 * {@link SchemaSource} (so a reference can only reach a file of the mod or an https URL), and every
 * {@code $ref} of it is resolved when it is loaded, so that a schema that cannot be used is known before it is
 * applied.
 */
final class SchemaResources {
    static final int DRAFT_4 = 4, DRAFT_6 = 6, DRAFT_7 = 7, DRAFT_2019 = 2019, DRAFT_2020 = 2020;

    /** Where a schema is: the document, the path in it, the base URI of its references and its draft. */
    static final class Loc {
        final String doc;
        final String ptr;
        final URI base;
        final int draft;

        Loc(String doc, String ptr, URI base, int draft) {
            this.doc = doc;
            this.ptr = ptr;
            this.base = base;
            this.draft = draft;
        }

        /** The place of a subschema, reached through the given keyword path. */
        Loc sub(JsonElement schema, String... segments) {
            StringBuilder p = new StringBuilder(ptr);
            for (String s : segments) p.append('/').append(JsonValues.escapeToken(s));
            return new Loc(doc, p.toString(), baseOf(schema, base, draft), draft);
        }

        /** The identity of the location, which keys the errors. */
        String key() {
            return doc + "#" + ptr;
        }
    }

    /** A schema and its place. */
    static final class Target {
        final JsonElement schema;
        final Loc loc;

        Target(JsonElement schema, Loc loc) {
            this.schema = schema;
            this.loc = loc;
        }
    }

    private final SchemaSource source;
    private final Map<String, Target> resources = new HashMap<>();
    private final Map<String, Target> anchors = new HashMap<>();

    SchemaResources(SchemaSource source) {
        this.source = source;
    }

    static int draftOf(JsonElement root) {
        if (root != null && root.isJsonObject() && root.getAsJsonObject().get("$schema") != null
                && root.getAsJsonObject().get("$schema").isJsonPrimitive()) {
            String s = root.getAsJsonObject().get("$schema").getAsString();
            if (s.contains("draft-04")) return DRAFT_4;
            if (s.contains("draft-06")) return DRAFT_6;
            if (s.contains("draft-07")) return DRAFT_7;
            if (s.contains("2019-09")) return DRAFT_2019;
        }
        return DRAFT_2020;
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    /** The base URI that a schema sets for what is inside it: its {@code $id} (or {@code id}) resolved against the outer one. */
    private static URI baseOf(JsonElement schema, URI outer, int draft) {
        if (schema == null || !schema.isJsonObject()) return outer;
        String id = string(schema.getAsJsonObject(), draft == DRAFT_4 ? "id" : "$id");
        if (id == null || id.isEmpty() || id.startsWith("#")) return outer;
        try {
            URI u = outer.resolve(new URI(id));
            String full = u.toString();
            int hash = full.indexOf('#');
            return hash < 0 ? u : new URI(full.substring(0, hash));
        } catch (URISyntaxException | RuntimeException e) {
            return outer;
        }
    }

    /** Loads the schema that a location names (a {@code file:} or https URI), with its references. */
    Target loadRoot(URI location) throws SchemaException {
        return resolveUri(location);
    }

    /** The schema that a reference of a schema names. */
    Target resolve(String ref, Loc from) throws SchemaException {
        URI r;
        try {
            r = new URI(ref);
        } catch (URISyntaxException e) {
            throw new SchemaException(ref + " is not a valid reference.");
        }
        URI abs;
        try {
            abs = from.base.resolve(r);
        } catch (RuntimeException e) {
            throw new SchemaException("Cannot resolve " + ref + ".");
        }
        return resolveUri(abs);
    }

    private Target resolveUri(URI abs) throws SchemaException {
        String fragment = abs.getRawFragment();
        String doc;
        String full = abs.toString();
        int hash = full.indexOf('#');
        doc = hash < 0 ? full : full.substring(0, hash);
        Target t = resources.get(doc);
        if (t == null) {
            JsonElement root = source.load(doc);
            URI docUri = URI.create(doc);
            int draft = draftOf(root);
            Loc rootLoc = new Loc(doc, "", baseOf(root, docUri, draft), draft);
            t = new Target(root, rootLoc);
            resources.put(doc, t);
            register(t);
            resolveReferences(t);
        }
        if (fragment == null || fragment.isEmpty()) return t;
        if (fragment.startsWith("/")) return pointer(t, fragment, abs);
        String name = decode(fragment);
        Target a = anchors.get(doc + "#" + name);
        if (a == null) a = anchors.get(t.loc.base.toString() + "#" + name);
        if (a == null) throw new SchemaException("Cannot resolve " + abs + ": there is no such anchor.");
        return a;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8.name());
        } catch (Exception e) {
            return s;
        }
    }

    private static Target pointer(Target t, String fragment, URI abs) throws SchemaException {
        JsonElement cur = t.schema;
        StringBuilder ptr = new StringBuilder(t.loc.ptr);
        for (String raw : decode(fragment).substring(1).split("/", -1)) {
            String token = raw.replace("~1", "/").replace("~0", "~");
            if (cur != null && cur.isJsonObject()) {
                cur = cur.getAsJsonObject().get(token);
            } else if (cur != null && cur.isJsonArray()) {
                try {
                    int i = Integer.parseInt(token);
                    cur = i >= 0 && i < cur.getAsJsonArray().size() ? cur.getAsJsonArray().get(i) : null;
                } catch (NumberFormatException e) {
                    cur = null;
                }
            } else {
                cur = null;
            }
            if (cur == null) throw new SchemaException("Cannot resolve " + abs + ": there is no such place in the schema.");
            ptr.append('/').append(JsonValues.escapeToken(token));
        }
        return new Target(cur, new Loc(t.loc.doc, ptr.toString(), baseOf(cur, t.loc.base, t.loc.draft), t.loc.draft));
    }

    /** Registers the schemas of a document that have an {@code $id}, and its anchors. */
    private void register(Target root) {
        Keywords.walk(root.loc, root.schema, (loc, schema) -> {
            JsonObject o = schema.getAsJsonObject();
            String idKey = loc.draft == DRAFT_4 ? "id" : "$id";
            String id = string(o, idKey);
            if (id != null && !id.isEmpty()) {
                if (id.startsWith("#")) {
                    anchors.put(loc.base + "#" + id.substring(1), new Target(schema, loc));
                    anchors.put(loc.doc + "#" + id.substring(1), new Target(schema, loc));
                } else {
                    resources.putIfAbsent(loc.base.toString(), new Target(schema, loc));
                }
            }
            for (String k : new String[]{"$anchor", "$dynamicAnchor"}) {
                String a = string(o, k);
                if (a != null) {
                    anchors.put(loc.base + "#" + a, new Target(schema, loc));
                    anchors.put(loc.doc + "#" + a, new Target(schema, loc));
                }
            }
        });
    }

    /** Resolves every reference of a document, which loads the documents they name. */
    private void resolveReferences(Target root) throws SchemaException {
        SchemaException[] failure = new SchemaException[1];
        Keywords.walk(root.loc, root.schema, (loc, schema) -> {
            if (failure[0] != null) return;
            JsonObject o = schema.getAsJsonObject();
            for (String k : new String[]{"$ref", "$dynamicRef", "$recursiveRef"}) {
                String ref = string(o, k);
                if (ref == null) continue;
                try {
                    resolve(ref, loc);
                } catch (SchemaException e) {
                    failure[0] = e;
                    return;
                }
            }
        });
        if (failure[0] != null) throw failure[0];
    }

    /** The keywords that hold schemas, and a walk over the schemas of a document. */
    static final class Keywords {
        private Keywords() {
        }

        interface Visitor {
            void visit(Loc loc, JsonElement schema);
        }

        interface Child {
            void accept(Loc loc, JsonElement schema);
        }

        private static final String[] SINGLE = {"not", "if", "then", "else", "contains", "propertyNames",
                "additionalProperties", "additionalItems", "unevaluatedItems", "unevaluatedProperties", "contentSchema", "items"};
        private static final String[] LISTS = {"allOf", "anyOf", "oneOf", "prefixItems", "items"};
        private static final String[] MAPS = {"properties", "patternProperties", "$defs", "definitions", "dependentSchemas", "dependencies"};

        /** Visits the object schema at loc and the object schemas inside it. */
        static void walk(Loc loc, JsonElement schema, Visitor v) {
            walk(loc, schema, v, 0);
        }

        private static void walk(Loc loc, JsonElement schema, Visitor v, int depth) {
            if (schema == null || !schema.isJsonObject() || depth > 200) return;
            v.visit(loc, schema);
            children(loc, schema.getAsJsonObject(), (l, s) -> walk(l, s, v, depth + 1));
        }

        /** The direct subschemas of a schema. */
        static void children(Loc loc, JsonObject o, Child f) {
            for (String k : SINGLE) {
                JsonElement e = o.get(k);
                if (e != null && (e.isJsonObject() || e.isJsonPrimitive())) f.accept(loc.sub(e, k), e);
            }
            for (String k : LISTS) {
                JsonElement e = o.get(k);
                if (e != null && e.isJsonArray()) {
                    JsonArray a = e.getAsJsonArray();
                    for (int i = 0; i < a.size(); i++) f.accept(loc.sub(a.get(i), k, String.valueOf(i)), a.get(i));
                }
            }
            for (String k : MAPS) {
                JsonElement e = o.get(k);
                if (e != null && e.isJsonObject()) {
                    for (Map.Entry<String, JsonElement> m : e.getAsJsonObject().entrySet()) {
                        if (m.getValue().isJsonObject() || m.getValue().isJsonPrimitive()) {
                            f.accept(loc.sub(m.getValue(), k, m.getKey()), m.getValue());
                        }
                    }
                }
            }
        }
    }
}
