package dev.skillmanager.wta;

import java.io.IOException;

/**
 * wta ran but its answer is not one this skill-manager can read: stdout is not one JSON
 * document, the schema is not {@link WtaResult#SCHEMA}, a case id is not in the generated
 * catalog (the engine and this build disagree about what the cases are), or the exit code
 * is not the one the catalog fixes for the cases reported.
 *
 * <p>Deliberately not a catalog case: it is a fault in the pairing of two builds, not an
 * outcome of the engine, and treating an unknown id as "some refusal" would print a
 * remedy nobody wrote.
 */
public final class WtaProtocolException extends IOException {
    public WtaProtocolException(String message) { super(message); }
    public WtaProtocolException(String message, Throwable cause) { super(message, cause); }
}
