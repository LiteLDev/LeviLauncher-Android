package org.levimc.launcher.core.mods.config;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.levimc.launcher.core.mods.config.SchemaResources.Loc;
import org.levimc.launcher.core.mods.config.SchemaResources.Target;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Validates a value against a JSON Schema (draft-04, -06, -07, 2019-09 and 2020-12; 2020-12 when the schema does
 * not say), and finds the title and the description that the schema gives to each location.
 *
 * <p>Supported: type, enum, const, required, properties, patternProperties, additionalProperties, propertyNames,
 * minProperties, maxProperties, dependentRequired, dependentSchemas, dependencies, items, prefixItems,
 * additionalItems, contains, minContains, maxContains, minItems, maxItems, uniqueItems, minLength, maxLength,
 * pattern, minimum, maximum, exclusiveMinimum, exclusiveMaximum, multipleOf, allOf, anyOf, oneOf, not,
 * if/then/else, $ref, $dynamicRef and $recursiveRef (resolved as plain references), $defs and definitions.
 * format is an annotation only; unevaluatedProperties and unevaluatedItems are not checked.
 */
final class SchemaEvaluator {
    /** An error of the validation: where in the value, which keyword of which schema, and what is wrong. */
    static final class Err {
        final String at, key, message;

        Err(String at, String key, String message) {
            this.at = at;
            this.key = key;
            this.message = message;
        }
    }

    private static final int MAX_DEPTH = 100;
    private static final int MAX_ANNOTATE_DEPTH = 64;

    private final SchemaResources resources;
    private final Map<String, Pattern> patterns = new HashMap<>();

    SchemaEvaluator(SchemaResources resources) {
        this.resources = resources;
    }

    /** Validates a value; the report holds the errors and what the schema says about each location. */
    ConfigReport evaluate(Target root, JsonElement value) {
        ConfigReport r = ConfigReport.empty();
        List<Err> errs = new ArrayList<>();
        check(root.loc, root.schema, value, "", errs, 0);
        for (Err e : errs) r.add(e.at, new ConfigReport.Issue(e.key, e.message));
        annotate(root.loc, root.schema, value, "", r, 0, new HashSet<>());
        return r;
    }

    private boolean valid(Loc loc, JsonElement schema, JsonElement inst, String at, int depth) {
        List<Err> tmp = new ArrayList<>();
        check(loc, schema, inst, at, tmp, depth);
        return tmp.isEmpty();
    }

    private static Err err(String at, Loc loc, String keyword, String message) {
        return new Err(at, loc.key() + "/" + keyword, message);
    }

    private static String string(JsonObject o, String key) {
        JsonElement e = o.get(key);
        return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
    }

    private Target target(String ref, Loc loc) {
        try {
            return resources.resolve(ref, loc);
        } catch (SchemaException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- validation

    private void check(Loc loc, JsonElement schema, JsonElement inst, String at, List<Err> out, int depth) {
        if (depth > MAX_DEPTH || schema == null) return;
        if (schema.isJsonPrimitive()) {
            if (schema.getAsJsonPrimitive().isBoolean() && !schema.getAsBoolean()) {
                out.add(err(at, loc, "false", "the schema does not allow any value"));
            }
            return;
        }
        if (!schema.isJsonObject()) return;
        JsonObject s = schema.getAsJsonObject();

        String ref = string(s, "$ref");
        if (ref != null) {
            Target t = target(ref, loc);
            if (t != null) check(t.loc, t.schema, inst, at, out, depth + 1);
            // Before 2019-09 a reference hides what is next to it.
            if (loc.draft <= SchemaResources.DRAFT_7) return;
        }
        for (String k : new String[]{"$dynamicRef", "$recursiveRef"}) {
            String r = string(s, k);
            if (r != null) {
                Target t = target(r, loc);
                if (t != null) check(t.loc, t.schema, inst, at, out, depth + 1);
            }
        }

        JsonElement type = s.get("type");
        if (type != null) checkType(loc, type, inst, at, out);
        JsonElement en = s.get("enum");
        if (en != null && en.isJsonArray()) {
            boolean found = false;
            for (JsonElement e : en.getAsJsonArray()) {
                if (JsonValues.equal(e, inst)) {
                    found = true;
                    break;
                }
            }
            if (!found) out.add(err(at, loc, "enum", "value must be one of " + describeList(en.getAsJsonArray())));
        }
        if (s.has("const") && !JsonValues.equal(s.get("const"), inst)) {
            out.add(err(at, loc, "const", "value must be " + s.get("const")));
        }

        if (inst.isJsonObject()) checkObject(loc, s, inst.getAsJsonObject(), at, out, depth);
        else if (inst.isJsonArray()) checkArray(loc, s, inst.getAsJsonArray(), at, out, depth);
        else if (inst.isJsonPrimitive()) {
            JsonPrimitive p = inst.getAsJsonPrimitive();
            if (p.isString()) checkString(loc, s, p.getAsString(), at, out);
            else if (p.isNumber()) checkNumber(loc, s, JsonValues.decimal(p), at, out);
        }

        checkCombinators(loc, s, inst, at, out, depth);
    }

    private static String describeList(JsonArray a) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < a.size(); i++) {
            if (i > 0) b.append(", ");
            b.append(a.get(i));
        }
        return b.toString();
    }

