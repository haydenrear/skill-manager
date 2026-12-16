package dev.skillmanager.repo;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import dev.skillmanager.commands.RepoCommand;
import dev.skillmanager.shared.util.Fs;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.MonoRepos;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * The per-repository derived data (MRC-14, #477; {@code MonoRepoInternal}'s
 * {@code DerivedFrom}, annotated {@code @command DeriveMonoRepoData}).
 *
 * <p>One file per mono-repo per home, at
 * {@code <home>/cache/mono-repos/<repo>.json}: everything an agent needs to
 * orient in the repository without running anything. It is the
 * {@code repo show --json} document as it was when the checkout last moved,
 * produced by the same code ({@link RepoCommand#describeCheckout}), plus a
 * {@code derived} header saying which commit and manifest it describes.
 *
 * <p>Under {@code cache/} on purpose: that directory is never copied by
 * {@code home clone} (the file names this home's absolute paths), and it is
 * not a place {@link MonoRepos#names} or any reader of {@code repos/} looks.
 * Never inside the checkout, so never committed. {@code home verify} does
 * walk it; see {@link #declaredParentReference} for the one reference to a
 * parent home it is allowed to hold.
 *
 * <p>Readers: {@code skt status} and {@code skt repo} read the file directly,
 * with no subprocess. {@code repo show --json} reports whether it is current
 * ({@code derived{path, commit, current}}).
 */
public final class MonoRepoDataGenerator {

    /** Version of the {@code derived} header. The document's own {@code schema} is {@link RepoCommand#SCHEMA}. */
    public static final int SCHEMA = 1;

    /** What the file is, for a reader that finds it without context. */
    public static final String KIND = "skill-manager/mono-repo-derived";

    /** Directory under the home's {@code cache/} that holds the files. */
    public static final String DIR = "mono-repos";

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    private MonoRepoDataGenerator() {}

    /** {@code <home>/cache/mono-repos}. */
    public static Path dir(SkillStore store) {
        return store.cacheDir().resolve(DIR);
    }

    /** {@code <home>/cache/mono-repos/<repo>.json}. */
    public static Path file(SkillStore store, String repo) {
        return dir(store).resolve(repo + ".json");
    }

    /** The command that regenerates {@code repo}'s file by hand. */
    public static String command(SkillStore store, String repo) {
        return "skill-manager repo derive " + repo + " --home " + store.root();
    }

    /**
     * Write {@code repo}'s derived data from its checkout as it is now.
     * Atomic: a reader sees the file as it was or as it is, never half of it.
     *
     * @return the file written
     * @throws IOException when the repository cannot be described or the
     *     file cannot be written; the file that was there is left as it was
     */
    public static Path write(SkillStore store, String repo) throws IOException {
        Map<String, Object> core = RepoCommand.describeCheckout(store, repo);
        Path file = file(store, repo);
        Map<String, Object> header = new LinkedHashMap<>();
        header.put("schema", SCHEMA);
        header.put("kind", KIND);
        header.put("path", file.toString());
        header.put("commit", commitOf(core));
        header.put("manifest_sha256", digest(Path.of(String.valueOf(core.get("manifest")))));
        header.put("generated_at", UnitStore.nowIso());
        header.put("regenerate", command(store, repo));
        byte[] bytes = (JSON.writeValueAsString(RepoCommand.withDerived(core, header)) + "\n")
                .getBytes(StandardCharsets.UTF_8);
        Fs.ensureDir(file.getParent());
        Path tmp = Files.createTempFile(file.getParent(), "." + repo + ".", ".tmp");
        try {
            Files.write(tmp, bytes);
            try {
                Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(tmp);
        }
        return file;
    }

    /** Delete {@code repo}'s derived data. A file that is not there is not an error. */
    public static void delete(SkillStore store, String repo) throws IOException {
        Files.deleteIfExists(file(store, repo));
        BuildRunner.forgetTargets(store, repo);
    }

    /** The file's document, or null when it is missing or cannot be read. */
    public static Map<String, Object> read(SkillStore store, String repo) {
        Path file = file(store, repo);
        if (!Files.isRegularFile(file)) return null;
        try {
            return JSON.readValue(Files.readAllBytes(file), new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (IOException | RuntimeException unreadable) {
            return null;
        }
    }

    /**
     * Whether the file describes the checkout as it is.
     *
     * @param path        the file
     * @param exists      whether it is there and readable
     * @param commit      the commit it was generated at, or null
     * @param generatedAt when, or null
     * @param current     it names this home, the checkout's commit and the manifest's content
     * @param reason      why it is not current; null when it is
     * @param regenerate  the command that rewrites it
     */
    public record Status(Path path, boolean exists, String commit, String generatedAt, boolean current,
                         String reason, String regenerate) {

        /** The {@code derived} section of {@code repo show --json}. */
        public Map<String, Object> describe() {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("path", path.toString());
            out.put("exists", exists);
            out.put("commit", commit);
            out.put("generated_at", generatedAt);
            out.put("current", current);
            out.put("reason", reason);
            out.put("regenerate", regenerate);
            return out;
        }

        /** The line {@code problems} carries when the file is not current. */
        public String problem() {
            return "derived data " + path + " is " + (exists ? "stale" : "missing") + " (" + reason
                    + "): run `" + regenerate + "`";
        }
    }

    /**
     * Compare the file with {@code core}, the description of the checkout as
     * it is now ({@link RepoCommand#describeCheckout}).
     */
    @SuppressWarnings("unchecked")
    public static Status status(SkillStore store, String repo, Map<String, Object> core) {
        Path file = file(store, repo);
        String regenerate = command(store, repo);
        Map<String, Object> doc = read(store, repo);
        if (doc == null) {
            return new Status(file, false, null, null, false,
                    Files.exists(file) ? "it cannot be read" : "it was never written", regenerate);
        }
        Map<String, Object> header = doc.get("derived") instanceof Map<?, ?> m
                ? (Map<String, Object>) m : Map.of();
        String commit = header.get("commit") == null ? null : String.valueOf(header.get("commit"));
        String at = header.get("generated_at") == null ? null : String.valueOf(header.get("generated_at"));
        String now = commitOf(core);
        String reason = null;
        if (!Objects.equals(String.valueOf(header.get("schema")), String.valueOf(SCHEMA))
                || !Objects.equals(String.valueOf(doc.get("schema")), String.valueOf(core.get("schema")))) {
            reason = "it was written by another version of skill-manager";
        } else if (!Objects.equals(doc.get("home"), core.get("home"))) {
            reason = "it describes another home, " + doc.get("home");
        } else if (!Objects.equals(commit, now)) {
            reason = "generated at " + shortHash(commit) + ", the checkout is at " + shortHash(now);
        } else {
            String digest;
            try {
                digest = digest(Path.of(String.valueOf(core.get("manifest"))));
            } catch (IOException unreadable) {
                digest = null;
            }
            if (!Objects.equals(header.get("manifest_sha256"), digest)) {
                reason = "the manifest was edited since it was generated";
            } else if (!Objects.equals(provisioned(doc), provisioned(core))) {
                reason = "the build runner was provisioned or removed since it was generated";
            } else if (Boolean.FALSE.equals(targetsKnown(doc)) && Boolean.TRUE.equals(targetsKnown(core))) {
                // MRC-17 (#496): a file written while the runner did not
                // answer names no target. It is not current once they can be read.
                reason = "the runner's targets could not be read when it was generated";
            }
        }
        return new Status(file, true, commit, at, reason == null, reason, regenerate);
    }

    /**
     * The mono-repo whose derived file {@code rel} is, when that file names
     * a parent home ON PURPOSE; empty otherwise.
     *
     * <p>A home that holds a mono-repo as a git worktree or a link reads its
     * parent's clone, and the derived data says so: {@code
     * checkout.object_store} and {@code build.cache.primary_checkout} name
     * the primary clone (for a link, every path does). {@code home verify}
     * refuses a state file that names the home a copy was made from; this is
     * the one such file that is meant to, as {@code repos/<name>/.git} is for
     * the worktree itself ({@link MonoRepos#declaredWorktreeGitDir}).
     *
     * <p>Declared only when all of these hold: {@code rel} is {@code
     * cache/mono-repos/<name>.json}; this home's records say it holds {@code
     * <name>} as a worktree or a link; the file is derived data ({@link
     * #KIND}); and it describes THIS home, so a file copied from another home
     * is not excused.
     */
    public static java.util.Optional<String> declaredParentReference(SkillStore store, String rel) {
        if (rel == null) return java.util.Optional.empty();
        String[] parts = rel.replace(java.io.File.separatorChar, '/').split("/");
        if (parts.length != 3 || !"cache".equals(parts[0]) || !DIR.equals(parts[1])
                || !parts[2].endsWith(".json")) {
            return java.util.Optional.empty();
        }
        String repo = parts[2].substring(0, parts[2].length() - ".json".length());
        MonoRepos.Holding holds = MonoRepos.holding(store, repo);
        if (holds != MonoRepos.Holding.WORKTREE && holds != MonoRepos.Holding.LINK) {
            return java.util.Optional.empty();
        }
        Map<String, Object> doc = read(store, repo);
        if (doc == null || !(doc.get("derived") instanceof Map<?, ?> header)
                || !KIND.equals(header.get("kind")) || !(doc.get("home") instanceof String home)) {
            return java.util.Optional.empty();
        }
        try {
            if (!Files.isSameFile(Path.of(home), store.root())) return java.util.Optional.empty();
        } catch (IOException | RuntimeException notThisHome) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(repo);
    }

    /**
     * The first mention of {@code sourceHome} in {@code file} that is NOT a
     * mention of {@code declaredClone} (that home's clone of the repository,
     * or a path under it); null when every mention is.
     *
     * <p>MRC-17 (#496): {@link #declaredParentReference} used to excuse the
     * whole file, so any field of it could name the parent home. What is
     * declared is the reference to the parent's clone of this repository:
     * the value of {@code checkout.object_store} and
     * {@code build.cache.primary_checkout} for a worktree, and every path
     * into the checkout for a link. A mention of the parent home that is not
     * that clone (its units, its records, another repository of a similar
     * name) is not, and {@code home verify} reports it.
     *
     * <p>Counted over the file's raw text, as {@code HomeProvenance} counts
     * its own exemption: a mention is accounted for only by what follows it.
     *
     * @return the mention, shortened to what a reader needs to find it; or
     *     the reason the file could not be read
     */
    public static String undeclaredHomeMention(Path file, String sourceHome, Path declaredClone) {
        return undeclaredHomeMention(file, sourceHome, declaredClone, null);
    }

    /**
     * As above, also excusing a mention of {@code sharedStore} or a path under
     * it. The shared store belongs to no home; where it happens to stand
     * inside the source home's directory (a home whose directory is also the
     * user's {@code HOME}, as in the mono-repo graph), the runner store the
     * file names there ({@code build.cache.store}) is not that home's state.
     */
    public static String undeclaredHomeMention(Path file, String sourceHome, Path declaredClone,
                                               Path sharedStore) {
        if (file == null || sourceHome == null || sourceHome.isBlank()) return null;
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException unreadable) {
            return "the file could not be read (" + unreadable.getMessage() + ")";
        }
        String clone = declaredClone == null ? null : declaredClone.toString();
        String shared = sharedStore == null ? null : sharedStore.toString();
        for (int at = text.indexOf(sourceHome); at >= 0; at = text.indexOf(sourceHome, at + sourceHome.length())) {
            // MRC-21 (#504), MAN-6: <sourceHome>-x is another directory, not this home.
            if (!dev.skillmanager.store.PathMention.endsSegment(text, at + sourceHome.length())) continue;
            if (clone != null && text.startsWith(clone, at) && endsPathSegment(text, at + clone.length())) {
                continue;
            }
            if (shared != null && text.startsWith(shared, at) && endsPathSegment(text, at + shared.length())) {
                continue;
            }
            int end = at;
            while (end < text.length() && end - at < 160 && text.charAt(end) != '"'
                    && !Character.isWhitespace(text.charAt(end))) {
                end++;
            }
            return text.substring(at, end);
        }
        return null;
    }

    /** Whether the path that ends at {@code at} ends a whole segment there, so {@code acme} is not {@code acme-2}. */
    private static boolean endsPathSegment(String text, int at) {
        if (at >= text.length()) return true;
        char c = text.charAt(at);
        if (c == '.') return at + 1 >= text.length() || !isNameChar(text.charAt(at + 1));
        return !isNameChar(c);
    }

    private static boolean isNameChar(char c) {
        return Character.isLetterOrDigit(c) || c == '-' || c == '_' || c == '.';
    }

    @SuppressWarnings("unchecked")
    private static String commitOf(Map<String, Object> core) {
        Object checkout = core.get("checkout");
        Object commit = checkout instanceof Map<?, ?> m ? ((Map<String, Object>) m).get("commit") : null;
        return commit == null ? null : commit.toString();
    }

    /** {@code build.provisioned} of a description; null when it declares no build. */
    private static Object provisioned(Map<String, Object> doc) {
        return doc.get("build") instanceof Map<?, ?> build ? build.get("provisioned") : null;
    }

    private static Object targetsKnown(Map<String, Object> doc) {
        return doc.get("build") instanceof Map<?, ?> build ? build.get("targets_known") : null;
    }

    private static String shortHash(String hash) {
        return hash == null ? "no commit" : hash.substring(0, Math.min(7, hash.length()));
    }

    private static String digest(Path file) throws IOException {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IOException(impossible);
        }
    }
}
