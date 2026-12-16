package dev.skillmanager._lib.test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-22 (#507): <b>no tracked symlink may point at an absolute path or
 * resolve outside the repository.</b>
 *
 * <p>An eval harness once committed its scratch home: five symlinks into the
 * operator's real home directory (caches, config, keychains) and a copied
 * docker config. Anything that walks the tree and follows links (a reviewer,
 * a copy, a recursive delete) then reached the operator's own files. A
 * relative link that climbs out of the checkout does the same on every other
 * machine.
 *
 * <p>Reads the index ({@code git ls-files -s}, mode {@code 120000}) and each
 * link's target from its blob, so it never follows a link to judge it. Links
 * into the gitignored project home ({@code test_graph/sdk -> ../.skill-manager/...})
 * stay inside the repository and pass.
 */
public final class TrackedSymlinksStayInsideTest {

    public static int run() throws Exception {
        return Tests.suite("TrackedSymlinksStayInsideTest")

                .test("the rule itself: absolute and climbing targets are refused, inside targets are not", () -> {
                    Path repo = Path.of("/r");
                    assertTrue(escapes(repo, "a/link", "/home/someone/.cache") != null, "an absolute target");
                    assertTrue(escapes(repo, "a/link", "../../outside") != null, "a target that climbs out");
                    assertTrue(escapes(repo, "a/b/link", "../../../x") != null, "climbing out from deeper");
                    assertEquals(null, escapes(repo, "test_graph/sdk", "../.skill-manager/plugins/x"),
                            "a link into the project home stays inside");
                    assertEquals(null, escapes(repo, "a/link", "b/c"), "a link beside itself");
                })

                .test("no tracked symlink has an absolute target or resolves outside the repository", () -> {
                    Path repo = repoRoot();
                    if (repo == null) {
                        System.out.println("  (not a git checkout: nothing tracked to read)");
                        return;
                    }
                    String index = git(repo, "ls-files", "-s", "-z");
                    List<String> offenders = new ArrayList<>();
                    int links = 0;
                    for (String record : index.split("\0")) {
                        if (!record.startsWith("120000 ")) continue;
                        links++;
                        int tab = record.indexOf('\t');
                        String[] head = record.substring(0, tab).split(" ");
                        String path = record.substring(tab + 1);
                        String target = git(repo, "cat-file", "-p", head[1]).strip();
                        String why = escapes(repo, path, target);
                        if (why != null) offenders.add(path + " -> " + target + " (" + why + ")");
                    }
                    assertTrue(links > 0, "the walk must reach the tracked links (test_graph/sdk is one)");
                    assertEquals(List.of(), offenders, "tracked symlinks that leave the repository");
                })

                .test("nothing is tracked inside an eval harness's scratch home (.evalhome*/)", () -> {
                    Path repo = repoRoot();
                    if (repo == null) return;
                    List<String> tracked = new ArrayList<>();
                    for (String path : git(repo, "ls-files", "-z").split("\0")) {
                        if (path.matches("(.*/)?\\.evalhome[^/]*/.*")) tracked.add(path);
                    }
                    assertEquals(List.of(), tracked, "files tracked in a scratch home (a copied config, a link out)");
                })
                .runAll();
    }

    /** Why the link at {@code path} (repo-relative) with {@code target} leaves {@code repo}, or null. */
    static String escapes(Path repo, String path, String target) {
        if (target.startsWith("/") || target.matches("^[A-Za-z]:[\\\\/].*") || target.startsWith("~")) {
            return "absolute target";
        }
        Path at = repo.resolve(path).getParent();
        Path resolved = (at == null ? repo : at).resolve(target).normalize();
        return resolved.startsWith(repo.normalize()) ? null : "resolves outside the repository";
    }

    private static Path repoRoot() {
        try {
            String top = git(Path.of("").toAbsolutePath(), "rev-parse", "--show-toplevel").strip();
            return top.isEmpty() ? null : Path.of(top);
        } catch (IOException notACheckout) {
            return null;
        }
    }

    private static String git(Path dir, String... args) throws IOException {
        List<String> argv = new ArrayList<>(List.of("git"));
        argv.addAll(List.of(args));
        Process p = new ProcessBuilder(argv).directory(dir.toFile()).redirectErrorStream(false).start();
        String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            if (p.waitFor() != 0) throw new IOException("git " + String.join(" ", args) + " failed");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        return out;
    }
}
