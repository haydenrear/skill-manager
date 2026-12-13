package dev.skillmanager.wta;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The catalog check for the Java side (GOAL-errors-are-cataloged-effects, metric a): in a
 * path MIGRATED onto wta, every refusal is a catalog case. A refusal written as a string
 * literal -- an exception message (thrown, or built by a factory), a failed receipt, an
 * exit-code halt, an error line, a line on {@code System.err}, picocli's
 * {@code ParameterException} -- is a violation unless ITS OWN expression (the argument or
 * right-hand side it is part of) names a {@link WtaCase} (by constant or by a {@code WTA-} id
 * the catalog has), or the exact string is on {@link #ALLOWLIST}. A message built first in a
 * string variable (a local, a field, a text block) is judged where it is written
 * (MRC-43, step-2 review C8).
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

    /**
     * A call or construction whose string argument is a refusal the agent reads: any
     * {@code throw} (a constructor or a factory), any exception or error constructed anywhere
     * (a factory's body; picocli's {@code ParameterException}), a failed or halting receipt,
     * an exit-code halt, an error or warning line, a line printed to {@code System.err}.
     */
    static final Pattern REFUSAL_SITE = Pattern.compile(
            "(\\bthrow\\s+"
                    + "|\\bnew\\s+[\\w.]*(Exception|Error)\\s*\\("
                    + "|EffectReceipt\\.(failed|failedAndHalt|okAndHalt|halted|partial)\\s*\\("
                    + "|new\\s+ContextFact\\.HaltWithExitCode\\s*\\("
                    + "|Log\\.(error|warn)\\s*\\("
                    + "|System\\.err\\.(print|println|printf|format|append|write)\\s*\\()");
    static final Pattern CASE_ID = Pattern.compile("WTA-[A-Z0-9]+(?:-[A-Z0-9]+)+");
    static final Pattern CASE_CONSTANT = Pattern.compile("\\bWtaCase\\.[A-Z][A-Z0-9_]*\\b");
    /** {@code String msg = ...;}, {@code static final String X = ...;}, {@code var m = ...;}. */
    static final Pattern DECLARATION = Pattern.compile(
            "^\\s*(?:@\\w+\\s+)*(?:(?:public|private|protected|static|final)\\s+)*(?:String|var|CharSequence)\\s+(\\w+)\\s*=(?!=)");
    /** {@code msg = ...;} or {@code msg += ...;} for a name declared as a string. */
    static final Pattern ASSIGNMENT = Pattern.compile("^\\s*(?:this\\.)?(\\w+)\\s*\\+?=(?!=)");
    static final Pattern IDENTIFIER = Pattern.compile("(?<![.\\w])([A-Za-z_]\\w*)\\b(?!\\s*\\()");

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
            List<Statement> statements = lex(Files.readString(file));
            Map<String, List<Statement>> strings = stringVariables(statements);
            Set<String> seen = new LinkedHashSet<>();
            for (Statement st : statements) {
                if (!REFUSAL_SITE.matcher(st.code).find()) continue;
                // The site's own literals, and those of every string variable it names
                // (followed through further variables), each judged where it is written.
                List<Statement> sources = new ArrayList<>();
                sources.add(st);
                Set<String> followed = new LinkedHashSet<>();
                List<String> names = identifiers(st.code, strings);
                while (!names.isEmpty()) {
                    String n = names.remove(0);
                    if (!followed.add(n)) continue;
                    for (Statement a : strings.get(n)) {
                        sources.add(a);
                        names.addAll(identifiers(a.code.substring(a.rhs), strings));
                    }
                }
                for (Statement src : sources) {
                    for (int i = 0; i < src.literals.size(); i++) {
                        if (src != st && src.literalAt(i) < src.rhs) continue;
                        String key = src.index + ":" + i;
                        if (!seen.add(key)) continue;
                        judge(rel, src, i, allowlist, allowUsed, out);
                    }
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

    /**
     * One literal: a {@code WTA-} id the catalog lacks is a violation; otherwise it passes when
     * ITS OWN expression -- the argument or right-hand side it is part of, not the whole
     * statement -- names a {@link WtaCase} or a catalog id, says nothing, or is allowlisted.
     */
    private static void judge(String rel, Statement st, int i, Set<String> allowlist, Set<String> allowUsed,
                              List<Violation> out) {
        String s = st.literals.get(i);
        boolean unknownId = false;
        Matcher id = CASE_ID.matcher(s);
        while (id.find()) {
            if (WtaCase.byId(id.group()).isEmpty()) {
                out.add(new Violation(rel, st.line, s, id.group() + " is not a catalog case"));
                unknownId = true;
            }
        }
        if (unknownId || !saysAnything(s)) return;
        String own = st.ownExpression(i);
        if (CASE_CONSTANT.matcher(own).find()) return;
        Matcher ph = PLACEHOLDER.matcher(own);
        while (ph.find()) {
            Matcher cid = CASE_ID.matcher(st.literals.get(Integer.parseInt(ph.group(1))));
            while (cid.find()) if (WtaCase.byId(cid.group()).isPresent()) return;
        }
        if (allowlist.contains(s)) {
            allowUsed.add(s);
            return;
        }
        out.add(new Violation(rel, st.line, s, "a refusal string that is not a catalog case"));
    }

    /** A literal with words in it once format specifiers are gone ({@code "%s"} says nothing). */
    static boolean saysAnything(String literal) {
        return literal.replaceAll("%[-#+ 0,(]*\\d*(\\.\\d+)?[a-zA-Z%]", "")
                .chars().anyMatch(Character::isLetter);
    }

    private static final char MARK = '\u0000';
    private static final Pattern PLACEHOLDER = Pattern.compile(MARK + "(\\d+)" + MARK);

    /**
     * One statement: its code with every string literal (text blocks included) replaced by a
     * placeholder {@code \0<n>\0}, the literals' values, its first line, and -- for a string
     * declaration or assignment -- where its right-hand side starts in {@link #code}.
     */
    private static final class Statement {
        final int index;
        final int line;
        final String code;
        final List<String> literals;
        int rhs = 0;

        Statement(int index, int line, String code, List<String> literals) {
            this.index = index;
            this.line = line;
            this.code = code;
            this.literals = literals;
        }

        int literalAt(int i) {
            return code.indexOf(MARK + Integer.toString(i) + MARK);
        }

        /** The expression literal {@code i} belongs to: bounded by the nearest unmatched bracket, comma or '='. */
        String ownExpression(int i) {
            int at = literalAt(i);
            int from = at, depth = 0;
            for (int k = at - 1; k >= 0; k--) {
                char c = code.charAt(k);
                if (c == ')' || c == ']' || c == '}') depth++;
                else if (c == '(' || c == '[' || c == '{') { if (depth == 0) break; depth--; }
                else if (depth == 0 && (c == ',' || c == ';' || isAssign(k))) break;
                from = k;
            }
            int to = at, end = at + 1;
            while (end < code.length() && code.charAt(end) != MARK) end++;
            depth = 0;
            for (int k = end + 1; k < code.length(); k++) {
                char c = code.charAt(k);
                if (c == '(' || c == '[' || c == '{') depth++;
                else if (c == ')' || c == ']' || c == '}') { if (depth == 0) break; depth--; }
                else if (depth == 0 && (c == ',' || c == ';')) break;
                to = k;
            }
            return code.substring(from, Math.max(to + 1, end + 1));
        }

        private boolean isAssign(int k) {
            if (code.charAt(k) != '=') return false;
            char before = k > 0 ? code.charAt(k - 1) : ' ';
            char after = k + 1 < code.length() ? code.charAt(k + 1) : ' ';
            return after != '=' && "=!<>".indexOf(before) < 0;
        }
    }

    /** Every string variable the file declares or assigns, with the statements that give it a value. */
    private static Map<String, List<Statement>> stringVariables(List<Statement> statements) {
        Map<String, List<Statement>> out = new LinkedHashMap<>();
        for (Statement st : statements) {
            Matcher d = DECLARATION.matcher(st.code);
            if (d.find()) {
                st.rhs = d.end();
                out.computeIfAbsent(d.group(1), k -> new ArrayList<>()).add(st);
            }
        }
        for (Statement st : statements) {
            Matcher a = ASSIGNMENT.matcher(st.code);
            if (st.rhs == 0 && a.find() && out.containsKey(a.group(1))) {
                st.rhs = a.end();
                out.get(a.group(1)).add(st);
            }
        }
        return out;
    }

    private static List<String> identifiers(String code, Map<String, List<Statement>> strings) {
        List<String> out = new ArrayList<>();
        Matcher m = IDENTIFIER.matcher(code);
        while (m.find()) if (strings.containsKey(m.group(1))) out.add(m.group(1));
        return out;
    }

    /**
     * Split Java source into statements -- at {@code ;}, <code>{</code> and <code>}</code>
     * outside literals and comments -- with string literals and text blocks lifted out, so a
     * semicolon or brace inside a message never splits it and a comment is never read.
     */
    static List<Statement> lex(String src) {
        List<Statement> out = new ArrayList<>();
        StringBuilder code = new StringBuilder();
        List<String> lits = new ArrayList<>();
        int line = 1, start = -1, n = src.length();
        for (int i = 0; i < n; i++) {
            char c = src.charAt(i);
            if (c == '\n') line++;
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '/') {
                while (i < n && src.charAt(i) != '\n') i++;
                if (i < n) line++;
                code.append('\n');
                continue;
            }
            if (c == '/' && i + 1 < n && src.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(src.charAt(i) == '*' && src.charAt(i + 1) == '/')) {
                    if (src.charAt(i) == '\n') line++;
                    i++;
                }
                i++;
                code.append(' ');
                continue;
            }
            if (start < 0 && !Character.isWhitespace(c)) start = line;
            if (c == '"' && src.startsWith("\"\"\"", i)) {
                int close = src.indexOf("\"\"\"", i + 3);
                if (close < 0) close = n - 3;
                String body = src.substring(i + 3, Math.max(i + 3, close));
                for (int k = 0; k < body.length(); k++) if (body.charAt(k) == '\n') line++;
                code.append(MARK).append(lits.size()).append(MARK);
                lits.add(textBlock(body));
                i = close + 2;
                continue;
            }
            if (c == '"' || c == '\'') {
                StringBuilder lit = new StringBuilder();
                int k = i + 1;
                for (; k < n && src.charAt(k) != c && src.charAt(k) != '\n'; k++) {
                    if (src.charAt(k) == '\\' && k + 1 < n) { lit.append(src.charAt(k)).append(src.charAt(k + 1)); k++; }
                    else lit.append(src.charAt(k));
                }
                if (c == '"') {
                    code.append(MARK).append(lits.size()).append(MARK);
                    lits.add(lit.toString());
                } else {
                    code.append("' '");
                }
                i = k;
                continue;
            }
            code.append(c);
            if (c == ';' || c == '{' || c == '}') {
                out.add(new Statement(out.size(), start < 0 ? line : start, code.toString(), lits));
                code.setLength(0);
                lits = new ArrayList<>();
                start = -1;
            }
        }
        if (!code.toString().isBlank()) out.add(new Statement(out.size(), start < 0 ? line : start, code.toString(), lits));
        return out;
    }

    /** A text block's value, roughly: its lines with the common indentation removed. */
    private static String textBlock(String body) {
        String[] ls = body.split("\n", -1);
        int indent = Integer.MAX_VALUE;
        for (int k = 1; k < ls.length; k++) {
            if (ls[k].isBlank()) continue;
            int w = 0;
            while (w < ls[k].length() && Character.isWhitespace(ls[k].charAt(w))) w++;
            indent = Math.min(indent, w);
        }
        StringBuilder b = new StringBuilder();
        for (int k = 1; k < ls.length; k++) {
            String l = ls[k];
            if (k == ls.length - 1 && l.isBlank()) break;
            b.append(l.length() >= indent && indent != Integer.MAX_VALUE ? l.substring(indent) : l.strip());
            if (k < ls.length - 1) b.append('\n');
        }
        return b.toString().strip();
    }
}
