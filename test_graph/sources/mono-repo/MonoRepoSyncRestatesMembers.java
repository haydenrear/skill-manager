///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES MonoRepoSupport.java

import com.fasterxml.jackson.databind.JsonNode;
import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * {@code sync <repo>} moves the ONE checkout once and restates every member
 * record in the same step (MRC-12, #475; {@code SyncMonoRepo} and
 * {@code NoMemberIsApartFromItsRepository} in {@code MonoRepoSyncInternal}).
 *
 * <p>A second root home installs the mono-repo at the commit the first was
 * installed at. Then the trunk of the remote moves: the commit
 * {@code mono.repo.publish.one.commit} published is merged, a member is ADDED
 * and a member is REMOVED. One {@code sync <repo>} in the second home, and:
 *
 * <ul>
 *   <li>its checkout is at the trunk's new commit, and holds the published
 *       edit;</li>
 *   <li>the added member has a record and is shown; the removed member has no
 *       record, and {@code show} of it fails;</li>
 *   <li>every member record, and the repository's, names that one commit:
 *       read from {@code installed/}, not from the sync's report.</li>
 * </ul>
 *
 * <p>The control arm reads the same things before the sync, so a pass cannot
 * be a home that was already there.
 *
 * <p>MRC-14 (#477, {@code DerivedDataIsNeverStale}): the derived data file
 * ({@code cache/mono-repos/<repo>.json}) is read from disk before the sync and
 * immediately after it, and the next {@code repo show --json} must report it
 * current. Nothing regenerates it in between.
 */
public class MonoRepoSyncRestatesMembers {
    static final String ID = "mono.repo.sync.restates.members";
    static final String ADDED = "hello-mono-added";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.publish.one.commit")
            .tags("mono-repo", "sync", "git")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the remote's trunk is moved here.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String remote = ctx.get("mono.repo.publish.one.commit", "remote").orElse(null);
            String installedHead = ctx.get("mono.repo.publish.one.commit", "installedHead").orElse(null);
            String published = ctx.get("mono.repo.publish.one.commit", "commit").orElse(null);
            if (remote == null || installedHead == null || published == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path area = Path.of(remote).getParent();
            Path home = area.resolve("root-b").resolve(".skill-manager");
            Path checkout = home.resolve("repos").resolve(MonoRepoSupport.REPO);
            Path records = home.resolve("installed").resolve(MonoRepoSupport.REPO);
            Path upstream = area.resolve("upstream-work");
            String removed = MonoRepoSupport.REPO + "/" + MonoRepoSupport.PLUGIN;
            String added = MonoRepoSupport.REPO + "/" + ADDED;

            Files.createDirectories(home);
            ProcessRecord install = MonoRepoSupport.sm(ctx, "install", home.toString(),
                    "install", "git+file://" + remote, "--yes");
            MonoRepoSupport.git(ctx, "head-before", checkout, "rev-parse", "HEAD");
            boolean controlAtTheInstalledCommit = install.exitCode() == 0
                    && installedHead.equals(MonoRepoSupport.log(ctx, "head-before").strip());
            boolean controlMembersBefore = Files.isRegularFile(records.resolve(MonoRepoSupport.PLUGIN + ".json"))
                    && Files.isRegularFile(records.resolve(MonoRepoSupport.SKILL + ".json"))
                    && !Files.exists(records.resolve(ADDED + ".json"));

            // The trunk moves: the published commit, a member added, a member removed.
            MonoRepoSupport.git(ctx, "upstream-clone", area, "clone", "-q", "file://" + remote, upstream.toString());
            ProcessRecord merge = MonoRepoSupport.git(ctx, "upstream-merge", upstream, "merge", "-q", "--ff-only", published);
            MonoRepoSupport.write(upstream.resolve("skills").resolve(ADDED).resolve("SKILL.md"), """
                    ---
                    name: %s
                    description: A member added upstream after the mono-repo was installed.
                    ---

                    # %s
                    """.formatted(ADDED, ADDED));
            MonoRepoSupport.write(upstream.resolve("skills").resolve(ADDED).resolve("skill-manager.toml"), """
                    skill_references = []

                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    """.formatted(ADDED));
            MonoRepoSupport.git(ctx, "upstream-rm", upstream, "rm", "-r", "-q", "plugins/" + MonoRepoSupport.PLUGIN);
            MonoRepoSupport.git(ctx, "upstream-add", upstream, "add", "-A");
            ProcessRecord commit = MonoRepoSupport.git(ctx, "upstream-commit", upstream,
                    "commit", "-q", "-m", "add a member, remove a member");
            ProcessRecord push = MonoRepoSupport.git(ctx, "upstream-push", upstream, "push", "-q", "origin", "HEAD:main");
            MonoRepoSupport.git(ctx, "upstream-head", upstream, "rev-parse", "HEAD");
            String trunk = MonoRepoSupport.log(ctx, "upstream-head").strip();
            boolean trunkMoved = merge.exitCode() == 0 && commit.exitCode() == 0 && push.exitCode() == 0
                    && trunk.length() == 40 && !trunk.equals(installedHead);

            // MRC-14 (#477): the derived data moves in the SAME command. Control
            // first: before the sync the file names the members of the installed
            // commit.
            Path derivedFile = home.resolve("cache").resolve("mono-repos").resolve(MonoRepoSupport.REPO + ".json");
            JsonNode derivedBefore = MonoRepoSupport.readJson(derivedFile);
            boolean controlDerivedBefore = derivedBefore != null
                    && installedHead.equals(derivedBefore.path("derived").path("commit").asText())
                    && !MonoRepoSupport.byName(derivedBefore.path("members"), removed).isMissingNode()
                    && MonoRepoSupport.byName(derivedBefore.path("members"), added).isMissingNode();

            ProcessRecord sync = MonoRepoSupport.sm(ctx, "sync", home.toString(),
                    "sync", MonoRepoSupport.REPO, "--skip-mcp");

            // Read before anything else runs against this home: no window in
            // which the checkout is at the trunk and the file is not.
            JsonNode derivedAfter = MonoRepoSupport.readJson(derivedFile);
            boolean derivedMovedWithTheSync = derivedAfter != null
                    && trunk.equals(derivedAfter.path("derived").path("commit").asText())
                    && derivedAfter.path("members").size() == 2
                    && !MonoRepoSupport.byName(derivedAfter.path("members"), added).isMissingNode()
                    && MonoRepoSupport.byName(derivedAfter.path("members"), removed).isMissingNode();

            MonoRepoSupport.git(ctx, "head-after", checkout, "rev-parse", "HEAD");
            boolean checkoutAtTheTrunk = trunk.equals(MonoRepoSupport.log(ctx, "head-after").strip());
            boolean holdsThePublishedEdit = Files.readString(
                    checkout.resolve("skills").resolve(MonoRepoSupport.SKILL).resolve("SKILL.md"))
                    .contains("edited by mono.repo.publish.one.commit");
            boolean addedMemberHasARecord = Files.isRegularFile(records.resolve(ADDED + ".json"));
            boolean removedMemberHasNoRecord = !Files.exists(records.resolve(MonoRepoSupport.PLUGIN + ".json"));
            boolean everyRecordNamesTheOneCommit = addedMemberHasARecord;
            for (String name : List.of(ADDED, MonoRepoSupport.SKILL)) {
                JsonNode record = MonoRepoSupport.readJson(records.resolve(name + ".json"));
                everyRecordNamesTheOneCommit &= record != null && trunk.equals(record.path("gitHash").asText());
            }
            JsonNode repoRecord = MonoRepoSupport.readJson(
                    home.resolve("installed").resolve(MonoRepoSupport.REPO + ".json"));
            everyRecordNamesTheOneCommit &= repoRecord != null && trunk.equals(repoRecord.path("gitHash").asText());
            boolean oneCheckout = MonoRepoSupport.gitEntries(home).size() == 1;

            ProcessRecord showAdded = MonoRepoSupport.sm(ctx, "show-added", home.toString(), "show", added, "--json");
            ProcessRecord showRemoved = MonoRepoSupport.sm(ctx, "show-removed", home.toString(), "show", removed, "--json");
            ProcessRecord show = MonoRepoSupport.sm(ctx, "repo-show", home.toString(),
                    "repo", "show", MonoRepoSupport.REPO, "--json");
            JsonNode doc = MonoRepoSupport.json(ctx, "repo-show");
            boolean repoShowListsTheNewMembers = show.exitCode() == 0 && doc != null
                    && doc.path("members").size() == 2
                    && !MonoRepoSupport.byName(doc.path("members"), added).isMissingNode()
                    && MonoRepoSupport.byName(doc.path("members"), removed).isMissingNode();
            // The first `repo show` after the sync says the file is current,
            // with no `repo derive` between them.
            boolean derivedCurrentImmediately = doc != null
                    && doc.path("derived").path("current").asBoolean(false)
                    && trunk.equals(doc.path("derived").path("commit").asText())
                    && !doc.path("problems").toString().contains("derived data");

            boolean pass = controlAtTheInstalledCommit && controlMembersBefore && trunkMoved && sync.exitCode() == 0
                    && checkoutAtTheTrunk && holdsThePublishedEdit && addedMemberHasARecord
                    && removedMemberHasNoRecord && everyRecordNamesTheOneCommit && oneCheckout
                    && showAdded.exitCode() == 0 && showRemoved.exitCode() != 0 && repoShowListsTheNewMembers
                    && controlDerivedBefore && derivedMovedWithTheSync && derivedCurrentImmediately;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "sync rc=" + sync.exitCode() + " records="
                            + MonoRepoSupport.children(records) + " members=" + (doc == null ? null : doc.path("members"))))
                    .process(install).process(sync).process(showAdded).process(showRemoved).process(show)
                    .assertion("control_second_home_at_the_installed_commit", controlAtTheInstalledCommit)
                    .assertion("control_members_before_the_sync", controlMembersBefore)
                    .assertion("setup_trunk_moved_with_a_member_added_and_one_removed", trunkMoved)
                    .assertion("sync_repo_exits_zero", sync.exitCode() == 0)
                    .assertion("checkout_moved_to_the_trunk_commit", checkoutAtTheTrunk)
                    .assertion("checkout_holds_the_published_edit", holdsThePublishedEdit)
                    .assertion("member_added_upstream_has_a_record", addedMemberHasARecord)
                    .assertion("member_removed_upstream_has_no_record", removedMemberHasNoRecord)
                    .assertion("every_record_names_the_one_commit", everyRecordNamesTheOneCommit)
                    .assertion("home_still_holds_one_checkout", oneCheckout)
                    .assertion("added_member_is_shown", showAdded.exitCode() == 0)
                    .assertion("removed_member_is_not_shown", showRemoved.exitCode() != 0)
                    .assertion("repo_show_lists_the_members_of_the_new_commit", repoShowListsTheNewMembers)
                    .assertion("control_derived_data_named_the_installed_members", controlDerivedBefore)
                    .assertion("derived_data_rewritten_by_the_same_sync", derivedMovedWithTheSync)
                    .assertion("repo_show_reports_derived_data_current_immediately", derivedCurrentImmediately);
        });
    }
}
