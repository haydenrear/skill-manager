package dev.skillmanager.lock;

import dev.skillmanager.store.SkillStore;
import dev.skillmanager.shared.util.Fs;
import org.tomlj.Toml;
import org.tomlj.TomlArray;
import org.tomlj.TomlParseResult;
import org.tomlj.TomlTable;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * TOML-backed record of every CLI tool installed by skill-manager. Keyed by
 * {@code backend.tool} so a skill wanting a second version of the same tool
 * is surfaced as a conflict before any install runs.
 *
 * <p>File layout (pretty-printed example):
 * <pre>
 * ["pip"."ruff"]
 * version = "0.6.0"
 * spec = "pip:ruff==0.6.0"
 * requested_by = ["skill-a"]
 * installed_at = "2026-04-21T14:00:00Z"
 *
 * ["npm"."typescript"]
 * version = "5.4.5"
 * spec = "npm:typescript@5.4.5"
 * requested_by = ["skill-b"]
 * </pre>
 */
public final class CliLock {

    public static final String FILENAME = "cli-lock.toml";

    /** {@link Entry#provided}: the artifact is this home's {@code bin/cli/<binary>}. */
    public static final String PROVIDED_HOME = "home";

    /**
     * {@link Entry#provided}: the system satisfied the dependency from PATH,
     * outside every Skill Manager home, and nothing was linked into
     * {@code bin/cli} — so no shim there is expected (#409).
     */
    public static final String PROVIDED_SYSTEM = "system";

    /**
     * The basis recorded for a digest that predates the basis being recorded.
     * Old rows carry {@code install_fingerprint} and nothing that says what it
     * covered; "I do not know" is the true answer and is written down as one.
     */
    static final String LEGACY_BASIS = "unrecorded — written before the basis was";

