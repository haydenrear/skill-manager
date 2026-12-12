package dev.skillmanager.wta;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The catalog check for the Java side (GOAL-errors-are-cataloged-effects, metric a): in a
 * path MIGRATED onto wta, every refusal is a catalog case. A refusal written as a string
 * literal -- an exception message, a failed receipt, an exit-code halt, an error line --
 * is a violation unless the same statement names a {@link WtaCase} (by constant or by a
 * {@code WTA-} id the catalog has), or the exact string is on {@link #ALLOWLIST}.
 *
 * <p>An id that LOOKS like a case ({@code "WTA-..."}) but is not in the catalog is a
 * violation too, and so is an allowlist entry that no migrated path still contains: the
 * allowlist only shrinks.
 *
 * <p><b>Both lists start empty</b> (MRC-32: plumbing only, nothing migrated). A ticket that
 * moves a path onto wta (MRC-34..37) adds the path to {@link #MIGRATED_PATHS}; the check
 * then holds that path to the catalog from that commit on. {@code WtaRefusalLintTest} runs
 * it over the repository, so a violation fails {@code jbang RunTests.java}.
 */
public final class WtaRefusalLint {

    private WtaRefusalLint() {}

    /**
     * Source files (relative to the repository root) whose refusals must all be catalog
     * cases. Add a path when its command is migrated onto wta.
     */
    public static final List<String> MIGRATED_PATHS = List.of();

    /**
     * Exact refusal strings in migrated paths that are knowingly NOT cases, each with its
     * reason in a comment beside it. Empty: an entry here is a debt, not a convenience.
     */
    public static final Set<String> ALLOWLIST = Set.of();

    /** A call or construction whose string argument is a refusal the agent reads. */
    static final Pattern REFUSAL_SITE = Pattern.compile(
            "(throw\\s+new\\s+\\w*(Exception|Error)\\s*\\("
                    + "|EffectReceipt\\.(failed|failedAndHalt|okAndHalt|halted|partial)\\s*\\("
                    + "|new\\s+ContextFact\\.HaltWithExitCode\\s*\\("
                    + "|Log\\.(error|warn)\\s*\\()");
    static final Pattern STRING_LITERAL = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    static final Pattern CASE_ID = Pattern.compile("WTA-[A-Z0-9]+(?:-[A-Z0-9]+)+");
    static final Pattern CASE_CONSTANT = Pattern.compile("\\bWtaCase\\.[A-Z][A-Z0-9_]*\\b");

    /** One refusal string that is not a case. */
    public record Violation(String path, int line, String text, String why) {
        @Override public String toString() { return path + ":" + line + ": " + why + ": \"" + text + "\""; }
    }

    /** Run the check over the declared migrated paths and allowlist, under {@code repoRoot}. */
    public static List<Violation> check(Path repoRoot) throws IOException {
        return check(repoRoot, MIGRATED_PATHS, ALLOWLIST);
    }

    public static List<Violation> check(Path repoRoot, List<String> migrated, Set<String> allowlist)
            throws IOException {
        List<Violation> out = new ArrayList<>();
        Set<String> allowUsed = new LinkedHashSet<>();
        for (String rel : migrated) {
            Path file = repoRoot.resolve(rel);
            if (!Files.isRegularFile(file)) {
                out.add(new Violation(rel, 0, rel, "a migrated path that does not exist"));
                continue;
            }
            List<String> lines = Files.readAllLines(file);
            for (Statement st : statements(lines)) {
                if (!REFUSAL_SITE.matcher(st.text).find()) continue;
                boolean namesCase = CASE_CONSTANT.matcher(st.text).find();
                Matcher lit = STRING_LITERAL.matcher(st.text);
                List<String> literals = new ArrayList<>();
                while (lit.find()) literals.add(lit.group(1));
                Set<String> reported = new LinkedHashSet<>();
                for (String s : literals) {
                    Matcher id = CASE_ID.matcher(s);
                    while (id.find()) {
                        if (WtaCase.byId(id.group()).isEmpty()) {
                            out.add(new Violation(rel, st.line, s, id.group() + " is not a catalog case"));
                            reported.add(s);
                        } else {
                            namesCase = true;
                        }
                    }
                }
                if (namesCase) continue;
                for (String s : literals) {
                    if (reported.contains(s) || !saysAnything(s)) continue;
                    if (allowlist.contains(s)) {
                        allowUsed.add(s);
                        continue;
                    }
                    out.add(new Violation(rel, st.line, s, "a refusal string that is not a catalog case"));
                }
            }
        }
        for (String a : allowlist) {
            if (!allowUsed.contains(a)) {
                out.add(new Violation("(allowlist)", 0, a, "an allowlist entry no migrated path contains"));
            }
        }
        return out;
    }

    /** A literal with words in it once format specifiers are gone ({@code "%s"} says nothing). */
    static boolean saysAnything(String literal) {
        return literal.replaceAll("%[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]", "")
                .chars().anyMatch(Character::isLetter);
    }

    private record Statement(int line, String text) {}

    /** Statements, roughly: lines joined until a {@code ;} or a block brace closes them. */
    private static List<Statement> statements(List<String> lines) {
        List<Statement> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int start = 0;
        boolean inBlockComment = false;
        for (int i = 0; i < lines.size(); i++) {
            String l = lines.get(i);
            String t = l.strip();
            if (inBlockComment) {
                if (t.contains("*/")) inBlockComment = false;
                continue;
            }
            if (t.startsWith("/*")) {
                if (!t.contains("*/")) inBlockComment = true;
                continue;
            }
            if (t.startsWith("//") || t.startsWith("*")) continue;
            if (cur.length() == 0) start = i + 1;
            cur.append(l).append('\n');
            if (t.endsWith(";") || t.endsWith("{") || t.endsWith("}")) {
                out.add(new Statement(start, cur.toString()));
                cur.setLength(0);
            }
        }
        if (cur.length() > 0) out.add(new Statement(start, cur.toString()));
        return out;
    }
}
