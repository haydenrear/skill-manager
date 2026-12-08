package dev.skillmanager.store;

/**
 * Whether a text names a directory, as opposed to a longer name that merely
 * starts with its spelling.
 *
 * <p>MRC-21 (#504), MAN-6. A home path was searched for as a raw substring, so
 * a home at {@code …/.skill-manager} was "named" by every mention of its
 * sibling {@code …/.skill-manager-x}: a clone made into that sibling failed
 * its own verification on files that named only the copy. The substitution
 * half of the clone learned this boundary in #330 ({@code HomeCloner.replaceAll});
 * the detection half had not. One rule, here, for every reader.
 *
 * <p>A hit counts when what follows it cannot continue the last path segment:
 * end of text, a separator, or any character that is not a plausible file-name
 * character.
 */
public final class PathMention {

    private PathMention() {}

    /** Index of the first whole-segment mention of {@code path} in {@code text} at or after {@code from}, or -1. */
    public static int indexOf(String text, String path, int from) {
        if (text == null || path == null || path.isEmpty()) return -1;
        for (int at = text.indexOf(path, from); at >= 0; at = text.indexOf(path, at + 1)) {
            if (endsSegment(text, at + path.length())) return at;
        }
        return -1;
    }

    public static boolean contains(String text, String path) {
        return indexOf(text, path, 0) >= 0;
    }

    /** How many whole-segment mentions of {@code path} {@code text} holds. */
    public static int count(String text, String path) {
        if (text == null || path == null || path.isEmpty()) return 0;
        int n = 0;
        for (int at = indexOf(text, path, 0); at >= 0; at = indexOf(text, path, at + path.length())) n++;
        return n;
    }

    /** True when the character at {@code at} cannot continue the path segment that ended just before it. */
    public static boolean endsSegment(String text, int at) {
        if (at >= text.length()) return true;
        return !continuesSegment(text.charAt(at));
    }

    /** The byte form of {@link #endsSegment(String, int)}, bounded by {@code limit}. */
    public static boolean endsSegment(byte[] content, int at, int limit) {
        if (at >= limit) return true;
        if ((content[at] & 0x80) != 0) return false;
        return !continuesSegment((char) (content[at] & 0xFF));
    }

    private static boolean continuesSegment(char c) {
        if (c == '/') return false;
        return Character.isLetterOrDigit(c) || c == '.' || c == '_' || c == '-'
                || c == '+' || c == '~' || c == '@' || c == '%' || c >= 0x80;
    }
}
