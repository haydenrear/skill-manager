///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES ../lib/SmEnv.java
//DEPS com.fasterxml.jackson.core:jackson-databind:2.20.2

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * A unit installed from a SUBDIRECTORY of a git repository keeps its git
 * identity (MRC-6, #469), end to end via the CLI:
 *
 * <ol>
 *   <li>Stamp a repository whose only unit lives two levels down
 *       ({@code units/nested/<name>}), and push it to a local bare remote.</li>
 *   <li>{@code install git+<bare>#:units/nested/<name>}: the coordinate's
 *       {@code #[ref]:<path>} fragment names the directory.</li>
 *   <li>The installed record says GIT, names the repository and the subpath,
 *       and carries no error (before this ticket: LOCAL_DIR, and
 *       NEEDS_GIT_MIGRATION on the first sync, #333).</li>
 *   <li>Upstream commits; {@code sync <name>} moves the record to that commit
 *       and the new file reaches the unit directory.</li>
 * </ol>
 *
 * <p>The unit directory itself is a plain copy of the subdirectory, with no
 * {@code .git}: the repository is kept beside the store, and that it is not
 * the unit directory is asserted too.
 */
public class SourceSubpathInstallSyncs {
    static final String ID = "source.subpath.install_syncs";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("source.sync.clears_stale_transitive_error")
            .tags("source-tracking", "sync", "install", "git", "subpath")
            .sideEffects("fs:tmp")
            .timeout("180s");

    private static final String SKILL_NAME = "subpath-fixture";
    private static final String SUBPATH = "units/nested/" + SKILL_NAME;

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String claudeHome = ctx.get("env.prepared", "claudeHome").orElse(null);
            String codexHome = ctx.get("env.prepared", "codexHome").orElse(null);
            String geminiHome = ctx.get("env.prepared", "geminiHome").orElse(null);
            if (home == null || claudeHome == null || codexHome == null || geminiHome == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }

            // 1. A repository with one unit two levels down, and a bare remote.
            Path work = Path.of(home).resolve("subpath-fixture-work");
            Path bare = Path.of(home).resolve("subpath-fixture-remote.git");
            if (Files.exists(work)) deleteRecursive(work);
            if (Files.exists(bare)) deleteRecursive(bare);
            Path unitSrc = work.resolve(SUBPATH);
            Files.createDirectories(unitSrc);
            Files.writeString(work.resolve("README.md"), "a repository holding a unit below its root\n");
            Files.writeString(unitSrc.resolve("SKILL.md"),
                    "---\n"
                            + "name: " + SKILL_NAME + "\n"
                            + "description: Subpath install fixture.\n"
                            + "version: 0.0.1\n"
                            + "---\n\n"
                            + "# " + SKILL_NAME + "\n");
            Files.writeString(unitSrc.resolve("skill-manager.toml"),
                    "skill_references = []\n"
                            + "[skill]\nname = \"" + SKILL_NAME + "\"\nversion = \"0.0.1\"\n");
            boolean bootstrapped = git(Path.of(home), "init", "--bare", "-b", "main", "--quiet", bare.toString()) == 0
                    && git(work, "init", "-b", "main", "--quiet") == 0
                    && commit(work, "initial") == 0
                    && git(work, "remote", "add", "origin", bare.toString()) == 0
                    && git(work, "push", "--quiet", "origin", "main") == 0;
            if (!bootstrapped) return NodeResult.fail(ID, "fixture git bootstrap failed");
            String first = gitOut(work, "rev-parse", "HEAD");

            // 2. Install it by repository and path.
            String coord = "git+" + bare + "#:" + SUBPATH;
            int installRc = skillManager(home, claudeHome, codexHome, geminiHome, "install", coord, "--yes");
            Path record = Path.of(home).resolve("installed").resolve(SKILL_NAME + ".json");
            if (installRc != 0 || !Files.isRegularFile(record)) {
                return NodeResult.fail(ID, "install rc=" + installRc + " record=" + Files.isRegularFile(record));
            }

            // 3. What the record says.
            ObjectMapper json = new ObjectMapper();
            JsonNode installed = json.readTree(record.toFile());
            String identity = bare.toString().substring(0, bare.toString().length() - ".git".length());
            boolean kindGit = "GIT".equals(installed.path("kind").asText());
            boolean namesRepository = identity.equals(installed.path("repository").asText());
            boolean namesSubpath = SUBPATH.equals(installed.path("subpath").asText());
            boolean originIsRepository = bare.toString().equals(installed.path("origin").asText());
            boolean atFirstCommit = first.equals(installed.path("gitHash").asText());
            boolean noErrorsAfterInstall = errorCount(installed) == 0;

            Path unitDir = Path.of(home).resolve("skills").resolve(SKILL_NAME);
            boolean unitAtItsRoot = Files.isRegularFile(unitDir.resolve("SKILL.md"))
                    && !Files.exists(unitDir.resolve("units"));
            boolean unitIsPlainDirectory = !Files.exists(unitDir.resolve(".git"));

            // 4. Upstream moves; sync must move the unit and its record.
            Files.writeString(unitSrc.resolve("notes.md"), "added upstream after install\n");
            if (commit(work, "add notes") != 0 || git(work, "push", "--quiet", "origin", "main") != 0) {
                return NodeResult.fail(ID, "could not publish the second commit");
            }
            String second = gitOut(work, "rev-parse", "HEAD");
            int syncRc = skillManager(home, claudeHome, codexHome, geminiHome, "sync", SKILL_NAME);
            JsonNode synced = json.readTree(record.toFile());
            boolean recordMoved = second.equals(synced.path("gitHash").asText()) && !second.equals(first);
            boolean contentMoved = Files.isRegularFile(unitDir.resolve("notes.md"));
            boolean stillGitWithSubpath = "GIT".equals(synced.path("kind").asText())
                    && SUBPATH.equals(synced.path("subpath").asText());
            boolean noErrorsAfterSync = errorCount(synced) == 0;

            boolean pass = kindGit && namesRepository && namesSubpath && originIsRepository && atFirstCommit
                    && noErrorsAfterInstall && unitAtItsRoot && unitIsPlainDirectory
                    && syncRc == 0 && recordMoved && contentMoved && stillGitWithSubpath && noErrorsAfterSync;
            NodeResult result = pass
                    ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "kind=" + installed.path("kind").asText()
                            + " repository=" + installed.path("repository").asText()
                            + " subpath=" + installed.path("subpath").asText()
                            + " origin=" + installed.path("origin").asText()
                            + " errorsAfterInstall=" + installed.path("errors")
                            + " syncRc=" + syncRc
                            + " gitHash=" + synced.path("gitHash").asText() + " want=" + second
                            + " errorsAfterSync=" + synced.path("errors"));
            return result
                    .assertion("record_kind_is_git", kindGit)
                    .assertion("record_names_repository", namesRepository)
                    .assertion("record_names_subpath", namesSubpath)
                    .assertion("record_origin_is_repository_not_fragment", originIsRepository)
                    .assertion("record_at_installed_commit", atFirstCommit)
                    .assertion("no_error_kind_after_install", noErrorsAfterInstall)
                    .assertion("unit_files_at_unit_root", unitAtItsRoot)
                    .assertion("unit_directory_has_no_git", unitIsPlainDirectory)
                    .assertion("sync_exits_zero", syncRc == 0)
                    .assertion("sync_moves_record_to_upstream_commit", recordMoved)
                    .assertion("sync_brings_upstream_file", contentMoved)
                    .assertion("still_git_with_subpath_after_sync", stillGitWithSubpath)
                    .assertion("no_error_kind_after_sync", noErrorsAfterSync);
        });
    }

    private static int errorCount(JsonNode record) {
        JsonNode errors = record.path("errors");
        return errors.isArray() ? errors.size() : 0;
    }

    private static int commit(Path dir, String message) throws IOException, InterruptedException {
        int addRc = git(dir, "add", "-A");
        if (addRc != 0) return addRc;
        return git(dir,
                "-c", "user.email=fixture@skillmanager.local",
                "-c", "user.name=fixture",
                "commit", "--quiet", "-m", message);
    }

    private static int skillManager(String home, String claudeHome, String codexHome,
                                    String geminiHome, String... args)
            throws IOException, InterruptedException {
        Path repoRoot = Path.of(System.getProperty("user.dir")).resolve("..").normalize();
        java.util.List<String> argv = new java.util.ArrayList<>();
        argv.add(repoRoot.resolve("skill-manager").toString());
        for (String a : args) argv.add(a);
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        SmEnv.apply(pb, home, repoRoot.toString(),
                SmEnv.sandbox(claudeHome, codexHome, geminiHome));
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) System.out.println(line);
        }
        return p.waitFor();
    }

    private static int git(Path dir, String... args) throws IOException, InterruptedException {
        java.util.List<String> argv = new java.util.ArrayList<>();
        argv.add("git");
        for (String a : args) argv.add(a);
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        pb.directory(dir.toFile());
        Process p = pb.start();
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) System.out.println(line);
        }
        return p.waitFor();
    }

    private static String gitOut(Path dir, String... args) throws IOException, InterruptedException {
        java.util.List<String> argv = new java.util.ArrayList<>();
        argv.add("git");
        for (String a : args) argv.add(a);
        ProcessBuilder pb = new ProcessBuilder(argv).redirectErrorStream(true);
        pb.directory(dir.toFile());
        Process p = pb.start();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        p.waitFor();
        return out;
    }

    private static void deleteRecursive(Path p) throws IOException {
        try (var s = Files.walk(p)) {
            s.sorted(java.util.Comparator.reverseOrder())
                    .forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} });
        }
    }
}
