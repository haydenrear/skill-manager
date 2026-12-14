package dev.skillmanager.wta;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * One wta outcome, decoded: the JSON document every verb prints (MRC-30,
 * {@code wta/src/wta/outcome.py}):
 *
 * <pre>
 * {"wta": 1, "verb": "remove", "outcome": "ok" | "refused" | "error", "exit_code": 0 | 20 | 21,
 *  "cases": [{"id", "class", "severity", "title", "subject", "detail", "remedy"}, ...],
 *  "result": {...verb-specific...}}
 * </pre>
 *
 * <p>Decoding is strict, because everything downstream trusts it: a known case's class and
 * severity must be the catalog's, and the outcome and exit code must be the ones the
 * catalog fixes for the cases reported (any refusal: refused/20; else any error: error/21;
 * else ok/0). A document that breaks any of these is a {@link WtaProtocolException}
 * ({@link WtaClientFailure#DISAGREES}), never a guessed outcome.
 *
 * <p><b>A complete document</b> (MRC-48, R2C-C2/C5): {@code wta} is the integer 1;
 * {@code verb} is a string, and the verb run when the caller says which; {@code outcome} is one
 * of ok, refused, error; {@code exit_code} is an integer; {@code cases} is a list of objects each
 * with an {@code id} and a {@code class}; {@code result} is an object; no key appears twice in
 * any object. A document missing any of these is {@link WtaClientFailure#DISAGREES} -- never ok.
 *
 * <p><b>A case id the catalog lacks</b> (a newer wta) does not discard the document
 * (MRC-43, C6): every known case is kept with its remedy, and the unknown one is kept as an
 * {@link UnknownCase} with what wta said about it, named by
 * {@link WtaClientFailure#UNKNOWN_CASE}. The document's outcome must still be at least what
 * its known cases make it; the result is never ok -- skill-manager cannot call clean an
 * outcome it could not read -- so an ok document with an unknown case reads as error/21.
 *
 * <p><b>Meaning, not only shape</b> (MRC-50): this is the check skt's {@code decode_answer}
 * now mirrors (R2D-C1/C2/C6).
 *
 * <p><b>Announced</b> (MRC-50; design announce-then-delete §2.1, §7): a destructive verb run
 * without {@code --yes --plan <digest>} deletes nothing and answers {@code announced}, exit 0.
 * Its cases may not stop it (no refusal, no error), and its result must carry a readable
 * {@link WtaAnnouncement} -- a plan digest, the deletion set and the warning. Such a result is
 * neither {@link #ok()} (nothing was deleted) nor a failure: {@link #announced()}.
 */
public record WtaResult(String verb, Outcome outcome, int exitCode, List<WtaFinding> cases,
                        Map<String, Object> result, List<UnknownCase> unknownCases) {

    /**
     * A case wta reported whose id is not in this build's catalog, as wta described it. Its
     * class is wta's word for it ({@code refusal}, {@code error}, ...), not checked.
     */
    public record UnknownCase(String id, String caseClass, String severity, String title,
                              String subject, String detail, String remedy) {
        public Map<String, Object> toJson() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("id", id);
            out.put("class", caseClass);
            out.put("severity", severity);
            out.put("title", title);
            out.put("subject", subject);
            out.put("detail", detail);
            out.put("remedy", remedy);
            out.put("client_case", WtaClientFailure.UNKNOWN_CASE.id());
            return out;
        }
    }

    /** The document schema this build reads. */
    public static final int SCHEMA = 1;

    /**
     * The verbs that announce (wta {@code plan.run_verb}): only these may answer
     * {@code announced}, and run without {@code --yes} they never answer {@code ok}
     * (MRC-52, R2E-C3/C7; skt's {@code ANNOUNCING_VERBS}).
     */
    public static final java.util.Set<String> ANNOUNCING_VERBS = java.util.Set.of("close-out", "release", "remove");

    /** The catalog case whose presence says a wta announces before it deletes (MRC-49; R2E-C6). */
    public static final String ANNOUNCE_MARK = "WTA-PLAN-REQUIRED";

    private static final ObjectMapper JSON = new ObjectMapper();

    public enum Outcome {
        OK("ok"), REFUSED("refused"), ERROR("error"),
        /** Nothing deleted: the verb named what confirming it would delete (MRC-50). Exit 0. */
        ANNOUNCED("announced");

        private final String label;
        Outcome(String label) { this.label = label; }
        public String label() { return label; }

        static Optional<Outcome> of(String label) {
            for (Outcome o : values()) if (o.label.equals(label)) return Optional.of(o);
            return Optional.empty();
        }
    }

    public WtaResult {
        cases = cases == null ? List.of() : List.copyOf(cases);
        result = result == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(result));
        unknownCases = unknownCases == null ? List.of() : List.copyOf(unknownCases);
    }

    /** A result every case of which the catalog knows. */
    public WtaResult(String verb, Outcome outcome, int exitCode, List<WtaFinding> cases, Map<String, Object> result) {
        this(verb, outcome, exitCode, cases, result, List.of());
    }

    /**
     * Whether the operation completed (warnings and adoptions included) -- and every case it
     * reported is one this build can read.
     */
    public boolean ok() { return outcome == Outcome.OK && unknownCases.isEmpty(); }

    /**
     * Whether wta announced what a destructive verb would delete and deleted nothing (exit 0):
     * the caller renders {@link #announcement()} and returns; it never prompts (design §7).
     */
    public boolean announced() { return outcome == Outcome.ANNOUNCED && unknownCases.isEmpty(); }

    /**
     * The announcement this result carries: an {@code announced} outcome's, or the new one a
     * refusal such as WTA-PLAN-CHANGED carries. Empty when there is none (or it cannot be read
     * on an outcome that did not require one).
     */
    public Optional<WtaAnnouncement> announcement() {
        try {
            return Optional.ofNullable(WtaAnnouncement.read(JSON.valueToTree(result), false));
        } catch (WtaAnnouncement.Unreadable | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    /** The case that stopped the operation -- the first refusal, else the first error. */
    public Optional<WtaFinding> stopping() {
        for (WtaFinding f : cases) if (f.wtaCase().caseClass() == WtaCase.CaseClass.REFUSAL) return Optional.of(f);
        for (WtaFinding f : cases) if (f.wtaCase().caseClass() == WtaCase.CaseClass.ERROR) return Optional.of(f);
        return Optional.empty();
    }

    /** The cases a run met, by catalog case, in the engine's order. */
    public List<WtaCase> wtaCases() {
        List<WtaCase> out = new ArrayList<>(cases.size());
        for (WtaFinding f : cases) out.add(f.wtaCase());
        return out;
    }

    /** The outcome the catalog fixes for a set of cases. */
    public static Outcome outcomeOf(List<WtaFinding> cases) {
        boolean error = false;
        for (WtaFinding f : cases) {
            if (f.wtaCase().caseClass() == WtaCase.CaseClass.REFUSAL) return Outcome.REFUSED;
            if (f.wtaCase().caseClass() == WtaCase.CaseClass.ERROR) error = true;
        }
        return error ? Outcome.ERROR : Outcome.OK;
    }

    /** The exit code the catalog fixes for a set of cases: the class's code of what stopped it, else 0. */
    public static int exitCodeOf(List<WtaFinding> cases) {
        return switch (outcomeOf(cases)) {
            case REFUSED -> WtaCase.CaseClass.REFUSAL.exitCode();
            case ERROR -> WtaCase.CaseClass.ERROR.exitCode();
            case OK, ANNOUNCED -> 0;
        };
    }

    /** A result built from findings (tests and handlers): outcome and exit code come from the catalog. */
    public static WtaResult of(String verb, List<WtaFinding> cases, Map<String, Object> result) {
        return new WtaResult(verb, outcomeOf(cases), exitCodeOf(cases), cases, result);
    }

    /** {@link #decode(String, Integer)} without a process exit code to check against. */
    public static WtaResult decode(String stdout) throws WtaProtocolException {
        return decode(stdout, null);
    }

    /** {@link #decode(String, Integer, java.util.Set)} for a caller that does not know the verb run. */
    public static WtaResult decode(String stdout, Integer processExit) throws WtaProtocolException {
        return decode(stdout, processExit, (java.util.Set<String>) null);
    }

    /** {@link #decode(String, Integer, java.util.Set)} for the one verb run. */
    public static WtaResult decode(String stdout, Integer processExit, String verbRun) throws WtaProtocolException {
        return decode(stdout, processExit, verbRun == null ? null : java.util.Set.of(verbRun));
    }

    private static final ObjectMapper STRICT = new ObjectMapper()
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    /**
     * Decode one wta document.
     *
     * @param stdout      everything wta printed on stdout
     * @param processExit the process's exit code, checked against the document's; null to skip
     * @param verbsRun    the verbs the document may answer (R2C-C5); null to accept any verb
     */
    @SuppressWarnings("unchecked")
    public static WtaResult decode(String stdout, Integer processExit, java.util.Set<String> verbsRun)
            throws WtaProtocolException {
        // No document at all: a crash when the process failed, otherwise "not wta's answer".
        WtaClientFailure noDoc = processExit != null && processExit != 0
                ? WtaClientFailure.CRASHED : WtaClientFailure.NOT_JSON;
        if (stdout == null || stdout.isBlank()) {
            throw new WtaProtocolException(noDoc, "wta printed nothing on stdout (exit " + processExit + ")");
        }
        JsonNode root;
        try {
            // Exactly one document: anything after it (a second document, a stray line some
            // library printed) is not wta's answer (MRC-46, R2B-C9).
            root = JSON.reader().with(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(stdout.strip());
        } catch (Exception e) {
            throw new WtaProtocolException(noDoc, "wta's stdout is not one JSON document: " + clip(stdout), e);
        }
        if (root == null || !root.isObject()) {
            throw new WtaProtocolException(noDoc, "wta's stdout is not a JSON object: " + clip(stdout));
        }
        WtaClientFailure bad = WtaClientFailure.DISAGREES;
        try {
            STRICT.reader().readTree(stdout.strip());
        } catch (Exception e) {
            // It parsed leniently, so what the strict reader refuses is a duplicated key.
            throw new WtaProtocolException(bad, "wta document has a duplicate key: " + e.getMessage().lines()
                    .findFirst().orElse(""), e);
        }
        JsonNode schema = root.path("wta");
        if (!schema.isInt() || schema.intValue() != SCHEMA) {
            throw new WtaProtocolException(bad, "wta document schema " + schema
                    + " is not the schema this skill-manager reads (the integer " + SCHEMA + ")");
        }
        JsonNode verbNode = root.path("verb");
        if (!verbNode.isTextual() || verbNode.asText().isEmpty()) {
            throw new WtaProtocolException(bad, "wta document has no verb (" + verbNode + ")");
        }
        String verb = verbNode.asText();
        if (verbsRun != null && !verbsRun.contains(verb)) {
            throw new WtaProtocolException(bad, "wta answered verb '" + verb + "' to the verb run ("
                    + String.join(" or ", verbsRun) + ")");
        }
        JsonNode outcomeNode = root.path("outcome");
        Outcome outcome = (outcomeNode.isTextual() ? Outcome.of(outcomeNode.asText()) : Optional.<Outcome>empty())
                .orElseThrow(() -> new WtaProtocolException(bad, "wta outcome " + outcomeNode
                        + " is not ok, refused, error or announced"));
        if (!root.path("exit_code").isInt()) {
            throw new WtaProtocolException(bad, "wta document has no integer exit_code (" + root.path("exit_code") + ")");
        }
        int exit = root.path("exit_code").intValue();
        List<WtaFinding> cases = new ArrayList<>();
        List<UnknownCase> unknown = new ArrayList<>();
        JsonNode arr = root.path("cases");
        if (arr.isMissingNode() || arr.isNull()) {
            throw new WtaProtocolException(bad, "wta document has no cases list");
        }
        if (!arr.isArray()) {
            throw new WtaProtocolException(bad, "wta document's cases is not a list");
        }
        int i = 0;
        for (JsonNode c : arr) {
            if (!c.isObject()) {
                throw new WtaProtocolException(bad, "wta document's case " + i + " is not an object: " + c);
            }
            for (String field : List.of("id", "class")) {
                if (!c.path(field).isTextual() || c.path(field).asText().isEmpty()) {
                    throw new WtaProtocolException(bad, "wta document's case " + i + " has no " + field);
                }
            }
            i++;
        }
        JsonNode resultNode = root.path("result");
        if (!resultNode.isObject()) {
            throw new WtaProtocolException(bad, "wta document's result is "
                    + (resultNode.isMissingNode() ? "missing" : "not an object: " + clip(resultNode.toString())));
        }
        if (outcome == Outcome.ANNOUNCED && !ANNOUNCING_VERBS.contains(verb)) {
            // R2E-C7: only a destructive verb announces; its confirm command would be one wta rejects.
            throw new WtaProtocolException(bad, "wta answers 'announced' for '" + verb
                    + "', a verb that cannot announce (only close-out, release, remove do)");
        }
        if (outcome == Outcome.ANNOUNCED || resultNode.has("delete")) {
            // Any deletion set this build renders (WTA-PLAN-CHANGED's new one too) is read strictly (R2E-C2/C4).
            try {
                WtaAnnouncement.read(resultNode, true);
            } catch (WtaAnnouncement.Unreadable e) {
                throw new WtaProtocolException(bad, "wta's " + outcome.label() + " answer's announcement " + e.getMessage());
            }
        }
        for (JsonNode c : arr) {
            String id = c.path("id").asText("");
            String cls = c.path("class").asText("");
            String sev = c.path("severity").asText("");
            var known = WtaCase.byId(id);
            if (known.isEmpty()) {
                unknown.add(new UnknownCase(id.isEmpty() ? "(no id)" : id, cls, sev, c.path("title").asText(""),
                        c.path("subject").asText(""), c.path("detail").asText(""), c.path("remedy").asText("")));
                continue;
            }
            WtaCase wc = known.get();
            if (!wc.caseClass().label().equals(cls)) {
                throw new WtaProtocolException(bad, id + ": wta says class '" + cls + "', the catalog says '"
                        + wc.caseClass().label() + "'");
            }
            if (!sev.isEmpty() && !wc.severity().label().equals(sev)) {
                throw new WtaProtocolException(bad, id + ": wta says severity '" + sev + "', the catalog says '"
                        + wc.severity().label() + "'");
            }
            cases.add(new WtaFinding(wc, c.path("subject").asText(""), c.path("detail").asText(""),
                    c.path("remedy").asText("")));
        }
        Outcome expected = outcomeOf(cases);
        boolean agrees = unknown.isEmpty()
                ? outcome == expected || (expected == Outcome.OK && outcome == Outcome.ANNOUNCED)
                : rank(outcome) >= rank(expected);
        if (!agrees) {
            throw new WtaProtocolException(bad, "wta says outcome '" + outcome.label() + "' but its cases make it '"
                    + expected.label() + "'");
        }
        int fixed = unknown.isEmpty() ? exitCodeOf(cases) : exitCodeOf(outcome);
        if (exit != fixed) {
            throw new WtaProtocolException(bad, "wta says exit_code " + exit + " but the catalog fixes "
                    + fixed + " for its " + (unknown.isEmpty() ? "cases" : "outcome"));
        }
        if (processExit != null && processExit != exit) {
            throw new WtaProtocolException(bad, "wta exited " + processExit + " but its document says exit_code " + exit);
        }
        Map<String, Object> result = JSON.convertValue(resultNode, Map.class);
        if (!unknown.isEmpty() && (outcome == Outcome.OK || outcome == Outcome.ANNOUNCED)) {
            // Completed, by wta's word -- but with a case this build cannot read. Not clean.
            return new WtaResult(verb, Outcome.ERROR, WtaClientFailure.UNKNOWN_CASE.exitCode(), cases, result, unknown);
        }
        return new WtaResult(verb, outcome, exit, cases, result, unknown);
    }

    private static int rank(Outcome o) {
        return switch (o) {
            case OK, ANNOUNCED -> 0;
            case ERROR -> 1;
            case REFUSED -> 2;
        };
    }

    private static int exitCodeOf(Outcome o) {
        return switch (o) {
            case REFUSED -> WtaCase.CaseClass.REFUSAL.exitCode();
            case ERROR -> WtaCase.CaseClass.ERROR.exitCode();
            case OK, ANNOUNCED -> 0;
        };
    }

    /** The document this result decodes from, in wta's own shape (the --json payload). */
    public Map<String, Object> toJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("wta", SCHEMA);
        out.put("verb", verb);
        out.put("outcome", outcome.label());
        out.put("exit_code", exitCode);
        List<Map<String, Object>> cs = new ArrayList<>();
        for (WtaFinding f : cases) cs.add(f.toJson());
        out.put("cases", cs);
        out.put("result", result);
        if (!unknownCases.isEmpty()) {
            List<Map<String, Object>> us = new ArrayList<>();
            for (UnknownCase u : unknownCases) us.add(u.toJson());
            out.put("unknown_cases", us);
        }
        return out;
    }

    static String clip(String s) {
        String t = s.strip();
        return t.length() <= 400 ? t : t.substring(0, 400) + "…";
    }
}
