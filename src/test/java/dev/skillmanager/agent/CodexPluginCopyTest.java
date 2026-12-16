package dev.skillmanager.agent;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.project.HarnessPluginCli;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-59 (#573, step-2h review §3 "the .codex cache", owner Q3): Codex's copy of a plugin is
 * clean and current.
 *
 * <p>The fake {@code codex} below does what codex-cli 0.177.4 was measured to do for {@code plugin
 * add <p>@<mp>} (evidence: {@code results/epic-monorepo-cache/tickets/MRC-59/codex-copy.txt}):
 * it copies the marketplace's {@code plugins/<p>} into {@code $CODEX_HOME/plugins/cache/<mp>/<p>/
 * <version>}, {@code .git} included, every symlink dropped, and a second add re-copies. Scratch
 * homes and a scratch {@code CODEX_HOME} only; no real {@code codex} is run.
 */
public final class CodexPluginCopyTest {

    public static int run() throws Exception {
        return Tests.suite("CodexPluginCopyTest")

                .test("the copy Codex makes keeps the source's symlinks, so git status there is clean", () -> {
                    scratch((s) -> {
                        // What codex alone leaves: three symlinks reported deleted (the review's "3 uncommitted").
                        s.fakeAdd();
                        Path copy = s.copy();
                        assertEquals(3, status(copy).size(), "codex alone drops the symlinks: " + status(copy));

                        HarnessPluginCli.Result r = s.driver().reinstallPlugin("p", "mp");
                        assertTrue(r.ok(), "add: " + r);
                        assertEquals(List.of(), status(copy), "clean after skill-manager's add");
                        assertTrue(Files.isSymbolicLink(copy.resolve("skills/t/sdk")), "a symlink, as in the source");
                        assertEquals(Files.readSymbolicLink(s.source.resolve("skills/t/sdk")),
                                Files.readSymbolicLink(copy.resolve("skills/t/sdk")), "the same target text");
                        assertContains(r.stdout(), "restored 3 symlink(s)", "said");
                    });
                })

                .test("a copy left at an old commit is re-added by the next agent sync (refreshMarketplace)", () -> {
                    scratch((s) -> {
                        s.driver().reinstallPlugin("p", "mp");
                        Files.writeString(s.source.resolve("NEW.md"), "new\n");
                        git(s.source, "add", "NEW.md");
                        git(s.source, "commit", "-qm", "moved outside a sync");
                        Path copy = s.copy();
                        assertTrue(CodexPluginCopy.stale(s.marketplace.resolve("plugins/p"), copy).isPresent(), "stale");

                        HarnessPluginCli.Result r = s.driver().refreshMarketplace(s.marketplace, "mp");

                        assertTrue(r.ok(), "refresh: " + r);
                        assertContains(r.stdout(), "refreshed p@mp", "said");
                        assertEquals(CodexPluginCopy.head(s.source), CodexPluginCopy.head(copy), "current");
                        assertEquals(List.of(), status(copy), "and clean");
                    });
                })

                .test("control: a current copy is not re-added", () -> {
                    scratch((s) -> {
                        s.driver().reinstallPlugin("p", "mp");
                        int before = s.adds.size();
                        HarnessPluginCli.Result r = s.driver().refreshMarketplace(s.marketplace, "mp");
                        assertTrue(r.ok(), "refresh: " + r);
                        assertEquals(before, s.adds.size(), "no add: " + s.adds);
                        assertTrue(CodexPluginCopy.stale(s.marketplace.resolve("plugins/p"), s.copy()).isEmpty(), "current");
                    });
                })
                .runAll();
    }

    /** A plugin checkout with three tracked symlinks, a marketplace listing it, a scratch CODEX_HOME. */
    static final class Scratch {
        final Path root, source, marketplace, codexHome, config;
        final List<List<String>> adds = new ArrayList<>();

        Scratch(Path root) throws Exception {
            this.root = root;
            source = Files.createDirectories(root.resolve("home/plugins/p"));
            git(source, "init", "-q", "-b", "main");
            Files.createDirectories(source.resolve("skills/t/real"));
            Files.writeString(source.resolve("skills/t/real/f"), "f\n");
            Files.createDirectories(source.resolve(".claude-plugin"));
            Files.writeString(source.resolve(".claude-plugin/plugin.json"), "{\"name\":\"p\",\"version\":\"0.1.0\"}\n");
            for (String l : List.of("sdk", "build-logic", "standard-nodes")) {
                Files.createSymbolicLink(source.resolve("skills/t/" + l), Path.of("real"));
            }
            git(source, "add", "-A");
            git(source, "commit", "-qm", "a");
            marketplace = Files.createDirectories(root.resolve("home/plugin-marketplace/plugins")).getParent();
            Files.createSymbolicLink(marketplace.resolve("plugins/p"), Path.of("../../plugins/p"));
            codexHome = Files.createDirectories(root.resolve("agent-root/.codex"));
            config = codexHome.resolve("config.toml");
            Files.writeString(config, "[marketplaces.mp]\nsource_type = \"local\"\nsource = \"" + marketplace + "\"\n");
        }

        HarnessPluginCli.Codex driver() {
            return new HarnessPluginCli.Codex((cmd, env) -> {
                if (cmd.size() >= 4 && cmd.get(1).equals("plugin") && cmd.get(2).equals("add")) {
                    adds.add(cmd);
                    fakeAdd();
                    return new HarnessPluginCli.Result(0, "Added plugin `p` from marketplace `mp`.", "");
                }
                return new HarnessPluginCli.Result(0, "", "");
            }, config);
        }

        /** codex-cli's `plugin add`, as measured: a fresh copy, symlinks dropped. */
        void fakeAdd() {
            try {
                Path dest = codexHome.resolve("plugins/cache/mp/p/0.1.0");
                if (Files.exists(dest)) deleteTree(dest);
                Path src = marketplace.resolve("plugins/p").toRealPath();
                Files.walkFileTree(src, new SimpleFileVisitor<>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes a) throws IOException {
                        Files.createDirectories(dest.resolve(src.relativize(d).toString()));
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path f, BasicFileAttributes a) throws IOException {
                        if (!a.isSymbolicLink()) {
                            Files.copy(f, dest.resolve(src.relativize(f).toString()), StandardCopyOption.COPY_ATTRIBUTES,
                                    LinkOption.NOFOLLOW_LINKS);
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }

        Path copy() { return codexHome.resolve("plugins/cache/mp/p/0.1.0"); }
    }

    @FunctionalInterface
    interface Body { void run(Scratch s) throws Exception; }

    private static void scratch(Body body) throws Exception {
        Path root = Files.createTempDirectory("sm-mrc59-codex-").toRealPath();
        try {
            body.run(new Scratch(root));
        } finally {
            deleteTree(root);
        }
    }

    static void deleteTree(Path p) throws IOException {
        try (Stream<Path> walk = Files.walk(p)) {
            for (Path x : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(x);
        }
    }

    static List<String> status(Path dir) throws Exception {
        return git(dir, "status", "--porcelain");
    }

    static List<String> git(Path cwd, String... args) throws Exception {
        List<String> cmd = new ArrayList<>(List.of("git", "-c", "user.name=t", "-c", "user.email=t@t"));
        cmd.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(cwd.toFile()).redirectErrorStream(true);
        pb.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        pb.environment().put("GIT_CONFIG_GLOBAL", "/dev/null");
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes());
        if (p.waitFor() != 0) throw new AssertionError("git " + String.join(" ", args) + ": " + out);
        return out.lines().filter(l -> !l.isBlank()).toList();
    }
}
