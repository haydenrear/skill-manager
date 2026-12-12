package dev.skillmanager.store;

import dev.skillmanager.model.AgentUnit;
import dev.skillmanager.model.MonoRepoParser;
import dev.skillmanager.model.SkillParser;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

/**
 * The ONE place that knows where a unit can be (MRC-10, #473;
 * {@code definitions.collisions}).
 *
 * <h2>The three places</h2>
 *
 * <ol>
 *   <li>{@code <home>/skills/<unit>} and its siblings {@code plugins/},
 *       {@code docs/}, {@code harnesses/}: a unit installed alone.</li>
 *   <li>{@code <home>/plugins/<plugin>/skills/<unit>}: a skill a plugin
 *       contains.</li>
 *   <li>a mono-repo MEMBER path: {@code <checkout>/<path>}, where the
 *       checkout is wherever {@link MonoRepos#checkout} says and the path is
 *       what the member's record names. A member plugin's contained skill is
 *       {@code <checkout>/<path>/skills/<unit>}.</li>
 * </ol>
 *
 * <p>A lookup that knows only some of them breaks a correctly laid out home:
 * that is how a skill contained in a plugin went unaddressable, and it is what
 * a member would be to every call site that asks {@code skills/<unit>}. So no
 * call site asks a directory; it asks here.
 *
 * <h2>Names</h2>
 *
 * <pre>
 *   &lt;unit&gt;                  bare: resolves only when unambiguous
 *   &lt;plugin&gt;:&lt;skill&gt;        a contained skill
 *   &lt;repo&gt;/&lt;unit&gt;           a member; the IDENTITY, never refused
 *   &lt;repo&gt;/&lt;plugin&gt;:&lt;skill&gt; a skill inside a member plugin
 *   ./&lt;unit&gt;                the unit installed alone in this home under that name
 * </pre>
 *
 * <p>{@code ./<unit>} exists for the one case no other spelling reaches: a
 * unit installed alone whose bare name a member shares (MAN2-6). The refusal
 * of the ambiguous bare name offers it, and {@code sync}, {@code uninstall}
 * and {@code remove} accept it.
 *
 * <p>Names are unique within a mono-repo, not across a home. A bare name
 * resolves when exactly one installed unit has it and is REFUSED, with the
 * candidates, when several do ({@code ABareNameResolvesOnlyWhenUnambiguous}).
 * Nothing is picked by directory order.
 */
public final class UnitLocator {

    private final SkillStore store;

    public UnitLocator(SkillStore store) {
        this.store = store;
    }

    /** Which of the three places a unit was found in. */
    public enum Place {
        /** {@code skills/}, {@code plugins/}, {@code docs/} or {@code harnesses/} of the home. */
        HOME,
        /** {@code plugins/<plugin>/skills/<unit>}. */
        PLUGIN_SKILL,
        /** A mono-repo member path. */
        MEMBER,
        /** A skill inside a member plugin. */
        MEMBER_PLUGIN_SKILL
    }

    /**
     * One unit, found.
     *
     * @param name   the name that addresses exactly this unit: the bare name
     *               of a unit installed alone, {@code plugin:skill},
     *               {@code repo/unit} or {@code repo/plugin:skill}
     * @param kind   the unit's kind
     * @param dir    its directory
     * @param place  where that is
     * @param repo   the mono-repo it belongs to, or null
     * @param plugin the plugin that contains it (qualified when that plugin is
     *               a member), or null
     */
    public record Found(String name, UnitKind kind, Path dir, Place place, String repo, String plugin) {

        /** An installed unit with a record of its own, as opposed to a skill a plugin contains. */
        public boolean isInstalledUnit() {
            return place == Place.HOME || place == Place.MEMBER;
        }

        /** The last half of {@link #name}: what the unit's own manifest calls it. */
        public String leaf() { return UnitLocator.leaf(name); }
    }

    /** The outcome of a lookup. The model's RESOLVED | REFUSED | NOT_FOUND. */
    public sealed interface Result permits Resolved, Ambiguous, NotFound {
        default Optional<Found> found() {
            return this instanceof Resolved r ? Optional.of(r.unit()) : Optional.empty();
        }
    }

    public record Resolved(Found unit) implements Result {}

    /** Several installed units have the name. Nothing was chosen. */
    public record Ambiguous(String name, List<Found> candidates) implements Result {
        public Ambiguous { candidates = List.copyOf(candidates); }

        /** The refusal, naming every candidate by the name that addresses it. */
        public String message() {
            List<String> names = candidates.stream().map(UnitLocator::addressingName).toList();
            return "'" + name + "' is ambiguous: " + names.size() + " installed units have that name ("
                    + String.join(", ", names) + "). Name one of them.";
        }
    }