    private static String typeName(JsonElement v) {
        if (v.isJsonNull()) return "null";
        if (v.isJsonObject()) return "object";
        if (v.isJsonArray()) return "array";
        JsonPrimitive p = v.getAsJsonPrimitive();
        if (p.isBoolean()) return "boolean";
        if (p.isNumber()) return isInteger(JsonValues.decimal(p)) ? "integer" : "number";
        return "string";
    }

    private static boolean isInteger(BigDecimal d) {
        return d.signum() == 0 || d.stripTrailingZeros().scale() <= 0;
    }

    private static boolean typeMatches(String t, JsonElement v) {
        String actual = typeName(v);
        if (t.equals(actual)) return true;
        return t.equals("number") && actual.equals("integer");
    }

    private void checkType(Loc loc, JsonElement type, JsonElement inst, String at, List<Err> out) {
        List<String> want = new ArrayList<>();
        if (type.isJsonPrimitive()) want.add(type.getAsString());
        else if (type.isJsonArray()) {
            for (JsonElement e : type.getAsJsonArray()) {
                if (e.isJsonPrimitive()) want.add(e.getAsString());
            }
        }
        if (want.isEmpty()) return;
        for (String t : want) {
            if (typeMatches(t, inst)) return;
        }
        String got = typeName(inst);
        if (got.equals("integer")) got = "number";
        out.add(err(at, loc, "type", "got " + got + ", want " + (want.size() == 1 ? want.get(0) : "one of " + String.join(", ", want))));
    }

