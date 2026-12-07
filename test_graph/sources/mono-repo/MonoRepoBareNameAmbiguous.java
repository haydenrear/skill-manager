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

/**
 * A bare name resolves only when exactly one installed unit has it (MRC-10,
 * #473; {@code MonoRepoInternal}'s {@code ResolveBareName} and
 * {@code ABareNameResolvesOnlyWhenUnambiguous}).
 *
 * <ol>
 *   <li>Control: with one mono-repo installed, {@code show hello-mono-skill}
 *       resolves, to {@code hello-mono-repo/hello-mono-skill}.</li>
 *   <li>Install a second mono-repo whose member has the same bare name. The
 *       install is NOT refused: names are unique within a mono-repo, not
 *       across a home.</li>
 *   <li>{@code show hello-mono-skill} is now refused, and the refusal lists
 *       both qualified names. Each qualified name still resolves, to its own
 *       repository's checkout.</li>
 *   <li>A member does not sync apart from its repository: {@code sync
 *       <repo>/<unit>} is refused with a message naming the repository, and
 *       the checkout does not move.</li>
 *   <li>The agent's flat skills directory still holds the FIRST repository's
 *       skill: the second install did not replace what the agent loads.</li>
 * </ol>
 *
 * <p>Runs last among the root-home nodes, because it installs a second
 * mono-repo into the root home.
 */
public class MonoRepoBareNameAmbiguous {
    static final String ID = "mono.repo.bare.name.ambiguous";

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("mono.repo.members.loaded", "mono.repo.show.json", "mono.repo.worktree.home")
            .tags("mono-repo", "names", "collision", "sync")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: the control arm needs the home with ONE mono-repo.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String home = ctx.get("env.prepared", "home").orElse(null);
            String claudeHome = ctx.get("env.prepared", "claudeHome").orElse(null);
            String twinBare = ctx.get("mono.repo.fixture.published", "twinBare").orElse(null);
            String head = ctx.get("mono.repo.fixture.published", "head").orElse(null);
            String checkoutRaw = ctx.get("mono.repo.installed", "checkout").orElse(null);
            if (home == null || claudeHome == null || twinBare == null || head == null || checkoutRaw == null) {
                return NodeResult.fail(ID, "missing upstream context");
            }
            Path root = Path.of(home);
            Path checkout = MonoRepoSupport.real(Path.of(checkoutRaw));
            String first = MonoRepoSupport.REPO + "/" + MonoRepoSupport.SKILL;
            String second = MonoRepoSupport.TWIN + "/" + MonoRepoSupport.SKILL;

            // 1. Control: one unit has the bare name, and it resolves.
            ProcessRecord bareBefore = MonoRepoSupport.sm(ctx, "show-bare-before", home,
                    "show", MonoRepoSupport.SKILL, "--json");
            JsonNode bareBeforeDoc = MonoRepoSupport.json(ctx, "show-bare-before");
            boolean controlBareNameResolves = bareBefore.exitCode() == 0 && bareBeforeDoc != null
                    && first.equals(bareBeforeDoc.path("name").asText());

            // 2. A second mono-repo with a same-named member installs.
            ProcessRecord installTwin = MonoRepoSupport.sm(ctx, "install-twin", home,
                    "install", "git+file://" + twinBare, "--yes");
            Path twinCheckout = root.resolve("repos").resolve(MonoRepoSupport.TWIN);
            boolean twinInstalled = installTwin.exitCode() == 0
                    && Files.isDirectory(twinCheckout.resolve(".git"))
                    && Files.isRegularFile(root.resolve("installed").resolve(MonoRepoSupport.TWIN)
                            .resolve(MonoRepoSupport.SKILL + ".json"));

