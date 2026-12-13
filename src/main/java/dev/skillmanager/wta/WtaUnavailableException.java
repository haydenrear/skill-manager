package dev.skillmanager.wta;

import java.io.IOException;

/**
 * No wta could be found or started for this home. The message names every probe
 * {@link WtaClient#locate} tried and what it saw, so it can be acted on as printed.
 * It is {@link WtaClientFailure#UNAVAILABLE}: exit 21 when it fails a RunWta.
 */
public final class WtaUnavailableException extends IOException {
    public WtaUnavailableException(String message) { super(message); }
    public WtaUnavailableException(String message, Throwable cause) { super(message, cause); }

    public WtaClientFailure failure() { return WtaClientFailure.UNAVAILABLE; }

    /** What to do about it. */
    public String remedy() { return failure().remedy(); }
}