    private void checkObject(Loc loc, JsonObject s, JsonObject inst, String at, List<Err> out, int depth) {
        JsonElement req = s.get("required");
        if (req != null && req.isJsonArray()) {
            List<String> missing = new ArrayList<>();
            for (JsonElement e : req.getAsJsonArray()) {
                if (e.isJsonPrimitive() && !inst.has(e.getAsString())) missing.add("'" + e.getAsString() + "'");
            }
            if (!missing.isEmpty()) {
                out.add(err(at, loc, "required", "missing propert" + (missing.size() == 1 ? "y " : "ies ") + String.join(", ", missing)));
            }
        }
        Integer min = intOf(s, "minProperties"), max = intOf(s, "maxProperties");
        if (min != null && inst.size() < min) out.add(err(at, loc, "minProperties", "minimum " + min + " properties required, but got " + inst.size()));
        if (max != null && inst.size() > max) out.add(err(at, loc, "maxProperties", "maximum " + max + " properties required, but got " + inst.size()));

        JsonObject props = objectOf(s, "properties");
        JsonObject patternProps = objectOf(s, "patternProperties");
        List<String> additional = new ArrayList<>();
        for (Map.Entry<String, JsonElement> m : inst.entrySet()) {
            String name = m.getKey();
            String child = JsonValues.child(at, name);
            boolean matched = false;
            if (props != null && props.has(name)) {
                matched = true;
                check(loc.sub(props.get(name), "properties", name), props.get(name), m.getValue(), child, out, depth + 1);
            }
            if (patternProps != null) {
                for (Map.Entry<String, JsonElement> p : patternProps.entrySet()) {
                    Pattern re = pattern(p.getKey());
                    if (re != null && re.matcher(name).find()) {
                        matched = true;
                        check(loc.sub(p.getValue(), "patternProperties", p.getKey()), p.getValue(), m.getValue(), child, out, depth + 1);
                    }
                }
            }
            if (!matched && s.has("additionalProperties")) {
                JsonElement ap = s.get("additionalProperties");
                if (ap.isJsonPrimitive() && ap.getAsJsonPrimitive().isBoolean()) {
                    if (!ap.getAsBoolean()) additional.add("'" + name + "'");
                } else {
                    check(loc.sub(ap, "additionalProperties"), ap, m.getValue(), child, out, depth + 1);
                }
            }
            JsonElement names = s.get("propertyNames");
            if (names != null) {
                check(loc.sub(names, "propertyNames"), names, new JsonPrimitive(name), child, out, depth + 1);
            }
        }
        if (!additional.isEmpty()) {
            out.add(err(at, loc, "additionalProperties", "additional propert" + (additional.size() == 1 ? "y " : "ies ")
                    + String.join(", ", additional) + " not allowed"));
        }

        JsonObject depReq = objectOf(s, "dependentRequired");
        if (depReq != null) {
            for (Map.Entry<String, JsonElement> d : depReq.entrySet()) {
                if (inst.has(d.getKey()) && d.getValue().isJsonArray()) requireAll(loc, "dependentRequired", d.getKey(), d.getValue().getAsJsonArray(), inst, at, out);
            }
        }
        JsonObject depSchemas = objectOf(s, "dependentSchemas");
        if (depSchemas != null) {
            for (Map.Entry<String, JsonElement> d : depSchemas.entrySet()) {
                if (inst.has(d.getKey())) check(loc.sub(d.getValue(), "dependentSchemas", d.getKey()), d.getValue(), inst, at, out, depth + 1);
            }
        }
        JsonObject deps = objectOf(s, "dependencies");
        if (deps != null) {
            for (Map.Entry<String, JsonElement> d : deps.entrySet()) {
                if (!inst.has(d.getKey())) continue;
                if (d.getValue().isJsonArray()) requireAll(loc, "dependencies", d.getKey(), d.getValue().getAsJsonArray(), inst, at, out);
                else check(loc.sub(d.getValue(), "dependencies", d.getKey()), d.getValue(), inst, at, out, depth + 1);
            }
        }
    }

    private static void requireAll(Loc loc, String keyword, String when, JsonArray names, JsonObject inst, String at, List<Err> out) {
        List<String> missing = new ArrayList<>();
        for (JsonElement e : names) {
            if (e.isJsonPrimitive() && !inst.has(e.getAsString())) missing.add("'" + e.getAsString() + "'");
        }
        if (!missing.isEmpty()) {
            out.add(err(at, loc, keyword, "properties " + String.join(", ", missing) + " are required when '" + when + "' is present"));
        }
    }

