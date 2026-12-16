package dev.skillmanager.repo;

import dev.skillmanager.model.MonoRepoManifest;
import org.tomlj.TomlArray;
import org.tomlj.TomlTable;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The {@code [agent]} table of {@code skill-manager-repo.toml} (MRC-14, #477;
 * {@code definitions.source_location}): what a mono-repo says to an agent
 * that opens a session in a home holding it.
 *
 * <pre>
 * [agent]
 * summary      = "one line: what this repository is for"
 * status_lines = ["build: skt moon run cli:build", "..."]   # skt status prints these verbatim
 * notes        = "docs/AGENT-NOTES.md"                      # a markdown file in the repository
 *
 * [agent.entry_points]                                      # what to read first, by name
 * cli = "cli/hello_mono/__main__.py"
 * </pre>
 *
 * <p>The table is advice, so reading it never fails: a key of the wrong
 * shape, a line over the cap or a path that leaves the repository is dropped
 * and named in {@link #problems}, and the manifest still installs. A key this
 * class does not know is kept in {@link #unknown} and reported, not refused.
 *
 * @param declared     whether the manifest holds an {@code [agent]} table
 * @param summary      one line, or null
 * @param statusLines  the lines {@code skt status} prints, at most
 *                     {@link #MAX_STATUS_LINES}, each at most
 *                     {@link #MAX_LINE_LENGTH} characters
 * @param entryPoints  name to repository-relative path, in the order written
 * @param notes        repository-relative path of a markdown file, or null
 * @param unknown      keys this class does not read, as written
 * @param raw          the whole table, as written
 * @param problems     what was dropped or cut, and why
 */
public record RepoAgent(boolean declared, String summary, List<String> statusLines,
                        Map<String, String> entryPoints, String notes,
                        Map<String, Object> unknown, Map<String, Object> raw, List<String> problems) {

    public static final String TABLE = "agent";

    /** How many {@code status_lines} are kept: the report is injected into every session. */
    public static final int MAX_STATUS_LINES = 5;

    /** How long one line (a status line or the summary) may be. */
    public static final int MAX_LINE_LENGTH = 160;

    /** How many {@code entry_points} are kept. */
    public static final int MAX_ENTRY_POINTS = 12;

    private static final Set<String> KNOWN = Set.of("summary", "status_lines", "entry_points", "notes");

    public static final RepoAgent NONE = new RepoAgent(false, null, List.of(), Map.of(), null,
            Map.of(), Map.of(), List.of());

    public RepoAgent {
        statusLines = statusLines == null ? List.of() : List.copyOf(statusLines);
        entryPoints = entryPoints == null ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(entryPoints));
        unknown = unknown == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unknown));
        raw = raw == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(raw));
        problems = problems == null ? List.of() : List.copyOf(problems);
    }

    /** The manifest's {@code [agent]} table; {@link #NONE} when it has none. Never throws. */
    public static RepoAgent of(MonoRepoManifest manifest) {
        return manifest.table(TABLE).map(RepoAgent::parse).orElse(NONE);
    }

    public static RepoAgent parse(TomlTable table) {
        List<String> problems = new ArrayList<>();
        Map<String, Object> raw = plain(table);

        String summary = null;
        Object rawSummary = raw.get("summary");
        if (rawSummary instanceof String s) {
            summary = line(s, "summary", problems);
        } else if (rawSummary != null) {
            problems.add("[agent] summary must be a string; ignored");
        }

        List<String> lines = new ArrayList<>();
        Object rawLines = raw.get("status_lines");
        if (rawLines instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof String s)) {
                    problems.add("[agent] status_lines entry " + item + " is not a string; dropped");
                    continue;
                }
                if (lines.size() == MAX_STATUS_LINES) {
                    problems.add("[agent] status_lines holds " + list.size() + " lines; the first "
                            + MAX_STATUS_LINES + " are kept");
                    break;
                }
                String kept = line(s, "status_lines entry", problems);
                if (kept != null && !kept.isEmpty()) lines.add(kept);
            }
        } else if (rawLines != null) {
            problems.add("[agent] status_lines must be an array of strings; ignored");
        }

        Map<String, String> entries = new LinkedHashMap<>();
        Object rawEntries = raw.get("entry_points");
        if (rawEntries instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> e : map.entrySet()) {
                String name = String.valueOf(e.getKey());
                if (!(e.getValue() instanceof String path)) {
                    problems.add("[agent] entry_points." + name + " must be a path string; dropped");
                    continue;
                }
                String rel = relative(path, "entry_points." + name, problems);
                if (rel == null) continue;
                if (entries.size() == MAX_ENTRY_POINTS) {
                    problems.add("[agent] entry_points holds " + map.size() + " entries; the first "
                            + MAX_ENTRY_POINTS + " are kept");
                    break;
                }
                entries.put(name, rel);
            }
        } else if (rawEntries != null) {
            problems.add("[agent] entry_points must be a table of name = \"path\"; ignored");
        }

        String notes = null;
        Object rawNotes = raw.get("notes");
        if (rawNotes instanceof String s) {
            notes = relative(s, "notes", problems);
        } else if (rawNotes != null) {
            problems.add("[agent] notes must be the path of a markdown file in the repository; ignored");
        }

        Map<String, Object> unknown = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : raw.entrySet()) {
            if (!KNOWN.contains(e.getKey())) unknown.put(e.getKey(), e.getValue());
        }
        return new RepoAgent(true, summary, lines, entries, notes, unknown, raw, problems);
    }

    /**
     * The section {@code repo show --json} and the derived data carry.
     * {@code checkout} resolves the paths so a reader knows which are there.
     */
    public Map<String, Object> describe(Path checkout) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("declared", declared);
        if (!declared) return out;
        out.put("summary", summary);
        out.put("status_lines", statusLines);
        List<Map<String, Object>> entries = new ArrayList<>();
        for (Map.Entry<String, String> e : entryPoints.entrySet()) {
            // MRC-17 (#496): a path that resolves outside the checkout is not an entry.
            if (leaves(checkout, e.getValue())) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            Path abs = checkout.resolve(e.getValue());
            row.put("name", e.getKey());
            row.put("path", e.getValue());
            row.put("absolute_path", abs.toString());
            row.put("present", Files.exists(abs));
            entries.add(row);
        }
        out.put("entry_points", entries);
        Map<String, Object> notesRow = null;
        if (notes != null && !leaves(checkout, notes)) {
            Path abs = checkout.resolve(notes);
            notesRow = new LinkedHashMap<>();
            notesRow.put("path", notes);
            notesRow.put("absolute_path", abs.toString());
            notesRow.put("present", Files.isRegularFile(abs));
        }
        out.put("notes", notesRow);
        out.put("unknown", unknown);
        out.put("raw", raw);
        return out;
    }

    /** Problems a reader of {@code checkout} is told: the parse's, and paths that are not there. */
    public List<String> problemsIn(Path checkout) {
        List<String> out = new ArrayList<>(problems);
        for (Map.Entry<String, String> e : entryPoints.entrySet()) {
            if (leaves(checkout, e.getValue())) {
                out.add("[agent] entry_points." + e.getKey() + " names " + e.getValue()
                        + ", which is a link to a place outside the checkout; it is not shown. "
                        + "Name a file inside the repository in skill-manager-repo.toml");
            } else if (!Files.exists(checkout.resolve(e.getValue()))) {
                out.add("[agent] entry_points." + e.getKey() + " names " + e.getValue()
                        + ", which is not in the checkout");
            }
        }
        if (notes != null && leaves(checkout, notes)) {
            out.add("[agent] notes names " + notes + ", which is a link to a place outside the "
                    + "checkout; it is not shown. Name a file inside the repository in "
                    + "skill-manager-repo.toml");
        } else if (notes != null && !Files.isRegularFile(checkout.resolve(notes))) {
            out.add("[agent] notes names " + notes + ", which is not a file in the checkout");
        }
        return out;
    }

    /**
     * Whether {@code rel}, which is inside {@code checkout} as written,
     * resolves through a symbolic link to a place outside it.
     *
     * <p>MRC-17 (#496): the rule that these are paths inside the repository
     * was checked on the text alone. A link inside the checkout that points
     * out of it passed, was reported present, and was printed to agents as
     * the repository's read-first entry. A path that does not exist, or whose
     * link is broken, leaves nothing: it is reported as not there.
     */
    private static boolean leaves(Path checkout, String rel) {
        try {
            Path root = checkout.toRealPath();
            return !checkout.resolve(rel).toRealPath().startsWith(root);
        } catch (java.io.IOException | RuntimeException notThere) {
            return false;
        }
    }

    /** One printable line, cut to the cap; null when it holds a control character. */
    private static String line(String value, String what, List<String> problems) {
        String s = value.strip();
        for (int i = 0; i < s.length(); i++) {
            if (Character.isISOControl(s.charAt(i))) {
                problems.add("[agent] " + what + " holds a line break or control character; dropped "
                        + "(each is ONE printable line)");
                return null;
            }
        }
        if (s.length() > MAX_LINE_LENGTH) {
            problems.add("[agent] " + what + " is " + s.length() + " characters; cut to " + MAX_LINE_LENGTH);
            s = s.substring(0, MAX_LINE_LENGTH - 1) + "…";
        }
        return s;
    }

    /** A '/'-separated path inside the repository, or null (with a problem) when it is not one. */
    private static String relative(String value, String what, List<String> problems) {
        String s = value.strip().replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        boolean leaves = s.isEmpty() || s.startsWith("/") || s.matches("^[A-Za-z]:.*");
        for (String part : s.split("/")) if (part.equals("..")) leaves = true;
        for (int i = 0; i < s.length() && !leaves; i++) if (Character.isISOControl(s.charAt(i))) leaves = true;
        if (leaves) {
            problems.add("[agent] " + what + " = \"" + value.strip() + "\" is not a path inside the "
                    + "repository; dropped");
            return null;
        }
        return s;
    }

    private static Map<String, Object> plain(TomlTable table) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : table.keySet()) out.put(key, plain(table.get(List.of(key))));
        return out;
    }

    private static Object plain(Object value) {
        if (value instanceof TomlTable t) return plain(t);
        if (value instanceof TomlArray a) {
            List<Object> out = new ArrayList<>();
            for (int i = 0; i < a.size(); i++) out.add(plain(a.get(i)));
            return out;
        }
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Long || value instanceof Double) {
            return value;
        }
        return value.toString();   // dates and times, as written
    }
}
