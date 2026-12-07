package dev.skillmanager.store;

import dev.skillmanager._lib.test.Tests;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-7 (#470): the per-user shared store, with no cache class in sight.
 * {@code CacheInternal}'s {@code BuildIntoSharedStore},
 * {@code MaterializeFromSharedStore} and {@code PruneSharedStore}, and the
 * invariants {@code StoreEntryIsNeverModifiedInPlace},
 * {@code MaterializedTreeMatchesItsStoreEntryAndIsOwned},
 * {@code NoTreeNamesAnotherHomeUnlessDeclaredLink} and
 * {@code PruneRemovesOnlyUnreferencedEntries}.
 *
 * <p>Every store here is a temporary directory; the user's own store is never
 * opened.
 */
public final class SharedStoreTest {

    private static final String CLASS = "skill-script";
    private static final String FP_ONE = "1".repeat(64);
    private static final String FP_TWO = "2".repeat(64);

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("SharedStoreTest");

        suite.test("the default store is in the user's cache directory, and the property overrides it", () -> {
            Path fallback = SharedStore.defaultRoot();
            assertTrue(fallback.endsWith(Path.of("skill-manager", "shared-store")),
                    "default: " + fallback);
            assertFalse(fallback.toString().contains(".skill-manager"),
                    "the default is not inside a home: " + fallback);
            Path tmp = tmp("store-prop-");
            String before = System.getProperty(SharedStore.PROPERTY);
            System.setProperty(SharedStore.PROPERTY, tmp.toString());
            try {
                assertEquals(tmp, SharedStore.open().root(), "the property names the store");
            } finally {
                restore(before);
            }
        });

        suite.test("an entry is built once: a second publish of the key runs no builder", () -> {
            SharedStore store = SharedStore.at(tmp("store-once-"));
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            AtomicInteger builds = new AtomicInteger();
            SharedStore.Builder builder = staging -> {
                builds.incrementAndGet();
                return tree(staging, "first");
            };
            SharedStore.Publication first = store.publish(key, null, Map.of("unit", "u"), builder);
            SharedStore.Publication second = store.publish(key, null, Map.of(), builder);

            assertTrue(first.built(), "the first publish built the entry");
            assertFalse(second.built(), "the second found it");
            assertEquals(1, builds.get(), "the builder ran once");
            assertEquals(List.of("bin/cli/tool", "cache/tree"), first.entry().outputs(), "outputs");
            assertEquals("u", first.entry().facts().get("unit"), "facts are kept");
            assertEquals(1, store.list().size(), "one entry listed");
            assertEquals(0, children(store.root().resolve("v1/staging")).size(),
                    "nothing is left in staging");
        });

        suite.test("a published entry is read-only: no file in it can be written or added", () -> {
            SharedStore store = SharedStore.at(tmp("store-ro-"));
            SharedStore.Entry entry = store.publish(new SharedStore.Key(CLASS, FP_ONE), null,
                    Map.of(), staging -> tree(staging, "sealed")).entry();
            Path inside = entry.payload().resolve("cache/tree/bin/tool");
            String before = Files.readString(inside);

            assertRefused(() -> Files.writeString(inside, "changed"), "overwrite a payload file");
            assertRefused(() -> Files.writeString(entry.payload().resolve("cache/tree/new"), "x"),
                    "add a file to the payload");
            assertRefused(() -> Files.writeString(entry.dir().resolve("entry.json"), "{}"),
                    "rewrite entry.json");
            assertRefused(() -> Files.delete(inside), "delete a payload file");
            assertEquals(before, Files.readString(inside), "the entry's bytes did not change");
        });

        suite.test("a builder that fails publishes nothing and leaves no staging directory", () -> {
            SharedStore store = SharedStore.at(tmp("store-fail-"));
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            try {
                store.publish(key, null, Map.of(), staging -> {
                    Files.writeString(staging.resolve("half"), "x");
                    throw new IOException("the build failed");
                });
                throw new AssertionError("expected the build's failure");
            } catch (IOException expected) {
                assertContains(expected.getMessage(), "the build failed", "the builder's own error");
            }
            assertTrue(store.find(key).isEmpty(), "no entry");
            assertEquals(0, children(store.root().resolve("v1/staging")).size(), "no staging left");
        });

        suite.test("a build that declares an output it did not write, or one outside a home, is refused", () -> {
            SharedStore store = SharedStore.at(tmp("store-out-"));
            for (List<String> declared : List.of(List.<String>of(), List.of("cache/absent"),
                    List.of("../escape"), List.of("/abs"))) {
                try {
                    store.publish(new SharedStore.Key(CLASS, FP_ONE), null, Map.of(), staging -> {
                        tree(staging, "x");
                        return declared;
                    });
                    throw new AssertionError("expected a refusal for " + declared);
                } catch (IOException expected) {
                    assertContains(expected.getMessage(), "shared store", "refused: " + declared);
                }
            }
            assertEquals(0, store.list().size(), "nothing was published");
        });

        suite.test("two homes building one key at once: one entry, whole, and both get it", () -> {
            SharedStore store = SharedStore.at(tmp("store-race-"));
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            int builders = 8;
            CountDownLatch allInside = new CountDownLatch(builders);
            AtomicInteger builds = new AtomicInteger();
            ExecutorService pool = Executors.newFixedThreadPool(builders);
            List<Future<SharedStore.Publication>> futures = new ArrayList<>();
            for (int i = 0; i < builders; i++) {
                String who = "builder-" + i;
                futures.add(pool.submit(() -> store.publish(key, null, Map.of("by", who), staging -> {
                    builds.incrementAndGet();
                    allInside.countDown();
                    // Every builder is inside its build before any publishes.
                    try {
                        allInside.await();
                    } catch (InterruptedException interrupted) {
                        throw new IOException(interrupted);
                    }
                    return tree(staging, who);
                })));
            }
            int won = 0;
            List<SharedStore.Publication> results = new ArrayList<>();
            for (Future<SharedStore.Publication> f : futures) {
                SharedStore.Publication p = f.get();
                results.add(p);
                if (p.built()) won++;
            }
            pool.shutdown();

            assertEquals(builders, builds.get(), "every home missed and built");
            assertEquals(1, won, "exactly one build was published");
            SharedStore.Entry entry = store.find(key).orElseThrow();
            String winner = entry.facts().get("by");
            assertContains(Files.readString(entry.payload().resolve("cache/tree/bin/tool")),
                    winner, "the payload and entry.json are the same builder's");
            for (SharedStore.Publication p : results) {
                assertEquals(winner, p.entry().facts().get("by"), "every caller got the one entry");
            }
            assertEquals(1, store.list().size(), "one entry");
            assertEquals(0, children(store.root().resolve("v1/staging")).size(),
                    "the losing builds were discarded");
        });

        suite.test("materialize copies the entry into the home and re-anchors every path to it", () -> {
            SharedStore store = SharedStore.at(tmp("store-mat-"));
            Path builder = home("home-builder-");
            Path other = home("home-other-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            Path[] staged = new Path[1];
            store.publish(key, builder, Map.of("install_fingerprint", "abc"), staging -> {
                staged[0] = staging;
                return anchoredTree(staging, builder);
            });

            SharedStore.Materialization made = store.materialize(key, "u--tool", other);

            Path tree = other.resolve("cache/tree");
            String shim = Files.readString(other.resolve("bin/cli/tool"));
            String console = Files.readString(tree.resolve("bin/tool"));
            String editable = Files.readString(tree.resolve("editable.pth"));
            assertEquals("#!/bin/sh\nexec \"" + other + "/cache/tree/bin/tool\" \"$@\"\n", shim,
                    "the shim names this home");
            assertTrue(console.startsWith("#!" + other + "/cache/tree/venv/bin/python\n"),
                    "the shebang names this home: " + console);
            assertEquals(other + "/skills/u/src\n", editable,
                    "the building home's path is this home's");
            assertEquals(other.resolve("cache/tree/bin/tool").toString(),
                    Files.readSymbolicLink(tree.resolve("link")).toString(),
                    "an absolute link is re-anchored");
            for (Path file : List.of(other.resolve("bin/cli/tool"), tree.resolve("bin/tool"),
                    tree.resolve("editable.pth"))) {
                String text = Files.readString(file);
                assertFalse(text.contains(staged[0].toString()), file + " names the staging dir");
                assertFalse(text.contains(builder.toString()), file + " names the building home");
            }
            assertTrue(Files.isExecutable(tree.resolve("bin/tool")), "the executable bit is kept");
            assertTrue(Files.isWritable(tree.resolve("bin/tool")) && Files.isWritable(tree),
                    "the copy is the home's own: writable");
            Files.writeString(tree.resolve("bin/tool"), "home edit");
            assertTrue(made.reanchored() >= 4, "rewrites counted: " + made.reanchored());

            SharedStore.Entry entry = store.find(key).orElseThrow();
            assertContains(Files.readString(entry.payload().resolve("cache/tree/bin/tool")),
                    staged[0].toString(), "the entry itself was not rewritten or edited");
            assertFalse(Files.exists(other.resolve("cache/tree/.materializing")), "no temp left");
            try (var left = Files.list(other.resolve("cache"))) {
                assertEquals(List.of("shared-store.json", "tree"),
                        left.map(p -> p.getFileName().toString()).sorted().toList(),
                        "cache/ holds the tree and the home's record");
            }

            SharedStore.HomeSlot slot = SharedStore.materialized(other, CLASS, "u--tool").orElseThrow();
            assertEquals(key, slot.key(), "the home records the entry");
            assertEquals("abc", slot.facts().get("install_fingerprint"), "and the entry's facts");
            assertEquals(store.root(), slot.store(), "and which store");
            List<SharedStore.Reference> references = store.references(key);
            assertEquals(1, references.size(), "one reference");
            assertTrue(references.get(0).live(), "live");
            assertEquals(other, references.get(0).home(), "naming the home");
        });

        suite.test("the home that built an entry materializes it with its own paths", () -> {
            SharedStore store = SharedStore.at(tmp("store-self-"));
            Path builder = home("home-self-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.publish(key, builder, Map.of(), staging -> anchoredTree(staging, builder));
            store.materialize(key, "u--tool", builder);
            assertEquals(builder + "/skills/u/src\n",
                    Files.readString(builder.resolve("cache/tree/editable.pth")),
                    "its own unit path is unchanged");
            assertTrue(Files.readString(builder.resolve("bin/cli/tool"))
                    .contains(builder + "/cache/tree/bin/tool"), "staging became the home");
        });

        suite.test("a binary file naming the building home is refused in another home, and nothing is placed", () -> {
            SharedStore store = SharedStore.at(tmp("store-bin-"));
            Path builder = home("home-binb-");
            Path other = home("home-bino-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.publish(key, builder, Map.of(), staging -> {
                List<String> outputs = tree(staging, "x");
                byte[] blob = ("\0\0rpath=" + builder + "/skills/u/lib\0").getBytes(StandardCharsets.UTF_8);
                Files.write(staging.resolve("cache/tree/native.bin"), blob);
                return outputs;
            });
            try {
                store.materialize(key, "u--tool", other);
                throw new AssertionError("expected NotRelocatableException");
            } catch (SharedStore.NotRelocatableException expected) {
                assertContains(expected.getMessage(), "native.bin", "names the file");
            }
            assertFalse(Files.exists(other.resolve("cache/tree")), "no tree was placed");
            assertFalse(Files.exists(other.resolve("bin/cli/tool")), "no shim was placed");
            assertEquals(0, store.references(key).size(), "no reference was left");
            assertTrue(SharedStore.materialized(other).isEmpty(), "the home recorded nothing");
            // The home that built it holds that path itself, so it may take the entry.
            store.materialize(key, "u--tool", builder);
            assertTrue(Files.exists(builder.resolve("cache/tree/native.bin")), "the builder can");
        });

        suite.test("a #! line too long for the kernel after re-anchoring is refused", () -> {
            SharedStore store = SharedStore.at(tmp("store-shebang-"));
            Path builder = home("home-sb-");
            Path deep = tmp("deep-").resolve("a".repeat(200)).resolve("b".repeat(200))
                    .resolve("c".repeat(150));
            Files.createDirectories(deep);
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.publish(key, builder, Map.of(), staging -> anchoredTree(staging, builder));
            try {
                store.materialize(key, "u--tool", deep);
                throw new AssertionError("expected NotRelocatableException");
            } catch (SharedStore.NotRelocatableException expected) {
                assertContains(expected.getMessage(), "#!", "says why");
            }
            assertFalse(Files.exists(deep.resolve("cache/tree")), "nothing was placed");
        });

        suite.test("materialize replaces a link at an output path and never writes through it", () -> {
            SharedStore store = SharedStore.at(tmp("store-link-"));
            Path home = home("home-link-");
            Path foreign = tmp("foreign-").resolve("tool");
            Files.writeString(foreign, "another home's shim");
            Files.createDirectories(home.resolve("bin/cli"));
            Files.createSymbolicLink(home.resolve("bin/cli/tool"), foreign);
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.publish(key, null, Map.of(), staging -> tree(staging, "mine"));

            store.materialize(key, "u--tool", home);

            assertEquals("another home's shim", Files.readString(foreign), "the link's target is untouched");
            assertFalse(Files.isSymbolicLink(home.resolve("bin/cli/tool")), "the home holds a file");
        });

        suite.test("obtain: a miss builds then materializes; the next home is a hit and builds nothing", () -> {
            SharedStore store = SharedStore.at(tmp("store-obtain-"));
            Path first = home("home-first-");
            Path second = home("home-second-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            AtomicInteger builds = new AtomicInteger();
            SharedStore.Builder builder = staging -> {
                builds.incrementAndGet();
                return tree(staging, "once");
            };
            SharedStore.Materialization a = store.obtain(key, "u--tool", first, first, Map.of(), builder);
            SharedStore.Materialization b = store.obtain(key, "u--tool", second, second, Map.of(), builder);

            assertTrue(a.built(), "the first home built the entry");
            assertFalse(b.built(), "the second did not");
            assertEquals(1, builds.get(), "one build for two homes");
            assertTrue(Files.isRegularFile(first.resolve("cache/tree/bin/tool"))
                    && Files.isRegularFile(second.resolve("cache/tree/bin/tool")), "both hold the tree");
            assertEquals(2L, store.references(key).stream().filter(SharedStore.Reference::live).count(),
                    "two live references");
        });

        suite.test("a changed fingerprint is a new entry: the old one is byte for byte what it was", () -> {
            SharedStore store = SharedStore.at(tmp("store-new-"));
            Path home = home("home-new-");
            SharedStore.Key one = new SharedStore.Key(CLASS, FP_ONE);
            SharedStore.Key two = new SharedStore.Key(CLASS, FP_TWO);
            store.obtain(one, "u--tool", home, home, Map.of(), staging -> tree(staging, "one"));
            String before = digest(store.find(one).orElseThrow().dir());

            store.obtain(two, "u--tool", home, home, Map.of(), staging -> tree(staging, "two"));

            assertEquals(before, digest(store.find(one).orElseThrow().dir()), "entry one is untouched");
            assertEquals(2, store.list().size(), "two entries");
            assertContains(Files.readString(home.resolve("cache/tree/bin/tool")), "two",
                    "the home holds the new entry's bytes");
            assertEquals(two, SharedStore.materialized(home, CLASS, "u--tool").orElseThrow().key(),
                    "and records the new entry");
            assertEquals(0, store.references(one).size(), "re-materializing released the old entry");
        });

        suite.test("prune removes only entries no home references", () -> {
            SharedStore store = SharedStore.at(tmp("store-prune-"));
            Path home = home("home-prune-");
            SharedStore.Key held = new SharedStore.Key(CLASS, FP_ONE);
            SharedStore.Key loose = new SharedStore.Key(CLASS, FP_TWO);
            store.obtain(held, "u--tool", home, home, Map.of(), staging -> tree(staging, "held"));
            store.publish(loose, null, Map.of(), staging -> tree(staging, "loose"));

            SharedStore.PruneReport rehearsal = store.prune(true);
            assertEquals(List.of(loose), keys(rehearsal.removed()), "dry run names the loose entry");
            assertEquals(2, store.list().size(), "and removes nothing");

            SharedStore.PruneReport pruned = store.prune(false);
            assertEquals(List.of(loose), keys(pruned.removed()), "removed: the unreferenced entry");
            assertEquals(List.of(held), keys(pruned.kept()), "kept: the referenced one");
            assertTrue(pruned.bytesRemoved() > 0, "bytes reported");
            assertTrue(store.find(held).isPresent() && store.find(loose).isEmpty(), "on disk too");
            assertTrue(Files.isRegularFile(home.resolve("cache/tree/bin/tool")),
                    "the home's copy is untouched");
        });

        suite.test("a reference lasts as long as the home's tree: remove the tree and prune takes the entry", () -> {
            SharedStore store = SharedStore.at(tmp("store-life-"));
            Path home = home("home-life-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.obtain(key, "u--tool", home, home, Map.of(), staging -> tree(staging, "x"));

            Files.delete(home.resolve("bin/cli/tool"));
            assertEquals(List.of(key), keys(store.prune(false).kept()),
                    "one output still stands, so the entry is still referenced");

            deleteTree(home.resolve("cache/tree"));
            SharedStore.PruneReport pruned = store.prune(false);
            assertEquals(List.of(key), keys(pruned.removed()), "no output stands: unreferenced");
            assertEquals(1, pruned.staleReferences().size(), "the dead reference record is reported");
            assertTrue(store.find(key).isEmpty(), "the entry is gone");
            assertFalse(Files.exists(store.root().resolve("v1/refs").resolve(CLASS).resolve(FP_ONE)),
                    "and its reference records with it");
        });

        suite.test("a home that is deleted outright stops referencing", () -> {
            SharedStore store = SharedStore.at(tmp("store-gone-"));
            Path home = home("home-gone-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.obtain(key, "u--tool", home, home, Map.of(), staging -> tree(staging, "x"));
            deleteTree(home);
            assertEquals(List.of(key), keys(store.prune(false).removed()), "pruned");
        });

        suite.test("release drops the home's record and the store's reference, and no tree", () -> {
            SharedStore store = SharedStore.at(tmp("store-rel-"));
            Path home = home("home-rel-");
            SharedStore.Key key = new SharedStore.Key(CLASS, FP_ONE);
            store.obtain(key, "u--tool", home, home, Map.of(), staging -> tree(staging, "x"));

            SharedStore.release(home, CLASS, "u--tool");

            assertTrue(SharedStore.materialized(home).isEmpty(), "the home records nothing");
            assertEquals(0, store.references(key).size(), "the store holds no reference");
            assertTrue(Files.isRegularFile(home.resolve("cache/tree/bin/tool")), "the tree stands");
            assertTrue(store.find(key).isPresent(), "the entry stands until a prune");
        });

        suite.test("prune and list on a store that was never written do nothing", () -> {
            Path root = tmp("store-absent-").resolve("never");
            SharedStore store = SharedStore.at(root);
            assertEquals(0, store.list().size(), "no entries");
            assertEquals(0, store.prune(false).removed().size(), "nothing to prune");
            assertFalse(Files.exists(root), "and the store directory was not created");
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------- fixtures

    /** A shim and a tree with no absolute path in them. */
    private static List<String> tree(Path staging, String marker) throws IOException {
        Path bin = staging.resolve("cache/tree/bin");
        Files.createDirectories(bin);
        Files.writeString(bin.resolve("tool"), "#!/bin/sh\necho " + marker + "\n");
        bin.resolve("tool").toFile().setExecutable(true, false);
        Files.createDirectories(staging.resolve("bin/cli"));
        Files.writeString(staging.resolve("bin/cli/tool"), "#!/bin/sh\necho shim " + marker + "\n");
        staging.resolve("bin/cli/tool").toFile().setExecutable(true, false);
        return List.of("cache/tree", "bin/cli/tool");
    }

    /** What a venv-building script leaves: staging and building-home paths, by every route. */
    private static List<String> anchoredTree(Path staging, Path buildingHome) throws IOException {
        Path tree = staging.resolve("cache/tree");
        Files.createDirectories(tree.resolve("bin"));
        Files.writeString(tree.resolve("bin/tool"),
                "#!" + staging + "/cache/tree/venv/bin/python\nprint('tool')\n");
        tree.resolve("bin/tool").toFile().setExecutable(true, false);
        Files.writeString(tree.resolve("editable.pth"), buildingHome + "/skills/u/src\n");
        Files.createSymbolicLink(tree.resolve("link"), staging.resolve("cache/tree/bin/tool"));
        Files.createDirectories(staging.resolve("bin/cli"));
        Files.writeString(staging.resolve("bin/cli/tool"),
                "#!/bin/sh\nexec \"" + staging + "/cache/tree/bin/tool\" \"$@\"\n");
        staging.resolve("bin/cli/tool").toFile().setExecutable(true, false);
        return List.of("bin/cli/tool", "cache/tree");
    }

    private static Path tmp(String prefix) throws IOException {
        return Files.createTempDirectory(prefix).toRealPath();
    }

    private static Path home(String prefix) throws IOException {
        Path home = tmp(prefix).resolve(".skill-manager");
        Files.createDirectories(home);
        return home;
    }

    private static List<SharedStore.Key> keys(List<SharedStore.Entry> entries) {
        return entries.stream().map(SharedStore.Entry::key).toList();
    }

    private static List<Path> children(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) return List.of();
        try (var entries = Files.list(dir)) {
            return entries.toList();
        }
    }

    /** Paths, kinds and bytes of everything under {@code dir}. */
    private static String digest(Path dir) throws Exception {
        java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
        try (var walk = Files.walk(dir)) {
            for (Path p : walk.sorted().toList()) {
                md.update(dir.relativize(p).toString().getBytes(StandardCharsets.UTF_8));
                if (Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)) md.update(Files.readAllBytes(p));
            }
        }
        return java.util.HexFormat.of().formatHex(md.digest());
    }

    private static void deleteTree(Path top) throws IOException {
        try (var walk = Files.walk(top)) {
            for (Path p : walk.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(p);
        }
    }

    private static void assertRefused(Tests.Body write, String what) throws Exception {
        if ("root".equals(System.getProperty("user.name"))) return;
        try {
            write.run();
        } catch (IOException refused) {
            return;
        }
        throw new AssertionError("the store let a caller " + what);
    }

    private static void restore(String before) {
        if (before == null) System.clearProperty(SharedStore.PROPERTY);
        else System.setProperty(SharedStore.PROPERTY, before);
    }
}
