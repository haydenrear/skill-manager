package dev.skillmanager.model;

/**
 * Parsed coordinate form. Sealed sum over the four shapes the
 * resolver eventually dispatches on:
 *
 * <ul>
 *   <li>{@link Bare} — {@code name} or {@code name@version}; kind is
 *       inferred at resolve time.</li>
 *   <li>{@link Kinded} — {@code skill:name} / {@code plugin:name},
 *       optionally {@code @version}; pins the resolver to one kind.</li>
 *   <li>{@link DirectGit} — {@code github:user/repo[#ref]} or
 *       {@code git+url[#ref]}; the resolver clones and inspects the
 *       on-disk shape to determine kind. The fragment may also name a
 *       directory inside the repository, in git's own {@code <rev>:<path>}
 *       spelling: {@code #ref:path/to/unit}, or {@code #:path/to/unit} with
 *       no ref (MRC-6, #469).</li>
 *   <li>{@link Local} — {@code file:///abs}, {@code ./rel},
 *       {@code ../rel}, or {@code /abs}; same on-disk-shape detection.</li>
 * </ul>
 *
 * <p>{@link #raw()} preserves the user's original input verbatim — the
 * canonical {@link #render()} form is parseable but may differ in
 * spacing or prefix choice (e.g. {@code github:foo/bar} round-trips
 * as itself, not as {@code git+https://github.com/foo/bar}).
 *
 * <p>This type is the input the resolver (ticket 04) dispatches on.
 * Ticket 02 only delivers parsing — no resolution, no fetching. The
 * exhaustive {@code switch} pattern in handlers downstream is what
 * makes adding new coord shapes a compiler-checked refactor.
 */
public sealed interface Coord permits Coord.Bare, Coord.Kinded, Coord.DirectGit, Coord.Local, Coord.SubElement {

    /** The raw input string, trimmed. Round-trip target for tests. */
    String raw();

    /** Re-render to a canonical, parseable form. Defaults to {@link #raw()}. */
    default String render() { return raw(); }

    // ----------------------------------------------------------------- shapes

    record Bare(String raw, String name, String version) implements Coord {}

    record Kinded(String raw, UnitKind kind, String name, String version) implements Coord {}

    /**
     * A git repository, optionally a ref, optionally a directory inside it.
     *
     * <h2>The subpath spelling (MRC-6, #469)</h2>
     *
     * <p>One spelling for {@code github:} and {@code git+} alike, an extension
     * of the {@code #ref} fragment both already had:
     *
     * <pre>
     *   github:owner/repo#main:skills/hello      ref and path
     *   github:owner/repo#:skills/hello          path, default branch
     *   git+https://host/x.git#v1.2:plugins/p    ref and path
     *   github:owner/repo#main                   ref only, as before
     * </pre>
     *
     * <p>It is git's own {@code <rev>:<path>}. A ref cannot contain a colon
     * ({@code git check-ref-format}), so the first colon of the fragment always
     * separates the two and a fragment with no colon still means a ref.
     *
     * <p>{@link #subpath} is {@code '/'}-separated and relative to the
     * repository root, with no leading, trailing or doubled slash; null when
     * the coordinate names the repository itself. It is not checked here for
     * {@code ..} segments (the parser is permissive, the resolver is strict):
     * {@link #validSubpath} is the check the fetcher makes.
     */
    record DirectGit(String raw, String url, String ref, String subpath) implements Coord {

        /** A coordinate naming the repository itself, as before MRC-6. */
        public DirectGit(String raw, String url, String ref) {
            this(raw, url, ref, null);
        }

        public DirectGit {
            ref = ref == null || ref.isBlank() ? null : ref.trim();
            subpath = normalizeSubpath(subpath);
        }

        /**
         * This coordinate as a fetchable source string that carries the
         * subpath and NOT the ref: {@code git+<url>} or
         * {@code git+<url>#:<subpath>}. The ref travels beside it, as the
         * version, everywhere a source and a version are passed as a pair.
         */
        public String source() {
            return "git+" + url + (subpath == null ? "" : "#:" + subpath);
        }
    }

    record Local(String raw, String path) implements Coord {}

    /**
     * Addresses one named entry inside a {@link AgentUnit}'s manifest —
     * e.g. one {@code [[sources]]} row of a doc-repo. The resolver still
     * resolves to the unit; {@link #elementName} is a binding-time
     * selector that {@code skill-manager bind} consumes.
     *
     * <p>Wraps an inner {@link Coord} that itself names the unit
     * ({@link Bare} or {@link Kinded} in practice — sub-element form on
     * a direct-git or local-path coord isn't accepted by the parser).
     * Versions and kind selectors live on the inner coord; the
     * sub-element segment is always the trailing {@code /<name>}.
     */
    record SubElement(String raw, Coord unitCoord, String elementName) implements Coord {}

    // ----------------------------------------------------------------- parser

