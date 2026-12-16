package dev.skillmanager.repo;

import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.MonoRepoManifest;
import org.tomlj.TomlArray;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The {@code [build]} table of {@code skill-manager-repo.toml} (MRC-13, #476;
 * {@code MonoRepoBuildInternal}: {@code DeclareRepoBuildRunner}).
 *
 * <pre>
 * [build]
 * runner  = "moon"                      # the only runner
 * version = "2.6.8"                     # an exact version: the pin
 * targets = ["cli:build", "workflows:*"]  # optional; which targets agents are shown. Default: all
 * wrap    = "court-capture --"          # optional; a command prefix every run goes under
 * </pre>
 *
 * <p>The table names the runner and nothing about what it runs. The runner's
 * own files ({@code .moon/workspace.yml}, each project's {@code moon.yml}) are
 * the source of truth for projects, tasks, inputs and outputs, and are not
 * translated: the target list is read from the runner.
 *
 * <p>A manifest with no {@code [build]} table has no runner. A table that
 * cannot be read is an error the caller reports; it does not refuse the
 * manifest, whose members install without it.
 *
 * @param runner  {@code "moon"}
 * @param version the pinned version, exact
 * @param targets patterns over {@code <project>:<task>}; empty means every target
 * @param wrap    the prefix as an argument vector; empty when none is set
 */
public record RepoBuild(String runner, String version, List<String> targets, List<String> wrap) {

    public static final String TABLE = "build";
    public static final String MOON = "moon";

    /** The npm package moon is distributed as. */
    public static final String MOON_PACKAGE = "@moonrepo/cli";

    private static final Pattern EXACT_VERSION = Pattern.compile("\\d+\\.\\d+\\.\\d+(?:[-+][0-9A-Za-z.+-]+)?");
    private static final Pattern TARGET_PATTERN = Pattern.compile("(\\*|[A-Za-z0-9_.@/-]+):(\\*|[A-Za-z0-9_.@/-]+)");

    public RepoBuild {
        targets = targets == null ? List.of() : List.copyOf(targets);
        wrap = wrap == null ? List.of() : List.copyOf(wrap);
    }

    /**
     * The manifest's {@code [build]} table, or empty when it has none.
     *
     * @throws IOException when the table is there and cannot be read: an
     *     unknown runner, a version that is not exact, a malformed target
     *     pattern or an unterminated quote in {@code wrap}
     */
    public static Optional<RepoBuild> of(MonoRepoManifest manifest) throws IOException {
        Optional<TomlTable> table = manifest.table(TABLE);
        if (table.isEmpty()) return Optional.empty();
        return Optional.of(parse(table.get(), String.valueOf(manifest.manifestPath())));
    }

    public static RepoBuild parse(TomlTable table, String origin) throws IOException {
        String runner = string(table, "runner", origin);
        if (runner == null || runner.isBlank()) {
            throw new IOException(origin + ": [build] needs runner = \"" + MOON + "\"");
        }
        if (!MOON.equals(runner)) {
            throw new IOException(origin + ": [build] runner \"" + runner + "\" is not supported; the "
                    + "only runner is \"" + MOON + "\"");
        }
        String version = string(table, "version", origin);
        if (version == null || !EXACT_VERSION.matcher(version).matches()) {
            throw new IOException(origin + ": [build] needs version = \"<major>.<minor>.<patch>\", an "
                    + "exact version" + (version == null ? "" : " (found \"" + version + "\")")
                    + ": the runner is pinned, since the settings that share its output store "
                    + "across worktrees are marked unstable upstream");
        }
        List<String> targets = new ArrayList<>();
        Object raw = table.get(List.of("targets"));
        if (raw != null) {
            if (!(raw instanceof TomlArray array)) {
                throw new IOException(origin + ": [build] targets must be an array of "
                        + "\"<project>:<task>\" patterns");
            }
            for (int i = 0; i < array.size(); i++) {
                if (!(array.get(i) instanceof String pattern) || !TARGET_PATTERN.matcher(pattern).matches()) {
                    throw new IOException(origin + ": [build] targets entry " + array.get(i) + " is not "
                            + "\"<project>:<task>\"; either half may be \"*\"");
                }
                targets.add(pattern);
            }
        }
        String wrap = string(table, "wrap", origin);
        return new RepoBuild(runner, version, targets, wrap == null ? List.of() : words(wrap, origin));
    }

    /** Whether agents are shown {@code target} ({@code <project>:<task>}). */
    public boolean exposes(String target) {
        if (targets.isEmpty()) return true;
        int colon = target.indexOf(':');
        if (colon < 0) return false;
        String project = target.substring(0, colon);
        String task = target.substring(colon + 1);
        for (String pattern : targets) {
            int at = pattern.indexOf(':');
            String p = pattern.substring(0, at);
            String t = pattern.substring(at + 1);
            if ((p.equals("*") || p.equals(project)) && (t.equals("*") || t.equals(task))) return true;
        }
        return false;
    }

    /** {@code npm:@moonrepo/cli@<version>}: the pin as the npm backend installs it. */
    public String spec() {
        return "npm:" + MOON_PACKAGE + "@" + version;
    }

    /**
     * The runner as a CLI dependency, so it is provisioned, locked and
     * compared like any pinned CLI a unit declares.
     */
    public CliDependency dependency() {
        return new CliDependency(MOON, spec(), null, null, MOON, true, Map.of());
    }

    private static String string(TomlTable table, String key, String origin) throws IOException {
        Object value = table.get(List.of(key));
        if (value == null) return null;
        if (!(value instanceof String s)) {
            throw new IOException(origin + ": [build] " + key + " must be a string");
        }
        return s.strip();
    }

    /** Split a command prefix into words: whitespace separates, single and double quotes group. */
    static List<String> words(String text, String origin) throws IOException {
        List<String> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        boolean inWord = false;
        char quote = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                else word.append(c);
            } else if (c == '\'' || c == '"') {
                quote = c;
                inWord = true;
            } else if (Character.isWhitespace(c)) {
                if (inWord) out.add(word.toString());
                word.setLength(0);
                inWord = false;
            } else {
                word.append(c);
                inWord = true;
            }
        }
        if (quote != 0) throw new IOException(origin + ": [build] wrap has an unterminated quote");
        if (inWord) out.add(word.toString());
        return out;
    }
}
