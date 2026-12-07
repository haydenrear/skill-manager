package dev.skillmanager.effects;

import dev.skillmanager.model.DocRepoParser;
import dev.skillmanager.model.HarnessParser;
import dev.skillmanager.model.PluginParser;
import dev.skillmanager.model.SkillParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.MaterializationEscrow;
import dev.skillmanager.source.GitOps;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SkillStore;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Handler for {@link SkillEffect.SyncFromLocalDir} — drives the
 * {@code sync --from <dir>} apply path. Runs the diff, prompts on stdin
 * when {@code !yes && !merge}, and either copies the directory verbatim
 * or delegates to {@link SyncGitHandler#runMerge} for the
 * {@code --merge} 3-way variant.
 *
 * <p>User-facing output is the renderer's job — the diff lines and the
 * confirm prompt are direct stdin/stdout flow, not Log.* calls. Outcomes
 * surface via {@link ContextFact.SyncGitMerged} / {@link
 * ContextFact.SyncGitConflicted} / {@link ContextFact.SyncGitRefused} /
 * {@link ContextFact.SyncGitFailed} on the receipt.
 */
public final class SyncFromLocalDirHandler {

    private SyncFromLocalDirHandler() {}

    public static EffectReceipt run(SkillEffect.SyncFromLocalDir e, EffectContext ctx) {
        SkillStore store = ctx.store();
        String skillName = e.skillName();
        Path src;
        try {
            src = e.fromDir().toAbsolutePath().normalize();
        } catch (Exception ex) {
            return EffectReceipt.failed(e, "invalid --from path: " + ex.getMessage());
        }
        if (!Files.isDirectory(src)) {
            return EffectReceipt.failed(e, "--from is not a directory: " + src);
        }
        UnitKind kind = new UnitStore(store).read(skillName)
                .map(InstalledUnit::unitKind)
                .orElse(UnitKind.SKILL);
        String shapeError = validateSourceShape(src, kind);
        if (shapeError != null) {
            return EffectReceipt.failed(e, shapeError);
        }
        Path storeDir = store.unitDir(skillName, kind);
        boolean storeIsGit = GitOps.isGitRepo(storeDir);
        boolean srcIsGit = GitOps.isGitRepo(src);

        if (storeIsGit && GitOps.isAvailable() && e.merge() && srcIsGit) {
            SyncGitHandler.BaselineWatch watch = SyncGitHandler.BaselineWatch.before(store, skillName, kind);
            SyncGitHandler.MergeResult mr =
                    SyncGitHandler.runMerge(ctx, storeDir, src.toString(), "HEAD", skillName);
            if (mr.rc() == 0) watch.afterUpstreamMove();
            return switch (mr.rc()) {
                case 0 -> EffectReceipt.ok(e, new ContextFact.SyncGitMerged(skillName, mr.fetchedHash()));
                case 8 -> EffectReceipt.partial(e, "merge conflict",
                        new ContextFact.SyncGitConflicted(skillName, mr.conflictedFiles()));
                case SyncGitHandler.MergeResult.REFUSED -> EffectReceipt.partial(e, mr.refusal(),
                        new ContextFact.SyncGitFailed(skillName, mr.refusal()));
                default -> EffectReceipt.failed(e,
                        java.util.List.of(new ContextFact.SyncGitFailed(skillName, "merge rc=" + mr.rc())),
                        "merge failed");
            };
        }
        if (storeIsGit && GitOps.isAvailable()) {
            String baseline = sourceHash(store, skillName);
            // THE SAME QUESTION SyncGitHandler ASKS, and deliberately the same
            // function. Both paths refuse with the same sentence -- "extra
            // local changes (working tree edits, or commits ahead of the
            // installed baseline)" -- so if only one of them learned that a
            // dereferenced store link is the materializer's work and not an
            // author's, a `sync --from` would go on refusing a materialized
            // child copy forever, in the same words, for a reason that had
            // already been fixed next door. Two readings of one rule is this
            // epic's signature defect; SyncPathsAgreeAboutDirtyTest fails if a
            // third sync path spells it a third way.
            boolean dirty = dev.skillmanager.source.DereferencedStoreLinks
                    .isAuthoredDirty(storeDir, baseline);
            // Same two halves, named the same way as the git path next door --
            // see SyncPathsAgreeAboutDirtyTest. There is no upstream ref here to
            // fast-forward TO, so this path has no third state to release; it
            // only reports WHICH half refused it.
            boolean worktreeEdits = dev.skillmanager.source.DereferencedStoreLinks
                    .hasAuthoredWorktreeChanges(storeDir);
            if (dirty && !e.merge()) {
                return EffectReceipt.partial(e, "extra local changes — re-run with --merge",
                        new ContextFact.SyncGitRefused(skillName, src.toString(), false, true,
                                worktreeEdits));
            }
            if (e.merge() && !srcIsGit && dirty) {
                return EffectReceipt.partial(e, "source not git, store dirty",
                        new ContextFact.SyncGitRefused(skillName, src.toString(), false, true,
                                worktreeEdits));
            }
        }

        StringBuilder summary = new StringBuilder();
        ProcessBuilder pb = new ProcessBuilder("git", "diff", "--no-index", "--name-status",
                "--", storeDir.toString(), src.toString())
                .redirectErrorStream(true);
        Process p;
        try { p = pb.start(); }
        catch (IOException ex) {
            return EffectReceipt.failed(e, "`git` not available on PATH: " + ex.getMessage());
        }
        try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
            String line;
            while ((line = r.readLine()) != null) {
                System.out.println(line);
                summary.append(line).append('\n');
            }
        } catch (IOException ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        }
        int rc;
        try { rc = p.waitFor(); }
        catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            return EffectReceipt.failed(e, "interrupted");
        }
        if (rc == 0 || summary.length() == 0) {
            return EffectReceipt.ok(e);
        }
        if (rc != 1) {
            return EffectReceipt.failed(e, "git diff exit " + rc);
        }

        System.out.println();
        System.out.println("To inspect the full diff, run:");
        System.out.println();
        System.out.println("    git diff --no-index " + storeDir + " " + src);
        System.out.println();

        if (!e.yes()) {
            System.out.print("Apply these changes to " + storeDir + "? [y/N] ");
            System.out.flush();
            try {
                BufferedReader stdin = new BufferedReader(new InputStreamReader(System.in));
                String input = stdin.readLine();
                if (input == null || !input.trim().toLowerCase().startsWith("y")) {
                    return EffectReceipt.skipped(e, "user declined");
                }
            } catch (IOException ex) {
                return EffectReceipt.failed(e, "could not read stdin: " + ex.getMessage());
            }
        }
        SyncGitHandler.BaselineWatch watch = SyncGitHandler.BaselineWatch.before(store, skillName, kind);
        // THE APPLY IS A WHOLESALE REPLACE, so it needs the same carry-over
        // ChildHomeMaterializer.swapIn needs. Delete-then-copy destroys every
        // byte the destination holds that the source does not, and a
        // materialized child home holds exactly such bytes on purpose: the
        // dereferenced store links that make it independent of the home it was
        // materialized from (CHM-5).
        //
        // Before HIS-4 this path was unreachable for such a unit -- the
        // dereference made it read dirty and the handler refused above -- so
        // the missing carry-over cost nothing. HIS-4 taught the gate that a
        // dereference is not an author's work, which is right, and thereby
        // walked this path straight into the delete. MEASURED by review, exit 0:
        // the link came back pointing OUT of the unit and the child home's own
        // bytes were gone. That is a data-loss defect HIS-4 introduced, in the
        // shape it had deferred as DEF-014, and it is why the escrow is a
        // shared class rather than a private helper in the other handler.
        //
        // restoreTrackedShape=false: unlike the merge path there is no git
        // operation to keep happy here, and the whole tree is about to be
        // deleted regardless.
        MaterializationEscrow escrow =
                MaterializationEscrow.lift(storeDir, store.root(), false);
        try {
            Fs.deleteRecursive(storeDir);
            Fs.copyRecursive(src, storeDir);
            dev.skillmanager.source.SparseInstall.applyDeclared(storeDir);
        } catch (IOException ex) {
            return EffectReceipt.failed(e, ex.getMessage());
        } finally {
            escrow.restore();
        }
        watch.afterUpstreamMove();
        // Refresh the source record so its gitHash matches what's actually
        // on disk now. Without this, a future `sync` would compare against
        // the pre-copy baseline and report bogus drift / refuse the merge.
        if (GitOps.isGitRepo(storeDir)) {
            String newHash = GitOps.headHash(storeDir);
            if (newHash != null) {
                ctx.source(skillName).ifPresent(old -> {
                    try {
                        // OHV-3 (c): and its version, from the manifest just copied in.
                        ctx.writeSource(dev.skillmanager.source.RecordVersionRefresh.orSame(
                                ctx.store(), old.withGitMoved(newHash, UnitStore.nowIso())));
                    } catch (IOException ignored) {}
                });
            }
        }
        // HP-4 (#298): the bytes were just replaced wholesale from `src`, so
        // the manifest now in the store IS the one the record describes —
        // whether or not either side is a repository. The git branch above
        // restates only when the hash is HEAD; a plain directory has no hash
        // and left the record at the version first installed.
        ctx.source(skillName).ifPresent(old ->
                dev.skillmanager.source.RecordVersionRefresh.restatedAfterWrite(ctx.store(), old)
                        .ifPresent(next -> {
                            try {
                                ctx.writeSource(next);
                            } catch (IOException ignored) {}
                        }));
        return EffectReceipt.ok(e);
    }

    private static String sourceHash(SkillStore store, String skillName) {
        return new UnitStore(store).read(skillName)
                .map(InstalledUnit::gitHash).orElse(null);
    }

    private static String validateSourceShape(Path src, UnitKind kind) {
        return switch (kind) {
            case SKILL -> Files.isRegularFile(src.resolve(SkillParser.SKILL_FILENAME))
                    ? null
                    : "--from " + src + " is not a skill directory (missing "
                    + SkillParser.SKILL_FILENAME + ")";
            case PLUGIN -> Files.isRegularFile(src.resolve(PluginParser.PLUGIN_JSON_PATH))
                    ? null
                    : "--from " + src + " is not a plugin directory (missing "
                    + PluginParser.PLUGIN_JSON_PATH + ")";
            case DOC -> DocRepoParser.looksLikeDocRepo(src)
                    ? null
                    : "--from " + src + " is not a doc-repo directory (missing [doc-repo] in "
                    + DocRepoParser.TOML_FILENAME + ")";
            case HARNESS -> HarnessParser.looksLikeHarness(src)
                    ? null
                    : "--from " + src + " is not a harness directory (missing [harness] in "
                    + HarnessParser.TOML_FILENAME + ")";
            case REPO -> "a mono-repo is not synced from a directory";
        };
    }
}