    public record NotFound(String name) implements Result {}

    // ------------------------------------------------------------------ names

    /** True iff {@code name} is {@code <repo>/<unit>} or {@code <repo>/<plugin>:<skill>}. */
    public static boolean isMemberName(String name) {
        return splitMember(name) != null;
    }

    /** {@code [repo, rest]} of a member name, or null. {@code rest} may be {@code plugin:skill}. */
    public static String[] splitMember(String name) {
        if (name == null) return null;
        int slash = name.indexOf('/');
        if (slash <= 0 || slash != name.lastIndexOf('/') || slash == name.length() - 1) return null;
        String repo = name.substring(0, slash);
        String rest = name.substring(slash + 1);
        if (!MonoRepoParser.validName(repo)) return null;
        if (rest.isBlank() || rest.contains("\\") || rest.contains("..")) return null;
        int colon = rest.indexOf(':');
        if (colon >= 0 && (colon == 0 || colon != rest.lastIndexOf(':') || colon == rest.length() - 1)) {
            return null;
        }
        return new String[] {repo, rest};
    }

    /** The prefix that names the unit installed alone in this home: {@code ./<unit>}. */
    public static final String OWN_PREFIX = "./";

    /**
     * The name that addresses {@code found} alone, even where its bare name
     * is shared: {@code ./<unit>} for a unit installed alone in this home,
     * {@link Found#name} for every other place (MAN2-6).
     */
    public static String addressingName(Found found) {
        return found.place() == Place.HOME ? OWN_PREFIX + found.name() : found.name();
    }

    /**
     * The home's own name for {@code name}: {@code <unit>} for
     * {@code ./<unit>}, any other name unchanged. What the verbs that act on
     * a unit installed alone pass on once the locator has resolved it.
     */
    public static String ownName(String name) {
        return name != null && name.startsWith(OWN_PREFIX) ? name.substring(OWN_PREFIX.length()) : name;
    }

    /**
     * {@code name} as the verbs that act on a unit installed alone pass it
     * on: {@code ./<unit>} becomes {@code <unit>} when this home holds such a
     * unit, and null when it does not; any other name is returned unchanged.
     */
    public String ownNameOrNull(String name) {
        if (name == null || !name.startsWith(OWN_PREFIX)) return name;
        if (MonoRepos.isInstalled(store, name.substring(OWN_PREFIX.length()))) return null;
        return locate(name) instanceof Resolved r && r.unit().place() == Place.HOME ? r.unit().name() : null;
    }

    /**
     * Why {@code ./<unit>} cannot be acted on, or empty when it can (or the
     * name is not that spelling). {@code ./<unit>} never reaches a mono-repo:
     * a mono-repo of that name shares {@code installed/<unit>.json} with the
     * unit, so every verb downstream would act on the repository instead
     * (review of #510, R1). That is refused, never resolved.
     */
    public Optional<String> ownRefusal(String name) {
        if (name == null || !name.startsWith(OWN_PREFIX)) return Optional.empty();
        String bare = name.substring(OWN_PREFIX.length());
        if (MonoRepos.isInstalled(store, bare)) {
            return Optional.of("'" + name + "' names a unit installed alone, and a mono-repo named '" + bare
                    + "' is installed: the two share the record installed/" + bare + ".json, so no verb "
                    + "can act on the one without the other. Refused; nothing was changed.");
        }
        if (ownNameOrNull(name) == null) {
            return Optional.of("no unit is installed alone in this home under '" + bare + "' (" + name + ")");
        }
        return Optional.empty();
    }

    /** The mono-repo a member name belongs to, or null for any other name. */
    public static String repoOf(String name) {
        String[] parts = splitMember(name);
        return parts == null ? null : parts[0];
    }

    /**
     * What the unit's own manifest calls it: {@code hello} for
     * {@code repo/hello}, and any other name unchanged. The single path
     * segment a member goes by wherever one is needed (an agent's skills
     * directory, a marketplace entry).
     */
    public static String leaf(String name) {
        String[] parts = splitMember(name);
        return parts == null ? name : parts[1];
    }

    // ---------------------------------------------------------------- lookups

