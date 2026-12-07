package org.levimc.launcher.core.mods.config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;

import org.junit.Test;
import org.levimc.launcher.core.packages.engine.TextFormats;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

/** The in-place edits of TOML text, and the fall back to a whole file (ported from the Go modconfig tests). */
public class TomlEditorTest {
    private interface Change {
        void apply(JsonObject root);
    }

    private static JsonObject toml(String text) {
        return TextFormats.parseToml(text.getBytes(StandardCharsets.UTF_8));
    }

    private static JsonPrimitive num(String s) {
        return JsonValues.number(s);
    }

    private static JsonObject obj(JsonElement e) {
        return e.getAsJsonObject();
    }

    /** Renders a change; whole says that the file was written whole and not edited in place. */
    private static String[] renderWith(String text, Change change) throws Exception {
        JsonObject old = toml(text);
        JsonObject next = old.deepCopy();
        change.apply(next);
        boolean whole;
        try {
            String inPlace = TomlEditor.edit(text, old, next);
            whole = !JsonValues.equal(toml(inPlace), next);
        } catch (Exception e) {
            whole = true;
        }
        String out = TomlEditor.render(text, old, next);
        assertTrue("the text does not say what was asked:\n" + out, JsonValues.equal(toml(out), next));
        return new String[]{out, String.valueOf(whole)};
    }

    private static void inPlace(String name, String text, String want, Change change) throws Exception {
        String[] got = renderWith(text, change);
        assertEquals(name + ": the file was written whole:\n" + got[0], "false", got[1]);
        assertEquals(name, want, got[0]);
    }

    @Test
    public void changeAValueKeepsTheCommentAfterIt() throws Exception {
        inPlace("change", "a = 1 # one\nb = \"x\"\n", "a = 2 # one\nb = \"x\"\n", r -> r.add("a", num("2")));
    }

    @Test
    public void removeAKeyWithItsLine() throws Exception {
        inPlace("remove", "# c\na = 1\nb = 2\n", "# c\nb = 2\n", r -> r.remove("a"));
    }

    @Test
    public void addAKeyAfterTheLastKeyOfTheRootBeforeTheTables() throws Exception {
        inPlace("add to root", "a = 1\n\n[t]\nx = 1\n", "a = 1\nb = true\n\n[t]\nx = 1\n", r -> r.add("b", new JsonPrimitive(true)));
    }

    @Test
    public void addAKeyToATable() throws Exception {
        inPlace("add to table", "[t]\nx = 1\n# end\n\n[u]\ny = 2\n", "[t]\nx = 1\nz = \"s\"\n# end\n\n[u]\ny = 2\n",
                r -> obj(r.get("t")).add("z", new JsonPrimitive("s")));
    }

    @Test
    public void addAKeyToAnEmptyTable() throws Exception {
        inPlace("empty table", "[t]\n\n[u]\ny = 2\n", "[t]\nz = 1\n\n[u]\ny = 2\n", r -> obj(r.get("t")).add("z", num("1")));
    }

    @Test
    public void removeATableWithItsKeys() throws Exception {
        inPlace("remove table", "a = 1\n\n[t]\nx = 1\ny = 2\n\n[u]\nz = 3\n", "a = 1\n\n\n[u]\nz = 3\n", r -> r.remove("t"));
    }

    @Test
    public void addATableAfterTheTables() throws Exception {
        inPlace("add table", "a = 1\n[t]\nx = 1\n", "a = 1\n[t]\nx = 1\n\n[n]\nk = 1\n", r -> {
            JsonObject n = new JsonObject();
            n.add("k", num("1"));
            r.add("n", n);
        });
    }

    @Test
    public void replaceAnArrayAndAnInlineTable() throws Exception {
        inPlace("inline", "a = [1, 2] # xs\nb = { p = 1 }\n", "a = [1, 2, 3] # xs\nb = { p = 2 }\n", r -> {
            JsonArray a = new JsonArray();
            a.add(num("1"));
            a.add(num("2"));
            a.add(num("3"));
            r.add("a", a);
            JsonObject b = new JsonObject();
            b.add("p", num("2"));
            r.add("b", b);
        });
    }

