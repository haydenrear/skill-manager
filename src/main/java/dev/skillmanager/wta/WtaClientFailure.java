package dev.skillmanager.wta;

import java.util.ArrayList;
import java.util.List;

/**
 * MRC-43 (step-2 review C6): the ways a {@code RunWta} can fail WITHOUT wta
 * answering with an engine outcome -- wta was not found, did not answer in time, crashed,
 * printed something that is not its document, answered a document that contradicts this
 * build's catalog, or reported a case this build's catalog does not have.
 *
 * <p>These are not engine cases (the engine never got to say anything), so they are not in
 * {@code wta/catalog/cases.yaml}; they are skill-manager's own, named with an
 * {@code SKM-WTA-} id so an agent can tell them from a {@code WTA-} case and grep for them.
 * Every one is class error: exit {@link WtaCase.CaseClass#ERROR}'s code (21), carried on the
 * receipt as a {@code HaltWithExitCode}, so a failed RunWta never exits 0.
 *
 * <p>{@code TIMEOUT} kills wta and every process it started ({@link WtaClient}); wta may
 * have been mid-operation, and its own journal reports that on the next run
 * (WTA-OP-INTERRUPTED).
 */
public enum WtaClientFailure {

    UNAVAILABLE("SKM-WTA-UNAVAILABLE",
            "no wta could be found or started for this home",
            "Run skill-manager from its launcher (it exports SKILL_MANAGER_INSTALL_DIR), or set "
                    + "SKILL_MANAGER_WTA to a wta executable. Then re-run."),
    TIMEOUT("SKM-WTA-TIMEOUT",
            "wta did not answer in time; it and every process it started were killed",
            "Re-run. If it times out again, run the same command yourself (`skt wta <verb> ...`) to see "
                    + "where it stops. wta may have stopped mid-operation: its next run names that "
                    + "(WTA-OP-INTERRUPTED) before it changes anything."),
    CRASHED("SKM-WTA-CRASHED",
            "wta exited without its answer",
            "Read wta's stderr (quoted in the detail), fix what it reports, then re-run. If it is a wta "
                    + "defect, report it with that output."),
    NOT_JSON("SKM-WTA-NOT-JSON",
            "wta exited 0 but its stdout is not its JSON document",
            "Something other than wta answered, or wrote to wta's stdout. Check which wta runs "
                    + "(`skt wta --where`, SKILL_MANAGER_WTA), then re-run."),
    DISAGREES("SKM-WTA-DISAGREES",
            "wta's answer contradicts this skill-manager's catalog (schema, class, outcome or exit code)",
            "wta and skill-manager are from different builds. Re-pin the home's CLI "
                    + "(`skill-manager home shims --home <home>`) or reinstall skill-manager so its bundled "
                    + "wta is the one that runs, then re-run."),
    UNKNOWN_CASE("SKM-WTA-UNKNOWN-CASE",
            "wta reported a case this skill-manager's catalog does not have",
            "wta is newer than this skill-manager. Act on the case's own remedy (wta's, shown with it), "
                    + "then re-pin the home's CLI (`skill-manager home shims --home <home>`) so the two match.");

    private final String id;
    private final String title;
    private final String remedy;

    WtaClientFailure(String id, String title, String remedy) {
        this.id = id;
        this.title = title;
        this.remedy = remedy;
    }

    public String id() { return id; }
    public String title() { return title; }
    public String remedy() { return remedy; }

    /** Always the catalog's error code (21): the operation could not complete. */
    public int exitCode() { return WtaCase.CaseClass.ERROR.exitCode(); }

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
