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
 *            "inside": [{"directory", "items": [{"kind", "path", ...}]}]   (MRC-56, {@link #inside()}),
 *            "warning": "&lt;the owner's warning, verbatim&gt;",
 *            "information": {"note": "&lt;for information only ...&gt;",
 *                            "worktrees": [{"path", "status": text, "unpushed": text}]},
 *            "confirm": ..., "text": ...}
 * </pre>
 *
 * <p>{@code plan}, {@code delete} and {@code warning} are required. {@code information} is git's
 * own {@code status --short} and {@code log --oneline @{u}..} per worktree: printed, never judged.
 * The same reader is skt's ({@code skt.wta.announcement_of}).
 *
 * <p><b>Strict</b> (MRC-52, step-2e review R2E-C2/C4): {@code delete} holds exactly the five
 * kinds above ({@link #DELETE_KINDS}), each a list -- an extra kind is a deletion this build
 * cannot show, so it is {@link Unreadable}, never "(nothing: the set is empty)"; a missing one
 * likewise. {@code information} is required: an object with a {@code worktrees} list, each entry
 * carrying {@code status} and {@code unpushed} as text (a list of text is taken as lines) --
 * missing or of another type is {@link Unreadable}, never "(clean)". A worktree whose
 * {@code state} is neither present nor missing is shown with the state wta gave it.
 */
public record WtaAnnouncement(String plan, List<Worktree> worktrees, List<Branch> branches, List<String> stores,
                              List<Record> records, List<String> directories, List<Kept> kept, List<String> notes,
                              String warning, String informationNote, List<Information> information,
                              List<Inside> inside) {

    /**
     * MRC-56's {@code result.inside} item kinds ({@code wta/src/wta/plan.py} {@code inventory}): every
     * git entry and home inside a directory the verb deletes. Any other kind is {@link Unreadable}.
     */
    public static final List<String> INSIDE_KINDS = List.of("home", "worktree", "repository", "store", "gitlink");

    /**
     * MRC-56: one directory the verb deletes and everything inside it, each with its state.
     * {@link WtaAnnouncement#inside()} is null only when the engine sent no {@code inside} at all (an
     * engine before MRC-56); JSON null or any malformed entry is {@link Unreadable}, never "nothing".
     */
    public record Inside(String directory, List<Item> items) {
        public Inside { items = List.copyOf(items); }
    }

    /** A worktree outside the deleted directory that uses a store inside it. */
    public record User(String path, String id, String state, String homeId, String homeBy, String branch, String tip) {}

    /**
     * One listed item. Git state ({@code branch}, {@code tip}, {@code upstream}, {@code unpushed},
     * {@code changes}, {@code untracked}, {@code status}) is null where wta gave none.
     */
    public record Item(String kind, String path, List<String> foundBy, List<String> homeIds, String store,
                       String registration, String registeredAt, String homeId, String homeBy, List<String> homes,
                       int refs, int unreadableRefs, List<User> users, boolean hasState, String branch, String tip,
                       String upstream, Integer unpushed, Integer changes, Integer untracked, String status) {
        public Item {
            foundBy = List.copyOf(foundBy);
            homeIds = List.copyOf(homeIds);
            homes = List.copyOf(homes);
            users = List.copyOf(users);
        }

        /** What an agent must not miss: uncommitted, unpushed, no upstream, outside users, a registration not here. */
        public List<String> alarms() {
            List<String> out = new ArrayList<>();
            if (hasState && List.of("worktree", "repository", "gitlink").contains(kind)) {
                if (status != null && status.startsWith("git exited")) out.add("its state cannot be read: " + status);
                if (changes != null && changes > 0) out.add(changes + " UNCOMMITTED change(s)");
                if (untracked != null && untracked > 0) out.add(untracked + " untracked file(s)");
                if (unpushed != null && unpushed > 0) out.add(unpushed + " UNPUSHED commit(s) (vs " + upstream + ")");
                else if (tip != null && upstream == null) out.add("no upstream: its commits may exist only here");
            }
            if ("worktree".equals(kind) && registration != null && !"here".equals(registration)) {
                out.add("elsewhere".equals(registration)
                        ? "registered at another path (" + registeredAt + ") in " + store
                        : "registration " + registration + " (" + store + ")");
            }
            if (List.of("repository", "store").contains(kind)) {
                if (unreadableRefs > 0) out.add(unreadableRefs + " UNREADABLE ref(s)");
                if (!users.isEmpty()) out.add("USED BY " + users.size() + " worktree(s) OUTSIDE: deleting it breaks them");
            }
            return out;
        }

        /** Whose it is, and how wta found that. */
        public String owner() {
            if ("home".equals(kind)) {
                return (homeIds.isEmpty() ? "" : "home " + String.join(", ", homeIds) + ", ")
                        + "found by " + (foundBy.isEmpty() ? "?" : String.join(", ", foundBy));
            }
            if (homeId != null) return "home " + homeId + " (by " + (homeBy == null ? "?" : homeBy) + ")";
            if (!homes.isEmpty()) return "homes " + String.join(", ", homes);
            return "no home recorded";
        }

        /** git's state in words, without the alarms. */
        public String state() {
            List<String> w = new ArrayList<>();
            if (hasState && (branch != null || tip != null)) {
                w.add((branch == null ? "detached" : branch.replaceFirst("^refs/heads/", "")) + " at "
                        + (tip == null ? "?" : tip.substring(0, Math.min(12, tip.length()))));
            }
            if (hasState && List.of("worktree", "repository", "gitlink").contains(kind) && alarms().isEmpty()) {
                w.add("clean, nothing unpushed");
            }
            if ("worktree".equals(kind) && "here".equals(registration)) w.add("registered in " + store);
            if (List.of("repository", "store").contains(kind)) w.add(refs + " ref(s)");
            return String.join("; ", w);
        }
    }

    /** The deletion kinds MRC-49's engine announces ({@code Plan.delete}); no other is read. */
    public static final java.util.List<String> DELETE_KINDS =
            java.util.List.of("worktrees", "branches", "stores", "records", "directories");

    /**
     * {@code locked} is the lock reason, or null. {@code state} is wta's word for a state other
     * than present or missing (shown as given), else null.
     */
    public record Worktree(String path, boolean missing, String locked, String state) {
        public Worktree(String path, boolean missing, String locked) { this(path, missing, locked, null); }
    }

    /** {@code sha} is the tip the branch will be deleted at (G1: {@code update-ref -d <ref> <sha>}). */
    public record Branch(String store, String ref, String sha, boolean withStore) {}

    public record Record(String store, String homeId) {}

    /**
     * A branch wta keeps ({@code kind} null), or (MRC-51) a directory it keeps (WTA-WT-KEPT):
     * {@code ref} is then the path, {@code sha} null and {@code kind} names which. A nested home
     * is no longer kept: since MRC-56 it is listed in {@link #inside()}. Any kind is shown as given.
     */
    public record Kept(String ref, String sha, String why, String kind) {
        public Kept(String ref, String sha, String why) { this(ref, sha, why, null); }
    }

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
        List<String> unknownKinds = new ArrayList<>();
        delete.fieldNames().forEachRemaining(k -> { if (!DELETE_KINDS.contains(k)) unknownKinds.add(k); });
        if (!unknownKinds.isEmpty()) {
            java.util.Collections.sort(unknownKinds);
            throw new Unreadable("names a deletion kind this build does not know (result.delete."
                    + String.join(", result.delete.", unknownKinds) + "); it cannot show that set, so it cannot be confirmed");
        }
        for (String kind : DELETE_KINDS) {
            if (!delete.has(kind)) throw new Unreadable("has no result.delete." + kind);
            // R2F-C5: JSON null is not "nothing to delete" -- it is a set this build cannot show.
            if (!delete.get(kind).isArray()) {
                throw new Unreadable("has result.delete." + kind + " that is "
                        + (delete.get(kind).isNull() ? "null" : delete.get(kind).getNodeType().name().toLowerCase())
                        + ", not a list");
            }
        }
        JsonNode warning = result.path("warning");
        if (!warning.isTextual() || warning.asText().isBlank()) throw new Unreadable("has no warning (result.warning)");

        List<Worktree> worktrees = new ArrayList<>();
        for (JsonNode w : list(delete.path("worktrees"), "delete.worktrees")) {
            String path = w.isTextual() ? w.asText() : text(w, "path");
            if (path == null) throw new Unreadable("has a worktree to delete with no path");
            JsonNode st = w.path("state");
            if (!st.isMissingNode() && !st.isNull() && !st.isTextual()) {
                throw new Unreadable("has a worktree to delete (" + path + ") whose state is not text");
            }
            String state = text(w, "state");
            worktrees.add(new Worktree(path, "missing".equals(state), text(w, "locked"),
                    state == null || state.equals("present") || state.equals("missing") ? null : state));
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
            if (!k.isObject()) throw new Unreadable("has a kept entry that is not an object");
            String ref = text(k, "ref");
            if (ref == null) throw new Unreadable("has a kept entry with no ref");
            for (String key : List.of("sha", "kind", "why")) {
                JsonNode v = k.path(key);
                if (!v.isMissingNode() && !v.isNull() && !v.isTextual()) {
                    throw new Unreadable("has a kept entry (" + ref + ") whose " + key + " is not text");
                }
            }
            kept.add(new Kept(ref, text(k, "sha"), k.path("why").asText(""), text(k, "kind")));
        }
        JsonNode info = result.path("information");
        List<Information> information = new ArrayList<>();
        if (info.isMissingNode() || info.isNull()) {
            throw new Unreadable("has no information (result.information): git's status lines are not optional");
        }
        if (!info.isObject()) throw new Unreadable("has information that is not an object (result.information)");
        String note = text(info, "note");
        if (!info.path("worktrees").isArray()) throw new Unreadable("has no information.worktrees list");
        for (JsonNode i : list(info.path("worktrees"), "information.worktrees")) {
            String path = text(i, "path");
            if (path == null) throw new Unreadable("has an information entry with no path");
            information.add(new Information(path, lines(i, "status", path), lines(i, "unpushed", path)));
        }
        return new WtaAnnouncement(plan.asText(), worktrees, branches,
                strings(delete.path("stores"), "delete.stores"), records,
                strings(delete.path("directories"), "delete.directories"), kept,
                strings(result.path("notes"), "notes"), warning.asText().strip(), note, information,
                inside(result));
    }

    /** MRC-56's {@code result.inside}, read strictly (the same reader as skt's {@code inside_of}). */
    static List<Inside> inside(JsonNode result) throws Unreadable {
        if (!result.has("inside")) return null;
        JsonNode raw = result.get("inside");
        if (!raw.isArray()) {
            throw new Unreadable("has result.inside that is " + (raw.isNull() ? "null" : raw.getNodeType().name().toLowerCase())
                    + ", not a list");
        }
        List<Inside> out = new ArrayList<>();
        for (JsonNode e : raw) {
            if (!e.isObject()) throw new Unreadable("has a result.inside entry that is not an object");
            String dir = text(e, "directory");
            if (dir == null) throw new Unreadable("has a result.inside entry with no directory");
            if (!e.path("items").isArray()) throw new Unreadable("has result.inside for " + dir + " with no items list");
            List<Item> items = new ArrayList<>();
            for (JsonNode i : e.path("items")) {
                if (!i.isObject()) throw new Unreadable("has an item inside " + dir + " that is not an object");
                String kind = i.path("kind").isTextual() ? i.path("kind").asText() : null;
                if (kind == null || !INSIDE_KINDS.contains(kind)) {
                    throw new Unreadable("names an item kind this build does not know inside " + dir + " (" + kind
                            + "); it cannot show that item, so the set cannot be confirmed");
                }
                String path = text(i, "path");
                if (path == null) throw new Unreadable("has a " + kind + " inside " + dir + " with no path");
                String what = "a " + kind + " inside " + dir + " (" + path + ")";
                List<User> users = new ArrayList<>();
                for (JsonNode u : list(i.path("users"), what + " users")) {
                    String up = text(u, "path");
                    if (up == null) throw new Unreadable("has a user of " + path + " with no path");
                    users.add(new User(up, optText(u, "id", what), optText(u, "state", what), optText(u, "home_id", what),
                            optText(u, "home_by", what), optText(u, "branch", what), optText(u, "tip", what)));
                }
                items.add(new Item(kind, path, strings(i.path("found_by"), what + " found_by"),
                        strings(i.path("home_ids"), what + " home_ids"), optText(i, "store", what),
                        optText(i, "registration", what), optText(i, "registered_at", what), optText(i, "home_id", what),
                        optText(i, "home_by", what), strings(i.path("homes"), what + " homes"),
                        size(i, "refs", what), size(i, "unreadable_refs", what), users, i.has("status"),
                        optText(i, "branch", what), optText(i, "tip", what), optText(i, "upstream", what),
                        optInt(i, "unpushed", what), optInt(i, "changes", what), optInt(i, "untracked", what),
                        optText(i, "status", what)));
            }
            out.add(new Inside(dir, items));
        }
        return out;
    }

    private static String optText(JsonNode n, String key, String what) throws Unreadable {
        JsonNode v = n.path(key);
        if (v.isMissingNode() || v.isNull()) return null;
        if (!v.isTextual()) throw new Unreadable("has " + what + " whose " + key + " is not text");
        return v.asText();
    }

    private static Integer optInt(JsonNode n, String key, String what) throws Unreadable {
        JsonNode v = n.path(key);
        if (v.isMissingNode() || v.isNull()) return null;
        if (!v.isIntegralNumber()) throw new Unreadable("has " + what + " whose " + key + " is not a number");
        return v.asInt();
    }

    private static int size(JsonNode n, String key, String what) throws Unreadable {
        JsonNode v = n.path(key);
        if (v.isMissingNode() || v.isNull()) return 0;
        if (!v.isObject()) throw new Unreadable("has " + what + " whose " + key + " is not an object");
        return v.size();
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
        inside = inside == null ? null : List.copyOf(inside);
    }

    /** Listed items (across directories) that carry an alarm ({@link Item#alarms()}). */
    public int insideAlarms() {
        int n = 0;
        if (inside != null) for (Inside d : inside) for (Item i : d.items()) if (!i.alarms().isEmpty()) n++;
        return n;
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

    /**
     * git's output as wta passes it: one newline-joined string (a list of text is taken as lines).
     * Missing, or of any other type, is {@link Unreadable} -- never an empty list, which would
     * render as "(clean)" or "(none)" (R2E-C4).
     */
    private static List<String> lines(JsonNode entry, String key, String path) throws Unreadable {
        JsonNode n = entry.path(key);
        List<String> out = new ArrayList<>();
        if (n.isMissingNode()) throw new Unreadable("has an information entry for " + path + " with no " + key);
        if (n.isArray()) {
            for (JsonNode l : n) {
                if (!l.isTextual()) {
                    throw new Unreadable("has an information entry for " + path + " whose " + key + " is not text");
                }
                if (!l.asText().isBlank()) out.add(l.asText());
            }
        } else if (n.isTextual()) {
            for (String l : n.asText().split("\n", -1)) if (!l.isBlank()) out.add(l);
        } else {
            throw new Unreadable("has an information entry for " + path + " whose " + key + " is not text");
        }
        return out;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.path(field);
        return v.isTextual() && !v.asText().isBlank() ? v.asText() : null;
    }
}