    @Test
    public void aMultiLineArrayAndStringStayScanned() throws Exception {
        inPlace("multi-line", "a = [\n  1, # one\n  2,\n]\ns = \"\"\"\nx\n[not]\n\"\"\"\nz = 1\n",
                "a = [\n  1, # one\n  2,\n]\ns = \"\"\"\nx\n[not]\n\"\"\"\nz = 2\n", r -> r.add("z", num("2")));
    }

    @Test
    public void dottedKeys() throws Exception {
        inPlace("dotted", "a.b = 1\na.c = 2\nd = 3\n", "a.b = 5\na.c = 2\na.e = 7\nd = 3\n", r -> {
            obj(r.get("a")).add("b", num("5"));
            obj(r.get("a")).add("e", num("7"));
        });
    }

    @Test
    public void crlfIsKept() throws Exception {
        inPlace("crlf", "a = 1\r\nb = 2\r\n", "a = 1\r\nb = 2\r\nc = 3\r\n", r -> r.add("c", num("3")));
    }

    @Test
    public void noNewlineAtTheEnd() throws Exception {
        inPlace("no newline", "a = 1", "a = 1\nb = 2\n", r -> r.add("b", num("2")));
    }

    @Test
    public void arrayOfTablesChangeAddRemove() throws Exception {
        inPlace("array of tables", "[[s]]\nn = 1\n\n[[s]]\nn = 2\n", "[[s]]\nn = 10\n\n[[s]]\nn = 2\n\n[[s]]\nn = 3\n", r -> {
            JsonArray arr = r.getAsJsonArray("s");
            obj(arr.get(0)).add("n", num("10"));
            JsonObject e = new JsonObject();
            e.add("n", num("3"));
            arr.add(e);
        });
        inPlace("remove last element", "[[s]]\nn = 1\n\n[[s]]\nn = 2\n", "[[s]]\nn = 1\n\n", r -> {
            JsonArray s = new JsonArray();
            s.add(r.getAsJsonArray("s").get(0));
            r.add("s", s);
        });
    }

    @Test
    public void aKeyWithAQuotedName() throws Exception {
        inPlace("quoted", "\"a b\" = 1\n", "\"a b\" = 2\n", r -> r.add("a b", num("2")));
    }

    @Test
    public void aNestedTableUnderATable() throws Exception {
        inPlace("nested", "[t]\nx = 1\n\n[t.u]\ny = 2\n", "[t]\nx = 1\n\n[t.u]\ny = 3\n",
                r -> obj(obj(r.get("t")).get("u")).add("y", num("3")));
    }

    @Test
    public void anElementThatIsNotATableFallsBackToTheWholeFile() throws Exception {
        String[] got = renderWith("# gone\n[[s]]\nn = 1\n", r -> r.getAsJsonArray("s").add(num("5")));
        assertEquals("true", got[1]);
        assertFalse(got[0].contains("# gone"));
    }

    @Test
    public void aTextThatCannotBeScannedIsWrittenWhole() throws Exception {
        JsonObject old = toml("a = 1\n");
        JsonObject next = old.deepCopy();
        next.add("a", num("2"));
        assertEquals("a = 2\n", TomlEditor.render("a = 1 b\n", old, next));
    }

    @Test
    public void nullIsNotWritten() {
        JsonObject old = toml("a = 1\n");
        JsonObject next = old.deepCopy();
        next.add("a", JsonNull.INSTANCE);
        try {
            TomlEditor.render("a = 1\n", old, next);
            fail("null was written");
        } catch (ConfigException e) {
            assertEquals(ConfigException.VALUE, e.getCode());
        }
    }

    @Test
    public void aValueChangedBetweenTypesAndReplacedByATable() throws Exception {
        inPlace("type change", "a = 1 # c\n", "a = \"s\" # c\n", r -> r.add("a", new JsonPrimitive("s")));
        String[] got = renderWith("a = 1\n[t]\nx = 1\n", r -> r.add("t", new JsonPrimitive("flat")));
        assertEquals("true", got[1]);
    }
}