    private void checkArray(Loc loc, JsonObject s, JsonArray inst, String at, List<Err> out, int depth) {
        Integer min = intOf(s, "minItems"), max = intOf(s, "maxItems");
        if (min != null && inst.size() < min) out.add(err(at, loc, "minItems", "minimum " + min + " items required, but got " + inst.size()));
        if (max != null && inst.size() > max) out.add(err(at, loc, "maxItems", "maximum " + max + " items required, but got " + inst.size()));
        if (s.has("uniqueItems") && s.get("uniqueItems").isJsonPrimitive() && s.get("uniqueItems").getAsJsonPrimitive().isBoolean()
                && s.get("uniqueItems").getAsBoolean()) {
            outer:
            for (int i = 0; i < inst.size(); i++) {
                for (int j = i + 1; j < inst.size(); j++) {
                    if (JsonValues.equal(inst.get(i), inst.get(j))) {
                        out.add(err(at, loc, "uniqueItems", "items at index " + i + " and " + j + " are equal"));
                        break outer;
                    }
                }
            }
        }
        JsonElement items = s.get("items");
        JsonElement prefix = s.get("prefixItems");
        String prefixKeyword = "prefixItems";
        if (prefix == null || !prefix.isJsonArray()) {
            prefix = items != null && items.isJsonArray() ? items : null;
            prefixKeyword = "items";
        }
        int fixed = prefix == null ? 0 : prefix.getAsJsonArray().size();
        for (int i = 0; i < fixed && i < inst.size(); i++) {
            JsonElement sub = prefix.getAsJsonArray().get(i);
            check(loc.sub(sub, prefixKeyword, String.valueOf(i)), sub, inst.get(i), JsonValues.child(at, i), out, depth + 1);
        }
        String restKeyword = items != null && items.isJsonArray() ? "additionalItems" : "items";
        JsonElement rest = items != null && items.isJsonArray() ? s.get("additionalItems") : items;
        if (rest != null && !rest.isJsonArray()) {
            for (int i = fixed; i < inst.size(); i++) {
                check(loc.sub(rest, restKeyword), rest, inst.get(i), JsonValues.child(at, i), out, depth + 1);
            }
        }
        JsonElement contains = s.get("contains");
        if (contains != null) {
            int matches = 0;
            for (int i = 0; i < inst.size(); i++) {
                if (valid(loc.sub(contains, "contains"), contains, inst.get(i), JsonValues.child(at, i), depth + 1)) matches++;
            }
            Integer minC = intOf(s, "minContains"), maxC = intOf(s, "maxContains");
            int needed = minC != null ? minC : 1;
            if (matches < needed && !(needed == 0)) {
                out.add(err(at, loc, minC != null ? "minContains" : "contains",
                        minC != null ? "minimum " + needed + " items must match, but got " + matches : "no item matches the schema of contains"));
            }
            if (maxC != null && matches > maxC) out.add(err(at, loc, "maxContains", "maximum " + maxC + " items may match, but got " + matches));
        }
    }

    private void checkString(Loc loc, JsonObject s, String inst, String at, List<Err> out) {
        Integer min = intOf(s, "minLength"), max = intOf(s, "maxLength");
        int length = inst.codePointCount(0, inst.length());
        if (min != null && length < min) out.add(err(at, loc, "minLength", "length must be >= " + min + ", but got " + length));
        if (max != null && length > max) out.add(err(at, loc, "maxLength", "length must be <= " + max + ", but got " + length));
        String pat = string(s, "pattern");
        if (pat != null) {
            Pattern re = pattern(pat);
            if (re != null && !re.matcher(inst).find()) out.add(err(at, loc, "pattern", "'" + inst + "' does not match pattern '" + pat + "'"));
        }
    }

    private void checkNumber(Loc loc, JsonObject s, BigDecimal v, String at, List<Err> out) {
        BigDecimal min = decimalOf(s, "minimum"), max = decimalOf(s, "maximum");
        JsonElement exMin = s.get("exclusiveMinimum"), exMax = s.get("exclusiveMaximum");
        boolean exMinFlag = exMin != null && exMin.isJsonPrimitive() && exMin.getAsJsonPrimitive().isBoolean() && exMin.getAsBoolean();
        boolean exMaxFlag = exMax != null && exMax.isJsonPrimitive() && exMax.getAsJsonPrimitive().isBoolean() && exMax.getAsBoolean();
        if (min != null) {
            int c = v.compareTo(min);
            if (exMinFlag ? c <= 0 : c < 0) out.add(err(at, loc, "minimum", (exMinFlag ? "exclusive " : "") + "minimum " + min.toPlainString() + ", but got " + v.toPlainString()));
        }
        if (max != null) {
            int c = v.compareTo(max);
            if (exMaxFlag ? c >= 0 : c > 0) out.add(err(at, loc, "maximum", (exMaxFlag ? "exclusive " : "") + "maximum " + max.toPlainString() + ", but got " + v.toPlainString()));
        }
        BigDecimal exMinN = decimalOf(s, "exclusiveMinimum"), exMaxN = decimalOf(s, "exclusiveMaximum");
        if (exMinN != null && v.compareTo(exMinN) <= 0) out.add(err(at, loc, "exclusiveMinimum", "exclusiveMinimum " + exMinN.toPlainString() + ", but got " + v.toPlainString()));
        if (exMaxN != null && v.compareTo(exMaxN) >= 0) out.add(err(at, loc, "exclusiveMaximum", "exclusiveMaximum " + exMaxN.toPlainString() + ", but got " + v.toPlainString()));
        BigDecimal mult = decimalOf(s, "multipleOf");
        if (mult != null && mult.signum() > 0) {
            try {
                if (v.remainder(mult).signum() != 0) out.add(err(at, loc, "multipleOf", v.toPlainString() + " is not multipleOf " + mult.toPlainString()));
            } catch (ArithmeticException ignored) {
                // A number too large to divide is not judged.
            }
        }
    }

