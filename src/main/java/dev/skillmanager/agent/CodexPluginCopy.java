package dev.skillmanager.agent;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/**
 * MRC-59 (#573, step-2h review, owner Q3): Codex's copy of a plugin,
 * {@code $CODEX_HOME/plugins/cache/<marketplace>/<plugin>/<version>}.
 *
 * <p><b>Who makes it.</b> Codex itself: skill-manager's agent sync runs {@code codex plugin add
 * <plugin>@<marketplace>} ({@code HarnessPluginCli.Codex}), and Codex copies the plugin's directory
 * (the marketplace's {@code plugins/<plugin>}, a skill-manager checkout) into its cache. Measured
 * on codex-cli 0.177.4: the copy holds the source's {@code .git} (so it is a repository) but
 * <b>drops every symlink</b>, so {@code git status} there reports each tracked symlink deleted
 * (tla-spec-dev's three {@code test_graph} links: "3 uncommitted" in every ticket rehearsal). A
 * second {@code plugin add} re-copies the current source.
 *
 * <p><b>What this does.</b> After each {@code plugin add}, {@link #keepSymlinks} recreates in the
 * copy every symlink of the source that the copy lacks, with the same target text, so the copy
 * matches its source and {@code git status} there is clean. Nothing in the copy is deleted.
 *
 * <p><b>Staleness.</b> The copy is only as new as the last {@code plugin add}. A checkout moved
 * outside an agent sync (a {@code git checkout} in the home's plugin checkout) leaves it at the
 * old commit. {@link #stale} says so (HEAD differs, or a symlink is missing), and the Codex
 * driver's {@code refreshMarketplace}, which every agent sync runs, re-adds a stale copy.
 */
public final class CodexPluginCopy {

    private CodexPluginCopy() {}

    /** The copy Codex keeps of {@code plugin} from {@code marketplace}: its newest version directory. */
    public static Optional<Path> copyOf(Path codexHome, String marketplace, String plugin) {
        Path dir = codexHome.resolve("plugins").resolve("cache").resolve(marketplace).resolve(plugin);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try (var s = Files.list(dir)) {
            return s.filter(p -> Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS))
                    .max(Comparator.comparing(Path::toString));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    /** Every symlink under {@code source}, relative, outside {@code .git}; none followed. */
    static List<Path> symlinks(Path source) throws IOException {
        List<Path> out = new ArrayList<>();
        if (!Files.isDirectory(source)) return out;
        Files.walkFileTree(source, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                return dir.getFileName() != null && dir.getFileName().toString().equals(".git") && !dir.equals(source)
                        ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isSymbolicLink()) out.add(source.relativize(file));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        return out;
    }

    /**
     * Recreate in {@code copy} each symlink of {@code source} it lacks, with the same target.
     * Returns the relative paths restored. A path the copy holds as anything else is left alone.
     */
    public static List<Path> keepSymlinks(Path source, Path copy) throws IOException {
        List<Path> restored = new ArrayList<>();
        if (!Files.isDirectory(copy, LinkOption.NOFOLLOW_LINKS)) return restored;
        Path src = source.toRealPath();
        for (Path rel : symlinks(src)) {
            Path at = copy.resolve(rel.toString());
            if (Files.exists(at, LinkOption.NOFOLLOW_LINKS)) continue;
            Files.createDirectories(at.getParent());
            Files.createSymbolicLink(at, Files.readSymbolicLink(src.resolve(rel)));
            restored.add(rel);
        }
        return restored;
    }

    /**
     * Why the copy does not match its source, or empty when it does: its HEAD is not the source's,
     * or a source symlink is missing from it. An absent copy is not stale (nothing to refresh).
     */
    public static Optional<String> stale(Path source, Path copy) {
        if (!Files.isDirectory(copy, LinkOption.NOFOLLOW_LINKS) || !Files.isDirectory(source)) return Optional.empty();
        String want = head(source), have = head(copy);
        if (want != null && !want.equals(have)) {
            return Optional.of("Codex's copy " + copy + " is at " + (have == null ? "no commit" : have)
                    + ", its source " + source + " at " + want);
        }
        try {
            Path src = source.toRealPath();
            for (Path rel : symlinks(src)) {
                if (!Files.exists(copy.resolve(rel.toString()), LinkOption.NOFOLLOW_LINKS)) {
                    return Optional.of("Codex's copy " + copy + " lacks the symlink " + rel);
                }
            }
        } catch (IOException e) {
            return Optional.of("cannot compare Codex's copy " + copy + " with " + source + ": " + e.getMessage());
        }
        return Optional.empty();
    }

    /** {@code git rev-parse HEAD} in {@code dir}, read-only, or null. */
    static String head(Path dir) {
        if (!Files.exists(dir.resolve(".git"), LinkOption.NOFOLLOW_LINKS)) return null;
        try {
            ProcessBuilder pb = new ProcessBuilder("git", "-C", dir.toString(), "rev-parse", "-q", "--verify", "HEAD")
                    .redirectErrorStream(true);
            pb.environment().put("GIT_OPTIONAL_LOCKS", "0");
            pb.redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null")));
            Process p = pb.start();
            String out = new String(p.getInputStream().readAllBytes()).strip();
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return null;
            }
            return p.exitValue() == 0 && !out.isEmpty() ? out : null;
        } catch (IOException e) {
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return null;
        }
    }
}
