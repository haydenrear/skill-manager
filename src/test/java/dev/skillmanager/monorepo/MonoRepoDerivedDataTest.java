package dev.skillmanager.monorepo;

import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.commands.SyncCommand;
import dev.skillmanager.effects.MonoRepoInstaller;
import dev.skillmanager.effects.MonoRepoRemover;
import dev.skillmanager.project.MonoRepoPublisher;
import dev.skillmanager.project.PullRequestOpener;
import dev.skillmanager.project.UnitPublisher;
import dev.skillmanager.repo.MonoRepoDataGenerator;
import dev.skillmanager.repo.RepoAgent;
import dev.skillmanager.store.HomeCloner;
import dev.skillmanager.store.HomeProvenance;
import dev.skillmanager.store.MonoRepoCustody;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.MonoRepos.Holding;
import dev.skillmanager.store.ProvisionHomeCheckout;
import dev.skillmanager.store.SkillStore;
import org.tomlj.Toml;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-14 (#477): the per-repository derived data and the {@code [agent]}
 * table. {@code MonoRepoInternal}'s {@code DerivedDataIsNeverStale}: the file
 * is rewritten in the step that moves the checkout, whichever step that is,
 * and goes when the repository does.
 */
public final class MonoRepoDerivedDataTest {

    private static final String REPO = "acme";

    public static int run() throws Exception {
        return Tests.suite("MonoRepoDerivedDataTest")

                .test("install writes one file per mono-repo, in the home and outside the checkout; its content is repo show's", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path file = MonoRepoDataGenerator.file(f.root, REPO);
                        assertEquals(f.root.root().resolve("cache/mono-repos/acme.json"), file, "the documented path");
                        assertTrue(Files.isRegularFile(file), "written by the install");
                        assertFalse(file.startsWith(MonoRepos.homeCheckout(f.root, REPO)), "not inside the checkout");
                        assertEquals(List.of(REPO), MonoRepos.names(f.root), "and not mistaken for a mono-repo");

                        Map<String, Object> doc = MonoRepoDataGenerator.read(f.root, REPO);
                        Map<String, Object> shown = RepoCommand.describe(f.root, REPO);
                        assertEquals(without(shown, "derived"), without(doc, "derived"),
                                "the file is the repo show --json document");
                        assertEquals(List.of("acme/alpha", "acme/beta"), memberNames(doc), "it names every member");
                        Map<String, Object> beta = members(doc).get(1);
                        assertEquals("plugin", beta.get("kind"), "with its kind");
                        assertEquals("plugins/beta", beta.get("path"), "its path");
                        assertEquals(true, beta.get("holds_flat_name"), "whether it holds its flat name");
                        assertContains(String.valueOf(beta.get("skills")), "acme/beta:inner", "and its contained skills");
                        assertContains(String.valueOf(doc.get("source_roots")), "cli", "the source roots");

                        Map<String, Object> header = map(doc.get("derived"));
                        assertEquals(MonoRepoDataGenerator.KIND, header.get("kind"), "it says what it is");
                        assertEquals(f.head, header.get("commit"), "and the commit it was generated at");
                        assertEquals(file.toString(), header.get("path"), "and where it is");
                        assertTrue(header.get("generated_at") != null, "and when");

                        Map<String, Object> derived = map(shown.get("derived"));
                        assertEquals(true, derived.get("current"), "repo show reports it current");
                        assertEquals(f.head, derived.get("commit"), "at the checkout's commit");
                        assertEquals(file.toString(), derived.get("path"), "and names the file");
                        assertEquals(List.of(), shown.get("problems"), "with no problem");
                    }
                })

                .test("sync <repo> that adds and removes a member rewrites the file in the same command", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        String upstream = f.upstream(work -> {
                            MonoRepoFixture.skill(work.resolve("skills/delta"), "delta");
                            MonoRepoFixture.git(work, "rm", "-r", "-q", "plugins/beta");
                        });
                        assertEquals(0, sync(f.root, REPO, "--skip-mcp").rc, "synced");
                        // No window: nothing ran between the sync and this read.
                        Map<String, Object> doc = MonoRepoDataGenerator.read(f.root, REPO);
                        assertEquals(List.of("acme/alpha", "acme/delta"), memberNames(doc),
                                "the file names the members of the new commit");
                        assertEquals(upstream, map(doc.get("derived")).get("commit"), "and that commit");
                        Map<String, Object> shown = RepoCommand.describe(f.root, REPO);
                        assertEquals(true, map(shown.get("derived")).get("current"), "current immediately");
                        assertEquals(without(shown, "derived"), without(doc, "derived"), "and equal to repo show");
                    }
                })

                .test("a pin (sync <repo> --to) rewrites it at the pinned commit", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        f.upstream(work -> MonoRepoFixture.skill(work.resolve("skills/delta"), "delta"));
                        assertEquals(0, sync(f.root, REPO, "--skip-mcp").rc, "at upstream");
                        assertEquals(3, memberNames(MonoRepoDataGenerator.read(f.root, REPO)).size(), "three members");

                        assertEquals(0, sync(f.root, REPO, "--skip-mcp", "--to", f.head).rc, "pinned");
                        Map<String, Object> doc = MonoRepoDataGenerator.read(f.root, REPO);
                        assertEquals(f.head, map(doc.get("derived")).get("commit"), "the file is at the pin");
                        assertEquals(List.of("acme/alpha", "acme/beta"), memberNames(doc), "with the pinned members");
                        assertEquals(true, map(RepoCommand.describe(f.root, REPO).get("derived")).get("current"), "current");
                    }
                })

                .test("provisioning a child home, a publish from it and the home sync merge each rewrite the file of the home that moved", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-1");
                        Map<String, Object> first = MonoRepoDataGenerator.read(child, REPO);
                        assertTrue(first != null, "provisioning the child's checkout wrote the child's file");
                        assertEquals(child.root().toString(), first.get("home"), "about the child home");
                        assertEquals("worktree", first.get("holding"), "what it holds");
                        assertEquals(MonoRepos.homeCheckout(child, REPO).toString(),
                                map(first.get("checkout")).get("path"), "and the child's checkout");
                        assertEquals(f.root.root().toString(), MonoRepoDataGenerator.read(f.root, REPO).get("home"),
                                "the parent's file is still the parent's");

                        Path checkout = MonoRepos.homeCheckout(child, REPO);
                        Files.writeString(checkout.resolve("skills/alpha/SKILL.md"), "alpha edited\n");
                        UnitPublisher.Result done = quiet(() -> new MonoRepoPublisher(child, PullRequestOpener.none())
                                .publish(REPO, new UnitPublisher.Options("T-1", null, null, null, false, false, null),
                                        "T-1", List.of()));
                        assertTrue(done.ok(), "published: " + done.detail());
                        assertEquals(done.commit(), map(MonoRepoDataGenerator.read(child, REPO).get("derived")).get("commit"),
                                "the publish rewrote the child's file at the new commit");
                        assertEquals(true, map(RepoCommand.describe(child, REPO).get("derived")).get("current"), "current");
                        assertEquals(f.head, map(MonoRepoDataGenerator.read(f.root, REPO).get("derived")).get("commit"),
                                "the parent did not move, and neither did its file");

                        List<MonoRepoCustody.RepoSync> merged = MonoRepoCustody.syncToParent(child, f.root, false);
                        assertEquals(MonoRepoCustody.SyncStatus.MERGED, merged.get(0).status(), merged.get(0).detail());
                        assertEquals(done.commit(), map(MonoRepoDataGenerator.read(f.root, REPO).get("derived")).get("commit"),
                                "the merge rewrote the parent's file");
                        assertEquals(true, map(RepoCommand.describe(f.root, REPO).get("derived")).get("current"),
                                "and it is current");
                    }
                })

                .test("home clone: the copy's file names the parent's clone on purpose and the copy verifies; a file about another home does not", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("cloned").resolve(".skill-manager");
                        HomeCloner.Report report = quiet(() ->
                                HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        SkillStore copy = new SkillStore(dest);
                        Map<String, Object> doc = MonoRepoDataGenerator.read(copy, REPO);
                        assertTrue(doc != null, "the clone wrote the copy's own file");
                        assertEquals("worktree", doc.get("holding"), "about a worktree");
                        assertContains(String.valueOf(map(doc.get("checkout")).get("object_store")),
                                f.root.root().toString(), "which reads the parent's clone, and says so");
                        assertEquals(List.of(), report.leaks(), "the clone's own verification finds no leak");
                        HomeCloner.Verification later = HomeCloner.verify(f.root.root(), dest, false);
                        assertEquals(List.of(), later.leaks(), "nor does home verify against the source");
                        assertContains(String.join("\n", later.declaredLinks()), "cache/mono-repos/" + REPO + ".json",
                                "the file is listed with the declared links, not hidden");
                        assertEquals(java.util.Optional.empty(),
                                MonoRepoDataGenerator.declaredParentReference(f.root, "cache/mono-repos/" + REPO + ".json"),
                                "a primary clone's file has no parent to name");

                        // The parent's file, copied over the copy's: it describes another home.
                        Files.copy(MonoRepoDataGenerator.file(f.root, REPO), MonoRepoDataGenerator.file(copy, REPO),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                        HomeCloner.Verification foreign = HomeCloner.verify(f.root.root(), dest, false);
                        assertTrue(foreign.leaks().stream().anyMatch(l -> l.toString().contains("cache/mono-repos/")),
                                "a file about another home is a leak: " + foreign.leaks());
                    }
                })

                // MRC-21 (#504), MAN-6. The source root was matched as a string prefix,
                // so a destination named <source>-x "named the source home" in every
                // file that named the copy itself.
                .test("MAN-6: a clone into a directory whose name extends the source home's name verifies", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.root.root().resolveSibling(f.root.root().getFileName() + "-x");
                        HomeCloner.Report report = quiet(() ->
                                HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        assertEquals(List.of(), report.leaks(), "the clone's own verification finds no leak");
                        assertEquals(List.of(), HomeCloner.verify(f.root.root(), dest, false).leaks(),
                                "nor does home verify against the source");
                        // The rule still bites: a real mention of the source home is a leak.
                        Path file = MonoRepoDataGenerator.file(new SkillStore(dest), REPO);
                        Files.writeString(file, Files.readString(file).replaceFirst("\\{",
                                java.util.regex.Matcher.quoteReplacement("{\n  \"mrc21_extra\" : \""
                                        + f.root.root().resolve("skills/alpha") + "\",")));
                        assertTrue(HomeCloner.verify(f.root.root(), dest, false).leaks().stream()
                                        .anyMatch(l -> l.path().equals("cache/mono-repos/" + REPO + ".json")),
                                "a mention of the source home itself is still a leak");

                        // R1 (review of #505): a sentence that ends with the source home's path
                        // still names it; a longer name that starts with it does not.
                        String generated = Files.readString(file).replaceFirst("\\{\n  \"mrc21_extra\" : \"[^\"]*\",", "{");
                        Files.writeString(file, generated.replaceFirst("\\{",
                                java.util.regex.Matcher.quoteReplacement("{\n  \"mrc21_note\" : \"made from "
                                        + f.root.root() + ". then\",")));
                        assertTrue(HomeCloner.verify(f.root.root(), dest, false).leaks().stream()
                                        .anyMatch(l -> l.path().equals("cache/mono-repos/" + REPO + ".json")),
                                "R1: the source home's path at the end of a sentence is a leak");
                        Files.writeString(file, generated.replaceFirst("\\{",
                                java.util.regex.Matcher.quoteReplacement("{\n  \"mrc21_note\" : \""
                                        + f.root.root() + ".bak\",")));
                        assertEquals(List.of(), HomeCloner.verify(f.root.root(), dest, false).leaks(),
                                "R1: <source>.bak is another directory, not a leak");
                    }
                })

                // pr-492 #1.
                .test("MRC-17: home verify excuses only the mention of the parent's clone; any other mention of the parent home in the file is a leak", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path dest = f.tmp.resolve("cloned").resolve(".skill-manager");
                        quiet(() -> HomeCloner.cloneHome(f.root.root(), dest, HomeCloner.Options.defaults()));
                        SkillStore copy = new SkillStore(dest);
                        Path file = MonoRepoDataGenerator.file(copy, REPO);
                        String legitimate = Files.readString(file);
                        assertEquals(List.of(), HomeCloner.verify(f.root.root(), dest, false).leaks(),
                                "precondition: the file as generated verifies");

                        // The same file, about this home, with one more field that names the parent home.
                        Files.writeString(file, legitimate.replaceFirst("\\{",
                                java.util.regex.Matcher.quoteReplacement("{\n  \"mrc17_extra\" : \""
                                        + f.root.root().resolve("skills/alpha") + "\",")));
                        assertTrue(MonoRepoDataGenerator.declaredParentReference(copy, "cache/mono-repos/" + REPO + ".json")
                                        .isPresent(),
                                "precondition: it is still this home's derived file of a worktree");
                        HomeCloner.Verification extra = HomeCloner.verify(f.root.root(), dest, false);
                        HomeCloner.Leak leak = extra.leaks().stream()
                                .filter(l -> l.path().equals("cache/mono-repos/" + REPO + ".json")).findFirst().orElse(null);
                        assertTrue(leak != null, "a field that names the parent home outside its clone of the "
                                + "repository is a leak: " + extra.leaks());
                        assertContains(leak.detail(), "skills/alpha", "and the leak names the mention");
                        assertFalse(String.join("\n", extra.declaredLinks()).contains("cache/mono-repos/"),
                                "and the file is not listed as a declared link");

                        // A repository of a similar name in the parent is not the declared clone either.
                        Files.writeString(file, legitimate.replaceFirst("\\{",
                                java.util.regex.Matcher.quoteReplacement("{\n  \"mrc17_extra\" : \""
                                        + MonoRepos.homeCheckout(f.root, REPO) + "-other\",")));
                        assertTrue(HomeCloner.verify(f.root.root(), dest, false).leaks().stream()
                                        .anyMatch(l -> l.path().equals("cache/mono-repos/" + REPO + ".json")),
                                "nor is the parent's clone of another repository");

                        Files.writeString(file, legitimate);
                        assertEquals(List.of(), HomeCloner.verify(f.root.root(), dest, false).leaks(),
                                "and the generated file verifies again");
                    }
                })

                .test("provisioning the runner is a change the file is compared on", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Map<String, Object> doc = new LinkedHashMap<>(MonoRepoDataGenerator.read(f.root, REPO));
                        Map<String, Object> build = new LinkedHashMap<>(map(doc.get("build")));
                        build.put("provisioned", !Boolean.TRUE.equals(build.get("provisioned")));
                        doc.put("build", build);
                        Files.writeString(MonoRepoDataGenerator.file(f.root, REPO),
                                new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(doc));
                        Map<String, Object> derived = map(RepoCommand.describe(f.root, REPO).get("derived"));
                        assertEquals(false, derived.get("current"), "not current");
                        assertContains(String.valueOf(derived.get("reason")), "provisioned", "and the reason says why");
                    }
                })

                .test("the file goes when the repository leaves the home", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        SkillStore child = f.worktreeHome(f.root, "ticket-2");
                        assertTrue(Files.isRegularFile(MonoRepoDataGenerator.file(child, REPO)), "there");
                        MonoRepoRemover.Outcome released = quiet(() -> MonoRepoRemover.remove(child, null, REPO, false));
                        assertEquals(0, released.exitCode(), released.detail());
                        assertFalse(Files.exists(MonoRepoDataGenerator.file(child, REPO)), "removed with the records");
                        assertTrue(Files.isRegularFile(MonoRepoDataGenerator.file(f.root, REPO)), "the parent's stays");

                        MonoRepos.forget(f.root, REPO);
                        assertFalse(Files.exists(MonoRepoDataGenerator.file(f.root, REPO)), "forget drops it");
                    }
                })

                .test("a failure to write does not fail the move; repo show says so and repo derive rewrites it", () -> {
                    try (Fixture f = Fixture.create()) {
                        // A regular file where the directory goes: the write cannot succeed.
                        Path blocker = MonoRepoDataGenerator.dir(f.root);
                        Files.createDirectories(blocker.getParent());
                        Files.writeString(blocker, "in the way\n");

                        MonoRepoInstaller.Outcome outcome = f.install(f.root, "git+file://" + f.bare);
                        assertTrue(MonoRepos.isInstalled(f.root, REPO), "the install succeeded: " + outcome);
                        assertEquals(2, MonoRepos.memberRecords(f.root, REPO).size(), "with its member records");

                        Map<String, Object> shown = RepoCommand.describe(f.root, REPO);
                        Map<String, Object> derived = map(shown.get("derived"));
                        assertEquals(false, derived.get("current"), "repo show reports the file is not current");
                        assertEquals(false, derived.get("exists"), "because it is not there");
                        String problems = String.valueOf(shown.get("problems"));
                        assertContains(problems, "derived data", "it is a problem");
                        assertContains(problems, "skill-manager repo derive acme --home " + f.root.root(),
                                "that names the command that fixes it");

                        Captured check = capture(new RepoCommand.DeriveCmd(f.root, REPO).check(true));
                        assertEquals(1, check.rc, "repo derive --check exits 1");
                        Captured stuck = capture(new RepoCommand.DeriveCmd(f.root, REPO));
                        assertEquals(1, stuck.rc, "and repo derive itself fails while the path is blocked");

                        Files.delete(blocker);
                        assertEquals(0, capture(new RepoCommand.DeriveCmd(f.root, REPO)).rc, "repo derive writes it");
                        assertEquals(0, capture(new RepoCommand.DeriveCmd(f.root, REPO).check(true)).rc, "--check agrees");
                        Map<String, Object> after = RepoCommand.describe(f.root, REPO);
                        assertEquals(true, map(after.get("derived")).get("current"), "current now");
                        assertEquals(List.of(), after.get("problems"), "and the problem is gone");
                    }
                })

                .test("a move skill-manager did not make is reported stale: a commit made with git, a manifest edited in place", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.install(f.root, "git+file://" + f.bare);
                        Path checkout = MonoRepos.homeCheckout(f.root, REPO);
                        Path manifest = checkout.resolve("skill-manager-repo.toml");
                        String original = Files.readString(manifest);
                        Files.writeString(manifest, original + "\n# edited\n");
                        Map<String, Object> edited = map(RepoCommand.describe(f.root, REPO).get("derived"));
                        assertEquals(false, edited.get("current"), "an edited manifest is not what the file describes");
                        assertContains(String.valueOf(edited.get("reason")), "manifest", "and the reason says so");
                        Files.writeString(manifest, original);
                        assertEquals(true, map(RepoCommand.describe(f.root, REPO).get("derived")).get("current"),
                                "put back, it is current again");

                        Files.writeString(checkout.resolve("cli/main.py"), "print('by hand')\n");
                        MonoRepoFixture.git(checkout, "add", "--", "cli/main.py");
                        MonoRepoFixture.git(checkout, "-c", "user.email=fixture@example.com", "-c", "user.name=fixture",
                                "commit", "-q", "-m", "by hand");
                        Map<String, Object> moved = map(RepoCommand.describe(f.root, REPO).get("derived"));
                        assertEquals(false, moved.get("current"), "a commit made with git leaves it stale");
                        assertEquals(f.head, moved.get("commit"), "it still names the commit it was generated at");
                        assertEquals(0, capture(new RepoCommand.DeriveCmd(f.root, null).all(true)).rc, "repo derive --all");
                        assertEquals(true, map(RepoCommand.describe(f.root, REPO).get("derived")).get("current"),
                                "rewrites it");
                    }
                })

                // ------------------------------------------------------------ [agent]

                .test("[agent]: the validated shape, in repo show and in the file; unknown keys are kept and reported", () -> {
                    try (Fixture f = Fixture.create()) {
                        f.upstream(work -> {
                            Path manifest = work.resolve("skill-manager-repo.toml");
                            String text = Files.readString(manifest);
                            Files.writeString(manifest, text.substring(0, text.indexOf("[agent]")) + """
                                    [agent]
                                    summary = "A fixture repository."
                                    status_lines = ["build: skt moon run cli:build", "ask before touching plugins/"]
                                    notes = "docs/AGENT.md"
                                    status = ["later"]

                                    [agent.entry_points]
                                    cli = "cli/main.py"
                                    gone = "cli/missing.py"
                                    """);
                            Files.createDirectories(work.resolve("docs"));
                            Files.writeString(work.resolve("docs/AGENT.md"), "# notes\n");
                        });
                        f.install(f.root, "git+file://" + f.bare);
                        Map<String, Object> shown = RepoCommand.describe(f.root, REPO);
                        Map<String, Object> agent = map(shown.get("agent"));
                        assertEquals(true, agent.get("declared"), "declared");
                        assertEquals("A fixture repository.", agent.get("summary"), "summary");
                        assertEquals(List.of("build: skt moon run cli:build", "ask before touching plugins/"),
                                agent.get("status_lines"), "status_lines, verbatim and in order");
                        assertEquals(true, map(agent.get("notes")).get("present"), "notes is found");
                        List<Map<String, Object>> entries = list(agent.get("entry_points"));
                        assertEquals("cli", entries.get(0).get("name"), "entry point name");
                        assertEquals(true, entries.get(0).get("present"), "present");
                        assertEquals(false, entries.get(1).get("present"), "a missing one is kept and marked");
                        assertEquals(List.of("later"), map(agent.get("unknown")).get("status"), "an unknown key is kept");
                        assertContains(String.valueOf(map(agent.get("raw")).keySet()), "status_lines", "the table as written");
                        assertContains(String.valueOf(shown.get("problems")), "entry_points.gone",
                                "a path that is not there is a problem");
                        assertEquals(agent, MonoRepoDataGenerator.read(f.root, REPO).get("agent"),
                                "the derived file carries the same section");
                    }
                })

                .test("[agent]: lines are capped in count and length; a wrong shape is dropped, never refused", () -> {
                    String longLine = "x".repeat(RepoAgent.MAX_LINE_LENGTH + 40);
                    RepoAgent agent = RepoAgent.parse(Toml.parse("""
                            [agent]
                            summary = 7
                            status_lines = ["one", "two", "three", "four", "%s", "six", "seven"]
                            notes = "../outside.md"

                            [agent.entry_points]
                            abs = "/etc/passwd"
                            ok = "./cli/main.py"
                            n = 3
                            """.formatted(longLine)).getTable("agent"));
                    assertEquals(RepoAgent.MAX_STATUS_LINES, agent.statusLines().size(), "capped in count");
                    assertEquals(RepoAgent.MAX_LINE_LENGTH, agent.statusLines().get(4).length(), "and in length");
                    assertEquals(null, agent.summary(), "a summary that is not a string is ignored");
                    assertEquals(null, agent.notes(), "a path that leaves the repository is dropped");
                    assertEquals(Map.of("ok", "cli/main.py"), agent.entryPoints(), "as is an absolute one");
                    String problems = String.join("\n", agent.problems());
                    assertContains(problems, "the first " + RepoAgent.MAX_STATUS_LINES + " are kept", "the cut is reported");
                    assertContains(problems, "cut to " + RepoAgent.MAX_LINE_LENGTH, "so is the truncation");
                    assertContains(problems, "summary must be a string", "and each dropped key");
                    assertContains(problems, "../outside.md", "by name");
                    assertContains(problems, "/etc/passwd", "by name");

                    RepoAgent multi = RepoAgent.parse(Toml.parse("""
                            [agent]
                            status_lines = ["fine", "two\\nlines"]
                            """).getTable("agent"));
                    assertEquals(List.of("fine"), multi.statusLines(), "a line holding a line break is dropped");
                    assertFalse(RepoAgent.NONE.declared(), "no table is no advice");
                })

                .test("MRC-17: [agent] paths that are links out of the checkout are a problem and are not shown", () -> {
                    // pr-492 #4.
                    try (Fixture f = Fixture.create()) {
                        Path outside = f.tmp.resolve("outside-secret.md");
                        Files.writeString(outside, "# not in the repository\n");
                        f.upstream(work -> {
                            Path manifest = work.resolve("skill-manager-repo.toml");
                            String text = Files.readString(manifest);
                            Files.writeString(manifest, text.substring(0, text.indexOf("[agent]")) + """
                                    [agent]
                                    notes = "docs/NOTES.md"

                                    [agent.entry_points]
                                    cli = "cli/main.py"
                                    out = "docs/out.md"
                                    inside = "docs/inside.py"
                                    """);
                            Files.createDirectories(work.resolve("docs"));
                            Files.createSymbolicLink(work.resolve("docs/out.md"), outside);
                            Files.createSymbolicLink(work.resolve("docs/NOTES.md"), outside);
                            // A link that stays inside the repository is an ordinary entry.
                            Files.createSymbolicLink(work.resolve("docs/inside.py"), Path.of("../cli/main.py"));
                        });
                        f.install(f.root, "git+file://" + f.bare);
                        Map<String, Object> shown = RepoCommand.describe(f.root, REPO);
                        Map<String, Object> agent = map(shown.get("agent"));
                        List<String> names = new ArrayList<>();
                        for (Map<String, Object> e : list(agent.get("entry_points"))) {
                            names.add(e.get("name") + "=" + e.get("present"));
                        }
                        assertEquals(List.of("cli=true", "inside=true"), names,
                                "the entry that leaves the checkout is not an entry");
                        assertEquals(null, agent.get("notes"), "nor is the notes file");
                        String problems = String.valueOf(shown.get("problems"));
                        assertContains(problems, "entry_points.out", "the entry point is a problem");
                        assertContains(problems, "[agent] notes names docs/NOTES.md", "and so is notes");
                        assertContains(problems, "outside the checkout", "which says why");
                        assertFalse(String.valueOf(agent.get("entry_points")).contains("outside-secret")
                                || problems.contains("outside-secret"), "the path outside is printed nowhere");
                        assertEquals(agent, MonoRepoDataGenerator.read(f.root, REPO).get("agent"),
                                "the derived file carries the same section");
                    }
                })

                .runAll();
    }

    // ------------------------------------------------------------- fixtures

    private interface Edit { void apply(Path work) throws IOException; }

    private interface Quiet<T> { T call() throws Exception; }

    private static final class Fixture implements AutoCloseable {
        final Path tmp;
        final Path work;
        final Path bare;
        String head;
        final TestHarness harness;
        final SkillStore root;

        private Fixture(Path tmp, Path work, Path bare, String head, TestHarness harness) {
            this.tmp = tmp;
            this.work = work;
            this.bare = bare;
            this.head = head;
            this.harness = harness;
            this.root = harness.store();
        }

        static Fixture create() throws IOException {
            Path tmp = Files.createTempDirectory("mono-derived-").toRealPath();
            Path work = MonoRepoFixture.commit(MonoRepoFixture.write(tmp.resolve("work"), REPO));
            Path bare = MonoRepoFixture.bare(work, tmp.resolve("remote.git"));
            TestHarness harness = TestHarness.createIn(tmp.resolve("root-home"));
            return new Fixture(tmp, work, bare, MonoRepoFixture.head(work), harness);
        }

        /** Commit {@code edit} upstream and push it to the bare remote's trunk. */
        String upstream(Edit edit) throws IOException {
            edit.apply(work);
            MonoRepoFixture.commit(work);
            MonoRepoFixture.git(work, "push", "-q", bare.toString(), "HEAD:main");
            return MonoRepoFixture.head(work);
        }

        SkillStore worktreeHome(SkillStore parent, String name) throws IOException {
            SkillStore child = MonoRepoFixture.home(tmp.resolve(name).resolve(".skill-manager"));
            HomeProvenance.recordDescent(parent.root(), child.root());
            ProvisionHomeCheckout.Outcome done = ProvisionHomeCheckout.provision(parent, child, REPO, null);
            if (done.holding() != Holding.WORKTREE) throw new IOException("expected a worktree, got " + done.holding());
            return child;
        }

        MonoRepoInstaller.Outcome install(SkillStore store, String source) {
            try {
                return quiet(() -> MonoRepoInstaller.install(store, null, source, null,
                        new MonoRepoInstaller.Options(true, false, false, false, false, false)));
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }

        @Override public void close() { harness.close(); }
    }

    private static Map<String, Object> without(Map<String, Object> doc, String key) {
        Map<String, Object> out = new LinkedHashMap<>(doc);
        out.remove(key);
        return out;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Object value) {
        return (Map<String, Object>) value;
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Object value) {
        return (List<Map<String, Object>>) value;
    }

    private static List<Map<String, Object>> members(Map<String, Object> doc) {
        return list(doc.get("members"));
    }

    private static List<String> memberNames(Map<String, Object> doc) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> m : members(doc)) out.add(String.valueOf(m.get("name")));
        return out;
    }

    private static Captured sync(SkillStore store, String... args) throws Exception {
        SyncCommand sync = new SyncCommand(store);
        new picocli.CommandLine(sync).parseArgs(args);
        return capture(sync);
    }

    private static <T> T quiet(Quiet<T> body) throws Exception {
        PrintStream out = System.out;
        PrintStream err = System.err;
        try {
            System.setOut(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(new ByteArrayOutputStream(), true, StandardCharsets.UTF_8));
            return body.call();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    private record Captured(int rc, String stdout, String stderr) {}

    private static Captured capture(Callable<Integer> command) throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            System.setErr(new PrintStream(err, true, StandardCharsets.UTF_8));
            int rc = command.call();
            System.out.flush();
            System.err.flush();
            return new Captured(rc, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
    }
}
