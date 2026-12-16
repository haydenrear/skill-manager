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
 * WTA-WT-LOCKED: the worktree is locked -- /home/x/wts/t-12
 *   remedy: Read the reason; if it no longer applies, `git -C <store> worktree unlock <path>`, then re-run.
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

    /**
     * One sentence for a whole outcome: {@code wta remove refused (exit 20): WTA-WT-LOCKED ...}.
     * A case this build's catalog lacks is named in it too (MRC-43, C6).
     */
    public static String headline(WtaResult r) {
        String head = "wta " + r.verb() + " " + r.outcome().label() + " (exit " + r.exitCode() + ")";
        String s = r.stopping().map(f -> head + ": " + caseLine(f.wtaCase(), f.subject())).orElse(head);
        if (r.unknownCases().isEmpty()) return s;
        List<String> ids = new ArrayList<>();
        for (WtaResult.UnknownCase u : r.unknownCases()) ids.add(u.id());
        return s + (r.stopping().isPresent() ? "; also " : ": ") + WtaClientFailure.UNKNOWN_CASE.id()
                + " " + String.join(", ", ids);
    }

    /**
     * The lines for a case wta reported that this build's catalog lacks: what wta said about
     * it (id, its title, subject, detail, ITS remedy), then the client case and its remedy.
     */
    public static List<String> lines(WtaResult.UnknownCase u) {
        List<String> out = new ArrayList<>(5);
        String head = WtaClientFailure.UNKNOWN_CASE.id() + ": wta reported " + u.id()
                + (u.caseClass().isBlank() ? "" : " (" + u.caseClass() + ")")
                + (u.title().isBlank() ? "" : ": " + u.title());
        out.add(u.subject().isBlank() ? head : head + " -- " + u.subject());
        if (!u.detail().isBlank()) out.add("  detail: " + u.detail());
        if (!u.remedy().isBlank()) out.add("  remedy (wta's): " + u.remedy());
        out.add("  remedy: " + WtaClientFailure.UNKNOWN_CASE.remedy());
        return out;
    }

    /**
     * The whole message a failed receipt carries for {@code r}: the headline, then every case
     * this build could not read, each with wta's remedy -- so nothing wta said is dropped.
     */
    public static String message(WtaResult r) {
        List<String> out = new ArrayList<>();
        out.add(headline(r));
        for (WtaResult.UnknownCase u : r.unknownCases()) out.addAll(lines(u));
        if (r.announcement().isPresent()) out.addAll(announcement(r, null));
        return String.join("\n", out);
    }

    /**
     * MRC-54: the human block for a refused or error answer -- the headline, then every case
     * (id, title, subject, detail, remedy) and every case this build could not read. On a
     * refusal nothing was deleted, and the headline says so. WTA-DIR-UNREADABLE (MRC-56) comes as
     * one case per path that cannot be read: each is printed.
     */
    public static List<String> refusal(WtaResult r) {
        List<String> out = new ArrayList<>();
        out.add(headline(r) + (r.outcome() == WtaResult.Outcome.REFUSED ? " -- nothing was deleted" : ""));
        for (WtaFinding f : r.cases()) for (String l : lines(f)) out.add("  " + l);
        for (WtaResult.UnknownCase u : r.unknownCases()) for (String l : lines(u)) out.add("  " + l);
        return out;
    }

    /**
     * MRC-50: the human block for an announcement (design announce-then-delete §2.1, §7) -- the
     * deletion set, the warning, git's own status lines labelled as information, and LAST the
     * exact command that confirms it: {@code command} with {@code --yes --plan <digest>} (any
     * {@code --yes}/{@code --plan} it carried dropped first). With no {@code command} the last
     * line names the key for the caller's own command. Empty when {@code r} carries none.
     * Nothing here prompts: the caller prints these lines and returns.
     */
    public static List<String> announcement(WtaResult r, List<String> command) {
        WtaAnnouncement a = r.announcement().orElse(null);
        if (a == null) return List.of();
        List<String> out = new ArrayList<>();
        out.add(r.outcome() == WtaResult.Outcome.ANNOUNCED
                ? "wta " + r.verb() + " announced: nothing was deleted. Confirming deletes exactly this set:"
                : "wta " + r.verb() + " " + r.outcome().label() + ": nothing was deleted. The set is now this (a new plan):");
        for (WtaAnnouncement.Worktree w : a.worktrees()) {
            out.add(row("worktree", w.path() + (w.missing() ? " (missing)" : "")
                    + (w.state() == null ? "" : "foreign".equals(w.state())
                            ? " (foreign: no longer this worktree; its directory is kept, only the registration goes)"
                            : " (state: " + w.state() + ")")
                    + (w.locked() == null ? "" : " (locked: " + w.locked() + ")")));
        }
        for (WtaAnnouncement.Branch b : a.branches()) {
            out.add(row("branch", b.ref() + " at " + b.sha() + (b.withStore() ? " (with its store)" : "")
                    + (b.store() == null ? "" : "  [" + b.store() + "]")));
        }
        for (String st : a.stores()) out.add(row("store", st));
        for (WtaAnnouncement.Record rec : a.records()) {
            out.add(row("record", "home " + rec.homeId() + (rec.store() == null ? "" : "  [" + rec.store() + "]")));
        }
        for (String d : a.directories()) out.add(row("directory", d));
        if (a.empty()) out.add("  (nothing: the set is empty)");
        // MRC-58: each deleted worktree's own state, and each deleted store's users and commits only here.
        for (WtaAnnouncement.Worktree w : a.worktrees()) {
            String words = w.words();
            List<String> alarms = w.alarms();
            if (words.isEmpty() && alarms.isEmpty()) continue;
            out.add("  " + (alarms.isEmpty() ? "  " : "!!") + " " + String.format("%-10s", "worktree") + " " + w.path()
                    + (words.isEmpty() ? "" : "  " + words));
            for (String al : alarms) out.add("         !! " + al);
        }
        if (a.storeStates() != null) for (WtaAnnouncement.StoreState st : a.storeStates()) {
            List<String> alarms = st.alarms();
            out.add("  " + (alarms.isEmpty() ? "  " : "!!") + " " + String.format("%-10s", "store") + " " + st.store()
                    + "  [homes " + (st.homes().isEmpty() ? "none recorded" : String.join(", ", st.homes())) + "]"
                    + (st.onlyHere().count() == 0 ? "  no commit only here" : ""));
            for (String al : alarms) out.add("         !! " + al);
        }
        for (WtaAnnouncement.Kept k : a.kept()) {
            out.add(row("kept", (k.kind() == null ? "" : k.kind() + " ") + k.ref() + (k.sha() == null ? "" : " at " + k.sha())
                    + (k.why().isBlank() ? "" : " — " + k.why())));
        }
        out.addAll(inside(a));
        // wta also writes each listed item as a note (for clients before MRC-56): said once, above.
        for (String n : a.notes()) if (a.inside() == null || !n.startsWith("deleted with ")) out.add(row("note", n));
        out.add("WARNING: " + a.warning());
        if (!a.information().isEmpty()) {
            out.add(a.informationNote() != null ? a.informationNote()
                    : "For information only, not a guarantee -- git's own status, which wta did not judge:");
            for (WtaAnnouncement.Information i : a.information()) {
                out.add("  " + i.path());
                out.add("    git status --short:" + (i.status().isEmpty() ? " (clean)" : ""));
                for (String l : i.status()) out.add("      " + l);
                out.add("    git log --oneline @{u}..:" + (i.unpushed().isEmpty() ? " (none)" : ""));
                for (String c : i.unpushed()) out.add("      " + c);
            }
        }
        if (command == null) {
            // No command to name (a caller that did not say what it ran): the key, not a fake command.
            out.add("To delete exactly this set, re-run the command you ran (without --check) adding:");
            out.add("  --yes --plan " + a.plan());
        } else {
            out.add("To delete exactly this set, run:");
            out.add("  " + confirmCommand(command, a.plan()));
        }
        return out;
    }

    /**
     * MRC-56: everything inside each deleted directory, each item with its kind, owner and state;
     * an item carrying an alarm (uncommitted, unpushed, outside users) is marked {@code !!}. The
     * same text as skt's {@code inside_lines}. Empty when the engine sent no listing.
     */
    public static List<String> inside(WtaAnnouncement a) {
        List<String> out = new ArrayList<>();
        if (a.inside() == null) return out;
        for (WtaAnnouncement.Inside d : a.inside()) {
            if (d.items().isEmpty()) {
                out.add(row("inside", d.directory() + ": no git entry or home inside"));
                continue;
            }
            out.add(row("inside", d.directory() + " -- deleted with it, each of these:"));
            for (WtaAnnouncement.Item i : d.items()) {
                List<String> alarms = i.alarms();
                String state = i.state();
                out.add("    " + (alarms.isEmpty() ? "  " : "!!") + " " + String.format("%-10s", i.kind()) + " " + i.path()
                        + "  [" + i.owner() + "]" + (state.isEmpty() ? "" : "  " + state));
                for (String al : alarms) out.add("         !! " + al);
                for (WtaAnnouncement.User u : i.users()) {
                    out.add("         outside user: " + u.path() + " (home " + (u.homeId() == null ? "?" : u.homeId())
                            + (u.branch() == null ? "" : ", " + u.branch().replaceFirst("^refs/heads/", "") + " at "
                                    + (u.tip() == null ? "?" : u.tip().substring(0, Math.min(12, u.tip().length()))))
                            + ", " + (u.state() == null ? "?" : u.state()) + ")");
                }
            }
        }
        return out;
    }

    /** Flags that only announce: wta refuses them beside {@code --yes} (R2E-C1), so a confirm drops them. */
    public static final List<String> ANNOUNCE_ONLY_FLAGS = List.of("--check");

    /**
     * {@code command --yes --plan <digest>}, shell-quoted, any {@code --yes} and {@code --plan} it
     * had dropped, and every announce-only flag of its verb ({@link #ANNOUNCE_ONLY_FLAGS}) with
     * them: wta refuses {@code --check --yes} (MRC-52, R2E-C1). Each is recognised by any prefix
     * wta accepts for it -- {@code --chec}, {@code --ye}, {@code --pl D} (MRC-54, R2F-C3;
     * {@link WtaArgs#withoutConfirm}).
     */
    public static String confirmCommand(List<String> command, String digest) {
        List<String> kept = WtaArgs.withoutConfirm(command);
        kept.add("--yes");
        kept.add("--plan");
        kept.add(digest);
        List<String> quoted = new ArrayList<>(kept.size());
        for (String a : kept) quoted.add(shellQuote(a));
        return String.join(" ", quoted);
    }

    static String shellQuote(String a) {
        if (!a.isEmpty() && a.matches("[A-Za-z0-9_@%+=:,./-]+")) return a;
        return "'" + a.replace("'", "'\"'\"'") + "'";
    }

    private static String row(String kind, String what) {
        return String.format("  %-9s %s", kind, what);
    }
}
