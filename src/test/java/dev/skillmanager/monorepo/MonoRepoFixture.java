package dev.skillmanager.monorepo;

import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A small mono-repo on disk for the MRC-10 suites: one skill, one plugin with
 * a contained skill, a built-source directory, and a directory that holds a
 * unit manifest and is listed by nothing.
 */
final class MonoRepoFixture {

    private MonoRepoFixture() {}

    static final String MANIFEST = """
            [repo]
            name = "%s"
            version = "1.2.3"
            description = "fixture"
            members = ["skills/*", "plugins/*"]

            [[source]]
            path = "cli"
            language = "python"

            [build]
            runner = "moon"
            version = "2.6.8"

            [agent]
            status = ["later"]
            """;

    static final String WORKSPACE = """
            projects:
              cli: 'cli'
            experiments:
              casOutputsCache: true
            cache:
              unstable_sharedWorktreeCache: true
            """;

    /** Write the fixture tree into {@code dir}, as mono-repo {@code name}. */
    static Path write(Path dir, String name) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("skill-manager-repo.toml"), MANIFEST.formatted(name));
        Files.createDirectories(dir.resolve("cli"));
        Files.writeString(dir.resolve("cli/main.py"), "print('hi')\n");
        // MRC-13: [build] names moon, so the repository is a moon workspace.
        Files.createDirectories(dir.resolve(".moon"));
        Files.writeString(dir.resolve(".moon/workspace.yml"), WORKSPACE);
        Files.writeString(dir.resolve(".gitignore"), ".moon/cache/\n");
        Files.writeString(dir.resolve("skills-README.md"), "not a unit\n");
        skill(dir.resolve("skills/alpha"), "alpha");
        Files.createDirectories(dir.resolve("skills/notes"));
        Files.writeString(dir.resolve("skills/notes/README.md"), "a directory with no unit manifest\n");
        plugin(dir.resolve("plugins/beta"), "beta", "inner");
        // Holds a unit manifest; no member pattern lists it.
        skill(dir.resolve("fixtures/gamma"), "gamma");
        return dir;
    }

    static void skill(Path dir, String name) throws IOException {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve("SKILL.md"), """
                ---
                name: %s
                description: fixture skill %s
                ---

                # %s
                """.formatted(name, name, name));
        Files.writeString(dir.resolve("skill-manager.toml"), """
                skill_references = []

                [skill]
                name = "%s"
                version = "0.0.1"
                """.formatted(name));
    }

    static void plugin(Path dir, String name, String contained) throws IOException {
        Files.createDirectories(dir.resolve(".claude-plugin"));
        Files.writeString(dir.resolve(".claude-plugin/plugin.json"), """
                {"name": "%s", "version": "0.0.1", "description": "fixture plugin"}
                """.formatted(name));
        Files.writeString(dir.resolve("skill-manager-plugin.toml"), """
                [plugin]
                name = "%s"
                version = "0.0.1"
                description = "fixture plugin"
                """.formatted(name));
        skill(dir.resolve("skills").resolve(contained), contained);
    }

    /** Commit everything in {@code dir} as one commit on {@code main}. */
    static Path commit(Path dir) throws IOException {
        if (!Files.exists(dir.resolve(".git"))) git(dir, "init", "-q", "-b", "main");
        git(dir, "add", "-A");
        git(dir, "-c", "user.email=fixture@example.com", "-c", "user.name=fixture",
                "commit", "-q", "--allow-empty", "-m", "fixture");
        return dir;
    }

    /** A bare clone of {@code work}: the "remote" an install names. */
    static Path bare(Path work, Path bare) throws IOException {
        git(work.getParent(), "clone", "-q", "--bare", work.toString(), bare.toString());
        return bare;
    }

    static String head(Path dir) throws IOException {
        return git(dir, "rev-parse", "HEAD").strip();
    }

    static String git(Path dir, String... args) throws IOException {
        List<String> argv = new ArrayList<>();
        argv.add("git");
        argv.addAll(List.of(args));
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true).directory(dir.toFile());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (p.waitFor() != 0) throw new IOException("git " + String.join(" ", args) + ": " + out);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        return out;
    }

    /** A home with nothing installed and no parent. */
    static SkillStore home(Path root) throws IOException {
        SkillStore store = new SkillStore(root);
        store.init();
        return store;
    }
}
