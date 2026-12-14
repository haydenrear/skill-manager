package dev.skillmanager.wta;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * MRC-50: what a destructive wta verb announces before it deletes anything (design
 * {@code results/epic-monorepo-cache/design/announce-then-delete.md} §2.1, §7). Run without
 * {@code --yes --plan <plan>}, {@code close-out}, {@code release} and {@code remove} delete
 * nothing and answer outcome {@code announced}, exit 0. WTA-PLAN-CHANGED (a refusal) carries the
 * NEW announcement in the same keys. The shape is MRC-49's engine ({@code wta/src/wta/plan.py},
 * {@code announcement}), read strictly:
 *
 * <pre>
 * "result": {"plan": "&lt;digest: the value of --plan&gt;",
 *            "delete": {"worktrees":   [{"path", "state", "locked", ...}],
 *                       "branches":    [{"store", "ref", "sha", "with_store"}],
 *                       "stores":      [path],
 *                       "records":     [{"store", "home_id"}],
 *                       "directories": [path]},
 *            "kept": [{"store", "ref", "sha", "why"}], "notes": [text],
 *            "warning": "&lt;the owner's warning, verbatim&gt;",
 *            "information": {"note": "&lt;for information only ...&gt;",
 *                            "worktrees": [{"path", "status": text, "unpushed": text}]},
 *            "confirm": ..., "text": ...}
 * </pre>
 *
 * <p>{@code plan}, {@code delete} and {@code warning} are required. {@code information} is git's
 * own {@code status --short} and {@code log --oneline @{u}..} per worktree: printed, never judged.
 * The same reader is skt's ({@code skt.wta.announcement_of}).
 */
public record WtaAnnouncement(String plan, List<Worktree> worktrees, List<Branch> branches, List<String> stores,
                              List<Record> records, List<String> directories, List<Kept> kept, List<String> notes,
                              String warning, String informationNote, List<Information> information) {

    /** {@code locked} is the lock reason, or null. */
    public record Worktree(String path, boolean missing, String locked) {}

    /** {@code sha} is the tip the branch will be deleted at (G1: {@code update-ref -d <ref> <sha>}). */
    public record Branch(String store, String ref, String sha, boolean withStore) {}

    public record Record(String store, String homeId) {}

    public record Kept(String ref, String sha, String why) {}

    public record Information(String path, List<String> status, List<String> unpushed) {}

    /** An announcement that is not one: its message names what is missing. */
    static final class Unreadable extends Exception {
        Unreadable(String message) { super(message); }
    }

    /**
     * The announcement {@code result} carries, or null when it carries none. With {@code required}
     * (an {@code announced} outcome) a missing one is {@link Unreadable}.
     */
    static WtaAnnouncement read(JsonNode result, boolean required) throws Unreadable {
        if (result == null || !result.isObject()) {
            if (required) throw new Unreadable("has no result object");
            return null;
        }
        JsonNode plan = result.path("plan");
        JsonNode delete = result.path("delete");
        if (!required && delete.isMissingNode()) return null;
        if (!plan.isTextual() || plan.asText().isBlank()) throw new Unreadable("has no plan digest (result.plan)");
        if (!delete.isObject()) {
            throw new Unreadable(delete.isMissingNode() ? "has no deletion set (result.delete)"
                    : "has a deletion set that is not an object (result.delete)");
        }
        JsonNode warning = result.path("warning");
        if (!warning.isTextual() || warning.asText().isBlank()) throw new Unreadable("has no warning (result.warning)");

        List<Worktree> worktrees = new ArrayList<>();
        for (JsonNode w : list(delete.path("worktrees"), "delete.worktrees")) {
            String path = w.isTextual() ? w.asText() : text(w, "path");
            if (path == null) throw new Unreadable("has a worktree to delete with no path");
            worktrees.add(new Worktree(path, "missing".equals(text(w, "state")), text(w, "locked")));
        }
        List<Branch> branches = new ArrayList<>();
        for (JsonNode b : list(delete.path("branches"), "delete.branches")) {
            String ref = text(b, "ref");
            String sha = text(b, "sha");
            if (ref == null) throw new Unreadable("has a branch to delete with no ref");
            if (sha == null) throw new Unreadable("has a branch to delete (" + ref + ") with no tip sha");
            branches.add(new Branch(text(b, "store"), ref, sha, b.path("with_store").asBoolean(false)));
        }
        List<Record> records = new ArrayList<>();
        for (JsonNode r : list(delete.path("records"), "delete.records")) {
            String home = text(r, "home_id");
            if (home == null) throw new Unreadable("has a record to delete with no home_id");
            records.add(new Record(text(r, "store"), home));
        }
        List<Kept> kept = new ArrayList<>();
        for (JsonNode k : list(result.path("kept"), "kept")) {
            kept.add(new Kept(String.valueOf(text(k, "ref")), text(k, "sha"), k.path("why").asText("")));
        }
        JsonNode info = result.path("information");
        String note = null;
        List<Information> information = new ArrayList<>();
        if (!info.isMissingNode() && !info.isNull()) {
            if (!info.isObject()) throw new Unreadable("has information that is not an object (result.information)");
            note = text(info, "note");
            for (JsonNode i : list(info.path("worktrees"), "information.worktrees")) {
                String path = text(i, "path");
                if (path == null) throw new Unreadable("has an information entry with no path");
                information.add(new Information(path, lines(i.path("status")), lines(i.path("unpushed"))));
            }
        }
        return new WtaAnnouncement(plan.asText(), worktrees, branches,
                strings(delete.path("stores"), "delete.stores"), records,
                strings(delete.path("directories"), "delete.directories"), kept,
                strings(result.path("notes"), "notes"), warning.asText().strip(), note, information);
    }

    public WtaAnnouncement {
        worktrees = List.copyOf(worktrees);
        branches = List.copyOf(branches);
        stores = List.copyOf(stores);
        records = List.copyOf(records);
        directories = List.copyOf(directories);
        kept = List.copyOf(kept);
        notes = List.copyOf(notes);
        information = List.copyOf(information);
    }

    /** True when confirming would delete nothing. */
    public boolean empty() {
        return worktrees.isEmpty() && branches.isEmpty() && stores.isEmpty() && records.isEmpty() && directories.isEmpty();
    }

    private static List<JsonNode> list(JsonNode n, String what) throws Unreadable {
        List<JsonNode> out = new ArrayList<>();
        if (n.isMissingNode() || n.isNull()) return out;
        if (!n.isArray()) throw new Unreadable("has " + what + " that is not a list");
        n.forEach(out::add);
        return out;
    }

    private static List<String> strings(JsonNode n, String what) throws Unreadable {
        List<String> out = new ArrayList<>();
        for (JsonNode p : list(n, what)) {
            if (!p.isTextual() || p.asText().isBlank()) throw new Unreadable("has an entry of " + what + " that is not text");
            out.add(p.asText());
        }
        return out;
    }

    /** git's output as wta passes it: one newline-joined string (a list is taken as lines too). */
    private static List<String> lines(JsonNode n) {
        List<String> out = new ArrayList<>();
        if (n.isArray()) {
            n.forEach(l -> out.add(l.asText(l.toString())));
        } else if (n.isTextual()) {
            for (String l : n.asText().split("\n", -1)) if (!l.isBlank()) out.add(l);
        }
        return out;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }
}
