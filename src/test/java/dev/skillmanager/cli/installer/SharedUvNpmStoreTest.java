package dev.skillmanager.cli.installer;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.artifacts.Artifact;
import dev.skillmanager.artifacts.ArtifactIds;
import dev.skillmanager.artifacts.ArtifactIndex;
import dev.skillmanager.commands.CacheCommand;
import dev.skillmanager.lock.CliInstallRecorder;
import dev.skillmanager.lock.CliLock;
import dev.skillmanager.model.CliDependency;
import dev.skillmanager.model.UnitKind;
import dev.skillmanager.policy.CacheDescription.CacheClass;
import dev.skillmanager.policy.CacheDescription.Mode;
import dev.skillmanager.source.InstalledUnit;
import dev.skillmanager.source.UnitStore;
import dev.skillmanager.store.SharedStore;
import dev.skillmanager.store.SkillStore;
import picocli.CommandLine;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertNotNull;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-9 (#472): the uv-tools, npm, tools and pm classes in mode {@code shared},
 * through the real backends and a real (temporary) store.
 *
 * <h2>What is real here and what is not</h2>
 *
 * <p>The installers are stand-ins: each home's bundled {@code uv} and
 * {@code npm} are scripts that write the tree the real one writes (the layout
 * was copied from a real {@code uv tool install cowsay==6.1} and a real
 * {@code npm install -g semver@7.6.3}), so no test reaches a package index and
 * each can count how often an installer ran. The interpreters are real: the
 * stand-in uv makes its environment with {@code python -m venv}, so
 * {@code pyvenv.cfg}, the {@code bin/python} link and the shebangs are a real
 * virtual environment's, and the copied tool is run with the machine's Python
 * and Node. A test that needs one the machine lacks says so and passes.
 */
public final class SharedUvNpmStoreTest {

    private static final String UNIT = "beta";
    private static final String PIP_TOOL = "mrc9-fixture-tool";
    private static final String NPM_TOOL = "mrc9-fixture-pkg";
    private static final String NPM_OTHER = "mrc9-fixture-other";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final Path PYTHON = interpreter(onPath("python3", "python"));
    private static final Path NODE = onPath("node");

    private static List<Path> bytecode(Path venv) throws IOException {
        try (var walk = Files.walk(venv)) {
            return walk.filter(p -> p.getFileName().toString().endsWith(".pyc")).sorted().toList();
        }
    }

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("SharedUvNpmStoreTest");

        // ------------------------------------------------------------ keys

        suite.test("keys: only an exact pin states its version", () -> {
            assertEquals("6.1", SharedUvTool.pinnedVersion("cowsay==6.1"), "pip exact");
            assertEquals("0.8.2", SharedUvTool.pinnedVersion("jinja2-cli[yaml] == 0.8.2"), "extras");
            assertEquals(null, SharedUvTool.pinnedVersion("ruff>=0.6"), "a range pins nothing");
            assertEquals(null, SharedUvTool.pinnedVersion("ruff==0.6.*"), "a wildcard pins nothing");
            assertEquals(null, SharedUvTool.pinnedVersion("ruff==0.6,<1"), "two clauses");
            assertEquals(null, SharedUvTool.pinnedVersion("ruff"), "bare");
            assertEquals(null, SharedUvTool.pinnedVersion("pkg @ git+https://example.invalid/x"), "url");
            assertEquals("7.6.3", SharedNpmTree.pinnedVersion("semver@7.6.3"), "npm exact");
            assertEquals("1.0.0-rc.1", SharedNpmTree.pinnedVersion("@scope/pkg@1.0.0-rc.1"), "scoped");
            assertEquals(null, SharedNpmTree.pinnedVersion("typescript@^5.4"), "a range");
            assertEquals(null, SharedNpmTree.pinnedVersion("@google/gemini-cli"), "scope, no version");
            assertEquals(null, SharedNpmTree.pinnedVersion("semver@latest"), "a tag");
        });

        suite.test("keys: every input moves the key, and nothing of the home is in it", () -> {
            String uv = SharedUvTool.storeFingerprint("cowsay==6.1", "6.1", "cpython-3.13.1");
            assertEquals(uv, SharedUvTool.storeFingerprint("cowsay==6.1", "6.1", "cpython-3.13.1"),
                    "stable");
            assertFalse(uv.equals(SharedUvTool.storeFingerprint("cowsay>=6", "6.1", "cpython-3.13.1")),
                    "the declared spec");
            assertFalse(uv.equals(SharedUvTool.storeFingerprint("cowsay==6.1", "6.2", "cpython-3.13.1")),
                    "the resolved version");
            assertFalse(uv.equals(SharedUvTool.storeFingerprint("cowsay==6.1", "6.1", "cpython-3.12.9")),
                    "the Python version");
            String npm = SharedNpmTree.storeFingerprint("u", "semver@7.6.3", "7.6.3", "22.9.0");
            assertEquals(npm, SharedNpmTree.storeFingerprint("u", "semver@7.6.3", "7.6.3", "22.9.0"),
                    "stable");
            assertFalse(npm.equals(SharedNpmTree.storeFingerprint("v", "semver@7.6.3", "7.6.3", "22.9.0")),
                    "the unit, whose name is in the tree's path");
            assertFalse(npm.equals(SharedNpmTree.storeFingerprint("u", "semver@^7", "7.6.3", "22.9.0")),
                    "the declared spec");
            assertFalse(npm.equals(SharedNpmTree.storeFingerprint("u", "semver@7.6.3", "7.6.4", "22.9.0")),
                    "the resolved version");
            assertFalse(npm.equals(SharedNpmTree.storeFingerprint("u", "semver@7.6.3", "7.6.3", "24.0.0")),
                    "the Node version");
            assertFalse(uv.equals(npm), "the two schemes do not collide");
        });

        suite.test("refusal: a compiled file naming the build directory, or a text file too big to rewrite", () -> {
            Path tmp = Files.createTempDirectory("mrc9-reloc-").toRealPath();
            Path staging = Files.createDirectories(tmp.resolve("staging"));
            Path tree = Files.createDirectories(staging.resolve("venvs/x"));
            Files.writeString(tree.resolve("ok.txt"), "at " + staging + "\n");
            Files.write(tree.resolve("cached.pyc"), binaryNaming(staging));
            SharedToolTree.requireRelocatable(tree, staging, p -> p.toString().endsWith(".pyc"));

            Files.write(tree.resolve("native.so"), binaryNaming(staging));
            String refused = refusal(() -> SharedToolTree.requireRelocatable(tree, staging,
                    p -> p.toString().endsWith(".pyc")));
            assertContains(refused, "x/native.so is a compiled file", "names the file and why");
            Files.delete(tree.resolve("native.so"));

            byte[] big = new byte[(int) SharedToolTree.REANCHOR_FILE_LIMIT + 64];
            java.util.Arrays.fill(big, (byte) 'a');
            byte[] path = staging.toString().getBytes(StandardCharsets.UTF_8);
            System.arraycopy(path, 0, big, 8, path.length);
            Files.write(tree.resolve("big.txt"), big);
            assertContains(refusal(() -> SharedToolTree.requireRelocatable(tree, staging,
                    p -> p.toString().endsWith(".pyc"))),
                    "x/big.txt names the directory it was built in and is larger than the shared "
                            + "store rewrites", "the size limit is said");

            // MRC-18 (#500): with no file excused the tree has two reasons, and
            // which one the walk reaches first is the filesystem's choice
            // (cached.pyc first on ext4, big.txt first on APFS). Both are said,
            // in path order.
            String both = refusal(() -> SharedToolTree.requireRelocatable(tree, staging, p -> false));
            int size = both.indexOf("x/big.txt names the directory it was built in");
            int compiled = both.indexOf("x/cached.pyc is a compiled file");
            assertTrue(size == 0 && compiled > size, "every reason, in path order: " + both);

            for (int i = 0; i < SharedToolTree.REFUSAL_REASONS_SHOWN + 2; i++) {
                Files.write(tree.resolve("lib" + i + ".so"), binaryNaming(staging));
            }
            String many = refusal(() -> SharedToolTree.requireRelocatable(tree, staging, p -> false));
            assertContains(many, "; and 4 more file(s) like these", "a long list is counted, not printed");
            assertFalse(many.contains("lib3.so"), "and stops at the limit: " + many);
        });

        // -------------------------------------------------------- uv-tools

        suite.test("uv-tools shared: one install for two homes, and the second runs no installer", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", "shared", "private");
            SkillStore second = scene.home("second", "shared", "private");

            assertEquals(InstallOutcome.INSTALLED, install(first, "pip"), "first home");
            assertEquals(InstallOutcome.INSTALLED, install(second, "pip"), "second home");
            assertEquals(1, scene.count("uv-install"), "uv tool install ran once for two homes");
            assertEquals(0, scene.count("uv-resolve"), "an exact pin asks no resolver");

            List<SharedStore.Entry> entries = scene.store().list();
            assertEquals(1, entries.size(), "one store entry");
            SharedStore.Entry entry = entries.get(0);
            assertEquals("uv-tools", entry.key().cacheClass(), "class");
            assertEquals(List.of("venvs/" + PIP_TOOL), entry.outputs(), "the entry is the environment");
            assertFalse(Files.exists(entry.payload().resolve("bin"), LinkOption.NOFOLLOW_LINKS),
                    "bin/cli is not in the entry: " + entry.payload());
            assertEquals("1.2.3", entry.facts().get("resolved_version"), "facts: version");
            assertEquals(PipBackend.digest(PIP_TOOL + "==1.2.3", "1.2.3"),
                    entry.facts().get("install_fingerprint"), "facts: the pip-v1 digest");
            assertTrue(entry.facts().get("python").matches("[a-z]+-\\d+\\.\\d+\\.\\d+.*"),
                    "facts: python " + entry.facts().get("python"));
            assertEquals(2L, scene.store().references(entry.key()).stream()
                    .filter(SharedStore.Reference::live).count(), "both homes reference it");

            for (SkillStore home : List.of(first, second)) {
                Path venv = home.venvsDir().resolve(PIP_TOOL);
                Path link = home.cliBinDir().resolve(PIP_TOOL);
                assertTrue(Files.isSymbolicLink(link), "bin/cli entry is a link the home made");
                assertEquals(venv.resolve("bin").resolve(PIP_TOOL), linkEnd(link),
                        "into this home's environment");
                assertEquals(PIP_TOOL + " 1.2.3 from " + venv.toRealPath() + "\n",
                        realPrefix(run(link.toString())), "the tool runs out of the home it is in");
                assertContains(Files.readString(venv.resolve("bin").resolve(PIP_TOOL)),
                        "#!" + venv + "/bin/python\n", "shebang names this home's interpreter link");
                assertContains(Files.readString(venv.resolve("uv-receipt.toml")),
                        home.cliBinDir() + "/" + PIP_TOOL, "the receipt names this home's bin/cli");
                assertFalse(Files.isSymbolicLink(venv), "the environment is a directory of the home's own");
                assertTrue(Files.isWritable(venv.resolve("pyvenv.cfg")), "and writable");
            }
            assertNamesNeither(second.venvsDir(), first.root().toString(), "the building home");
            assertNamesNeither(second.venvsDir(), scene.storeRoot.toString(), "the store");
            assertNamesNeither(first.venvsDir(), scene.storeRoot.toString(), "the store");
        });

        suite.test("uv-tools shared: lock row, fingerprint and RECORD read as a private install's", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore builder = scene.home("builder", "shared", "private");
            SkillStore taker = scene.home("taker", "shared", "private");
            SkillStore own = scene.home("own", "private", "private");
            installAndRecord(builder, "pip");
            installAndRecord(taker, "pip");
            installAndRecord(own, "pip");
            assertEquals(2, scene.count("uv-install"), "one shared build and one private install");

            CliLock.Entry materialized = row(taker, "pip");
            CliLock.Entry privately = row(own, "pip");
            assertEquals(privately.installFingerprint(), materialized.installFingerprint(),
                    "install_fingerprint");
            assertEquals(privately.fingerprint().kind(), materialized.fingerprint().kind(), "kind");
            assertEquals(privately.fingerprint().basis(), materialized.fingerprint().basis(), "basis");
            assertEquals(privately.version(), materialized.version(), "version");
            assertEquals(privately.spec(), materialized.spec(), "spec");
            assertEquals(privately.binary(), materialized.binary(), "binary");
            assertEquals(privately.declaredPin(), materialized.declaredPin(), "declared pin");
            assertEquals(privately.provided(), materialized.provided(), "provided");
            assertContains(materialized.fingerprint().basis(), "version 1.2.3 resolved into venvs/",
                    "a resolved fingerprint, not a declared-only one");

            for (SkillStore home : List.of(taker, own)) {
                Path venv = home.venvsDir().resolve(PIP_TOOL);
                byte[] script = Files.readAllBytes(venv.resolve("bin").resolve(PIP_TOOL));
                assertContains(Files.readString(record(venv)), "../../../bin/" + PIP_TOOL + ",sha256="
                                + SharedUvTool.recordHash(script) + "," + script.length,
                        "RECORD holds the script's hash as it stands in " + home.root().getParent().getFileName());
            }

            // The DAG names the entry on the shim and on the tree.
            SharedStore.Key key = scene.store().list().get(0).key();
            String input = ArtifactIds.sharedStoreInput(key.cacheClass(), key.fingerprint());
            ArtifactIndex index = ArtifactIndex.of(taker);
            Artifact shim = index.byId(ArtifactIds.cliShim("pip", materialized.tool())).orElseThrow();
            Artifact tree = index.byId(ArtifactIds.provisionedTree("venvs", PIP_TOOL)).orElseThrow();
            assertTrue(shim.inputs().contains(input), "shim inputs: " + shim.inputs());
            assertTrue(tree.inputs().contains(input), "tree inputs: " + tree.inputs());
            assertEquals(key.toString(), shim.recorded().get("store_entry"), "recorded on the shim");
            assertEquals(materialized.installFingerprint(),
                    shim.recorded().get("store_entry_install_fingerprint"),
                    "the entry's inputs are the lock row's, so the artifact is not stale");
            Artifact ownShim = ArtifactIndex.of(own)
                    .byId(ArtifactIds.cliShim("pip", privately.tool())).orElseThrow();
            assertTrue(ownShim.inputs().stream().noneMatch(i -> i.startsWith("shared-store:")),
                    "a private install names no entry: " + ownShim.inputs());
        });

        suite.test("uv-tools shared: a range is keyed by what the resolver says, and a hit still installs nothing", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            scene.pipSpec = PIP_TOOL + ">=1";
            SkillStore first = scene.home("first", "shared", "private");
            SkillStore second = scene.home("second", "shared", "private");
            install(first, "pip");
            install(second, "pip");
            assertEquals(1, scene.count("uv-install"), "installed once");
            assertEquals(2, scene.count("uv-resolve"), "each home asked the resolver");
            SharedStore.Entry entry = scene.store().list().get(0);
            assertEquals("4.5.6", entry.facts().get("resolved_version"), "keyed by the resolved version");
            assertEquals(entry.key().fingerprint(), SharedUvTool.storeFingerprint(
                    PIP_TOOL + ">=1", "4.5.6", entry.facts().get("python")), "the key");
            assertContains(run(second.cliBinDir().resolve(PIP_TOOL).toString()), "4.5.6", "runs");
        });

        suite.test("uv-tools shared: forced over unchanged inputs materializes again and never rebuilds", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore home = scene.home("force", "shared", "private");
            install(home, "pip");
            Files.writeString(home.venvsDir().resolve(PIP_TOOL).resolve("scribble"), "mine");
            new InstallerRegistry().installOne(dep(home, "pip"), home, UNIT, true);
            assertEquals(1, scene.count("uv-install"), "no second build");
            assertFalse(Files.exists(home.venvsDir().resolve(PIP_TOOL).resolve("scribble")),
                    "the tree is the entry's again");
            assertFalse(Files.exists(scene.store().list().get(0).payload()
                    .resolve("venvs/" + PIP_TOOL + "/scribble")), "and the entry was never written");
        });

        suite.test("uv-tools shared: a tree that cannot be relocated stays private, with the reason", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            scene.uvExtra = "printf 'lib\\000%s\\n' \"$venv\" > \"$venv/lib/native.so\"";
            SkillStore home = scene.home("native", "shared", "private");
            String log = captureErr(() -> install(home, "pip"));
            assertContains(log, "native.so is a compiled file that records the directory it was built in",
                    "the reason is said");
            assertContains(log, "Installing it privately", "and what happens instead");
            assertEquals(2, scene.count("uv-install"), "the staged build, then the private install");
            assertEquals(0, scene.store().list().size(), "nothing was published");
            assertFalse(Files.exists(home.root().resolve(SharedStore.HOME_RECORD)), "no reference");
            assertContains(run(home.cliBinDir().resolve(PIP_TOOL).toString()),
                    "from " + home.venvsDir().resolve(PIP_TOOL).toRealPath(), "the private tool runs");
            assertContains(scene.read("uv-env"), "UV_TOOL_DIR=" + home.venvsDir() + "\n",
                    "the private install wrote this home's own venvs/");
        });

        suite.test("uv-tools shared: a failed shared build is not a failed install", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            // Fails wherever it is told to build into the store, and nowhere else.
            scene.uvExtra = "case \"$UV_TOOL_DIR\" in */staging/*) exit 3 ;; esac";
            SkillStore home = scene.home("fails", "shared", "private");
            String log = captureErr(() -> assertEquals(InstallOutcome.INSTALLED, install(home, "pip"),
                    "the private install succeeded"));
            assertContains(log, "building the shared entry with", "said");
            assertContains(log, "exited 3", "with what the installer returned");
            assertEquals(0, scene.store().list().size(), "nothing was published");
            assertTrue(Files.isExecutable(home.cliBinDir().resolve(PIP_TOOL)), "the tool is there");
        });

        suite.test("uv-tools shared: a copy that does not run is removed and the home installs its own", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            // The dist-info directory says 1.2.3 and the metadata the
            // interpreter reads says otherwise: the tree passes the build's
            // check and fails the run.
            scene.uvExtra = "sed -i.bak 's/^Version: .*/Version: 9.9.9/' \"$di/METADATA\" && rm \"$di/METADATA.bak\"";
            SkillStore home = scene.home("broken", "shared", "private");
            String log = captureErr(() -> install(home, "pip"));
            assertContains(log, "does not run in this home", "said");
            assertContains(log, "it holds " + PIP_TOOL + " 9.9.9, not 1.2.3", "with the reason");
            assertEquals(2, scene.count("uv-install"), "the entry's build, then the private install");
            assertEquals(List.of(), SharedStore.materialized(home.root()), "the home references nothing");
            assertEquals(0L, scene.store().references(scene.store().list().get(0).key()).stream()
                    .filter(SharedStore.Reference::live).count(), "and the store agrees");
            assertTrue(Files.isExecutable(home.cliBinDir().resolve(PIP_TOOL)), "the private tool is there");
        });

        suite.test("uv-tools repair: interpreter link, pyvenv.cfg home, shebang and RECORD", () -> {
            if (skipWithout("python", PYTHON)) return;
            Path tmp = Files.createTempDirectory("mrc9-venv-").toRealPath();
            Path venv = tmp.resolve("venvs/tool");
            exec(PYTHON.toString(), "-m", "venv", "--without-pip", venv.toString());
            Path bin = venv.resolve("bin");
            Path sitePackages;
            try (var walk = Files.walk(venv.resolve("lib"), 2)) {
                sitePackages = walk.filter(p -> p.getFileName().toString().equals("site-packages"))
                        .findFirst().orElseThrow();
            }
            Path info = Files.createDirectories(sitePackages.resolve("tool-1.0.dist-info"));
            Files.writeString(info.resolve("METADATA"), "Metadata-Version: 2.1\nName: tool\nVersion: 1.0\n");
            // As a copy arrives from a machine state that no longer holds: the
            // interpreter it was built with is gone, and one script still
            // names an interpreter outside the environment.
            Path script = bin.resolve("tool");
            Files.writeString(script, "#!/gone/venvs/tool/bin/python\nimport sys\nprint(sys.prefix)\n");
            Files.setPosixFilePermissions(script, PosixFilePermissions.fromString("rwxr-xr-x"));
            Files.writeString(info.resolve("RECORD"), "../../../bin/tool,sha256=stale,1\n"
                    + "tool-1.0.dist-info/METADATA,sha256=untouched,5\ntool-1.0.dist-info/RECORD,,\n");
            Files.delete(bin.resolve("python"));
            Files.createSymbolicLink(bin.resolve("python"), Path.of("/gone/python3.99"));
            Files.writeString(venv.resolve("pyvenv.cfg"),
                    "home = /gone\nimplementation = CPython\ninclude-system-site-packages = false\n");

            assertContains(failure(() -> SharedUvTool.repair(venv, null)),
                    "its interpreter (/gone/python3.99) is not on this machine", "without one, refused");

            SharedUvTool.Interpreter python = new SharedUvTool.Interpreter(PYTHON, "cpython-test");
            int changed = SharedUvTool.repair(venv, python);
            assertEquals(4, changed, "link, pyvenv.cfg, shebang, RECORD");
            assertEquals(PYTHON.toRealPath(), Files.readSymbolicLink(bin.resolve("python")), "interpreter link");
            assertContains(Files.readString(venv.resolve("pyvenv.cfg")),
                    "home = " + PYTHON.toRealPath().getParent() + "\n", "pyvenv.cfg home");
            assertContains(Files.readString(venv.resolve("pyvenv.cfg")), "implementation = CPython\n",
                    "the other keys are kept");
            assertContains(Files.readString(script), "#!" + bin + "/python\nimport sys\n", "shebang");
            byte[] now = Files.readAllBytes(script);
            assertEquals("../../../bin/tool,sha256=" + SharedUvTool.recordHash(now) + "," + now.length,
                    Files.readAllLines(info.resolve("RECORD")).get(0), "RECORD row of the script");
            assertEquals("tool-1.0.dist-info/METADATA,sha256=untouched,5",
                    Files.readAllLines(info.resolve("RECORD")).get(1), "other rows are left");
            assertEquals(0, SharedUvTool.repair(venv, python), "a second pass changes nothing");

            // MRC-17 (coordinator addition 3): a RECORD none of whose rows
            // changes is not written at all, so it stays the store's bytes.
            // Read-only makes any write of it throw.
            Path other = Files.createDirectories(sitePackages.resolve("other-2.0.dist-info"));
            Files.writeString(other.resolve("RECORD"), "other/__init__.py,sha256=x,1\nother-2.0.dist-info/RECORD,,\n");
            Files.setPosixFilePermissions(other.resolve("RECORD"), PosixFilePermissions.fromString("r--r--r--"));
            Files.setPosixFilePermissions(info.resolve("RECORD"), PosixFilePermissions.fromString("r--r--r--"));
            assertEquals(0, SharedUvTool.repair(venv, python), "no row changes: neither RECORD is opened for writing");
            Files.setPosixFilePermissions(info.resolve("RECORD"), PosixFilePermissions.fromString("rw-r--r--"));

            // MRC-17 (coordinator addition 2): the check writes no bytecode.
            List<Path> pycBefore = bytecode(venv);
            SharedUvTool.verify(venv, "tool", "1.0");
            assertEquals(pycBefore, bytecode(venv), "verify left no .pyc in the environment");
            assertEquals(venv.toRealPath().toString(), realPrefix(run(script.toString())).trim(),
                    "the repaired script runs in the environment");
            assertContains(failure(() -> SharedUvTool.verify(venv, "tool", "2.0")),
                    "it holds tool 1.0, not 2.0", "verify reads the version through the interpreter");
        });

        suite.test("uv-tools private: the command, the target and the home are as before, and no store is opened", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore home = scene.home("private", "private", "private");
            assertEquals(InstallOutcome.INSTALLED, install(home, "pip"), "installed");
            assertEquals("tool install --force " + PIP_TOOL + "==1.2.3\n", scene.read("uv-args"),
                    "the command line uv was given");
            assertContains(scene.read("uv-env"), "UV_TOOL_DIR=" + home.venvsDir() + "\n", "UV_TOOL_DIR");
            assertContains(scene.read("uv-env"), "UV_TOOL_BIN_DIR=" + home.cliBinDir() + "\n", "UV_TOOL_BIN_DIR");
            assertFalse(Files.exists(scene.storeRoot), "the shared store was never created");
            assertFalse(Files.exists(home.root().resolve(SharedStore.HOME_RECORD)),
                    "the home records no materialization");
            assertEquals(InstallOutcome.ALREADY_PRESENT, install(home, "pip"), "and a second pass skips");
            assertEquals(1, scene.count("uv-install"), "one install");
        });

        suite.test("uv-tools: a private install over a materialized tree releases the reference", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore home = scene.home("back", "shared", "private");
            install(home, "pip");
            assertEquals(1, SharedStore.materialized(home.root()).size(), "referenced");
            Files.writeString(home.root().resolve("home.policy.toml"), "policy = \"live\"\n");
            new InstallerRegistry().installOne(dep(home, "pip"), home, UNIT, true);
            assertEquals(List.of(), SharedStore.materialized(home.root()), "released");
        });

        // -------------------------------------------------------------- npm

        suite.test("npm shared: one install for two homes, links made per home, and a sibling package survives", () -> {
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            SkillStore first = scene.home("first", "private", "shared");
            SkillStore second = scene.home("second", "private", "shared");
            for (SkillStore home : List.of(first, second)) {
                install(home, "npm", NPM_OTHER);
                install(home, "npm", NPM_TOOL);
            }
            assertEquals(2, scene.count("npm-install"), "npm install ran once per package for two homes");
            assertEquals(0, scene.count("npm-view"), "an exact spec asks no registry");

            List<SharedStore.Entry> entries = scene.store().list();
            assertEquals(2, entries.size(), "one entry per package");
            SharedStore.Entry entry = entries.stream()
                    .filter(e -> NPM_TOOL.equals(e.facts().get("package_name"))).findFirst().orElseThrow();
            assertEquals(List.of("npm/" + UNIT + "/lib/node_modules/" + NPM_TOOL), entry.outputs(),
                    "the entry is the package, not the prefix");
            assertFalse(Files.exists(entry.payload().resolve("npm/" + UNIT + "/bin"),
                    LinkOption.NOFOLLOW_LINKS), "the prefix's bin/ is not in the entry");
            assertEquals(NpmBackend.digest(NPM_TOOL + "@2.0.1", "2.0.1"),
                    entry.facts().get("install_fingerprint"), "facts: the npm-v1 digest");
            assertEquals("0.0-test", entry.facts().get("node"), "facts: the bundled Node's version");

            for (SkillStore home : List.of(first, second)) {
                Path prefix = home.npmDir().resolve(UNIT);
                Path packageDir = prefix.resolve("lib/node_modules").resolve(NPM_TOOL);
                assertEquals(Path.of("../lib/node_modules/" + NPM_TOOL + "/bin/cli.js"),
                        Files.readSymbolicLink(prefix.resolve("bin").resolve(NPM_TOOL)),
                        "the prefix link is relative, as npm makes it");
                assertEquals(prefix.resolve("bin").resolve(NPM_TOOL),
                        linkEnd(home.cliBinDir().resolve(NPM_TOOL)), "bin/cli link");
                assertEquals(NPM_TOOL + " 2.0.1 from " + packageDir.toRealPath() + "/bin\n",
                        run(home.cliBinDir().resolve(NPM_TOOL).toString()), "runs out of this home");
                assertContains(run(home.cliBinDir().resolve(NPM_OTHER).toString()), NPM_OTHER + " 2.0.1",
                        "the package materialized first is still there");
                assertEquals("built at " + packageDir + "\n",
                        Files.readString(packageDir.resolve("build-info.txt")),
                        "an absolute path in the tree names this home");
            }
            assertNamesNeither(second.npmDir(), first.root().toString(), "the building home");
            assertNamesNeither(second.npmDir(), scene.storeRoot.toString(), "the store");
        });

        suite.test("npm shared: lock row and fingerprint read as a private install's, and the DAG names the entry", () -> {
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            SkillStore builder = scene.home("builder", "private", "shared");
            SkillStore taker = scene.home("taker", "private", "shared");
            SkillStore own = scene.home("own", "private", "private");
            installAndRecord(builder, "npm");
            installAndRecord(taker, "npm");
            installAndRecord(own, "npm");
            assertEquals(2, scene.count("npm-install"), "one shared build and one private install");

            CliLock.Entry materialized = row(taker, "npm");
            CliLock.Entry privately = row(own, "npm");
            assertEquals(privately.installFingerprint(), materialized.installFingerprint(),
                    "install_fingerprint");
            assertEquals(privately.fingerprint().kind(), materialized.fingerprint().kind(), "kind");
            assertEquals(privately.fingerprint().basis(), materialized.fingerprint().basis(), "basis");
            assertEquals(privately.version(), materialized.version(), "version");
            assertEquals(privately.spec(), materialized.spec(), "spec");
            assertEquals(privately.binary(), materialized.binary(), "binary");
            assertEquals(privately.provided(), materialized.provided(), "provided");
            assertContains(materialized.fingerprint().basis(), "version 2.0.1 installed into npm/" + UNIT,
                    "a resolved fingerprint");

            SharedStore.Key key = scene.store().list().get(0).key();
            String input = ArtifactIds.sharedStoreInput(key.cacheClass(), key.fingerprint());
            ArtifactIndex index = ArtifactIndex.of(taker);
            Artifact shim = index.byId(ArtifactIds.cliShim("npm", materialized.tool())).orElseThrow();
            Artifact tree = index.byId(ArtifactIds.provisionedTree("npm", UNIT)).orElseThrow();
            assertTrue(shim.inputs().contains(input), "shim inputs: " + shim.inputs());
            assertTrue(tree.inputs().contains(input), "tree inputs: " + tree.inputs());
            assertEquals(materialized.installFingerprint(),
                    shim.recorded().get("store_entry_install_fingerprint"), "the entry's inputs");
        });

        suite.test("npm shared: a range is keyed by what the registry says", () -> {
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            scene.npmSpec = NPM_TOOL + "@^7";
            SkillStore first = scene.home("first", "private", "shared");
            SkillStore second = scene.home("second", "private", "shared");
            install(first, "npm");
            install(second, "npm");
            assertEquals(1, scene.count("npm-install"), "installed once");
            assertEquals(2, scene.count("npm-view"), "each home asked the registry");
            assertEquals("7.8.9", scene.store().list().get(0).facts().get("resolved_version"),
                    "keyed by the resolved version");
        });

        suite.test("npm shared: a package installed as a link stays private, with the reason", () -> {
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            scene.npmExtra = "mv \"$dir\" \"$prefix/elsewhere\" && ln -s \"$prefix/elsewhere\" \"$dir\"";
            SkillStore home = scene.home("linked", "private", "shared");
            String log = captureErr(() -> install(home, "npm"));
            assertContains(log, "as a link to", "the reason is said");
            assertContains(log, "Installing it privately", "and what happens instead");
            assertEquals(0, scene.store().list().size(), "nothing was published");
            assertEquals(2, scene.count("npm-install"), "the staged build, then the private install");
            assertTrue(Files.exists(home.cliBinDir().resolve(NPM_TOOL)), "the private tool is linked");
        });

        suite.test("npm private: the command and the prefix are as before, and no store is opened", () -> {
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            SkillStore home = scene.home("private", "private", "private");
            assertEquals(InstallOutcome.INSTALLED, install(home, "npm"), "installed");
            assertEquals("install -g --prefix " + home.npmDir().resolve(UNIT) + " " + NPM_TOOL + "@2.0.1\n",
                    scene.read("npm-args"), "the command line npm was given");
            assertFalse(Files.exists(scene.storeRoot), "the shared store was never created");
            assertFalse(Files.exists(home.root().resolve(SharedStore.HOME_RECORD)),
                    "the home records no materialization");
            assertContains(run(home.cliBinDir().resolve(NPM_TOOL).toString()), "2.0.1", "runs");
        });

        suite.test("npm repair: bin links from the package's own declaration", () -> {
            Path tmp = Files.createTempDirectory("mrc9-npm-").toRealPath();
            Path prefix = tmp.resolve("npm/unit");
            Path scoped = Files.createDirectories(prefix.resolve("lib/node_modules/@scope/thing"));
            Files.writeString(scoped.resolve("main.js"), "#!/usr/bin/env node\n");
            Files.writeString(scoped.resolve("package.json"),
                    "{\"name\":\"@scope/thing\",\"version\":\"1.0.0\",\"bin\":\"main.js\"}");
            assertEquals(List.of("thing"), SharedNpmTree.linkBins(prefix, scoped, "@scope/thing"),
                    "a string bin is named for the package, without its scope");
            assertEquals(Path.of("../lib/node_modules/@scope/thing/main.js"),
                    Files.readSymbolicLink(prefix.resolve("bin/thing")), "relative link");
            assertTrue(Files.isExecutable(scoped.resolve("main.js")), "the target is made executable");

            Path many = Files.createDirectories(prefix.resolve("lib/node_modules/many/bin"));
            Files.writeString(many.resolve("a.js"), "");
            Files.writeString(many.resolve("b.js"), "");
            Files.writeString(many.getParent().resolve("package.json"),
                    "{\"name\":\"many\",\"version\":\"1.0.0\",\"bin\":{\"a\":\"bin/a.js\",\"b\":\"./bin/b.js\"}}");
            assertEquals(List.of("a", "b"), SharedNpmTree.linkBins(prefix, many.getParent(), "many"),
                    "an object bin links each name");
            assertEquals(Path.of("../lib/node_modules/many/bin/b.js"),
                    Files.readSymbolicLink(prefix.resolve("bin/b")), "normalized");

            Files.writeString(many.getParent().resolve("package.json"),
                    "{\"name\":\"many\",\"version\":\"1.0.0\",\"bin\":{\"x\":\"../../../../escape\"}}");
            assertContains(failure(() -> SharedNpmTree.linkBins(prefix, many.getParent(), "many")),
                    "which is not a file of the package", "a bin outside the package is refused");

            Files.writeString(many.getParent().resolve("package.json"), "{\"name\":\"many\",\"version\":\"1.0.0\"}");
            assertEquals(List.of(), SharedNpmTree.linkBins(prefix, many.getParent(), "many"), "no bin, no link");
        });

        // ------------------------------------------------------------ tools

        suite.test("tools shared: what the script wrote under tools/ is in its entry and reaches the second home", () -> {
            Scene scene = Scene.create();
            SkillStore first = scene.scriptHome("first", "shared");
            SkillStore second = scene.scriptHome("second", "shared");
            Files.createDirectories(first.root().resolve("tools/already"));
            Files.writeString(first.root().resolve("tools/already/marker"), "the home's own\n");

            install(first, "skill-script");
            install(second, "skill-script");
            assertEquals(1, scene.count("script"), "the script ran once");
            SharedStore.Entry entry = scene.store().list().get(0);
            assertEquals(List.of("bin/cli/mrc9-script-tool", "cache/skill-script-" + UNIT + "-mrc9-script-tool",
                    "tools/mrc9-thing"), entry.outputs(), "tools/ is an output of the script's entry");
            assertEquals("tools", entry.facts().get("captures"), "and the entry says so");
            assertFalse(Files.exists(entry.payload().resolve("tools/already"), LinkOption.NOFOLLOW_LINKS),
                    "a tool the home already had is not in the entry");
            assertEquals("saw the home's own\n", Files.readString(first.root().resolve("tools/mrc9-thing/saw")),
                    "the script could read the home's existing tools while it built");
            for (SkillStore home : List.of(first, second)) {
                assertEquals("home=" + home.root() + "\n",
                        Files.readString(home.root().resolve("tools/mrc9-thing/where")),
                        "the tool names the home it stands in");
            }
            assertEquals("the home's own\n", Files.readString(first.root().resolve("tools/already/marker")),
                    "and the home's own tool is untouched");
            ArtifactIndex index = ArtifactIndex.of(second);
            Artifact tree = index.byId(ArtifactIds.provisionedTree("tools", "mrc9-thing")).orElseThrow();
            assertTrue(tree.inputs().contains(ArtifactIds.sharedStoreInput(
                    entry.key().cacheClass(), entry.key().fingerprint())), "tree inputs: " + tree.inputs());
        });

        suite.test("tools private: the skill-script entry is the one MRC-7 built, under the key it had", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.scriptHome("only", "private");
            install(home, "skill-script");
            SharedStore.Entry entry = scene.store().list().get(0);
            assertEquals(List.of("bin/cli/mrc9-script-tool", "cache/skill-script-" + UNIT + "-mrc9-script-tool"),
                    entry.outputs(), "no tools output");
            assertEquals(null, entry.facts().get("captures"), "and no claim to one");
            CliDependency dep = dep(home, "skill-script");
            Path unit = home.skillDir(UNIT);
            String install = entry.facts().get("install_fingerprint");
            assertEquals(SkillScriptBackend.storeFingerprint(UNIT, dep, install, unit),
                    entry.key().fingerprint(), "the MRC-7 key");
            assertFalse(entry.key().fingerprint().equals(
                    SkillScriptBackend.storeFingerprint(UNIT, dep, install, unit, true)),
                    "an entry that holds tools/ is another key");
        });

        // --------------------------------------------------------------- pm

        suite.test("pm shared: accepted, changes nothing, and cache describe says why", () -> {
            Scene scene = Scene.create();
            SkillStore home = scene.home("pm", "shared", "shared");
            Files.writeString(home.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\npm = \"shared\"\ntools = \"shared\"\nuv-tools = \"shared\"\n");
            assertEquals(null, CacheClass.PM.whyNot(Mode.SHARED), "the description accepts it");
            JsonNode doc = JSON.readTree(capture(new CacheCommand.DescribeCmd(home), "--json"));
            JsonNode pm = classRow(doc, "pm");
            assertEquals("shared", pm.get("mode").asText(), "effective mode");
            assertContains(pm.get("shared_effect").asText(), "no effect: pm/ is carried by `home clone`",
                    "the reason is in the report");
            assertContains(classRow(doc, "tools").get("shared_effect").asText(),
                    "only for a unit whose skill-script class is also shared", "tools says what it depends on");
            assertContains(classRow(doc, "uv-tools").get("shared_effect").asText(),
                    "installed privately with a warning", "uv-tools says when it falls back");
            assertTrue(classRow(doc, "npm").get("shared_effect").isNull(),
                    "a class that is not shared carries no such line");
            assertContains(capture(new CacheCommand.DescribeCmd(home)), "    shared: no effect: pm/",
                    "and in the human report");
            // The bundled package manager is found exactly as in mode private.
            assertNotNull(new dev.skillmanager.pm.PackageManagerRuntime(home).bundledPath("uv"),
                    "pm/uv is this home's own");
            assertFalse(Files.exists(scene.storeRoot), "and no store entry was made for it");
        });

        // ------------------------------------------------ cache apply (MRC-11)

        suite.test("cache apply: a private uv tool and npm package become the store's entries, and still run", () -> {
            if (skipWithout("python", PYTHON) || skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            SkillStore home = scene.home("one", "private", "private");
            installAndRecord(home, "pip");
            installAndRecord(home, "npm");
            String pipBefore = run(home.cliBinDir().resolve(PIP_TOOL).toString());
            String npmBefore = run(home.cliBinDir().resolve(NPM_TOOL).toString());
            Files.writeString(home.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\nuv-tools = \"shared\"\nnpm = \"shared\"\n");

            var result = dev.skillmanager.policy.CacheReshaper.apply(home,
                    dev.skillmanager.policy.CacheReshaper.Options.defaults(), false);

            for (CacheClass cls : List.of(CacheClass.UV_TOOLS, CacheClass.NPM)) {
                var row = result.classes().stream().filter(c -> c.plan().cls() == cls).findFirst().orElseThrow();
                assertEquals("APPLIED", row.outcome().name(), cls.wire() + ": " + row.error() + " "
                        + row.plan().steps().stream().map(st -> st.line()).toList());
                assertEquals(List.of("publish", "materialize"),
                        row.plan().steps().stream().map(st -> st.action().wire()).toList(),
                        cls.wire() + ": this home's tree becomes the entry");
            }
            assertEquals(1, scene.count("uv-install"), "uv ran once, for the private install");
            assertEquals(1, scene.count("npm-install"), "npm ran once, for the private install");
            assertEquals(2, scene.store().list().size(), "one entry per tool");
            assertEquals(pipBefore, run(home.cliBinDir().resolve(PIP_TOOL).toString()), "the uv tool still runs");
            assertEquals(npmBefore, run(home.cliBinDir().resolve(NPM_TOOL).toString()), "the npm package still runs");
            assertEquals(2, SharedStore.materialized(home.root()).size(), "the home records both copies");
            assertFalse(dev.skillmanager.policy.CacheReshaper.apply(home,
                    dev.skillmanager.policy.CacheReshaper.Options.defaults(), false).plan().changes(),
                    "applying again changes nothing");

            // A second home takes the entries without an installer, as MRC-9 built it.
            SkillStore second = scene.home("two", "shared", "shared");
            installAndRecord(second, "pip");
            installAndRecord(second, "npm");
            assertEquals(1, scene.count("uv-install"), "the second home ran no uv");
            assertEquals(1, scene.count("npm-install"), "and no npm");
            assertContains(run(second.cliBinDir().resolve(PIP_TOOL).toString()),
                    second.root() + "/venvs/" + PIP_TOOL,
                    "an entry published by cache apply runs in another home, from that home");
        });

        suite.test("cache apply: uv-tools to a link on the lock's word, and back by the backend", () -> {
            if (skipWithout("python", PYTHON)) return;
            Scene scene = Scene.create();
            SkillStore parent = scene.home("parent", "private", "private");
            SkillStore child = scene.home("child", "private", "private");
            dev.skillmanager.store.HomeProvenance.recordDescent(parent.root(), child.root());
            installAndRecord(parent, "pip");
            installAndRecord(child, "pip");
            String expected = run(child.cliBinDir().resolve(PIP_TOOL).toString());
            Files.writeString(child.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\nuv-tools = \"link\"\n");
            var only = dev.skillmanager.policy.CacheReshaper.Options.defaults()
                    .only(java.util.Set.of(CacheClass.UV_TOOLS));

            var linked = dev.skillmanager.policy.CacheReshaper.apply(child, only, false).classes().get(0);
            assertEquals("APPLIED", linked.outcome().name(), "linked: " + linked.plan().refusal()
                    + " " + linked.error());
            assertEquals(List.of("remove-tree", "place-link"),
                    linked.plan().steps().stream().map(st -> st.action().wire()).toList(), "remove, then link");
            assertTrue(Files.isSymbolicLink(child.root().resolve("venvs")), "venvs is a link");
            assertContains(run(child.cliBinDir().resolve(PIP_TOOL).toString()),
                    parent.root() + "/venvs/" + PIP_TOOL, "the tool runs through the link, from the parent's tree");

            Files.writeString(child.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\nuv-tools = \"private\"\n");
            var back = dev.skillmanager.policy.CacheReshaper.apply(child, only, false).classes().get(0);
            assertEquals("APPLIED", back.outcome().name(), "private again: " + back.error());
            assertEquals(List.of("remove-link", "provision"),
                    back.plan().steps().stream().map(st -> st.action().wire()).toList(), "unlink, then install");
            assertTrue(Files.isDirectory(child.root().resolve("venvs/" + PIP_TOOL), LinkOption.NOFOLLOW_LINKS),
                    "a real environment in the child");
            assertEquals(3, scene.count("uv-install"), "uv ran once more, in the child");
            assertEquals(expected, run(child.cliBinDir().resolve(PIP_TOOL).toString()), "and the tool runs");
            assertTrue(Files.isDirectory(parent.root().resolve("venvs/" + PIP_TOOL)), "the parent's is untouched");
        });

        // ------------------------------------------------------ MRC-17 (#496)

        suite.test("MRC-17 npm shared: a package with dependencies nested under it runs from the second home", () -> {
            // pr-488 #1, as a global install really lays a package out: its
            // dependencies are INSIDE the package directory, so the entry
            // holds them. Live on rimraf@5.0.5 and @moonrepo/cli@2.6.8:
            // results/epic-monorepo-cache/tickets/MRC-17/live-npm.txt.
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            scene.npmExtra = """
                    mkdir -p "$dir/node_modules/dep"
                    echo 'module.exports = "dep-ok"' > "$dir/node_modules/dep/index.js"
                    printf '#!/usr/bin/env node\\nconsole.log(require("dep"))\\n' > "$dir/bin/cli.js"
                    """;
            SkillStore first = scene.home("first", "private", "shared");
            SkillStore second = scene.home("second", "private", "shared");
            install(first, "npm");
            install(second, "npm");
            assertEquals(1, scene.count("npm-install"), "one install for two homes");
            assertEquals("dep-ok\n", run(second.cliBinDir().resolve(NPM_TOOL).toString()),
                    "the materialized tool finds its dependency in the second home");
        });

        suite.test("MRC-17 npm shared: an install that places a package beside the declared one is not shared without it", () -> {
            // pr-488 #1, the layout the finding assumed. The entry is pruned
            // to the package directory, so a sibling would be lost to every
            // home; the package is then installed privately, whole.
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            scene.npmExtra = """
                    mkdir -p "$prefix/lib/node_modules/hoisted"
                    echo 'module.exports = "hoisted-ok"' > "$prefix/lib/node_modules/hoisted/index.js"
                    printf '#!/usr/bin/env node\\nconsole.log(require("hoisted"))\\n' > "$dir/bin/cli.js"
                    """;
            SkillStore home = scene.home("hoisting", "private", "shared");
            String log = captureErr(() -> install(home, "npm"));
            assertEquals("hoisted-ok\n", run(home.cliBinDir().resolve(NPM_TOOL).toString()),
                    "the installed tool runs: it has the package npm placed beside it");
            assertEquals(0, scene.store().list().size(), "and no entry was published without that package");
            assertContains(log, "hoisted", "the reason names what would have been lost");
            assertContains(log, "Installing it privately", "and what happens instead");
        });

        suite.test("MRC-17 cache apply: a package the recorded install placed beside the declared one is that install's; one added later is not", () -> {
            // The caveat MRC-11 raised: a sibling package has no lock row of
            // its own. It is not "unattributed" when the unit's recorded
            // install wrote it, and the record is then what proves its bytes.
            if (skipWithout("node", NODE)) return;
            Scene scene = Scene.create();
            scene.npmExtra = """
                    mkdir -p "$prefix/lib/node_modules/hoisted"
                    echo 'module.exports = "hoisted-ok"' > "$prefix/lib/node_modules/hoisted/index.js"
                    """;
            var only = dev.skillmanager.policy.CacheReshaper.Options.defaults()
                    .only(java.util.Set.of(CacheClass.NPM));
            String none = "policy = \"live\"\n\n[cache]\nnpm = \"none\"\n";

            SkillStore later = scene.home("later", "private", "private");
            installAndRecord(later, "npm");
            Path added = later.npmDir().resolve(UNIT).resolve("lib/node_modules/added-by-hand");
            Files.createDirectories(added);
            Files.writeString(added.resolve("index.js"), "module.exports = 1\n");
            Files.writeString(later.root().resolve("home.policy.toml"), none);
            var refused = dev.skillmanager.policy.CacheReshaper.apply(later, only, false).classes().get(0);
            assertEquals("REFUSED", refused.outcome().name(), "a package nobody installed is not removed");
            assertContains(refused.plan().refusal(), "added-by-hand", "and the refusal names it");
            assertTrue(Files.isRegularFile(added.resolve("index.js")), "it is still there");

            SkillStore home = scene.home("hoisting", "private", "private");
            installAndRecord(home, "npm");
            Files.writeString(home.root().resolve("home.policy.toml"), none);
            var applied = dev.skillmanager.policy.CacheReshaper.apply(home, only, false).classes().get(0);
            assertEquals("APPLIED", applied.outcome().name(), "the sibling is part of the recorded install: "
                    + applied.plan().refusal());
            assertFalse(Files.exists(home.npmDir(), LinkOption.NOFOLLOW_LINKS), "npm/ is removed");
        });

        return suite.runAll();
    }

    // ------------------------------------------------------------- fixture

    /** One temporary store, per-run counters, and any number of homes holding the same unit. */
    private static final class Scene {
        final Path tmp;
        final Path storeRoot;
        final Path logs;
        String pipSpec = PIP_TOOL + "==1.2.3";
        String npmSpec = NPM_TOOL + "@2.0.1";
        /** Shell appended to the stand-in uv's install, with {@code $venv} and {@code $di} set. */
        String uvExtra = ":";
        /** Shell appended to the stand-in npm's install, with {@code $dir} and {@code $prefix} set. */
        String npmExtra = ":";

        private Scene(Path tmp) throws IOException {
            this.tmp = tmp;
            this.storeRoot = tmp.resolve("store");
            this.logs = Files.createDirectories(tmp.resolve("logs"));
        }

        static Scene create() throws IOException {
            Scene scene = new Scene(Files.createTempDirectory("uvnpm-shared-").toRealPath());
            // Not created: a test of mode private asserts it still does not exist.
            System.setProperty(SharedStore.PROPERTY, scene.storeRoot.toString());
            return scene;
        }

        SharedStore store() {
            return SharedStore.at(storeRoot);
        }

        int count(String what) throws IOException {
            Path file = logs.resolve(what + ".count");
            return Files.isRegularFile(file) ? Files.readAllLines(file).size() : 0;
        }

        String read(String what) throws IOException {
            return Files.readString(logs.resolve(what));
        }

        SkillStore home(String name, String uvMode, String npmMode) throws Exception {
            SkillStore store = new SkillStore(tmp.resolve(name).resolve(".skill-manager"));
            store.init();
            Path unit = store.skillDir(UNIT);
            Files.createDirectories(unit);
            Files.writeString(unit.resolve("SKILL.md"),
                    "---\nname: " + UNIT + "\ndescription: fixture\n---\nbody\n");
            Files.writeString(unit.resolve("skill-manager.toml"), """
                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    description = "shared uv and npm fixture"

                    [[cli_dependencies]]
                    spec = "pip:%s"
                    on_path = "%s"

                    [[cli_dependencies]]
                    spec = "npm:%s"
                    on_path = "%s"

                    [[cli_dependencies]]
                    spec = "npm:%s@2.0.1"
                    on_path = "%s"
                    """.formatted(UNIT, pipSpec, PIP_TOOL, npmSpec, NPM_TOOL, NPM_OTHER, NPM_OTHER));
            register(store);
            Files.writeString(store.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\nuv-tools = \"" + uvMode + "\"\nnpm = \"" + npmMode + "\"\n");
            if ("private".equals(uvMode) && "private".equals(npmMode)) {
                Files.writeString(store.root().resolve("home.policy.toml"), "policy = \"live\"\n");
            }
            bundle(store, "uv", "uv", uvScript());
            if (NODE != null) {
                Path bin = bundle(store, "node", "npm", npmScript());
                Files.createSymbolicLink(bin.resolve("node"), NODE);
            }
            return store;
        }

        /** A home whose unit declares one skill-script that writes a cache tree, a shim and a tools/ tree. */
        SkillStore scriptHome(String name, String toolsMode) throws Exception {
            SkillStore store = new SkillStore(tmp.resolve(name).resolve(".skill-manager"));
            store.init();
            Path unit = store.skillDir(UNIT);
            Files.createDirectories(unit.resolve("skill-scripts"));
            Files.writeString(unit.resolve("SKILL.md"),
                    "---\nname: " + UNIT + "\ndescription: fixture\n---\nbody\n");
            Files.writeString(unit.resolve("skill-manager.toml"), """
                    [skill]
                    name = "%s"
                    version = "0.1.0"
                    description = "shared tools fixture"

                    [[cli_dependencies]]
                    spec = "skill-script:mrc9-script-tool"
                    on_path = "mrc9-script-tool"

                    [cli_dependencies.install.any]
                    script = "install.sh"
                    binary = "mrc9-script-tool"
                    """.formatted(UNIT));
            Files.writeString(unit.resolve("skill-scripts/install.sh"), """
                    #!/bin/sh
                    set -eu
                    echo run >> "@LOGS@/script.count"
                    tree="$SKILL_MANAGER_CACHE_DIR/skill-script-$SKILL_NAME-mrc9-script-tool"
                    mkdir -p "$tree" "$SKILL_MANAGER_HOME/bin/cli" "$SKILL_MANAGER_HOME/tools/mrc9-thing"
                    echo payload > "$tree/payload"
                    echo "home=$SKILL_MANAGER_HOME" > "$SKILL_MANAGER_HOME/tools/mrc9-thing/where"
                    if [ -f "$SKILL_MANAGER_HOME/tools/already/marker" ]; then
                      echo "saw $(cat "$SKILL_MANAGER_HOME/tools/already/marker")" > "$SKILL_MANAGER_HOME/tools/mrc9-thing/saw"
                    fi
                    printf '#!/bin/sh\\necho ok\\n' > "$SKILL_MANAGER_HOME/bin/cli/mrc9-script-tool"
                    chmod +x "$SKILL_MANAGER_HOME/bin/cli/mrc9-script-tool"
                    """.replace("@LOGS@", logs.toString()));
            register(store);
            Files.writeString(store.root().resolve("home.policy.toml"),
                    "policy = \"live\"\n\n[cache]\nskill-script = \"shared\"\ntools = \"" + toolsMode + "\"\n");
            return store;
        }

        private static void register(SkillStore store) throws IOException {
            new UnitStore(store).write(new InstalledUnit(UNIT, "0.1.0",
                    InstalledUnit.Kind.LOCAL_DIR, InstalledUnit.InstallSource.LOCAL_FILE,
                    null, null, null, "2026-01-01T00:00:00Z", List.of(), UnitKind.SKILL));
        }

        /** {@code pm/<id>/0.0-test/bin/<tool>} with {@code current} naming it, as a real home holds one. */
        private static Path bundle(SkillStore store, String id, String tool, String script)
                throws IOException {
            Path version = store.root().resolve("pm").resolve(id).resolve("0.0-test");
            Path bin = Files.createDirectories(version.resolve("bin"));
            Path file = bin.resolve(tool);
            Files.writeString(file, script);
            Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwxr-xr-x"));
            Files.createSymbolicLink(version.getParent().resolve("current"), version);
            return bin;
        }

        /**
         * Writes what {@code uv tool install} writes: a virtual environment in
         * {@code $UV_TOOL_DIR/<name>} with one entry-point script, the
         * distribution's {@code .dist-info} with a {@code RECORD} row for the
         * script, {@code uv-receipt.toml}, and a link in {@code $UV_TOOL_BIN_DIR}.
         */
        private String uvScript() {
            return """
                    #!/bin/sh
                    set -eu
                    LOGS="@LOGS@"
                    case "$1 $2" in
                      "python find")
                        echo "@PYTHON@"
                        exit 0 ;;
                      "pip compile")
                        echo run >> "$LOGS/uv-resolve.count"
                        for last; do :; done
                        echo "$(sed -e 's/[><=!~ ].*//' "$last")==4.5.6"
                        exit 0 ;;
                      "tool install")
                        echo run >> "$LOGS/uv-install.count"
                        echo "$*" > "$LOGS/uv-args"
                        env | grep '^UV_TOOL' | sort > "$LOGS/uv-env"
                        shift 2
                        py="@PYTHON@"; pkg=""
                        while [ $# -gt 0 ]; do
                          case "$1" in
                            --force) ;;
                            --python) py="$2"; shift ;;
                            *) pkg="$1" ;;
                          esac
                          shift
                        done
                        name=$(printf %s "$pkg" | sed -e 's/[><=!~ ].*//')
                        ver=$(printf %s "$pkg" | sed -n 's/.*==//p')
                        [ -n "$ver" ] || ver="4.5.6"
                        venv="$UV_TOOL_DIR/$name"
                        rm -rf "$venv"
                        "$py" -m venv --without-pip "$venv"
                        sp=$(echo "$venv"/lib/python*/site-packages)
                        di="$sp/$(printf %s "$name" | tr - _)-$ver.dist-info"
                        mkdir -p "$di"
                        printf 'Metadata-Version: 2.1\\nName: %s\\nVersion: %s\\n' "$name" "$ver" > "$di/METADATA"
                        printf '#!%s/bin/python\\nimport sys\\nprint("%s %s from " + sys.prefix)\\n' "$venv" "$name" "$ver" > "$venv/bin/$name"
                        chmod +x "$venv/bin/$name"
                        "$py" -c 'import base64,hashlib,sys
                    b=open(sys.argv[1],"rb").read()
                    h=base64.urlsafe_b64encode(hashlib.sha256(b).digest()).rstrip(b"=").decode()
                    print("../../../bin/%s,sha256=%s,%d" % (sys.argv[2], h, len(b)))' "$venv/bin/$name" "$name" > "$di/RECORD"
                        printf '[tool]\\nrequirements = [{ name = "%s" }]\\nentrypoints = [\\n    { name = "%s", install-path = "%s/%s" },\\n]\\n' "$name" "$name" "$UV_TOOL_BIN_DIR" "$name" > "$venv/uv-receipt.toml"
                        mkdir -p "$UV_TOOL_BIN_DIR"
                        ln -sf "$venv/bin/$name" "$UV_TOOL_BIN_DIR/$name"
                        @EXTRA@
                        exit 0 ;;
                    esac
                    echo "stand-in uv: unexpected $*" >&2
                    exit 64
                    """.replace("@LOGS@", logs.toString())
                    .replace("@PYTHON@", String.valueOf(PYTHON))
                    .replace("@EXTRA@", uvExtra);
        }

        /**
         * Writes what {@code npm install -g --prefix} writes: the package under
         * {@code lib/node_modules} and a relative link in the prefix's {@code bin/}.
         */
        private String npmScript() {
            return """
                    #!/bin/sh
                    set -eu
                    LOGS="@LOGS@"
                    case "$1" in
                      view)
                        echo run >> "$LOGS/npm-view.count"
                        echo '["7.0.0","7.8.9"]'
                        exit 0 ;;
                      install)
                        echo run >> "$LOGS/npm-install.count"
                        echo "$*" > "$LOGS/npm-args"
                        shift
                        prefix=""; pkg=""
                        while [ $# -gt 0 ]; do
                          case "$1" in
                            -g) ;;
                            --prefix) prefix="$2"; shift ;;
                            *) pkg="$1" ;;
                          esac
                          shift
                        done
                        name="${pkg%@*}"
                        ver="${pkg##*@}"
                        case "$ver" in [0-9]*.[0-9]*.[0-9]*) ;; *) ver="7.8.9" ;; esac
                        dir="$prefix/lib/node_modules/$name"
                        mkdir -p "$dir/bin" "$prefix/bin"
                        printf '{"name":"%s","version":"%s","bin":{"%s":"bin/cli.js"}}\\n' "$name" "$ver" "$name" > "$dir/package.json"
                        printf '#!/usr/bin/env node\\nconsole.log("%s %s from " + __dirname)\\n' "$name" "$ver" > "$dir/bin/cli.js"
                        chmod +x "$dir/bin/cli.js"
                        printf 'built at %s\\n' "$dir" > "$dir/build-info.txt"
                        ln -sf "../lib/node_modules/$name/bin/cli.js" "$prefix/bin/$name"
                        @EXTRA@
                        exit 0 ;;
                    esac
                    echo "stand-in npm: unexpected $*" >&2
                    exit 64
                    """.replace("@LOGS@", logs.toString()).replace("@EXTRA@", npmExtra);
        }
    }

    // ------------------------------------------------------------- helpers

    private static CliDependency dep(SkillStore store, String backend) throws IOException {
        return dep(store, backend, null);
    }

    private static CliDependency dep(SkillStore store, String backend, String onPath) throws IOException {
        for (var unit : store.listInstalledUnits().units()) {
            for (CliDependency dep : unit.cliDependencies()) {
                if (!backend.equals(dep.backend())) continue;
                if (onPath == null ? !NPM_OTHER.equals(dep.onPath()) : onPath.equals(dep.onPath())) {
                    return dep;
                }
            }
        }
        throw new IllegalStateException("the fixture declares no " + backend + " dep " + onPath);
    }

    private static InstallOutcome install(SkillStore store, String backend) throws IOException {
        return new InstallerRegistry().installOne(dep(store, backend), store, UNIT, false);
    }

    private static InstallOutcome install(SkillStore store, String backend, String onPath)
            throws IOException {
        return new InstallerRegistry().installOne(dep(store, backend, onPath), store, UNIT, false);
    }

    /** Install, then write the lock row the way a sync does. */
    private static void installAndRecord(SkillStore store, String backend) throws IOException {
        InstallerRegistry registry = new InstallerRegistry();
        CliDependency dep = dep(store, backend);
        registry.installOne(dep, store, UNIT, false);
        CliLock lock = CliLock.load(store);
        CliInstallRecorder.record(lock, registry, dep, store, UNIT);
        lock.save(store);
    }

    private static CliLock.Entry row(SkillStore store, String backend) throws IOException {
        return CliLock.load(store).all().stream().filter(e -> backend.equals(e.backend()))
                .findFirst().orElseThrow();
    }

    private static Path record(Path venv) throws IOException {
        try (var walk = Files.walk(venv.resolve("lib"), 4)) {
            return walk.filter(p -> p.getFileName().toString().equals("RECORD")).findFirst().orElseThrow();
        }
    }

    /** Where a link points, whether it is spelled absolutely or relative to its directory. */
    private static Path linkEnd(Path link) throws IOException {
        return link.getParent().resolve(Files.readSymbolicLink(link)).normalize();
    }

    private static JsonNode classRow(JsonNode doc, String cls) {
        for (JsonNode row : doc.get("classes")) {
            if (cls.equals(row.get("class").asText())) return row;
        }
        throw new IllegalStateException("no class row " + cls);
    }

    private static byte[] binaryNaming(Path path) {
        byte[] spelled = path.toString().getBytes(StandardCharsets.UTF_8);
        byte[] out = new byte[spelled.length + 4];
        System.arraycopy(spelled, 0, out, 4, spelled.length);
        return out;
    }

    /** The first executable of these names on PATH, or null. */
    private static Path onPath(String... names) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String name : names) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                Path candidate = Path.of(dir, name);
                if (Files.isExecutable(candidate)) return candidate;
            }
        }
        return null;
    }

    /**
     * The interpreter behind a {@code python} found on PATH, which may be a
     * version manager's launcher or an environment's link: an environment has
     * to be built from the interpreter itself.
     */
    private static Path interpreter(Path launcher) {
        if (launcher == null) return null;
        try {
            Process process = new ProcessBuilder(launcher.toString(), "-c",
                    "import sys;print(getattr(sys,'_base_executable',None) or sys.executable)")
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8).trim();
            if (process.waitFor() != 0 || out.isEmpty()) return null;
            Path found = Path.of(out);
            return Files.isExecutable(found) ? found : null;
        } catch (IOException | InterruptedException unusable) {
            return null;
        }
    }

    private static boolean skipWithout(String what, Path found) {
        if (found != null) return false;
        System.out.println("      (not exercised: no " + what + " on PATH)");
        return true;
    }

    private interface Throwing {
        void run() throws Exception;
    }

    private static String refusal(Throwing body) throws Exception {
        try {
            body.run();
        } catch (SharedToolTree.Refused refused) {
            return refused.getMessage();
        }
        throw new AssertionError("expected a refusal");
    }

    private static String failure(Throwing body) throws Exception {
        try {
            body.run();
        } catch (IOException failed) {
            return failed.getMessage();
        }
        throw new AssertionError("expected an IOException");
    }

    private static String run(String... command) throws Exception {
        Process process = new ProcessBuilder(command).redirectErrorStream(true).start();
        String out = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, process.waitFor(), "ran " + String.join(" ", command) + ": " + out);
        return out;
    }

    private static void exec(String... command) throws Exception {
        run(command);
    }

    /** {@code "<words> from <path>"} with the path's links resolved, for a comparison that is not about spelling. */
    private static String realPrefix(String line) throws IOException {
        int at = line.lastIndexOf(" from ");
        String path = (at < 0 ? line : line.substring(at + 6)).trim();
        String real = Path.of(path).toRealPath().toString();
        return at < 0 ? real + "\n" : line.substring(0, at + 6) + real + "\n";
    }

    /** No text file under {@code top} spells {@code path}. */
    private static void assertNamesNeither(Path top, String path, String what) throws IOException {
        List<Path> files = new ArrayList<>();
        try (var walk = Files.walk(top)) {
            walk.filter(p -> Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS)).forEach(files::add);
        }
        assertFalse(files.isEmpty(), "there are files to read under " + top);
        byte[] needle = path.getBytes(StandardCharsets.UTF_8);
        for (Path file : files) {
            byte[] content = Files.readAllBytes(file);
            if (SharedToolTree.isBinary(content)) continue;
            assertFalse(SharedToolTree.indexOf(content, needle) >= 0,
                    file + " names " + what + " (" + path + ")");
        }
        try (var walk = Files.walk(top)) {
            for (Path link : walk.filter(Files::isSymbolicLink).toList()) {
                assertFalse(Files.readSymbolicLink(link).toString().startsWith(path),
                        link + " links into " + what);
            }
        }
    }

    /** What the body logged to stderr and stdout, where {@code Log.warn} writes. */
    private static String captureErr(Throwing body) throws Exception {
        PrintStream realOut = System.out;
        PrintStream realErr = System.err;
        ByteArrayOutputStream captured = new ByteArrayOutputStream();
        PrintStream sink = new PrintStream(captured, true, StandardCharsets.UTF_8);
        try {
            System.setOut(sink);
            System.setErr(sink);
            body.run();
        } finally {
            System.setOut(realOut);
            System.setErr(realErr);
        }
        return captured.toString(StandardCharsets.UTF_8);
    }

    private static String capture(Object command, String... argv) {
        PrintStream realOut = System.out;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            System.setOut(new PrintStream(out, true, StandardCharsets.UTF_8));
            int rc = new CommandLine(command).execute(argv);
            System.out.flush();
            assertEquals(0, rc, "exit code of " + command.getClass().getSimpleName());
        } finally {
            System.setOut(realOut);
        }
        return out.toString(StandardCharsets.UTF_8);
    }

}
