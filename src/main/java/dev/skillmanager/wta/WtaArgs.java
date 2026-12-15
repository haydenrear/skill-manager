package dev.skillmanager.wta;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How wta's own parser reads an argument list (MRC-54, step-2f R2F-C2/C3; skt's
 * {@code resolve_option}). wta's argparse has accepted any unambiguous prefix of a long option
 * ({@code allow_abbrev}): {@code --ye --pl D} IS {@code --yes --plan D}, and {@code --chec} IS
 * {@code --check}. A client that looks for the literal token misreads the command the engine
 * runs. This resolves a token the way argparse does -- its exact option, else the ONE option of
 * that parser it is a prefix of -- against {@link #OPTIONS}, which mirrors
 * {@code wta/src/wta/cli.py _parser}.
 *
 * <p>Since MRC-53 wta's parsers have {@code allow_abbrev=False}: a prefix is WTA-USAGE-INVALID
 * (20), so this never meets an ok or an announcement from the bundled engine. No client sends or
 * expands a prefix -- the confirm command always spells {@code --yes --plan} -- this only READS
 * an answer, kept as belt and braces for an override pinned to a pre-MRC-53 wta.
 */
public final class WtaArgs {

    private WtaArgs() {}

    /** The top-level parser's options; the key of {@link #OPTIONS} for "before the verb". */
    static final String TOP = "";

    /** Every long option of the parsers a client resolves against, by verb ({@link #TOP}: before it). */
    static final Map<String, List<String>> OPTIONS = Map.of(
            TOP, List.of("--pretty", "--help"),
            "close-out", List.of("--home", "--home-id", "--worktree", "--check", "--yes", "--plan", "--help"),
            "remove", List.of("--checkout", "--store", "--worktree", "--home-id", "--yes", "--plan", "--help"),
            "release", List.of("--checkout", "--store", "--worktree", "--home-id", "--yes", "--plan", "--help"));

    /** Announce-only flags by verb: wta refuses them beside {@code --yes} (R2E-C1). Only close-out has one. */
    static final Map<String, List<String>> ANNOUNCE_ONLY = Map.of(
            "close-out", List.of("--check"), "remove", List.of(), "release", List.of());

    /** The flags a verb without a table is matched on, exactly. */
    private static final Set<String> EXACT_ONLY = Set.of("--yes", "--plan", "--check", "--help");

    /**
     * The wta option {@code token} names under {@code verb} ({@link #TOP} or null: before the
     * verb), or null: {@code -h} is {@code --help}; a long token ({@code --name} or
     * {@code --name=value}) is its exact option, else the one option it is a prefix of. Ambiguous,
     * unknown, or of a verb without a table (exact names only) is null.
     */
    public static String resolve(String verb, String token) {
        if ("-h".equals(token)) return "--help";
        if (!token.startsWith("--") || token.length() < 3) return null;
        int eq = token.indexOf('=');
        String name = eq < 0 ? token : token.substring(0, eq);
        List<String> options = OPTIONS.get(verb == null ? TOP : verb);
        if (options == null) return EXACT_ONLY.contains(name) ? name : null;
        if (options.contains(name)) return name;
        String hit = null;
        for (String o : options) {
            if (!o.startsWith(name)) continue;
            if (hit != null) return null;
            hit = o;
        }
        return hit;
    }

    /** One token, the verb whose parser reads it (null before the verb), and the option it resolves to. */
    record Token(String verb, String text, String option) {}

    /**
     * Each token of {@code wta <args>} with the parser that reads it. The verb is the first word
     * that is not an option (the top-level parser takes no valued option). With {@code verbs},
     * only a word in that set counts as the verb -- for a full command line such as
     * {@code skill-manager wta close-out ...}, whose leading words are not wta's.
     */
    static List<Token> tokens(List<String> args, Set<String> verbs) {
        List<Token> out = new ArrayList<>(args.size());
        String verb = null;
        for (String a : args) {
            if (verb == null && !a.startsWith("-") && (verbs == null || verbs.contains(a))) {
                verb = a;
                out.add(new Token(null, a, null));
                continue;
            }
            out.add(new Token(verb, a, verb == null && verbs != null && !a.startsWith("-") ? null : resolve(verb, a)));
        }
        return out;
    }

    /**
     * Whether {@code wta <args>} may complete a destructive verb: it passes {@code --yes} -- under
     * any prefix wta accepts for it (R2F-C2) -- or only asks for help.
     */
    public static boolean confirms(List<String> args) {
        for (Token t : tokens(args, null)) {
            if ("--yes".equals(t.option()) || "--help".equals(t.option())) return true;
        }
        return false;
    }

    /**
     * {@code command} without any {@code --yes}, {@code --plan} (and its value) or announce-only
     * flag of its verb, each recognised by any prefix wta accepts (R2F-C3). The verb is the first
     * word of {@code command} that is an announcing verb; words before it are kept as they are.
     */
    public static List<String> withoutConfirm(List<String> command) {
        List<String> kept = new ArrayList<>(command.size());
        boolean skip = false;
        for (Token t : tokens(command, WtaResult.ANNOUNCING_VERBS)) {
            if (skip) { skip = false; continue; }
            String o = t.option();
            if (o != null && t.verb() != null
                    && (o.equals("--yes") || ANNOUNCE_ONLY.getOrDefault(t.verb(), List.of()).contains(o))) continue;
            if ("--plan".equals(o) && t.verb() != null) {
                skip = !t.text().contains("=");
                continue;
            }
            kept.add(t.text());
        }
        return kept;
    }
}
