package dev.skillmanager.store;

import dev.skillmanager._lib.test.Tests;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-21 (#504), review finding R1. MAN-6 made a home path a mention only
 * where it ends a path segment, and counted {@code '.'} as continuing the
 * segment. A sentence that ends with the source home's path
 * ({@code <home>/.skill-manager.} then a space, a newline or the end of the
 * file) was then no mention at all, and a clone holding such a file verified
 * clean while it still named the source home. A dot continues the segment
 * only when a name character follows it.
 */
public final class PathMentionTest {

    private static final String HOME = "/h/u/.skill-manager";

    public static int run() throws Exception {
        return Tests.suite("PathMentionTest")

                .test("R1: a home path that ends a sentence is a mention of it", () -> {
                    for (String text : new String[] {
                            "see " + HOME + ". then",
                            "see " + HOME + ".\nnext line",
                            "see " + HOME + ".",
                            "see " + HOME + "...",
                            "(" + HOME + ".)",
                    }) {
                        assertTrue(PathMention.contains(text, HOME), "a mention: " + text.replace("\n", "\\n"));
                        assertEquals(1, PathMention.count(text, HOME), "counted once: " + text.replace("\n", "\\n"));
                        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                        assertTrue(PathMention.endsSegment(bytes, text.indexOf(HOME) + HOME.length(), bytes.length),
                                "the byte form agrees: " + text.replace("\n", "\\n"));
                    }
                })

                .test("R1 COMPANION: a longer name is not a mention of the home", () -> {
                    for (String text : new String[] {
                            HOME + ".bak",
                            HOME + "-x",
                            HOME + "..old",
                            HOME + ".d/file",
                    }) {
                        assertFalse(PathMention.contains(text, HOME), "not a mention: " + text);
                        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
                        assertFalse(PathMention.endsSegment(bytes, HOME.length(), bytes.length),
                                "the byte form agrees: " + text);
                    }
                    assertTrue(PathMention.contains(HOME + "/skills", HOME), "a child path still names it");
                })

                .test("R1: the clone's streamed leak scan judges a trailing dot with the bytes after the read", () -> {
                    // Files over the whole-file limit are read in 1 MiB chunks. A hit whose dot
                    // is the last byte of a chunk is carried and judged with what follows.
                    Path dir = Files.createTempDirectory("path-mention-").toRealPath();
                    try {
                        int chunk = 1 << 20;
                        // Each read after the first fills the buffer behind the carried tail
                        // (the needle and 64 bytes), so the 9th read ends at 9 * (chunk - carry) + carry.
                        int carry = HOME.length() + 64;
                        int pad = 9 * (chunk - carry) + carry - HOME.length() - 1; // the '.' ends that read
                        Path sentence = write(dir.resolve("sentence.txt"), pad, HOME + ". end\n");
                        Path sibling = write(dir.resolve("sibling.txt"), pad, HOME + ".bak/x\n");
                        Path atEof = write(dir.resolve("eof.txt"), pad, HOME + ".");
                        byte[] needle = HOME.getBytes(StandardCharsets.UTF_8);
                        assertTrue(containsPathMention(sentence, needle), "a sentence-final mention across a read is found");
                        assertTrue(containsPathMention(atEof, needle), "and one at the end of the file");
                        assertFalse(containsPathMention(sibling, needle), "a .bak sibling across a read is not");
                    } finally {
                        try (var walk = Files.walk(dir)) {
                            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
                        }
                    }
                })

                .runAll();
    }

    private static Path write(Path file, int pad, String tail) throws Exception {
        try (var out = Files.newOutputStream(file)) {
            byte[] block = new byte[1 << 16];
            java.util.Arrays.fill(block, (byte) 'a');
            for (int i = 0; i < block.length; i += 64) block[i] = '\n';
            int left = pad;
            while (left > 0) {
                int n = Math.min(left, block.length);
                out.write(block, 0, n);
                left -= n;
            }
            out.write(tail.getBytes(StandardCharsets.UTF_8));
        }
        return file;
    }

    private static boolean containsPathMention(Path file, byte[] needle) throws Exception {
        Method m = HomeCloner.class.getDeclaredMethod("containsPathMention", Path.class, byte[].class);
        m.setAccessible(true);
        return (boolean) m.invoke(null, file, needle);
    }
}