    /**
     * One locked CLI dep.
     *
     * <p>{@code binary} and {@code fingerprint} are ARTI-04 additions, and both
     * are optional: the field set only grows, no key is renamed, and no value
     * written before this change means anything different after it. That is the
     * whole of this change's migration story and the reason there is not one.
     *
     * @param binary the artifact this row produced, as the declaring unit named
     *        it in {@code on_path}. The row is keyed by PACKAGE
     *        ({@code ["brew"."opentofu"]}) while the shim is named for the
     *        BINARY ({@code bin/cli/tofu}), and the mapping between them used to
     *        exist only in the declaring unit's manifest — so uninstalling that
     *        unit made the artifact unlocatable, which three rows in the project
     *        home already are. A fingerprint on a row that cannot name its own
     *        output describes a claim rather than an artifact, so the two are
     *        recorded together or not at all.
     * @param fingerprint what the backend can say about this row's declared
     *        INPUTS, or the reason it can say nothing. See {@link Fingerprint}.
     * @param provided HOW the dependency was satisfied on the pass that wrote
     *        this row: {@link #PROVIDED_HOME} when the artifact is this home's
     *        {@code bin/cli/<binary>}, {@link #PROVIDED_SYSTEM} when
     *        {@code CliPresence.alreadyProvided} found it on PATH outside every
     *        Skill Manager home and nothing was linked (#409), or null for a row
     *        written before the field existed — "not recorded", never guessed
     *        into either value. {@code binary} still names the executable in
     *        both cases; this field is what says whether {@code bin/cli} is
     *        supposed to hold it.
     * @param gitInputs the same declared inputs as {@code fingerprint}, named by
     *        git rather than by their bytes ({@link
     *        dev.skillmanager.cli.installer.InstallerBackend#gitInputs}), or null
     *        when this row has none. A shortcut for readers and nothing else:
     *        equal means the inputs did not move, and any other answer is settled
     *        by the fingerprint.
     */
    public record Entry(
            String backend,
            String tool,
            String version,
            String spec,
            String sha256,
            List<String> requestedBy,
            String installedAt,
            String binary,
            Fingerprint fingerprint,
            String declaredPin,
            String provided,
            String gitInputs
    ) {
        public Entry {
            requestedBy = requestedBy == null ? List.of() : List.copyOf(requestedBy);
            declaredPin = declaredPin == null || declaredPin.isBlank() ? null : declaredPin;
            provided = provided == null || provided.isBlank() ? null : provided;
            gitInputs = gitInputs == null || gitInputs.isBlank() ? null : gitInputs;
        }

        /** The pre-#450 shape: a row that records no {@link #gitInputs}. */
        public Entry(String backend, String tool, String version, String spec,
                     String sha256, List<String> requestedBy, String installedAt,
                     String binary, Fingerprint fingerprint, String declaredPin,
                     String provided) {
            this(backend, tool, version, spec, sha256, requestedBy, installedAt, binary,
                    fingerprint, declaredPin, provided, null);
        }

        /** The pre-#409 shape: a row that records no {@link #provided}. */
        public Entry(String backend, String tool, String version, String spec,
                     String sha256, List<String> requestedBy, String installedAt,
                     String binary, Fingerprint fingerprint, String declaredPin) {
            this(backend, tool, version, spec, sha256, requestedBy, installedAt, binary,
                    fingerprint, declaredPin, null);
        }

        /** Whether this row records that the system, not this home, satisfied it. */
        public boolean providedBySystem() {
            return PROVIDED_SYSTEM.equals(provided);
        }

        /** The pre-#404 canonical shape: a row that records no {@link CliPin}. */
        public Entry(String backend, String tool, String version, String spec,
                     String sha256, List<String> requestedBy, String installedAt,
                     String binary, Fingerprint fingerprint) {
            this(backend, tool, version, spec, sha256, requestedBy, installedAt, binary,
                    fingerprint, null);
        }

        // Backwards-compat constructors — older callers (tests, in-tree
        // construction without a fingerprint) keep working untouched.
        public Entry(String backend, String tool, String version, String spec,
                     String sha256, List<String> requestedBy, String installedAt) {
            this(backend, tool, version, spec, sha256, requestedBy, installedAt, null, null);
        }

        public Entry(String backend, String tool, String version, String spec,
                     String sha256, List<String> requestedBy, String installedAt,
                     String installFingerprint) {
            this(backend, tool, version, spec, sha256, requestedBy, installedAt, null,
                    installFingerprint == null || installFingerprint.isBlank() ? null
                            : Fingerprint.ungraded(installFingerprint, LEGACY_BASIS));
        }

        /** The digest alone, for readers that only compare values. */
        public String installFingerprint() {
            return fingerprint == null ? null : fingerprint.value();
        }

        /**
         * This row under another tool key. MRC-17 (#496): a mono-repo's
         * runner row is kept per repository, and is handed to the installer
         * under the package's own name.
         */
        public Entry withTool(String nextTool) {
            return new Entry(backend, nextTool, version, spec, sha256, requestedBy, installedAt,
                    binary, fingerprint, declaredPin, provided, gitInputs);
        }

        public Entry withRequester(String skillName) {
            if (requestedBy.contains(skillName)) return this;
            List<String> merged = new ArrayList<>(requestedBy);
            merged.add(skillName);
            return new Entry(backend, tool, version, spec, sha256, merged, installedAt,
                    binary, fingerprint, declaredPin, provided, gitInputs);
        }

        public Entry withoutRequester(String skillName) {
            if (!requestedBy.contains(skillName)) return this;
            List<String> remaining = new ArrayList<>(requestedBy);
            remaining.remove(skillName);
            return new Entry(backend, tool, version, spec, sha256, remaining, installedAt,
                    binary, fingerprint, declaredPin, provided, gitInputs);
        }

        /**
         * A digest that moved takes {@link #gitInputs} with it: the stamp was a
         * statement about the digest it was recorded beside.
         */
        public Entry withFingerprint(Fingerprint next) {
            boolean sameDigest = next != null && fingerprint != null
                    && java.util.Objects.equals(next.value(), fingerprint.value());
            return new Entry(backend, tool, version, spec, sha256, requestedBy, installedAt,
                    binary, next, declaredPin, provided, sameDigest ? gitInputs : null);
        }

        /** This row naming its inputs by git; null says it cannot. */
        public Entry withGitInputs(String next) {
            return new Entry(backend, tool, version, spec, sha256, requestedBy, installedAt,
                    binary, fingerprint, declaredPin, provided, next);
        }

        /**
         * This row with the declaration it was installed from: the spec and the
         * {@link CliPin} digest, which {@link CliPin#moved} compares against the
         * next pass's declaration. Both move together, so {@code spec} never
         * describes a different declaration than the pin does.
         */
        public Entry withDeclaration(String nextSpec, String nextPin) {
            return new Entry(backend, tool, version, nextSpec == null ? spec : nextSpec,
                    sha256, requestedBy, installedAt, binary, fingerprint,
                    nextPin == null ? declaredPin : nextPin, provided, gitInputs);
        }

        /**
         * This row recording how it was satisfied on the pass that wrote it.
         * Unlike {@link #withBinary}, null is written as null: a pass that
         * could not tell must stop repeating the previous pass's answer.
         */
        public Entry withProvided(String next) {
            return new Entry(backend, tool, version, spec, sha256, requestedBy, installedAt,
                    binary, fingerprint, declaredPin, next, gitInputs);
        }

        /** Keeps the binary already recorded when {@code next} says nothing. */
        public Entry withBinary(String next) {
            return new Entry(backend, tool, version, spec, sha256, requestedBy, installedAt,
                    next == null || next.isBlank() ? binary : next, fingerprint, declaredPin, provided,
                    gitInputs);
        }
    }

