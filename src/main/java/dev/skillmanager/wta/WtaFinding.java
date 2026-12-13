package dev.skillmanager.wta;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * One catalog case a wta run met, as wta reported it: the {@link WtaCase} (always a
 * case of the generated catalog -- {@link WtaResult#decode} refuses an id it does not
 * know), what it is about ({@code subject}), the evidence ({@code detail}) and the remedy
 * with its placeholders filled in by the engine.
 *
 * <p>The case's class, severity, title and exit code are not carried: they are the
 * catalog's, read from {@link #wtaCase()}, so the Java side and the engine cannot
 * disagree about them without the decode failing.
 */
public record WtaFinding(WtaCase wtaCase, String subject, String detail, String remedy) {

    public WtaFinding {
        if (wtaCase == null) throw new IllegalArgumentException("a finding needs a catalog case");
        subject = subject == null ? "" : subject;
        detail = detail == null ? "" : detail;
        remedy = remedy == null || remedy.isBlank() ? wtaCase.remedy() : remedy;
    }

    /** A finding with no subject or detail, and the catalog's own remedy text. */
    public static WtaFinding of(WtaCase c) {
        return new WtaFinding(c, "", "", c.remedy());
    }

    /** True for a refusal or an error: the operation did not complete. */
    public boolean stops() {
        return wtaCase.caseClass() == WtaCase.CaseClass.REFUSAL
                || wtaCase.caseClass() == WtaCase.CaseClass.ERROR;
    }

    /** The shape every --json document carries for one case. */
    public Map<String, Object> toJson() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", wtaCase.id());
        out.put("class", wtaCase.caseClass().label());
        out.put("severity", wtaCase.severity().label());
        out.put("exitCode", wtaCase.exitCode());
        out.put("title", wtaCase.title());
        out.put("subject", subject);
        out.put("detail", detail);
        out.put("remedy", remedy);
        return out;
    }
}
