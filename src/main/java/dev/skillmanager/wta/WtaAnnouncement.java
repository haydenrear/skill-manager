package dev.skillmanager.wta;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.List;

/**
 * MRC-50: what a destructive wta verb announces before it deletes anything (design
 * {@code results/epic-monorepo-cache/design/announce-then-delete.md} §2.1, §7). Run without
 * {@code --yes --plan <digest>}, {@code close-out}, {@code release}, {@code remove} and
 * {@code uninstall} delete nothing and answer outcome {@code announced}, exit 0, with:
 *
 * <pre>
 * "result": {"digest": "&lt;plan digest&gt;",
 *            "delete": {"worktrees": [path], "branches": [{"ref", "sha"}], "stores": [path], "files": [path]},
 *            "kept": [{"subject", "why"}],                                     (optional)
 *            "warning": "&lt;the owner's warning, verbatim&gt;",
 *            "information": [{"worktree", "status": [line], "unpushed": [line] | null, "upstream"}]}  (optional)
 * </pre>
 *
 * <p>{@code digest} may also be given as {@code "plan": "<digest>"}, {@code delete} as
 * {@code deletion_set}, and every field nested under {@code "plan": {...}}. The same reader is
 * skt's ({@code skt.wta.announcement_of}). {@code information} is git's own {@code status
 * --short} and {@code log --oneline @{u}..} per worktree: printed, never judged. A null
 * {@code unpushed} means the worktree has no upstream.
 */
public record WtaAnnouncement(String digest, List<String> worktrees, List<Branch> branches, List<String> stores,
                              List<String> files, List<Kept> kept, String warning, List<Information> information) {

    public record Branch(String ref, String sha) {}

    public record Kept(String subject, String why) {}

    public record Information(String worktree, List<String> status, List<String> unpushed, String upstream) {}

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
        JsonNode base = result;
        if (plan.isObject()) {
            com.fasterxml.jackson.databind.node.ObjectNode merged = plan.deepCopy();
            result.fields().forEachRemaining(e -> { if (!e.getKey().equals("plan")) merged.set(e.getKey(), e.getValue()); });
            base = merged;
        }
        JsonNode digest = base.path("digest");
        if (digest.isMissingNode() && plan.isTextual()) digest = plan;
        JsonNode delete = base.has("delete") ? base.path("delete") : base.path("deletion_set");
        if (!required && digest.isMissingNode() && delete.isMissingNode()) return null;
        if (!digest.isTextual() || digest.asText().isBlank()) throw new Unreadable("has no plan digest (result.digest)");
        if (!delete.isObject()) {
            throw new Unreadable(delete.isMissingNode() ? "has no deletion set (result.delete)"
                    : "has a deletion set that is not an object (result.delete)");
        }
        JsonNode warning = base.path("warning");
        if (!warning.isTextual() || warning.asText().isBlank()) throw new Unreadable("has no warning (result.warning)");
        List<Branch> branches = new ArrayList<>();
        for (JsonNode b : list(delete.path("branches"), "delete.branches")) {
            if (!b.isObject()) throw new Unreadable("has a branch to delete that is not an object");
            String ref = firstText(b, "ref", "branch", "name");
            String sha = firstText(b, "sha", "tip");
            if (ref == null) throw new Unreadable("has a branch to delete with no ref");
            if (sha == null) throw new Unreadable("has a branch to delete (" + ref + ") with no tip sha");
            branches.add(new Branch(ref, sha));
        }
        List<Kept> kept = new ArrayList<>();
        for (JsonNode k : list(base.path("kept"), "kept")) {
            String subject = firstText(k, "subject", "ref", "path");
            kept.add(new Kept(subject == null ? "" : subject, k.path("why").asText("")));
        }
        List<Information> info = new ArrayList<>();
        for (JsonNode i : list(base.path("information"), "information")) {
            String wt = firstText(i, "worktree", "path");
            if (wt == null) throw new Unreadable("has an information entry with no worktree");
            JsonNode unpushed = i.path("unpushed");
            info.add(new Information(wt, lines(i.path("status"), "information.status"),
                    unpushed.isMissingNode() || unpushed.isNull() ? null : lines(unpushed, "information.unpushed"),
                    i.path("upstream").isTextual() ? i.path("upstream").asText() : null));
        }
        return new WtaAnnouncement(digest.asText(), paths(delete.path("worktrees"), "delete.worktrees"), branches,
                paths(delete.path("stores"), "delete.stores"), paths(delete.path("files"), "delete.files"), kept,
                warning.asText().strip(), info);
    }

    public WtaAnnouncement {
        worktrees = List.copyOf(worktrees);
        branches = List.copyOf(branches);
        stores = List.copyOf(stores);
        files = List.copyOf(files);
        kept = List.copyOf(kept);
        information = List.copyOf(information);
    }

    private static List<JsonNode> list(JsonNode n, String what) throws Unreadable {
        List<JsonNode> out = new ArrayList<>();
        if (n.isMissingNode() || n.isNull()) return out;
        if (!n.isArray()) throw new Unreadable("has " + what + " that is not a list");
        n.forEach(out::add);
        return out;
    }

    private static List<String> paths(JsonNode n, String what) throws Unreadable {
        List<String> out = new ArrayList<>();
        for (JsonNode p : list(n, what)) {
            String s = p.isObject() ? firstText(p, "path") : (p.isTextual() ? p.asText() : null);
            if (s == null || s.isBlank()) throw new Unreadable("has an entry of " + what + " that is not a path");
            out.add(s);
        }
        return out;
    }

    private static List<String> lines(JsonNode n, String what) throws Unreadable {
        List<String> out = new ArrayList<>();
        for (JsonNode l : list(n, what)) out.add(l.asText(l.toString()));
        return out;
    }

    private static String firstText(JsonNode n, String... fields) {
        for (String f : fields) {
            JsonNode v = n.path(f);
            if (v.isTextual() && !v.asText().isBlank()) return v.asText();
        }
        return null;
    }
}