    // backend -> tool -> entry
    private final Map<String, Map<String, Entry>> entries;

    private CliLock(Map<String, Map<String, Entry>> entries) {
        this.entries = entries;
    }

    /** A lock holding no row, backed by no file until {@link #save}. */
    public static CliLock empty() {
        return new CliLock(new TreeMap<>());
    }

    public static CliLock load(SkillStore store) throws IOException {
        Path file = store.root().resolve(FILENAME);
        Map<String, Map<String, Entry>> entries = new TreeMap<>();
        if (!Files.isRegularFile(file)) return new CliLock(entries);
        String text = Files.readString(file);
        TomlParseResult toml = Toml.parse(text);
        if (toml.hasErrors()) {
            String repaired = repairLegacyBareTableKeys(text);
            if (!repaired.equals(text)) {
                TomlParseResult retry = Toml.parse(repaired);
                if (!retry.hasErrors()) toml = retry;
            }
        }
        if (toml.hasErrors()) {
            throw new IOException(FILENAME + " has errors: " + toml.errors());
        }
        for (String backendKey : toml.keySet()) {
            TomlTable backendTable = toml.getTable(List.of(backendKey));
            if (backendTable == null) continue;
            Map<String, Entry> perTool = new TreeMap<>();
            for (String toolKey : backendTable.keySet()) {
                TomlTable t = backendTable.getTable(List.of(toolKey));
                if (t == null) continue;
                List<String> reqBy = new ArrayList<>();
                TomlArray arr = t.getArray("requested_by");
                if (arr != null) {
                    for (int i = 0; i < arr.size(); i++) {
                        Object v = arr.get(i);
                        if (v != null) reqBy.add(v.toString());
                    }
                }
                perTool.put(toolKey, new Entry(
                        backendKey,
                        toolKey,
                        t.getString("version"),
                        t.getString("spec"),
                        t.getString("sha256"),
                        reqBy,
                        t.getString("installed_at"),
                        t.getString("binary"),
                        readFingerprint(t),
                        t.getString("declared_pin"),
                        t.getString("provided"),
                        t.getString("install_git_inputs")
                ));
            }
            if (!perTool.isEmpty()) entries.put(backendKey, perTool);
        }
        return new CliLock(entries);
    }