    /** Find the unit {@code name} addresses. */
    public Result locate(String name) {
        if (name == null || name.isBlank()) return new NotFound(name);
        if (name.startsWith(OWN_PREFIX)) {
            return home(name.substring(OWN_PREFIX.length())).<Result>map(Resolved::new).orElse(new NotFound(name));
        }
        String[] member = splitMember(name);
        if (member != null) {
            String rest = member[1];
            int colon = rest.indexOf(':');
            if (colon < 0) {
                return member(member[0], rest).<Result>map(Resolved::new).orElse(new NotFound(name));
            }
            Optional<Found> plugin = member(member[0], rest.substring(0, colon));
            if (plugin.isEmpty() || plugin.get().kind() != UnitKind.PLUGIN) return new NotFound(name);
            Path skill = plugin.get().dir().resolve("skills").resolve(rest.substring(colon + 1));
            if (!isSkillDir(skill)) return new NotFound(name);
            return new Resolved(new Found(name, UnitKind.SKILL, skill, Place.MEMBER_PLUGIN_SKILL,
                    member[0], plugin.get().name()));
        }
        if (name.contains("/") || name.contains("\\") || name.contains("..")) return new NotFound(name);
        if (SkillStore.isQualifiedName(name)) {
            int colon = name.indexOf(':');
            return pick(name, containedIn(name.substring(0, colon), name.substring(colon + 1)));
        }
        List<Found> units = installedUnits(name);
        if (!units.isEmpty()) return pick(name, units);
        return pick(name, containedSkills(name));
    }

    /** {@link #locate} for a caller that wants a directory or a refusal. */
    public Found require(String name) throws IOException {
        Result result = locate(name);
        if (result instanceof Resolved r) return r.unit();
        if (result instanceof Ambiguous a) throw new IOException(a.message());
        throw new IOException("no installed unit named '" + name + "'");
    }

    /**
     * Every installed unit named {@code bare}: the one installed alone in this
     * home, if any, and each mono-repo member of that name. A unit installed
     * alone is one candidate whichever of the four kind directories holds it,
     * in the order {@link SkillStore#loadUnit} has always read them.
     */
    public List<Found> installedUnits(String bare) {
        List<Found> out = new ArrayList<>();
        home(bare).ifPresent(out::add);
        for (String repo : MonoRepos.names(store)) member(repo, bare).ifPresent(out::add);
        return out;
    }

    /**
     * The installed unit of {@code kind} that goes by {@code bare} where names
     * are FLAT: an agent's skills directory, the plugin marketplace.
     *
     * <p>A qualified name is an identity inside a home, and an agent has no
     * such thing: {@code .claude/skills/<name>} holds one skill. When several
     * installed units of one kind share a bare name, the one installed FIRST
     * keeps the flat name (ties, and units with no record, by name), so a
     * later install never replaces what an agent already loads. The others
     * stay installed and addressable by their qualified names; they are not
     * projected, and the caller says so.
     */
    public Optional<Found> flatNameHolder(String bare, UnitKind kind) {
        UnitStore records = new UnitStore(store);
        Found holder = null;
        String holderAt = null;
        for (Found candidate : installedUnits(bare)) {
            if (candidate.kind() != kind) continue;
            String at = records.read(candidate.name()).map(InstalledUnit::installedAt).orElse(null);
            if (at == null) at = "";
            if (holder == null || at.compareTo(holderAt) < 0
                    || (at.equals(holderAt) && candidate.name().compareTo(holder.name()) < 0)) {
                holder = candidate;
                holderAt = at;
            }
        }
        return Optional.ofNullable(holder);
    }

    /**
     * True iff the unit {@code name} is the one that goes by its bare name
     * where names are flat. True for any unit nothing else is named like.
     */
    public boolean holdsFlatName(String name, UnitKind kind) {
        Optional<Found> holder = flatNameHolder(leaf(name), kind);
        return holder.isEmpty() || holder.get().name().equals(name);
    }

    /** Every skill named {@code bare} that some installed plugin contains, home plugins first. */
    public List<Found> containedSkills(String bare) {
        List<Found> out = new ArrayList<>();
        if (bare == null || bare.isBlank() || bare.contains("/") || bare.contains(":")) return out;
        for (Path plugin : homePlugins()) {
            Path candidate = plugin.resolve("skills").resolve(bare);
            if (isSkillDir(candidate)) {
                String pluginName = plugin.getFileName().toString();
                out.add(new Found(pluginName + ":" + bare, UnitKind.SKILL, candidate,
                        Place.PLUGIN_SKILL, null, pluginName));
            }
        }
        for (Found plugin : members()) {
            if (plugin.kind() != UnitKind.PLUGIN) continue;
            Path candidate = plugin.dir().resolve("skills").resolve(bare);
            if (isSkillDir(candidate)) {
                out.add(new Found(plugin.name() + ":" + bare, UnitKind.SKILL, candidate,
                        Place.MEMBER_PLUGIN_SKILL, plugin.repo(), plugin.name()));
            }
        }
        return out;
    }

