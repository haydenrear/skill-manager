package dev.skillmanager.wta;

import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectContext;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * A wta outcome as an effect outcome. This is the whole mapping, and it is by the case's
 * CLASS, so every case in the catalog -- including one added tomorrow -- is mapped without
 * a line of Java:
 *
 * <table>
 *   <tr><th>wta outcome</th><th>receipt</th><th>facts</th></tr>
 *   <tr><td>ok (no case, warnings, adoptions)</td><td>{@link EffectStatus#OK}, continue</td>
 *       <td>one {@link ContextFact.WtaCaseMet} per case</td></tr>
 *   <tr><td>refused (any refusal)</td><td>{@link EffectStatus#FAILED}, halt</td>
 *       <td>the cases, plus {@link ContextFact.HaltWithExitCode} with the catalog's 20</td></tr>
 *   <tr><td>error (an error, no refusal)</td><td>{@link EffectStatus#FAILED}, halt</td>
 *       <td>the cases, plus {@link ContextFact.HaltWithExitCode} with the catalog's 21</td></tr>
 * </table>
 *
 * <p>FAILED rather than OK-and-halt for a refusal: the operation the program asked for did
 * not happen, so the {@code Executor} rolls back what the program did before it. wta's own
 * change is never compensated from Java -- wta changed nothing on a refusal and ran its own
 * recorded rollback on an error.
 */
public final class WtaEffects {

    private WtaEffects() {}

    /** The facts a result puts on its receipt. */
    public static List<ContextFact> facts(WtaResult r) {
        List<ContextFact> out = new ArrayList<>(r.cases().size() + 1);
        for (WtaFinding f : r.cases()) {
            out.add(new ContextFact.WtaCaseMet(f.wtaCase(), r.verb(), f.subject(), f.detail(), f.remedy()));
        }
        if (!r.ok()) out.add(new ContextFact.HaltWithExitCode(r.exitCode(), WtaCaseRendering.headline(r)));
        return out;
    }

    /** The receipt for {@code effect} that ran wta and got {@code r}. */
    public static EffectReceipt receipt(SkillEffect effect, WtaResult r) {
        return receipt(effect, r, List.of());
    }

    public static EffectReceipt receipt(SkillEffect effect, WtaResult r, List<ContextFact> extra) {
        List<ContextFact> facts = new ArrayList<>(facts(r));
        facts.addAll(extra);
        if (r.ok()) return EffectReceipt.ok(effect, facts);
        return EffectReceipt.failedAndHalt(effect, facts, WtaCaseRendering.headline(r));
    }

    /** The {@link SkillEffect.RunWta} handler: this home's wta, the production handlers. */
    public static EffectReceipt run(SkillEffect.RunWta e, EffectContext ctx) {
        WtaClient client;
        try {
            client = WtaClient.forStore(ctx.store());
        } catch (WtaUnavailableException ex) {
            return EffectReceipt.failedAndHalt(e, ex.getMessage());
        }
        return run(e, e.argv(), client, WtaCaseHandlers.defaultHandlers(), ctx);
    }

    /**
     * Run wta for {@code effect} and turn the outcome into its receipt, running the handler
     * of every case that has one. A wta that cannot be run, or whose answer cannot be read,
     * is a FAILED receipt with the reason and no case -- it is not an engine outcome.
     */
    public static EffectReceipt run(SkillEffect effect, List<String> argv, WtaClient client,
                                    WtaCaseHandlers handlers, EffectContext ctx) {
        WtaResult r;
        try {
            r = client.run(argv);
        } catch (IOException ex) {
            return EffectReceipt.failedAndHalt(effect, ex.getMessage());
        }
        List<ContextFact> extra = new ArrayList<>();
        for (WtaFinding f : r.cases()) {
            var h = handlers.forCase(f.wtaCase());
            if (h.isEmpty()) continue;
            try {
                extra.addAll(h.get().handle(f, r, ctx));
            } catch (IOException | RuntimeException ex) {
                List<ContextFact> facts = new ArrayList<>(facts(r));
                facts.addAll(extra);
                return EffectReceipt.failedAndHalt(effect, facts,
                        "wta " + r.verb() + ": handling " + f.wtaCase().id() + " failed: " + ex.getMessage());
            }
        }
        return receipt(effect, r, extra);
    }

    /** Every wta case a set of receipts carries, in order. */
    public static List<ContextFact.WtaCaseMet> cases(List<EffectReceipt> receipts) {
        List<ContextFact.WtaCaseMet> out = new ArrayList<>();
        for (EffectReceipt r : receipts) {
            for (ContextFact f : r.facts()) if (f instanceof ContextFact.WtaCaseMet m) out.add(m);
        }
        return out;
    }

    /**
     * The process exit code a set of receipts asks for, from the catalog: the refusal code if
     * any wta case on them is a refusal, else the error code if any is an error, else 0.
     */
    public static int exitCode(List<EffectReceipt> receipts) {
        List<WtaFinding> fs = new ArrayList<>();
        for (ContextFact.WtaCaseMet m : cases(receipts)) {
            fs.add(new WtaFinding(m.wtaCase(), m.subject(), m.detail(), m.remedy()));
        }
        return WtaResult.exitCodeOf(fs);
    }
}
