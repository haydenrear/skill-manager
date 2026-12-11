package dev.skillmanager.policy;

import dev.skillmanager.cli.installer.ClassTools;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.policy.CacheResolver.Decision;
import dev.skillmanager.policy.CacheResolver.DirDecision;
import dev.skillmanager.policy.CacheShapeRecord.Applied;
import dev.skillmanager.store.DiskProbe;
import dev.skillmanager.store.DiskProbe.Reading;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * {@code cache report}: what each cache class costs this home (MRC-11, #474).
 *
 * <p>Four numbers per class, kept apart because they answer different
 * questions and only one of them is disk this home is responsible for:
 *
 * <ul>
 *   <li><b>apparent</b>: the lengths of the files the class holds here. What
 *       {@code du} would say, and not a cost.</li>
 *   <li><b>private</b>: the bytes this home alone holds, measured by
 *       {@link DiskProbe}. This is what removing the home gives back, and it
 *       is {@code null} with {@code measured: false} where nothing can measure
 *       it.</li>
 *   <li><b>through the shared store</b>: the lengths of the trees this home
 *       took from store entries, with the entries. Their blocks are the
 *       store's until one side is rewritten.</li>
 *   <li><b>through links</b>: the lengths of the parent home's trees this home
 *       reads through a link. None of it is this home's.</li>
 * </ul>
 *
 * <p>The document's field names are the contract ({@value #SCHEMA}); adding a
 * field keeps the schema id, renaming or removing one changes it.
 */
public final class CacheReport {

    /** The {@code schema} of {@code cache report --json}. */
    public static final String SCHEMA = "cache-report/v1";

    private CacheReport() {}

    /** The report for {@code store}; with {@code shared} non-null, the store's totals too. */
    public static Map<String, Object> of(SkillStore store, SharedStore shared) throws IOException {
        Path home = store.root().toAbsolutePath().normalize();
        CacheResolver resolver = CacheResolver.forHome(store);
        CacheShapeRecord record = CacheShapeRecord.read(store);
        DiskProbe.Instrument instrument = DiskProbe.instrument();
        List<SharedStore.HomeSlot> slots = SharedStore.materialized(home);

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("schema", SCHEMA);
        report.put("home", home.toString());
        report.put("parent_home",
                resolver.parentHome() == null ? null : resolver.parentHome().toString());
        Map<String, Object> probe = new LinkedHashMap<>();
        probe.put("name", instrument.name());
        probe.put("measured", instrument.available());
        probe.put("reason", instrument.unavailable());
        probe.put("private_bytes_means", "bytes the filesystem says would be freed if the file "
                + "were deleted, summed per regular file; links are counted and never followed");
        report.put("instrument", probe);

        long apparent = 0;
        long storeBytes = 0;
        long linkBytes = 0;
        Reading classTotal = Reading.empty();
        List<Map<String, Object>> classes = new ArrayList<>();
        List<String> pending = new ArrayList<>();
        List<ReposShape.Held> heldRepos = ReposShape.of(store);
        for (CacheClass cls : CacheClass.values()) {
            // MAN-3: the same answer `cache describe` gives for repos.
            Decision decision = cls == CacheClass.REPOS
                    ? ReposShape.decision(resolver.resolve(cls), heldRepos) : resolver.resolve(cls);
            Applied applied = record.get(cls);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("class", cls.wire());
            row.put("mode", decision.mode().wire());
            row.put("layer", decision.layer().wire());
            row.put("source", decision.source());
            row.put("applied", appliedRow(applied));
            row.put("observed", CacheReshaper.observed(store, cls));
            boolean inSync = CacheReshaper.inSync(store, cls, decision.mode(), applied);
            row.put("in_sync", inSync);
            if (cls == CacheClass.REPOS ? ReposShape.applyNeeded(store, heldRepos) : !inSync) pending.add(cls.wire());
            if (cls == CacheClass.REPOS) row.put("repos", ReposShape.rows(heldRepos));

            Reading own = Reading.empty();
            long reachable = 0;
            List<Map<String, Object>> trees = new ArrayList<>();
            List<Map<String, Object>> links = new ArrayList<>();
            for (String rel : CacheShape.trees(home, cls)) {
                Path path = home.resolve(rel);
                Map<String, Object> tree = new LinkedHashMap<>();
                tree.put("path", rel);
                if (Files.isSymbolicLink(path)) {
                    Path target = target(path);
                    long behind = target != null && Files.exists(target)
                            ? DiskProbe.measure(real(target)).apparentBytes() : 0;
                    reachable += behind;
                    tree.put("kind", "link");
                    tree.put("apparent_bytes", 0L);
                    tree.put("private_bytes", instrument.available() ? Long.valueOf(0) : null);
                    Map<String, Object> link = new LinkedHashMap<>();
                    link.put("path", rel);
                    link.put("target", target == null ? null : target.toString());
                    link.put("resolves", target != null && Files.exists(target));
                    link.put("bytes", behind);
                    links.add(link);
                    own = own.plus(new Reading(0, instrument.available() ? 0L : null,
                            instrument.available(), instrument.unavailable(), 0, 1, 0, 0, 0));
                } else {
                    Reading reading = DiskProbe.measure(path);
                    own = own.plus(reading);
                    tree.put("kind", Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? "directory" : "file");
                    tree.put("apparent_bytes", reading.apparentBytes());
                    tree.put("private_bytes", reading.privateBytes());
                }
                trees.add(tree);
            }
            List<String> absentLinks = applied == null ? List.of() : applied.absentLinks();

            long throughStore = 0;
            List<Map<String, Object>> entries = new ArrayList<>();
            for (SharedStore.HomeSlot slot : slots) {
                if (!slot.key().cacheClass().equals(cls.wire())) continue;
                long held = 0;
                boolean stands = false;
                for (String output : slot.outputs()) {
                    Path path = home.resolve(output);
                    if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) continue;
                    stands = true;
                    held += DiskProbe.measure(path).apparentBytes();
                }
                if (!stands) continue;
                throughStore += held;
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("key", slot.key().toString());
                entry.put("slot", slot.slot());
                entry.put("outputs", slot.outputs());
                entry.put("bytes", held);
                // MAN2-10: the entry is looked for where the store section
                // looks too, the configured store, when the recorded path no
                // longer holds it (the store was moved).
                Optional<SharedStore.Located> inStore = SharedStore.locate(slot,
                        shared != null ? shared : SharedStore.open());
                Path where = inStore.map(SharedStore.Located::store).orElse(slot.store());
                entry.put("store", where == null ? null : where.toString());
                entry.put("recorded_store", slot.store() == null ? null : slot.store().toString());
                entry.put("entry_present", inStore.isPresent());
                entries.add(entry);
            }

            row.put("apparent_bytes", own.apparentBytes());
            row.put("private_bytes", own.privateBytes());
            row.put("measured", own.measured());
            row.put("measure_note", own.reason());
            row.put("files", own.files());
            row.put("symlinks", own.symlinks());
            row.put("files_sharing_blocks", own.sharingFiles());
            row.put("hard_linked_files", own.hardLinkedFiles());
            row.put("unmeasured_files", own.unmeasuredFiles());
            Map<String, Object> viaStore = new LinkedHashMap<>();
            viaStore.put("bytes", throughStore);
            viaStore.put("entries", entries);
            row.put("shared_store", viaStore);
            Map<String, Object> viaLinks = new LinkedHashMap<>();
            viaLinks.put("bytes", reachable);
            viaLinks.put("links", links);
            viaLinks.put("declared_absent", absentLinks);
            row.put("links", viaLinks);
            row.put("would_free_bytes", own.privateBytes());
            row.put("kept_private", applied == null ? List.of() : applied.keptPrivate());
            row.put("cheaper_modes", cheaper(store, cls, decision.mode(), own, resolver));
            row.put("trees", trees);
            classes.add(row);

            apparent += own.apparentBytes();
            storeBytes += throughStore;
            linkBytes += reachable;
            classTotal = classTotal.plus(own);
        }
        report.put("classes", classes);

        List<Map<String, Object>> dirs = new ArrayList<>();
        for (DirDecision dir : resolver.dirs()) {
            Path path = dir.path();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", dir.dir().name());
            row.put("path", path.toString());
            row.put("mode", dir.decision().mode().wire());
            row.put("layer", dir.decision().layer().wire());
            boolean link = Files.isSymbolicLink(path);
            // A link is reported as one and never followed: the runner's store
            // (moon-store, MRC-13) is links into the shared store when shared.
            row.put("kind", link ? "link"
                    : Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) ? "directory"
                    : Files.exists(path, LinkOption.NOFOLLOW_LINKS) ? "file" : "absent");
            row.put("declared_by", dir.declaredBy().wire());
            Reading reading = link ? Reading.empty() : DiskProbe.measure(path);
            row.put("apparent_bytes", reading.apparentBytes());
            row.put("private_bytes", reading.privateBytes());
            row.put("measured", reading.measured());
            row.put("symlinks", reading.symlinks());
            dirs.add(row);
        }
        report.put("dirs", dirs);

        Map<String, Object> totals = new LinkedHashMap<>();
        totals.put("apparent_bytes", apparent);
        totals.put("private_bytes", classTotal.privateBytes());
        totals.put("measured", classTotal.measured());
        totals.put("shared_store_bytes", storeBytes);
        totals.put("link_reachable_bytes", linkBytes);
        totals.put("would_free_bytes", classTotal.privateBytes());
        report.put("class_totals", totals);

        // The whole home, classes and everything else: what removing it frees.
        Reading whole = DiskProbe.measure(home);
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("apparent_bytes", whole.apparentBytes());
        all.put("private_bytes", whole.privateBytes());
        all.put("measured", whole.measured());
        all.put("measure_note", whole.reason());
        all.put("files", whole.files());
        all.put("symlinks", whole.symlinks());
        all.put("would_free_bytes", whole.privateBytes());
        report.put("home_totals", all);

        report.put("apply_needed", pending);
        report.put("apply_command", pending.isEmpty() ? null
                : "skill-manager cache apply --home " + home);
        report.put("store", shared == null ? null : storeTotals(shared));
        report.put("problems", resolver.problems());
        return report;
    }

    /** What a record says, as a report row; null when nothing was recorded. */
    public static Map<String, Object> appliedRow(Applied applied) {
        if (applied == null) return null;
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("mode", applied.modeWire());
        out.put("layer", applied.layer());
        out.put("by", applied.by());
        out.put("at", applied.at());
        out.put("links", applied.links());
        out.put("declared_absent", applied.absentLinks());
        out.put("kept_private", applied.keptPrivate());
        return out;
    }

    /** The modes that would hold fewer private bytes for this class here than it holds now. */
    private static List<String> cheaper(SkillStore store, CacheClass cls, Mode now, Reading own,
                                        CacheResolver resolver) {
        List<String> out = new ArrayList<>();
        if (own.privateBytes() == null || own.privateBytes() == 0) return out;
        for (Mode mode : List.of(Mode.SHARED, Mode.LINK, Mode.LAZY, Mode.NONE)) {
            if (mode == now || cls.whyNot(mode) != null) continue;
            if (mode == Mode.SHARED && !ClassTools.hasBackend(cls)) continue;
            if (mode == Mode.LINK && resolver.parentHome() == null) continue;
            out.add(mode.wire());
        }
        return out;
    }

    /** The store's own totals: what it holds, who references it, what prune would reclaim. */
    public static Map<String, Object> storeTotals(SharedStore shared) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("root", shared.root().toString());
        long bytes = 0;
        long unreferencedBytes = 0;
        int unreferenced = 0;
        int live = 0;
        int stale = 0;
        List<SharedStore.Entry> entries = shared.list();
        for (SharedStore.Entry entry : entries) {
            bytes += entry.bytes();
            boolean referenced = false;
            for (SharedStore.Reference reference : shared.references(entry.key())) {
                if (reference.live()) {
                    live++;
                    referenced = true;
                } else {
                    stale++;
                }
            }
            if (!referenced) {
                unreferenced++;
                unreferencedBytes += entry.bytes();
            }
        }
        Reading disk = Files.isDirectory(shared.root()) ? DiskProbe.measure(shared.root()) : Reading.empty();
        out.put("entries", entries.size());
        out.put("bytes", bytes);
        out.put("private_bytes", disk.privateBytes());
        out.put("measured", disk.measured());
        out.put("references", live);
        out.put("stale_references", stale);
        out.put("unreferenced_entries", unreferenced);
        out.put("unreferenced_bytes", unreferencedBytes);
        out.put("reclaim_command", unreferenced == 0 ? null : "skill-manager cache store prune");
        return out;
    }

    private static Path target(Path link) {
        try {
            Path target = Files.readSymbolicLink(link);
            return (target.isAbsolute() ? target : link.getParent().resolve(target)).normalize();
        } catch (IOException unreadable) {
            return null;
        }
    }

    private static Path real(Path path) {
        try {
            return path.toRealPath();
        } catch (IOException e) {
            return path.toAbsolutePath().normalize();
        }
    }
}
