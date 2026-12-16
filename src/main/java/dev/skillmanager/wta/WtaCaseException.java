package dev.skillmanager.wta;

/**
 * A wta run ended refused or in error, raised by a caller that is not inside a
 * {@link dev.skillmanager.effects.Program} (inside one, the outcome is a receipt instead:
 * {@link WtaEffects#receipt}). {@code SkillManagerCli} catches it and renders the cases
 * exactly as the program renderer does -- id, one-line explanation, remedy -- and exits
 * with the catalog's code.
 */
public final class WtaCaseException extends RuntimeException {

    private final WtaResult result;

    public WtaCaseException(WtaResult result) {
        super(WtaCaseRendering.headline(result));
        this.result = result;
    }

    public WtaResult result() { return result; }

    /** The catalog's exit code for this outcome (20 refused, 21 error). */
    public int exitCode() { return result.exitCode(); }
}
