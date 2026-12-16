package dev.skillmanager.cli.installer;

import dev.skillmanager.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Map;

final class Shell {

    private Shell() {}

    static int run(List<String> cmd) throws IOException {
        return run(cmd, Map.of());
    }

    static int run(List<String> cmd, Map<String, String> env) throws IOException {
        Log.step("exec: %s", String.join(" ", cmd));
        ProcessBuilder pb = new ProcessBuilder(cmd).inheritIO();
        pb.environment().putAll(env);
        Process p = pb.start();
        try {
            return p.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroy();
            throw new IOException("interrupted running " + cmd.get(0), e);
        }
    }

    static int runToLog(List<String> cmd, Map<String, String> env, Path logPath) throws IOException {
        if (logPath.getParent() != null) Files.createDirectories(logPath.getParent());
        Files.writeString(logPath,
                "$ " + String.join(" ", cmd) + System.lineSeparator(),
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        ProcessBuilder pb = new ProcessBuilder(cmd)
                .redirectInput(ProcessBuilder.Redirect.INHERIT)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.appendTo(logPath.toFile()));
        pb.environment().putAll(env);
        Process p = pb.start();
        try {
            return p.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            p.destroy();
            throw new IOException("interrupted running " + cmd.get(0), e);
        }
    }

    static void must(List<String> cmd) throws IOException {
        int rc = run(cmd, Map.of());
        if (rc != 0) throw new IOException(cmd.get(0) + " exited " + rc);
    }

    static void mustWithEnv(List<String> cmd, Map<String, String> env) throws IOException {
        int rc = run(cmd, env);
        if (rc != 0) throw new IOException(cmd.get(0) + " exited " + rc);
    }

    /** Run {@code cmd} and return its stdout (trimmed). Returns null on non-zero exit. */
    static String capture(List<String> cmd) throws IOException {
        return capture(new ProcessBuilder(cmd).redirectErrorStream(false));
    }

    /**
     * {@link #capture(List)} with {@code env} added and stderr discarded: for a
     * question whose only answer is stdout, and whose failure is a null.
     */
    static String captureQuiet(List<String> cmd, Map<String, String> env) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(cmd)
                .redirectError(ProcessBuilder.Redirect.DISCARD);
        pb.environment().putAll(env);
        return capture(pb);
    }

    private static String capture(ProcessBuilder pb) throws IOException {
        Process p = pb.start();
        StringBuilder out = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) out.append(line).append('\n');
        }
        try {
            int rc = p.waitFor();
            if (rc != 0) return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
        return out.toString().trim();
    }
}
