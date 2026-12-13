package dev.skillmanager.wta;

import java.util.ArrayList;
import java.util.List;

/**
 * How a wta case reads to an agent, in one place: the program renderer
 * ({@code ConsoleProgramRenderer}) and the CLI's failure path ({@code SkillManagerCli},
 * for a {@link WtaCaseException}) both print these lines, so the two cannot drift.
 *
 * <p>Text, per case: the case id, its one-line explanation (the catalog title), what it is
 * about, and the remedy, which the engine has already filled in for this subject:
 *
 * <pre>
 * WTA-WORK-STASH: the stash holds entries -- /home/x/repos/r.git
 *   remedy: Apply the stash to a branch and push it (...). Then re-run.
 * </pre>
 *
 * <p>JSON: {@link WtaFinding#toJson()} -- id, class, severity, exitCode, title, subject,
 * detail, remedy.
 */
public final class WtaCaseRendering {

    private WtaCaseRendering() {}

    /** The first line: case id, one-line explanation, and the subject when there is one. */
    public static String caseLine(WtaCase c, String subject) {
        String s = c.id() + ": " + c.title();
        return subject == null || subject.isBlank() ? s : s + " -- " + subject;
    }

    /** Every line one case prints: the case line, the evidence when given, the remedy. */
    public static List<String> lines(WtaCase c, String subject, String detail, String remedy) {
        List<String> out = new ArrayList<>(3);
        out.add(caseLine(c, subject));
        if (detail != null && !detail.isBlank()) out.add("  detail: " + detail);
        out.add("  remedy: " + (remedy == null || remedy.isBlank() ? c.remedy() : remedy));
        return out;
    }

    public static List<String> lines(WtaFinding f) {
        return lines(f.wtaCase(), f.subject(), f.detail(), f.remedy());
    }

    /** One sentence for a whole outcome: {@code wta remove refused (exit 20): WTA-WORK-STASH ...}. */
    public static String headline(WtaResult r) {
        String head = "wta " + r.verb() + " " + r.outcome().label() + " (exit " + r.exitCode() + ")";
        return r.stopping().map(f -> head + ": " + caseLine(f.wtaCase(), f.subject())).orElse(head);
    }
}
