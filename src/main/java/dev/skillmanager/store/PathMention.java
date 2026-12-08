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
 * character. A dot continues it only when a name character follows: a path at
 * the end of a sentence is still a mention of that path.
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
        int end = text.length();
        if (at >= end) return true;
        char c = text.charAt(at);
        if (c != '.') return !nameCharacter(c);
        // A '.' continues the name only when a name character follows the
        // dots: ".skill-manager.bak" is another name, ".skill-manager." at the
        // end of a sentence or a line is this one, with punctuation after it.
        int next = at;
        while (next < end && text.charAt(next) == '.') next++;
        return next >= end || !nameCharacter(text.charAt(next));
    }

    /** The byte form of {@link #endsSegment(String, int)}, bounded by {@code limit}. */
    public static boolean endsSegment(byte[] content, int at, int limit) {
        if (at >= limit) return true;
        int next = at;
        while (next < limit && content[next] == '.') next++;
        if (next >= limit) return true;
        if ((content[next] & 0x80) != 0) return false;
        return !nameCharacter((char) (content[next] & 0xFF));
    }

    /**
     * True when {@code content[at..limit)} is a non-empty run of dots: what
     * follows {@code limit} decides whether they continue the name, so a
     * reader that has not yet read past {@code limit} cannot judge the hit.
     */
    public static boolean dotsRunTo(byte[] content, int at, int limit) {
        if (at >= limit) return false;
        for (int i = at; i < limit; i++) if (content[i] != '.') return false;
        return true;
    }

    /** A character a file name plausibly holds, the dot aside (see {@link #endsSegment}). */
    private static boolean nameCharacter(char c) {
        return Character.isLetterOrDigit(c) || c == '_' || c == '-'
                || c == '+' || c == '~' || c == '@' || c == '%' || c >= 0x80;
    }
}
