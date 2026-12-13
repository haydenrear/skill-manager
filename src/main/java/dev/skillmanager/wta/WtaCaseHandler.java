package dev.skillmanager.wta;

import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectContext;

import java.io.IOException;
import java.util.List;

/**
 * What skill-manager does about one case beyond reporting it -- needed only when a case's
 * effect is NEW to skill-manager (a record to update, a binding to move). Every case is
 * already mapped and rendered without one: {@link WtaEffects#receipt} turns any catalog
 * case into a receipt, a {@link ContextFact.WtaCaseMet} and an exit code, by its class.
 *
 * <p>A handler runs after wta returns, inside the effect, and returns extra facts for the
 * receipt. It is registered in {@link WtaCaseHandlers}, one entry per case.
 */
@FunctionalInterface
public interface WtaCaseHandler {
    List<ContextFact> handle(WtaFinding finding, WtaResult result, EffectContext ctx) throws IOException;
}