    /** The member {@code <repo>/<unit>}, when it is recorded and its directory is there. */
    public Optional<Found> member(String repo, String unit) {
        if (!MonoRepoParser.validName(repo) || !MonoRepoParser.validName(unit)) return Optional.empty();
        Optional<InstalledUnit> record = new UnitStore(store).read(MonoRepos.qualified(repo, unit));
        if (record.isEmpty() || record.get().subpath() == null) return Optional.empty();
        Optional<Path> checkout = MonoRepos.checkout(store, repo);
        if (checkout.isEmpty()) return Optional.empty();
        Path dir = checkout.get().resolve(record.get().subpath());
        if (!Files.isDirectory(dir)) return Optional.empty();
        return Optional.of(new Found(record.get().name(), record.get().unitKind(), dir,
                Place.MEMBER, repo, null));
    }

    /**
     * Where the member {@code qualified} lives, whether or not the directory
     * is there: the path its record names inside its repository's checkout.
     * Empty for a name that is not a recorded member.
     */
    public Optional<Path> memberDir(String qualified) {
        String[] parts = splitMember(qualified);
        if (parts == null || parts[1].contains(":")) return Optional.empty();
        Optional<InstalledUnit> record = new UnitStore(store).read(qualified);
        if (record.isEmpty() || record.get().subpath() == null) return Optional.empty();
        return MonoRepos.checkout(store, parts[0]).map(c -> c.resolve(record.get().subpath()));
    }

    /** Every member of every installed mono-repo, in name order. */
    public List<Found> members() {
        List<Found> out = new ArrayList<>();
        for (String repo : MonoRepos.names(store)) out.addAll(members(repo));
        return out;
    }

    /** The members of {@code repo} whose directories are there, in name order. */
    public List<Found> members(String repo) {
        List<Found> out = new ArrayList<>();
        for (InstalledUnit record : MonoRepos.memberRecords(store, repo)) {
            member(repo, leaf(record.name())).ifPresent(out::add);
        }
        return out;
    }

    /** Load the unit {@code found} names, under {@link Found#name}. */
    public static AgentUnit load(Found found) throws IOException {
        AgentUnit unit = MonoRepoParser.loadUnit(found.dir(), found.kind());
        return unit.name().equals(found.name()) ? unit : MonoRepoParser.renamed(unit, found.name());
    }

    // ---------------------------------------------------------------- helpers

    private Result pick(String name, List<Found> candidates) {
        if (candidates.isEmpty()) return new NotFound(name);
        if (candidates.size() == 1) return new Resolved(candidates.get(0));
        return new Ambiguous(name, candidates);
    }

    /** The unit installed alone under {@code bare}, in {@code loadUnit}'s kind order. */
    private Optional<Found> home(String bare) {
        if (!MonoRepoParser.validName(bare)) return Optional.empty();
        if (store.containsPlugin(bare)) return Optional.of(home(bare, UnitKind.PLUGIN));
        if (store.containsHarness(bare)) return Optional.of(home(bare, UnitKind.HARNESS));
        if (store.containsDocRepo(bare)) return Optional.of(home(bare, UnitKind.DOC));
        if (store.contains(bare)) return Optional.of(home(bare, UnitKind.SKILL));
        return Optional.empty();
    }

    private Found home(String name, UnitKind kind) {
        return new Found(name, kind, store.unitDir(name, kind), Place.HOME, null, null);
    }

    /** {@code plugin:skill}: the home's plugin of that name first, then member plugins of that name. */
    private List<Found> containedIn(String plugin, String skill) {
        List<Found> out = new ArrayList<>();
        Path inHome = store.pluginsDir().resolve(plugin).resolve("skills").resolve(skill);
        if (isSkillDir(inHome)) {
            out.add(new Found(plugin + ":" + skill, UnitKind.SKILL, inHome, Place.PLUGIN_SKILL, null, plugin));
        }
        for (String repo : MonoRepos.names(store)) {
            Optional<Found> member = member(repo, plugin);
            if (member.isEmpty() || member.get().kind() != UnitKind.PLUGIN) continue;
            Path candidate = member.get().dir().resolve("skills").resolve(skill);
            if (isSkillDir(candidate)) {
                out.add(new Found(member.get().name() + ":" + skill, UnitKind.SKILL, candidate,
                        Place.MEMBER_PLUGIN_SKILL, repo, member.get().name()));
            }
        }
        return out;
    }

    private List<Path> homePlugins() {
        Path plugins = store.pluginsDir();
        if (!Files.isDirectory(plugins)) return List.of();
        try (Stream<Path> s = Files.list(plugins)) {
            return s.filter(Files::isDirectory)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        } catch (IOException unreadable) {
            return List.of();
        }
    }

    private static boolean isSkillDir(Path dir) {
        return Files.isDirectory(dir) && Files.isRegularFile(dir.resolve(SkillParser.SKILL_FILENAME));
    }
}
