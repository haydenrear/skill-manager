package dev.skillmanager.wta;

import java.util.ArrayList;
import java.util.List;

/**
 * MRC-43 (step-2 review C6): the ways a {@code RunWta} can fail WITHOUT wta
 * answering with an engine outcome -- wta was not found, did not answer in time, crashed,
 * printed something that is not its document, answered a document that contradicts this
 * build's catalog, or reported a case this build's catalog does not have.
 *
 * <p>These are not engine cases (the engine never got to say anything): they are the
 * catalog's {@code client:} section ({@link WtaCase.ClientCase}, MRC-45/MRC-46), named with an
 * {@code SKM-WTA-} id so an agent can tell them from a {@code WTA-} case and grep for them.
 * Every one is class error: exit {@link WtaCase.CaseClass#ERROR}'s code (21), carried on the
 * receipt as a {@code HaltWithExitCode}, so a failed RunWta never exits 0.
 *
 * <p>{@code TIMEOUT} kills wta and every process it started ({@link WtaClient}); wta may
 * have been mid-operation. Every act step is idempotent (MRC-49, G5): the next announce names
 * whatever is left, and confirming it finishes the job.
 */
public enum WtaClientFailure {

    // MRC-46 (R2B-C11, DEF-MRC43-002): the text is the catalog's -- wta/catalog/cases.yaml
    // `client:`, generated as WtaCase.ClientCase -- so skt and this client name the same
    // failure with the same id, title, remedy and exit code.
    UNAVAILABLE(WtaCase.ClientCase.UNAVAILABLE),
    TIMEOUT(WtaCase.ClientCase.TIMEOUT),
    CRASHED(WtaCase.ClientCase.CRASHED),
    NOT_JSON(WtaCase.ClientCase.NOT_JSON),
    DISAGREES(WtaCase.ClientCase.DISAGREES),
    UNKNOWN_CASE(WtaCase.ClientCase.UNKNOWN_CASE);

    private final WtaCase.ClientCase clientCase;
    private final String id;
    private final String title;
    private final String remedy;

    WtaClientFailure(WtaCase.ClientCase clientCase) {
        this.clientCase = clientCase;
        this.id = clientCase.id();
        this.title = clientCase.title();
        this.remedy = clientCase.remedy();
    }

    /** The catalog's client case this failure is. */
    public WtaCase.ClientCase clientCase() { return clientCase; }

    public String id() { return id; }
    public String title() { return title; }
    public String remedy() { return remedy; }

    /** The catalog's code for every client case (21): the operation could not complete. */
    public int exitCode() { return clientCase.exitCode(); }

    /** The lines an agent reads: id and explanation, the evidence, the remedy. */
    public List<String> lines(String detail) {
        return lines(detail, remedy);
    }

    /** {@link #lines(String)} with a remedy more specific than the case's own. */
    public List<String> lines(String detail, String specificRemedy) {
        List<String> out = new ArrayList<>(3);
        out.add(id + ": " + title);
        if (detail != null && !detail.isBlank()) out.add("  detail: " + detail);
        out.add("  remedy: " + (specificRemedy == null || specificRemedy.isBlank() ? remedy : specificRemedy));
        return out;
    }

    /**
     * The failure a wta exception is, or null when it is not one: a
     * {@link WtaProtocolException} or a {@link WtaUnavailableException}.
     */
    public static WtaClientFailure of(Throwable t) {
        if (t instanceof WtaProtocolException p) return p.failure();
        if (t instanceof WtaUnavailableException u) return u.failure();
        return null;
    }

    /** {@link #lines} as one message. */
    public String render(String detail) {
        return String.join("\n", lines(detail));
    }
}