            // 3. The bare name is refused, listing both; qualified names resolve.
            ProcessRecord bareAfter = MonoRepoSupport.sm(ctx, "show-bare-after", home, "show", MonoRepoSupport.SKILL);
            String refusal = MonoRepoSupport.log(ctx, "show-bare-after");
            boolean bareNameRefused = bareAfter.exitCode() != 0;
            boolean refusalListsBoth = refusal.contains(first) && refusal.contains(second);
            ProcessRecord showFirst = MonoRepoSupport.sm(ctx, "show-first", home, "show", first, "--json");
            JsonNode firstDoc = MonoRepoSupport.json(ctx, "show-first");
            ProcessRecord showSecond = MonoRepoSupport.sm(ctx, "show-second", home, "show", second, "--json");
            JsonNode secondDoc = MonoRepoSupport.json(ctx, "show-second");
            boolean qualifiedNamesResolveApart = showFirst.exitCode() == 0 && showSecond.exitCode() == 0
                    && firstDoc != null && secondDoc != null
                    && MonoRepoSupport.real(Path.of(firstDoc.path("path").asText("/nonexistent")))
                            .equals(checkout.resolve("skills").resolve(MonoRepoSupport.SKILL))
                    && MonoRepoSupport.real(Path.of(secondDoc.path("path").asText("/nonexistent")))
                            .equals(MonoRepoSupport.real(twinCheckout).resolve("skills").resolve(MonoRepoSupport.SKILL));

            // 4. A member does not sync apart from its repository.
            ProcessRecord syncMember = MonoRepoSupport.sm(ctx, "sync-member", home, "sync", first);
            String syncRefusal = MonoRepoSupport.log(ctx, "sync-member");
            boolean memberSyncRefused = syncMember.exitCode() != 0;
            boolean syncRefusalNamesTheRepository = syncRefusal.contains("mono-repo '" + MonoRepoSupport.REPO + "'");
            MonoRepoSupport.git(ctx, "head-after", checkout, "rev-parse", "HEAD");
            boolean checkoutDidNotMove = head.equals(MonoRepoSupport.log(ctx, "head-after").strip());
            ProcessRecord syncBare = MonoRepoSupport.sm(ctx, "sync-bare", home, "sync", MonoRepoSupport.SKILL);
            boolean ambiguousSyncRefused = syncBare.exitCode() != 0
                    && MonoRepoSupport.log(ctx, "sync-bare").contains(second);

            // 5. The agent still loads the first repository's skill.
            Path projected = Path.of(claudeHome).resolve(".claude").resolve("skills").resolve(MonoRepoSupport.SKILL);
            boolean agentStillLoadsTheFirst = Files.isSymbolicLink(projected)
                    && MonoRepoSupport.real(projected).equals(checkout.resolve("skills").resolve(MonoRepoSupport.SKILL));

            boolean pass = controlBareNameResolves && twinInstalled && bareNameRefused && refusalListsBoth
                    && qualifiedNamesResolveApart && memberSyncRefused && syncRefusalNamesTheRepository
                    && checkoutDidNotMove && ambiguousSyncRefused && agentStillLoadsTheFirst;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "bare before rc=" + bareBefore.exitCode() + " twin rc=" + installTwin.exitCode()
                            + " bare after rc=" + bareAfter.exitCode() + " sync member rc=" + syncMember.exitCode()
                            + " projected=" + (Files.exists(projected) ? MonoRepoSupport.real(projected) : "absent")))
                    .process(bareBefore).process(installTwin).process(bareAfter).process(showFirst)
                    .process(showSecond).process(syncMember).process(syncBare)
                    .assertion("control_bare_name_resolves_when_one_unit_has_it", controlBareNameResolves)
                    .assertion("second_mono_repo_with_same_member_name_installs", twinInstalled)
                    .assertion("bare_name_refused_when_two_units_have_it", bareNameRefused)
                    .assertion("refusal_lists_both_candidates", refusalListsBoth)
                    .assertion("qualified_names_resolve_to_their_own_checkouts", qualifiedNamesResolveApart)
                    .assertion("sync_of_a_member_is_refused", memberSyncRefused)
                    .assertion("sync_refusal_names_the_repository", syncRefusalNamesTheRepository)
                    .assertion("refused_sync_left_the_checkout_at_its_commit", checkoutDidNotMove)
                    .assertion("sync_by_ambiguous_bare_name_is_refused_listing_candidates", ambiguousSyncRefused)
                    .assertion("agent_flat_name_still_resolves_to_the_first_installed", agentStillLoadsTheFirst);
        });
    }
}
