//SOURCES ../lib/SmEnv.java
//DEPS com.fasterxml.jackson.core:jackson-databind:2.20.2

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hayden.testgraphsdk.sdk.NodeContext;
import com.hayden.testgraphsdk.sdk.ProcessRecord;
import com.hayden.testgraphsdk.sdk.Procs;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Shared by the {@code mono-repo} graph's nodes (MRC-10, #473): how a node
 * runs the CLI against one home, runs git, and reads a JSON document out of a
 * captured log. Not a node.
 *
 * <p>Every process goes through {@link Procs#run}, so each has a log under
 * {@code node-logs/} and a row in the node's envelope. {@code HOME} is
 * redirected into the sandbox {@code env.prepared} made for EVERY home a node
 * drives, and no home writes the developer's agent directories. Each home has
 * its OWN agent directories, though ({@link #applyHome}): the root home has
 * {@code env.prepared}'s, and a child home or the project-is-the-repo home has
 * the ones beside its store, which is the shape a per-checkout home really
 * has. They used to share {@code env.prepared}'s, and then the last home to
 * install re-pointed the one flat link all of them wrote (MRC-16, #493).
 */
final class MonoRepoSupport {

    /** The fixture repository's name, and the names of what it holds. */
    static final String REPO = "hello-mono-repo";
    static final String SKILL = "hello-mono-skill";
    static final String PLUGIN = "hello-mono-plugin";
    static final String CONTAINED = "hello-mono-contained";
    /** Holds a SKILL.md inside the fixture tree and is listed by no member pattern. */
    static final String UNLISTED_DIR = "fixtures/not-a-member";
    static final String UNLISTED_NAME = "not-a-member";
    /** A second mono-repo with a member named like {@link #SKILL}. */
    static final String TWIN = "hello-mono-twin";

    static final ObjectMapper JSON = new ObjectMapper();

    private MonoRepoSupport() {}

    static Path repoRoot() {
        return SmEnv.repoRoot();
    }

    /** {@code skill-manager <args>} against {@code home}. */
    static ProcessRecord sm(NodeContext ctx, String label, String home, String... args) {
        List<String> command = new ArrayList<>();
        command.add(SmEnv.cli().toString());
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        applyHome(ctx, pb, home);
        return Procs.run(ctx, label, pb);
    }

    /**
     * The environment of a CLI run against {@code home}.
     *
     * <p>The root home's agent directories are {@code env.prepared}'s. Any
     * other home's are the ones beside its store ({@code <checkout>/.claude},
     * {@code .codex}, {@code .gemini}), so two homes never project into one
     * agent directory: which unit holds a flat name is decided per home
     * ({@code UnitLocator.flatNameHolder} reads one store), and a node that
     * asserts it must not be reading a link another home wrote.
     */
    static ProcessBuilder applyHome(NodeContext ctx, ProcessBuilder pb, String home) {
        String rootHome = ctx.get("env.prepared", "home").orElse(null);
        Path store = Path.of(home).toAbsolutePath().normalize();
        boolean isRoot = rootHome == null
                || store.equals(Path.of(rootHome).toAbsolutePath().normalize());
        if (isRoot || store.getParent() == null) {
            SmEnv.apply(ctx, pb, home);
        } else {
            SmEnv.apply(pb, home, SmEnv.sandboxUnder(guardedAgentRoot(store)));
        }
        if (rootHome != null) SmEnv.alsoRedirectPosixHome(pb, rootHome);
        return pb;
    }

    /**
     * The directory a non-root home's agent directories are derived from: the
     * one that holds its store. Refused when that is the operator's home or a
     * directory above it (MRC-17, #496): a caller that passed
     * {@code ~/.skill-manager} would have had {@code CLAUDE_HOME=~} derived
     * for it, and the CLI would have projected into the operator's real
     * {@code ~/.claude}. {@code SmEnv.sandboxOf} never does that; neither does
     * this.
     */
    static Path guardedAgentRoot(Path store) {
        Path root = real(store.getParent());
        String userHome = System.getProperty("user.home");
        if (userHome != null && !userHome.isBlank()) {
            Path operator = real(Path.of(userHome));
            if (operator.startsWith(root)) {
                throw new IllegalStateException("refusing to run against " + store + ": its agent "
                        + "directories would be derived from " + root + ", which is the operator's "
                        + "home (" + operator + ") or a directory above it. Graph nodes drive "
                        + "scratch homes only");
            }
        }
        return store.getParent();
    }

    static ProcessRecord git(NodeContext ctx, String label, Path dir, String... args) {
        List<String> command = new ArrayList<>();
        command.add("git");
        command.addAll(List.of("-c", "user.email=fixture@skillmanager.local", "-c", "user.name=fixture"));
        command.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(dir.toFile());
        return Procs.run(ctx, label, pb);
    }

    static String log(NodeContext ctx, String label) {
        try {
            return Files.readString(Procs.logFile(ctx, label));
        } catch (IOException e) {
            return "";
        }
    }

    /**
     * The one JSON document a {@code --json} command printed, or null when the
     * log holds none. The log is stdout and stderr together, so the document
     * is looked for at each line that opens an object; a null return is a
     * failed read, and every caller asserts on it by name rather than reading
     * fields off an empty tree.
     */
    static JsonNode json(NodeContext ctx, String label) {
        String text = log(ctx, label);
        int at = 0;
        while (at < text.length()) {
            int lineEnd = text.indexOf('\n', at);
            if (lineEnd < 0) lineEnd = text.length();
            if (text.startsWith("{", at)) {
                try (JsonParser parser = JSON.getFactory().createParser(text.substring(at))) {
                    JsonNode node = JSON.readTree(parser);
                    if (node != null && node.isObject()) return node;
                } catch (IOException notJsonHere) {
                    // keep looking
                }
            }
            at = lineEnd + 1;
        }
        return null;
    }

    static JsonNode readJson(Path file) {
        try {
            return JSON.readTree(file.toFile());
        } catch (IOException e) {
            return null;
        }
    }

    /** The row of {@code rows} whose {@code name} is {@code name}, or a missing node. */
    static JsonNode byName(JsonNode rows, String name) {
        if (rows != null) {
            for (JsonNode row : rows) {
                if (name.equals(row.path("name").asText())) return row;
            }
        }
        return JSON.missingNode();
    }

    static int errorCount(JsonNode record) {
        if (record == null) return -1;
        JsonNode errors = record.path("errors");
        return errors.isArray() ? errors.size() : 0;
    }

    /** Every {@code .git} entry (directory or worktree file) at or below {@code dir}. */
    static List<Path> gitEntries(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.walk(dir)) {
            return s.filter(p -> p.getFileName() != null && ".git".equals(p.getFileName().toString())).toList();
        }
    }

    static List<String> children(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (Stream<Path> s = Files.list(dir)) {
            return s.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    static boolean isLinkedWorktree(Path checkout) {
        return Files.isRegularFile(checkout.resolve(".git"), LinkOption.NOFOLLOW_LINKS);
    }

    static Path real(Path p) {
        try {
            return p.toRealPath();
        } catch (IOException e) {
            return p.toAbsolutePath().normalize();
        }
    }

    static void copyTree(Path from, Path to) throws IOException {
        Files.walkFileTree(from, new SimpleFileVisitor<>() {
            @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs)
                    throws IOException {
                Files.createDirectories(to.resolve(from.relativize(dir).toString()));
                return FileVisitResult.CONTINUE;
            }

            @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs)
                    throws IOException {
                Files.copy(file, to.resolve(from.relativize(file).toString()),
                        StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }

    static void write(Path file, String text) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, text, StandardCharsets.UTF_8);
    }
}
