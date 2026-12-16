package dev.skillmanager.wta;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/** Shared fixtures for the MRC-32 wta suites: a fake wta, a wta document, console capture. */
final class WtaFixtures {

    private WtaFixtures() {}

    /**
     * A fake wta: an executable script in {@code dir} that appends its argv to
     * {@code argv.log}, writes its working directory to {@code cwd.log}, prints
     * {@code out.json} and exits with the code in {@code exit}.
     *
     * <p>{@code dir} is made a wta project whose catalog has {@link WtaResult#ANNOUNCE_MARK}, so
     * the fake stands for an engine that announces: {@link WtaClient#run} refuses a destructive
     * verb on any other (MRC-54, R2F-C4). {@link #looseFakeWta} is the same fake with no catalog.
     */
    static Path fakeWta(Path dir, String json, int exit) throws IOException {
        Path script = looseFakeWta(dir, json, exit);
        announces(dir);
        return script;
    }

    /**
     * Make {@code dir} a wta project whose catalog has {@link WtaResult#ANNOUNCE_MARK}: a fake
     * script in it stands for an engine that announces, so {@link WtaClient#run} starts its
     * destructive verbs (MRC-54, R2F-C4). Returns {@code dir}.
     */
    static Path announces(Path dir) throws IOException {
        Files.createDirectories(dir.resolve("src/wta"));
        Files.writeString(dir.resolve("pyproject.toml"), "[project]\nname = \"wta\"\nversion = \"0.0.0-fake\"\n");
        Files.writeString(dir.resolve("src/wta/cases.py"), "PLAN_REQUIRED = ('" + WtaResult.ANNOUNCE_MARK + "',)\n");
        return dir;
    }

    /** {@link #fakeWta} with no catalog above it: a wta nobody can name, not trusted to announce. */
    static Path looseFakeWta(Path dir, String json, int exit) throws IOException {
        Files.createDirectories(dir);
        Path script = dir.resolve("wta");
        Files.writeString(script, """
                #!/bin/sh
                d="$(cd "$(dirname "$0")" && pwd)"
                printf '%s\\n' "$*" >> "$d/argv.log"
                pwd -P > "$d/cwd.log"
                echo "fake wta on stderr" >&2
                cat "$d/out.json"
                exit "$(cat "$d/exit")"
                """);
        Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
        setAnswer(dir, json, exit);
        return script;
    }

    static void setAnswer(Path dir, String json, int exit) throws IOException {
        Files.writeString(dir.resolve("out.json"), json);
        Files.writeString(dir.resolve("exit"), Integer.toString(exit));
    }

    /** A wta document for one verb and these cases, outcome and exit code from the catalog. */
    static String doc(String verb, WtaCase... cases) {
        StringBuilder b = new StringBuilder();
        java.util.List<WtaFinding> fs = new java.util.ArrayList<>();
        for (WtaCase c : cases) fs.add(new WtaFinding(c, "/scratch/" + c.id().toLowerCase(), "evidence for " + c.id(), c.remedy()));
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(
                    toWire(WtaResult.of(verb, fs, java.util.Map.of("note", "fixture"))));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /** wta's own wire shape (no exitCode inside a case; that key is ours). */
    static java.util.Map<String, Object> toWire(WtaResult r) {
        java.util.Map<String, Object> m = r.toJson();
        @SuppressWarnings("unchecked")
        List<java.util.Map<String, Object>> cs = (List<java.util.Map<String, Object>>) m.get("cases");
        for (var c : cs) c.remove("exitCode");
        return m;
    }

    static Path tmp(String prefix) throws IOException {
        return Files.createTempDirectory(prefix).toRealPath();
    }

    static void delete(Path root) {
        if (root == null || !Files.exists(root)) return;
        try (Stream<Path> s = Files.walk(root)) {
            s.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    /** The repository root: the nearest ancestor of the working directory holding wta/ and SkillManager.java. */
    static Path repoRoot() {
        Path p = Path.of(System.getProperty("user.dir")).toAbsolutePath();
        for (; p != null; p = p.getParent()) {
            if (Files.isRegularFile(p.resolve("SkillManager.java"))
                    && Files.isRegularFile(p.resolve("wta/pyproject.toml"))) return p;
        }
        throw new IllegalStateException("not run from inside a skill-manager checkout: " + System.getProperty("user.dir"));
    }

    record Captured(String out, String err) {
        String all() { return out + err; }
    }

    @FunctionalInterface
    interface Body { void run() throws Exception; }

    /** Run {@code body} with stdout and stderr captured. */
    static Captured capture(Body body) throws Exception {
        PrintStream realOut = System.out, realErr = System.err;
        ByteArrayOutputStream o = new ByteArrayOutputStream(), e = new ByteArrayOutputStream();
        System.setOut(new PrintStream(o, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(e, true, StandardCharsets.UTF_8));
        try {
            body.run();
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
        return new Captured(o.toString(StandardCharsets.UTF_8), e.toString(StandardCharsets.UTF_8));
    }
}