    private void checkCombinators(Loc loc, JsonObject s, JsonElement inst, String at, List<Err> out, int depth) {
        JsonElement all = s.get("allOf");
        if (all != null && all.isJsonArray()) {
            JsonArray a = all.getAsJsonArray();
            for (int i = 0; i < a.size(); i++) check(loc.sub(a.get(i), "allOf", String.valueOf(i)), a.get(i), inst, at, out, depth + 1);
        }
        JsonElement any = s.get("anyOf");
        if (any != null && any.isJsonArray() && any.getAsJsonArray().size() > 0) {
            JsonArray a = any.getAsJsonArray();
            List<Err> causes = new ArrayList<>();
            boolean ok = false;
            for (int i = 0; i < a.size() && !ok; i++) {
                List<Err> tmp = new ArrayList<>();
                check(loc.sub(a.get(i), "anyOf", String.valueOf(i)), a.get(i), inst, at, tmp, depth + 1);
                if (tmp.isEmpty()) ok = true;
                causes.addAll(tmp);
            }
            if (!ok) out.addAll(causes);
        }
        JsonElement one = s.get("oneOf");
        if (one != null && one.isJsonArray() && one.getAsJsonArray().size() > 0) {
            JsonArray a = one.getAsJsonArray();
            List<Err> causes = new ArrayList<>();
            int matches = 0;
            for (int i = 0; i < a.size(); i++) {
                List<Err> tmp = new ArrayList<>();
                check(loc.sub(a.get(i), "oneOf", String.valueOf(i)), a.get(i), inst, at, tmp, depth + 1);
                if (tmp.isEmpty()) matches++;
                causes.addAll(tmp);
            }
            if (matches == 0) out.addAll(causes);
            else if (matches > 1) out.add(err(at, loc, "oneOf", "valid against more than one of the schemas of oneOf"));
        }
        JsonElement not = s.get("not");
        if (not != null && valid(loc.sub(not, "not"), not, inst, at, depth + 1)) {
            out.add(err(at, loc, "not", "value must not be valid against the schema of not"));
        }
        JsonElement cond = s.get("if");
        if (cond != null) {
            boolean holds = valid(loc.sub(cond, "if"), cond, inst, at, depth + 1);
            JsonElement branch = s.get(holds ? "then" : "else");
            if (branch != null) check(loc.sub(branch, holds ? "then" : "else"), branch, inst, at, out, depth + 1);
        }
    }

    private static JsonObject objectOf(JsonObject s, String key) {
        JsonElement e = s.get(key);
        return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
    }

    private static Integer intOf(JsonObject s, String key) {
        BigDecimal d = decimalOf(s, key);
        return d == null ? null : d.intValue();
    }

    private static BigDecimal decimalOf(JsonObject s, String key) {
        JsonElement e = s.get(key);
        if (e == null || !e.isJsonPrimitive() || !e.getAsJsonPrimitive().isNumber()) return null;
        return JsonValues.decimal(e.getAsJsonPrimitive());
    }

    private Pattern pattern(String re) {
        if (patterns.containsKey(re)) return patterns.get(re);
        Pattern p;
        try {
            p = Pattern.compile(re);
        } catch (PatternSyntaxException | StackOverflowError e) {
            p = null;
        }
        patterns.put(re, p);
        return p;
    }

    // ---------------------------------------------------------------- annotation

