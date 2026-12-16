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
 *   <tr><td>announced (MRC-50: nothing deleted)</td><td>{@link EffectStatus#OK}, halt</td>
 *       <td>the cases; the receipt's message is the announcement, ending with the confirm key.
 *       Exit 0: nothing after it may assume a deletion, and nothing waits for an answer</td></tr>
 * </table>
 *
 * <p>FAILED rather than OK-and-halt for a refusal: the operation the program asked for did
 * not happen, so the {@code Executor} rolls back what the program did before it. wta's own
 * change is never compensated from Java -- wta changed nothing on a refusal and ran its own
 * recorded rollback on an error.
 *
 * <p><b>When wta does not answer with an outcome</b> (MRC-43, C6) -- no wta, a timeout, a
 * crash, no JSON, a document that contradicts the catalog -- the receipt is FAILED and halts,
 * names the {@link WtaClientFailure} with its remedy, and carries
 * {@link ContextFact.HaltWithExitCode} 21. A case id the catalog lacks keeps every known
 * case on the receipt and names the unknown one with wta's remedy. A handler that fails is
 * 21 too. {@link #exitCode} is therefore never 0 for a failed RunWta.
 */
public final class WtaEffects {

    private WtaEffects() {}

    /** The facts a result puts on its receipt. */
    public static List<ContextFact> facts(WtaResult r) {
        List<ContextFact> out = new ArrayList<>(r.cases().size() + 1);
        for (WtaFinding f : r.cases()) {
            out.add(new ContextFact.WtaCaseMet(f.wtaCase(), r.verb(), f.subject(), f.detail(), f.remedy()));
        }
        if (!r.ok() && !r.announced()) {
            out.add(new ContextFact.HaltWithExitCode(r.exitCode(), WtaCaseRendering.message(r)));
        }
        return out;
    }

    /** The receipt for a RunWta that got no engine outcome: FAILED, halt, exit 21, the case named. */
    public static EffectReceipt failure(SkillEffect effect, WtaClientFailure failure, String detail) {
        String text = failure.render(detail);
        return EffectReceipt.failedAndHalt(effect,
                List.of(new ContextFact.HaltWithExitCode(failure.exitCode(), text)), text);
    }

    /** The {@link WtaClientFailure} an exception from {@link WtaClient#run} is. */
    static WtaClientFailure failureOf(IOException ex) {
        WtaClientFailure f = WtaClientFailure.of(ex);
        return f != null ? f : WtaClientFailure.CRASHED;
    }

    /** The receipt for {@code effect} that ran wta and got {@code r}. */
    public static EffectReceipt receipt(SkillEffect effect, WtaResult r) {
        return receipt(effect, r, List.of());
    }

    public static EffectReceipt receipt(SkillEffect effect, WtaResult r, List<ContextFact> extra) {
        List<ContextFact> facts = new ArrayList<>(facts(r));
        facts.addAll(extra);
        if (r.ok()) return EffectReceipt.ok(effect, facts);
        if (r.announced()) {
            // Nothing was deleted; the program stops here, exit 0, and the agent confirms by re-running.
            return EffectReceipt.okAndHalt(effect, WtaCaseRendering.message(r), facts.toArray(ContextFact[]::new));
        }
        return EffectReceipt.failedAndHalt(effect, facts, WtaCaseRendering.message(r));
    }

    /** The {@link SkillEffect.RunWta} handler: this home's wta, the production handlers. */
    public static EffectReceipt run(SkillEffect.RunWta e, EffectContext ctx) {
        WtaClient client;
        try {
            client = WtaClient.forStore(ctx.store());
        } catch (WtaUnavailableException ex) {
            return failure(e, ex.failure(), ex.getMessage());
        }
        return run(e, e.argv(), client, WtaCaseHandlers.defaultHandlers(), ctx);
    }

    /**
     * Run wta for {@code effect} and turn the outcome into its receipt, running the handler
     * of every case that has one. A wta that cannot be run, or whose answer cannot be read,
     * is a FAILED receipt with no catalog case: it names its {@link WtaClientFailure}, with the
     * reason and remedy, and carries exit 21. A handler that fails is FAILED with exit 21.
     */
    public static EffectReceipt run(SkillEffect effect, List<String> argv, WtaClient client,
                                    WtaCaseHandlers handlers, EffectContext ctx) {
        WtaResult r;
        try {
            r = client.run(argv);
        } catch (IOException ex) {
            return failure(effect, failureOf(ex), ex.getMessage());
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
                String msg = "wta " + r.verb() + ": handling " + f.wtaCase().id() + " failed: " + ex.getMessage();
                // The engine's own refusal/error code stands; a failure of ours on an ok outcome is 21.
                if (r.ok()) facts.add(new ContextFact.HaltWithExitCode(WtaCase.CaseClass.ERROR.exitCode(), msg));
                return EffectReceipt.failedAndHalt(effect, facts, msg);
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
     * The process exit code a set of receipts asks for: the refusal code (20) if any wta case
     * on them is a refusal or a failed wta receipt halts with it, else the error code (21) if
     * any case is an error or any wta receipt FAILED (no wta, timeout, crash, no JSON, a
     * contradicting document, an unknown case, a failed handler), else 0. Never 0 for a
     * failed RunWta (MRC-43, C6).
     */
    public static int exitCode(List<EffectReceipt> receipts) {
        List<WtaFinding> fs = new ArrayList<>();
        for (ContextFact.WtaCaseMet m : cases(receipts)) {
            fs.add(new WtaFinding(m.wtaCase(), m.subject(), m.detail(), m.remedy()));
        }
        int refusal = WtaCase.CaseClass.REFUSAL.exitCode();
        int error = WtaCase.CaseClass.ERROR.exitCode();
        int code = WtaResult.exitCodeOf(fs);
        if (code == refusal) return refusal;
        for (EffectReceipt r : receipts) {
            if (!isWta(r) || (r.status() != EffectStatus.FAILED && r.status() != EffectStatus.HALTED)) continue;
            int halt = 0;
            for (ContextFact f : r.facts()) {
                if (f instanceof ContextFact.HaltWithExitCode h && h.code() != 0) { halt = h.code(); break; }
            }
            if (halt == refusal) return refusal;
            code = error;
        }
        return code;
    }

    /** A receipt from running wta: a RunWta, or any effect whose receipt carries a wta case. */
    private static boolean isWta(EffectReceipt r) {
        if (r.effect() instanceof SkillEffect.RunWta) return true;
        for (ContextFact f : r.facts()) if (f instanceof ContextFact.WtaCaseMet) return true;
        return false;
    }
}