    /**
     * Parse a coordinate string. Throws {@link IllegalArgumentException}
     * for blank / null input; otherwise always produces a {@link Coord}
     * — even malformed-looking strings fall through to {@link Bare}, on
     * the principle that the parser is permissive and the resolver is
     * strict (a bare name is refused at fetch time, not here).
     */
    static Coord parse(String input) {
        if (input == null) throw new IllegalArgumentException("coord must not be null");
        String c = input.trim();
        if (c.isEmpty()) throw new IllegalArgumentException("coord must not be blank");

        if (c.startsWith("skill:")) return parseKinded(c, UnitKind.SKILL, "skill:");
        if (c.startsWith("plugin:")) return parseKinded(c, UnitKind.PLUGIN, "plugin:");
        if (c.startsWith("doc:")) return parseKinded(c, UnitKind.DOC, "doc:");
        if (c.startsWith("harness:")) return parseKinded(c, UnitKind.HARNESS, "harness:");
        if (c.startsWith("github:")) return parseGithub(c);
        if (c.startsWith("git+")) return parseGitPlus(c);
        // Both `file://abs/path` and `file:./rel` (legacy single-slash) are
        // accepted; the path projection drops the prefix verbatim.
        if (c.startsWith("file://")) return new Local(c, c.substring("file://".length()));
        if (c.startsWith("file:")) return new Local(c, c.substring("file:".length()));
        if (c.startsWith("./") || c.startsWith("../") || c.startsWith("/")) return new Local(c, c);

        return parseBare(c);
    }

    private static Coord parseBare(String raw) {
        // body[@version] — the body may itself contain a sub-element selector.
        int at = raw.indexOf('@');
        String body = at < 0 ? raw : raw.substring(0, at);
        String version = at < 0 ? null : raw.substring(at + 1).trim();

        int slash = body.indexOf('/');
        if (slash < 0) {
            return new Bare(raw, body.trim(), version);
        }
        String unitName = body.substring(0, slash).trim();
        String element = body.substring(slash + 1).trim();
        // Synthesize the inner unit coord's raw form so render() round-trips.
        String innerRaw = at < 0 ? unitName : unitName + "@" + version;
        Bare inner = new Bare(innerRaw, unitName, version);
        return new SubElement(raw, inner, element);
    }

    private static Coord parseKinded(String raw, UnitKind kind, String prefix) {
        String body = raw.substring(prefix.length());
        int at = body.indexOf('@');
        String namePart = at < 0 ? body : body.substring(0, at);
        String version = at < 0 ? null : body.substring(at + 1).trim();

        int slash = namePart.indexOf('/');
        if (slash < 0) {
            return new Kinded(raw, kind, namePart.trim(), version);
        }
        String unitName = namePart.substring(0, slash).trim();
        String element = namePart.substring(slash + 1).trim();
        String innerRaw = prefix + unitName + (version == null ? "" : "@" + version);
        Kinded inner = new Kinded(innerRaw, kind, unitName, version);
        return new SubElement(raw, inner, element);
    }

    private static DirectGit parseGithub(String raw) {
        return directGit(raw, raw.substring("github:".length()), "https://github.com/");
    }

    private static DirectGit parseGitPlus(String raw) {
        return directGit(raw, raw.substring("git+".length()), "");
    }

    /** {@code <repo>[#[<ref>][:<subpath>]]}: the one fragment grammar both prefixes share. */
    private static DirectGit directGit(String raw, String rest, String urlPrefix) {
        int hash = rest.indexOf('#');
        String repo = hash < 0 ? rest : rest.substring(0, hash);
        String fragment = hash < 0 ? null : rest.substring(hash + 1);
        String ref = fragment;
        String subpath = null;
        if (fragment != null) {
            int colon = fragment.indexOf(':');
            if (colon >= 0) {
                ref = fragment.substring(0, colon);
                subpath = fragment.substring(colon + 1);
            }
        }
        return new DirectGit(raw, urlPrefix + repo, ref, subpath);
    }

    /**
     * The git source a string names, when it names one: {@code github:},
     * {@code git+}, and the bare forms the fetcher has always cloned
     * ({@code ssh://}, {@code git@host:}, anything ending {@code .git}), each
     * with the optional {@code #[ref][:subpath]} fragment. Empty for a local
     * path or a bare name.
     *
     * <p>{@link #parse} reads the bare forms as {@link Bare}; this is the
     * question "would the fetcher clone this", asked in one place so the
     * fetcher, the resolver's de-duplication key and the provenance record
     * cannot disagree about where the fragment starts.
     */
    static java.util.Optional<DirectGit> gitSource(String source) {
        if (source == null) return java.util.Optional.empty();
        String s = source.trim();
        if (s.startsWith("github:")) return java.util.Optional.of(parseGithub(s));
        if (s.startsWith("git+")) return java.util.Optional.of(parseGitPlus(s));
        int hash = s.indexOf('#');
        String repo = hash < 0 ? s : s.substring(0, hash);
        if (repo.endsWith(".git") || repo.startsWith("ssh://") || repo.startsWith("git@")) {
            return java.util.Optional.of(directGit(s, s, ""));
        }
        return java.util.Optional.empty();
    }

    /** Trimmed, slash-normalized subpath; null when it names the repository root. */
    static String normalizeSubpath(String subpath) {
        if (subpath == null) return null;
        java.util.List<String> parts = new java.util.ArrayList<>();
        for (String part : subpath.trim().replace('\\', '/').split("/")) {
            if (!part.isBlank() && !part.equals(".")) parts.add(part.trim());
        }
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    /** Whether a normalized subpath stays inside the repository: no {@code ..} segment. */
    static boolean validSubpath(String subpath) {
        if (subpath == null) return true;
        for (String part : subpath.split("/")) {
            if (part.equals("..")) return false;
        }
        return true;
    }
}