    /** Walks the schema along the value and records the title and the description that it gives to each location. */
    private void annotate(Loc loc, JsonElement schema, JsonElement inst, String at, ConfigReport r, int depth, Set<String> seen) {
        if (schema == null || !schema.isJsonObject() || depth > MAX_ANNOTATE_DEPTH || !seen.add(loc.key() + "@" + at)) return;
        JsonObject s = schema.getAsJsonObject();
        String title = string(s, "title");
        if (title != null && !title.isEmpty()) r.titles.putIfAbsent(at, title);
        String description = string(s, "description");
        if (description != null && !description.isEmpty()) r.descriptions.putIfAbsent(at, description);

        for (String k : new String[]{"$ref", "$dynamicRef", "$recursiveRef"}) {
            String ref = string(s, k);
            if (ref != null) {
                Target t = target(ref, loc);
                if (t != null) annotate(t.loc, t.schema, inst, at, r, depth + 1, seen);
            }
        }
        JsonElement all = s.get("allOf");
        if (all != null && all.isJsonArray()) {
            JsonArray a = all.getAsJsonArray();
            for (int i = 0; i < a.size(); i++) annotate(loc.sub(a.get(i), "allOf", String.valueOf(i)), a.get(i), inst, at, r, depth + 1, seen);
        }
        for (String k : new String[]{"anyOf", "oneOf"}) {
            JsonElement group = s.get(k);
            if (group != null && group.isJsonArray()) {
                JsonArray a = group.getAsJsonArray();
                for (int i = 0; i < a.size(); i++) {
                    Loc sub = loc.sub(a.get(i), k, String.valueOf(i));
                    if (valid(sub, a.get(i), inst, at, depth + 1)) annotate(sub, a.get(i), inst, at, r, depth + 1, seen);
                }
            }
        }
        JsonElement cond = s.get("if");
        if (cond != null) {
            boolean holds = valid(loc.sub(cond, "if"), cond, inst, at, depth + 1);
            JsonElement branch = s.get(holds ? "then" : "else");
            if (branch != null) annotate(loc.sub(branch, holds ? "then" : "else"), branch, inst, at, r, depth + 1, seen);
        }

        if (inst.isJsonObject()) {
            JsonObject props = objectOf(s, "properties");
            JsonObject patternProps = objectOf(s, "patternProperties");
            for (Map.Entry<String, JsonElement> m : inst.getAsJsonObject().entrySet()) {
                String name = m.getKey();
                String child = JsonValues.child(at, name);
                boolean matched = false;
                if (props != null && props.has(name)) {
                    matched = true;
                    annotate(loc.sub(props.get(name), "properties", name), props.get(name), m.getValue(), child, r, depth + 1, seen);
                }
                if (patternProps != null) {
                    for (Map.Entry<String, JsonElement> p : patternProps.entrySet()) {
                        Pattern re = pattern(p.getKey());
                        if (re != null && re.matcher(name).find()) {
                            matched = true;
                            annotate(loc.sub(p.getValue(), "patternProperties", p.getKey()), p.getValue(), m.getValue(), child, r, depth + 1, seen);
                        }
                    }
                }
                JsonElement ap = s.get("additionalProperties");
                if (!matched && ap != null && ap.isJsonObject()) {
                    annotate(loc.sub(ap, "additionalProperties"), ap, m.getValue(), child, r, depth + 1, seen);
                }
            }
        } else if (inst.isJsonArray()) {
            JsonArray a = inst.getAsJsonArray();
            JsonElement items = s.get("items");
            JsonElement prefix = s.get("prefixItems");
            String prefixKeyword = "prefixItems";
            if (prefix == null || !prefix.isJsonArray()) {
                prefix = items != null && items.isJsonArray() ? items : null;
                prefixKeyword = "items";
            }
            int fixed = prefix == null ? 0 : prefix.getAsJsonArray().size();
            JsonElement rest = items != null && items.isJsonArray() ? s.get("additionalItems") : items;
            String restKeyword = items != null && items.isJsonArray() ? "additionalItems" : "items";
            for (int i = 0; i < a.size(); i++) {
                String child = JsonValues.child(at, i);
                if (i < fixed) {
                    JsonElement sub = prefix.getAsJsonArray().get(i);
                    annotate(loc.sub(sub, prefixKeyword, String.valueOf(i)), sub, a.get(i), child, r, depth + 1, seen);
                } else if (rest != null && rest.isJsonObject()) {
                    annotate(loc.sub(rest, restKeyword), rest, a.get(i), child, r, depth + 1, seen);
                }
            }
        }
    }
}
