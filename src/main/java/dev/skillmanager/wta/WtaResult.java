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
 * <p>Decoding is strict, because everything downstream trusts it: every case id must be a
 * {@link WtaCase} of the generated catalog, its class and severity must be the catalog's,
 * and the outcome and exit code must be the ones the catalog fixes for the cases reported
 * (any refusal: refused/20; else any error: error/21; else ok/0). A document that breaks
 * any of these is a {@link WtaProtocolException}, never a guessed outcome.
 */
public record WtaResult(String verb, Outcome outcome, int exitCode, List<WtaFinding> cases,
                        Map<String, Object> result) {

    /** The document schema this build reads. */
    public static final int SCHEMA = 1;

    private static final ObjectMapper JSON = new ObjectMapper();

    public enum Outcome {
        OK("ok"), REFUSED("refused"), ERROR("error");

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
    }

    /** Whether the operation completed (warnings and adoptions included). */
    public boolean ok() { return outcome == Outcome.OK; }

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
            case OK -> 0;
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

    /**
     * Decode one wta document.
     *
     * @param stdout      everything wta printed on stdout
     * @param processExit the process's exit code, checked against the document's; null to skip
     */
    @SuppressWarnings("unchecked")
    public static WtaResult decode(String stdout, Integer processExit) throws WtaProtocolException {
        if (stdout == null || stdout.isBlank()) {
            throw new WtaProtocolException("wta printed nothing on stdout (exit " + processExit + ")");
        }
        JsonNode root;
        try {
            root = JSON.readTree(stdout.strip());
        } catch (Exception e) {
            throw new WtaProtocolException("wta's stdout is not one JSON document: " + clip(stdout), e);
        }
        if (root == null || !root.isObject()) {
            throw new WtaProtocolException("wta's stdout is not a JSON object: " + clip(stdout));
        }
        if (!root.path("wta").canConvertToInt() || root.path("wta").asInt() != SCHEMA) {
            throw new WtaProtocolException("wta document schema " + root.path("wta")
                    + " is not the schema this skill-manager reads (" + SCHEMA + ")");
        }
        String verb = root.path("verb").asText("");
        Outcome outcome = Outcome.of(root.path("outcome").asText(""))
                .orElseThrow(() -> new WtaProtocolException("wta outcome " + root.path("outcome")
                        + " is not ok, refused or error"));
        if (!root.path("exit_code").canConvertToInt()) {
            throw new WtaProtocolException("wta document has no integer exit_code");
        }
        int exit = root.path("exit_code").asInt();
        List<WtaFinding> cases = new ArrayList<>();
        JsonNode arr = root.path("cases");
        if (!arr.isMissingNode() && !arr.isArray()) {
            throw new WtaProtocolException("wta document's cases is not a list");
        }
        for (JsonNode c : arr) {
            String id = c.path("id").asText("");
            WtaCase wc = WtaCase.byId(id).orElseThrow(() -> new WtaProtocolException(
                    "wta reported case " + (id.isEmpty() ? "(no id)" : id)
                            + ", which is not in this skill-manager's catalog"
                            + " (wta/catalog/cases.yaml and WtaCase.java disagree with the engine)"));
            String cls = c.path("class").asText("");
            if (!wc.caseClass().label().equals(cls)) {
                throw new WtaProtocolException(id + ": wta says class '" + cls + "', the catalog says '"
                        + wc.caseClass().label() + "'");
            }
            String sev = c.path("severity").asText("");
            if (!sev.isEmpty() && !wc.severity().label().equals(sev)) {
                throw new WtaProtocolException(id + ": wta says severity '" + sev + "', the catalog says '"
                        + wc.severity().label() + "'");
            }
            cases.add(new WtaFinding(wc, c.path("subject").asText(""), c.path("detail").asText(""),
                    c.path("remedy").asText("")));
        }
        Outcome expected = outcomeOf(cases);
        if (outcome != expected) {
            throw new WtaProtocolException("wta says outcome '" + outcome.label() + "' but its cases make it '"
                    + expected.label() + "'");
        }
        if (exit != exitCodeOf(cases)) {
            throw new WtaProtocolException("wta says exit_code " + exit + " but the catalog fixes "
                    + exitCodeOf(cases) + " for its cases");
        }
        if (processExit != null && processExit != exit) {
            throw new WtaProtocolException("wta exited " + processExit + " but its document says exit_code " + exit);
        }
        Map<String, Object> result = root.has("result") && root.get("result").isObject()
                ? JSON.convertValue(root.get("result"), Map.class)
                : Map.of();
        return new WtaResult(verb, outcome, exit, cases, result);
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
        return out;
    }

    static String clip(String s) {
        String t = s.strip();
        return t.length() <= 400 ? t : t.substring(0, 400) + "…";
    }
}
