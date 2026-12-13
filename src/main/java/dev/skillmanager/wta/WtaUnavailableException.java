package dev.skillmanager.wta;

import java.io.IOException;

/**
 * No wta could be found or started for this home. The message names every probe
 * {@link WtaClient#locate} tried and what it saw, so it can be acted on as printed.
 * It is {@link WtaClientFailure#UNAVAILABLE}: exit 21 when it fails a RunWta.
 */
public final class WtaUnavailableException extends IOException {
    private final String remedy;

    public WtaUnavailableException(String message) { this(message, (String) null); }
    public WtaUnavailableException(String message, Throwable cause) {
        super(message, cause);
        this.remedy = null;
    }
    /** A failure whose remedy is more specific than the case's own (e.g. "install uv", R2B-C10). */
    public WtaUnavailableException(String message, String remedy) {
        super(message);
        this.remedy = remedy;
    }

    public WtaClientFailure failure() { return WtaClientFailure.UNAVAILABLE; }

    /** What to do about it: the specific remedy when there is one, else the case's. */
    public String remedy() { return remedy != null ? remedy : failure().remedy(); }
}