    public void save(SkillStore store) throws IOException {
        Fs.ensureDir(store.root());
        Path file = store.root().resolve(FILENAME);
        StringBuilder sb = new StringBuilder();
        sb.append("# skill-manager CLI lock. Auto-managed — hand edits survive but are replaced on `install`.\n");
        sb.append("# Keyed by [package-manager.tool].\n\n");
        for (var backendEntry : entries.entrySet()) {
            for (var toolEntry : backendEntry.getValue().entrySet()) {
                Entry e = toolEntry.getValue();
                sb.append("[").append(tomlKey(backendEntry.getKey())).append(".").append(tomlKey(e.tool())).append("]\n");
                if (e.version() != null) sb.append("version = ").append(tomlString(e.version())).append('\n');
                if (e.spec() != null) sb.append("spec = ").append(tomlString(e.spec())).append('\n');
                if (e.sha256() != null) sb.append("sha256 = ").append(tomlString(e.sha256())).append('\n');
                sb.append("requested_by = ").append(tomlStringArray(e.requestedBy())).append('\n');
                if (e.installedAt() != null) sb.append("installed_at = ").append(tomlString(e.installedAt())).append('\n');
                if (e.binary() != null) sb.append("binary = ").append(tomlString(e.binary())).append('\n');
                if (e.declaredPin() != null) sb.append("declared_pin = ").append(tomlString(e.declaredPin())).append('\n');
                if (e.provided() != null) sb.append("provided = ").append(tomlString(e.provided())).append('\n');
                Fingerprint fp = e.fingerprint();
                if (fp != null && fp.present()) {
                    sb.append("install_fingerprint = ").append(tomlString(fp.value())).append('\n');
                    // The grade the BACKEND asserted, beside the prose. A
                    // consumer reads this; recovering it by matching words in
                    // the basis would be a proxy check in the instrument that
                    // measures proxy checks.
                    sb.append("install_fingerprint_kind = ")
                            .append(tomlString(fp.kind().token())).append('\n');
                    sb.append("install_fingerprint_basis = ").append(tomlString(fp.basis())).append('\n');
                } else if (fp != null) {
                    // Written, not dropped. A row with no fingerprint and no
                    // reason is indistinguishable from a row nobody asked, which
                    // is the state this ticket removed.
                    sb.append("install_fingerprint_gap = ").append(tomlString(fp.gap())).append('\n');
                }
                if (e.gitInputs() != null) {
                    sb.append("install_git_inputs = ").append(tomlString(e.gitInputs())).append('\n');
                }
                sb.append('\n');
            }
        }
        Files.writeString(file, sb.toString());
    }

    public Entry get(String backend, String tool) {
        Map<String, Entry> inner = entries.get(backend);
        return inner == null ? null : inner.get(tool);
    }

    public List<Entry> all() {
        List<Entry> out = new ArrayList<>();
        for (var inner : entries.values()) out.addAll(inner.values());
        return out;
    }

    public void put(Entry entry) {
        entries.computeIfAbsent(entry.backend(), k -> new TreeMap<>()).put(entry.tool(), entry);
    }

    public void remove(String backend, String tool) {
        Map<String, Entry> inner = entries.get(backend);
        if (inner != null) {
            inner.remove(tool);
            if (inner.isEmpty()) entries.remove(backend);
        }
    }

    public Entry recordInstall(String backend, String tool, String version, String spec,
                               String sha256, String requester) {
        return recordInstall(backend, tool, version, spec, sha256, requester, (String) null);
    }

    /**
     * Record a successful install with everything ARTI-04 asks a backend for:
     * the {@link Fingerprint} over its declared inputs and the {@code binary}
     * the row produced.
     */
    public Entry recordInstall(String backend, String tool, String version, String spec,
                               String sha256, String requester,
                               Fingerprint fingerprint, String binary) {
        Entry existing = get(backend, tool);
        Entry updated;
        if (existing != null && java.util.Objects.equals(existing.version(), version)) {
            updated = existing.withRequester(requester);
        } else {
            // #428 R3: a new version keeps the row's other claimants. Every
            // install path now runs CliPin.sharedConflict first, so reaching
            // here with other live requesters means they declare this version
            // too. Starting from {requester} alone is how a bump silently
            // dropped them. Stale ones are pruned by CliClaimants instead.
            List<String> reqBy = new ArrayList<>(
                    existing == null ? List.of() : existing.requestedBy());
            if (requester != null && !reqBy.contains(requester)) reqBy.add(requester);
            updated = new Entry(backend, tool, version, spec, sha256,
                    reqBy, Instant.now().toString(), null, null);
        }
        updated = updated.withBinary(binary);
        // Overwrite unconditionally, gap included: a row whose backend can no
        // longer describe its inputs must stop claiming the digest it carried
        // when it could, or the next comparison reads a fact about a state the
        // home has left.
        if (fingerprint != null) updated = updated.withFingerprint(fingerprint);
        put(updated);
        return updated;
    }

