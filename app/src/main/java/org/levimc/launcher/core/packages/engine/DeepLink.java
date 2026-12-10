package org.levimc.launcher.core.packages.engine;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/**
 * A link that asks to install a package (lip-uri(7), "Reading a link"):
 * {@code levimc://install/<module path>?version=<semver>&variant=<v>&side=<client|server>}. LeviLauncher for Android
 * installs the packages of the client: a link without {@code side} names the client.
 */
public final class DeepLink {
    public static final String SCHEME = "levimc";
    public static final String SIDE_CLIENT = Manifest.SIDE_CLIENT, SIDE_SERVER = Manifest.SIDE_SERVER;
    static final int MAX_LENGTH = 2048;
    private static final String PREFIX = SCHEME + "://";

    /** The module path, its case kept. */
    public final String modulePath;
    /** The version, or "" when the link names none. */
    public final String version;
    /** The variant, or "" for the default variant. */
    public final String variant;
    /** {@link #SIDE_CLIENT} or {@link #SIDE_SERVER}. */
    public final String side;

    private DeepLink(String modulePath, String version, String variant, String side) {
        this.modulePath = modulePath;
        this.version = version;
        this.variant = variant;
        this.side = side;
    }

    /** Thrown for an invalid link, with the reason. */
    public static final class InvalidException extends Exception {
        InvalidException(String reason) {
            super(reason);
        }
    }

    /** Whether {@code uri} is of the scheme {@code levimc} (ASCII case-insensitively), valid or not. */
    public static boolean isLink(String uri) {
        return uri != null && uri.regionMatches(true, 0, PREFIX, 0, PREFIX.length());
    }

    /** Reads a link; an invalid one throws with the reason. */
    public static DeepLink parse(String link) throws InvalidException {
        if (link == null) throw new InvalidException("no link");
        if (link.length() > MAX_LENGTH) throw new InvalidException("it is longer than " + MAX_LENGTH + " characters");
        for (int i = 0; i < link.length(); i++) {
            char c = link.charAt(i);
            if (c == '%') {
                if (i + 2 >= link.length() || hex(link.charAt(i + 1)) < 0 || hex(link.charAt(i + 2)) < 0) {
                    throw new InvalidException("a '%' does not start a percent-encoded octet");
                }
            } else if (!uriChar(c)) {
                throw new InvalidException("it has the character '" + c + "', which a URI cannot have");
            }
        }
        if (!isLink(link)) throw new InvalidException("it does not start with " + PREFIX);
        String rest = link.substring(PREFIX.length());
        int hash = rest.indexOf('#');
        if (hash >= 0) rest = rest.substring(0, hash);
        int q = rest.indexOf('?');
        String query = q < 0 ? "" : rest.substring(q + 1);
        String head = q < 0 ? rest : rest.substring(0, q);
        int slash = head.indexOf('/');
        String action = slash < 0 ? head : head.substring(0, slash);
        if (!action.equalsIgnoreCase("install")) throw new InvalidException("its action \"" + action + "\" is not install");
        String raw = slash < 0 ? "" : head.substring(slash + 1);
        if (raw.endsWith("/")) raw = raw.substring(0, raw.length() - 1);
        if (raw.isEmpty()) throw new InvalidException("it names no package");
        String path = decode(raw);
        String reason = Source.checkModulePath(path);
        if (reason != null) throw new InvalidException("'" + path + "' is not a valid module path: " + reason);
        String version = null, variant = null, side = null;
        for (String param : query.split("&", -1)) {
            if (param.isEmpty()) continue;
            int eq = param.indexOf('=');
            String name = decode(eq < 0 ? param : param.substring(0, eq));
            String value = eq < 0 ? "" : decode(param.substring(eq + 1));
            switch (name) {
                case "version":
                    if (version != null) throw new InvalidException("it has version more than once");
                    if (!value.isEmpty() && SemVer.parse(value) == null) {
                        throw new InvalidException("its version \"" + value + "\" is not a SemVer version");
                    }
                    version = value;
                    break;
                case "variant":
                    if (variant != null) throw new InvalidException("it has variant more than once");
                    if (!value.isEmpty() && !Source.isVariant(value)) throw new InvalidException("its variant \"" + value + "\" is not valid");
                    variant = value;
                    break;
                case "side":
                    if (side != null) throw new InvalidException("it has side more than once");
                    if (!value.equals(SIDE_SERVER) && !value.equals(SIDE_CLIENT)) {
                        throw new InvalidException("its side \"" + value + "\" is not server or client");
                    }
                    side = value;
                    break;
                default:
                    break; // other parameters are not read
            }
        }
        return new DeepLink(path, version == null ? "" : version, variant == null ? "" : variant,
                side == null ? SIDE_CLIENT : side);
    }

    /** The package argument of the link: the module path, '#' and the variant unless default, '@' and the version. */
    public String packageArgument() {
        return modulePath + (variant.isEmpty() ? "" : "#" + variant) + (version.isEmpty() ? "" : "@" + version);
    }

    public boolean isServer() {
        return SIDE_SERVER.equals(side);
    }

    @Override
    public String toString() {
        return "DeepLink{" + packageArgument() + ", side=" + side + "}";
    }

    /** Percent-decodes {@code s} (validated already), reading the octets as UTF-8, which they must be. */
    private static String decode(String s) throws InvalidException {
        if (s.indexOf('%') < 0) return s;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '%') {
                out.write(hex(s.charAt(i + 1)) * 16 + hex(s.charAt(i + 2)));
                i += 2;
            } else {
                out.write(c); // a URI character is ASCII
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(out.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new InvalidException("its percent-encoded octets are not UTF-8");
        }
    }

    private static int hex(char c) {
        if (c >= '0' && c <= '9') return c - '0';
        if (c >= 'a' && c <= 'f') return c - 'a' + 10;
        if (c >= 'A' && c <= 'F') return c - 'A' + 10;
        return -1;
    }

    /** RFC 3986's unreserved and reserved characters ('%' is checked apart). */
    private static boolean uriChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9'
                || "-._~:/?#[]@!$&'()*+,;=".indexOf(c) >= 0;
    }
}
