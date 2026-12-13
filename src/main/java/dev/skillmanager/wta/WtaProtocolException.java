package dev.skillmanager.wta;

import java.io.IOException;

/**
 * wta ran but its answer is not one this skill-manager can read: stdout is not one JSON
 * document, the schema is not {@link WtaResult#SCHEMA}, or the class, outcome or exit code
 * is not the one the catalog fixes for the cases reported -- or it did not answer in time.
 *
 * <p>Deliberately not a catalog case: it is a fault in running or pairing wta, not an
 * outcome of the engine. It carries the {@link WtaClientFailure} it is (MRC-43, C6), which
 * names it to the agent and fixes its exit code (21). A case id the catalog lacks is NOT
 * this exception: {@link WtaResult#decode} keeps the rest of the document and names the
 * unknown case ({@link WtaResult#unknownCases()}).
 */
public final class WtaProtocolException extends IOException {

    private final WtaClientFailure failure;

    public WtaProtocolException(WtaClientFailure failure, String message) {
        super(message);
        this.failure = failure;
    }

    public WtaProtocolException(WtaClientFailure failure, String message, Throwable cause) {
        super(message, cause);
        this.failure = failure;
    }

    /** Which client failure this is: TIMEOUT, CRASHED, NOT_JSON or DISAGREES. */
    public WtaClientFailure failure() { return failure; }
}