    /**
     * Record a successful install AND stamp a bare digest whose basis is not
     * known — the shape callers written before ARTI-04 use. The fingerprint is
     * opaque to this class; backends populate it however they want, and the
     * next install/sync/upgrade pass compares the stored value against a freshly
     * computed one.
     */
    public Entry recordInstall(String backend, String tool, String version, String spec,
                               String sha256, String requester, String fingerprint) {
        return recordInstall(backend, tool, version, spec, sha256, requester,
                fingerprint == null || fingerprint.isBlank() ? null
                        : Fingerprint.ungraded(fingerprint, LEGACY_BASIS),
                null);
    }

    // ------------------------------------------------------------------ utils

    /**
     * Read a row's fingerprint. A row with a digest and no recorded basis is a
     * row written before the basis was recorded, and says so rather than
     * inventing one; a row with only a gap keeps the gap, because the gap is
     * the record.
     */
    private static Fingerprint readFingerprint(TomlTable t) {
        String value = t.getString("install_fingerprint");
        if (value != null && !value.isBlank()) {
            String basis = t.getString("install_fingerprint_basis");
            if (basis == null || basis.isBlank()) basis = LEGACY_BASIS;
            // An unrecognized or absent grade is UNKNOWN, never RESOLVED. A row
            // written before the field existed carries a digest whose strength
            // nobody recorded, and guessing it upward is the one reading this
            // field exists to prevent.
            Fingerprint.Kind kind = Fingerprint.Kind.fromToken(
                    t.getString("install_fingerprint_kind"));
            return kind == null ? Fingerprint.ungraded(value, basis)
                                : new Fingerprint(value, kind, basis, null);
        }
        String gap = t.getString("install_fingerprint_gap");
        return gap == null || gap.isBlank() ? null : Fingerprint.gap(gap);
    }

    private static String tomlKey(String k) { return "\"" + k.replace("\"", "\\\"") + "\""; }

    private static String tomlString(String s) { return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\""; }

    private static String repairLegacyBareTableKeys(String text) {
        StringBuilder out = new StringBuilder(text.length());
        String[] lines = text.split("\\R", -1);
        for (int i = 0; i < lines.length; i++) {
            if (i > 0) out.append('\n');
            out.append(repairLegacyBareTableKeyLine(lines[i]));
        }
        return out.toString();
    }

    private static String repairLegacyBareTableKeyLine(String line) {
        String trimmed = line.stripLeading();
        String indent = line.substring(0, line.length() - trimmed.length());
        if (!trimmed.startsWith("[") || trimmed.startsWith("[[") || trimmed.startsWith("[\"")) {
            return line;
        }
        int close = trimmed.indexOf(']');
        if (close < 0) return line;
        String key = trimmed.substring(1, close);
        int dot = key.indexOf('.');
        if (dot <= 0) return line;
        String backend = key.substring(0, dot);
        String tool = key.substring(dot + 1);
        if (!isKnownBackend(backend) || tool.isBlank() || tool.startsWith("\"")) return line;
        return indent + "[" + tomlKey(backend) + "." + tomlKey(tool) + "]" + trimmed.substring(close + 1);
    }

    private static boolean isKnownBackend(String backend) {
        return switch (backend) {
            case "pip", "npm", "brew", "tar", "skill-script" -> true;
            default -> false;
        };
    }

    private static String tomlStringArray(List<String> list) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < list.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(tomlString(list.get(i)));
        }
        return sb.append("]").toString();
    }

    /** Pretty-print for {@code cli list}. */
    public Map<String, Map<String, Entry>> asNestedMap() {
        Map<String, Map<String, Entry>> copy = new LinkedHashMap<>();
        for (var e : entries.entrySet()) copy.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        return copy;
    }
}
