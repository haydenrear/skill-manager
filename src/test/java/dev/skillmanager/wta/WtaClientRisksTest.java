package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.agent.AgentHomes;
import dev.skillmanager.cli.SkillManagerCli;
import dev.skillmanager.sandbox.Confinement;
import dev.skillmanager.store.SkillStore;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-46 (#547): the Java client runs only the engine it ships, and says every failure by its
 * client case. The step-2b review's Java findings, each a regression test that fails on
 * 5066c2e0:
 *
 * <ul>
 *   <li>R2B-C6: the bundled engine runs with every {@code PYTHON*} and {@code UV_*} the caller
 *       had cleared -- a decoy {@code wta} package on PYTHONPATH does not answer.</li>
 *   <li>R2B-C7: a RELEASE ignores {@code SKILL_MANAGER_WTA} / {@code skill-manager.wta} unless
 *       the override's catalog (version and generated case module) is the bundled one, and says
 *       so.</li>
 *   <li>R2B-C8: the child runs in the caller's working directory; the hidden {@code wta}
 *       command scaffolds no home.</li>
 *   <li>R2B-C9: anything after the one JSON document is SKM-WTA-NOT-JSON.</li>
 *   <li>R2B-C10: {@code --json} keeps the SKM-WTA id; a missing uv says to install uv.</li>
 *   <li>R2B-C11: the client cases are the catalog's {@code client:} section (MRC-45,
 *       {@link WtaCase.ClientCase}).</li>
 * </ul>
 */
public final class WtaClientRisksTest {

    public static int run() throws Exception {
        return Tests.suite("WtaClientRisksTest")

                // ------------------------------------------------------------------ C6

                .test("C6: the bundled engine's environment has no inherited PYTHON* or UV_*", () -> {
                    Path dir = WtaFixtures.tmp("wta-c6-");
                    try {
                        Path home = Files.createDirectories(dir.resolve("home"));
                        WtaClient c = WtaClient.bundled(dir.resolve("wta"), home, "/opt/uv");
                        Map<String, String> inherited = new LinkedHashMap<>();
                        inherited.put("PATH", "/usr/bin:/bin");
                        inherited.put("HOME", "/h");
                        inherited.put("PYTHONPATH", "/decoy");
                        inherited.put("PYTHONHOME", "/decoy-home");
                        inherited.put("PYTHONSTARTUP", "/decoy/startup.py");
                        inherited.put("PYTHONSAFEPATH", "");
                        inherited.put("UV_PROJECT_ENVIRONMENT", "/other/venv");
                        inherited.put("UV_PYTHON", "/decoy/python");
                        inherited.put("UV_NO_SYNC", "1");
                        inherited.put("VIRTUAL_ENV", "/other/venv");
                        Map<String, String> child = c.childEnvironment(inherited);
                        for (String k : child.keySet()) {
                            if (k.equals("PYTHONDONTWRITEBYTECODE") || k.equals("UV_PROJECT_ENVIRONMENT")) continue;
                            assertFalse(k.startsWith("PYTHON") || k.startsWith("UV_") || k.equals("VIRTUAL_ENV"),
                                    "inherited " + k + " reaches the bundled engine");
                        }
                        assertEquals(WtaClient.venvFor(home).toString(), child.get("UV_PROJECT_ENVIRONMENT"),
                                "the venv is the home's, not the caller's");
                        assertEquals("/usr/bin:/bin", child.get("PATH"), "PATH kept");
                        assertEquals("/h", child.get("HOME"), "HOME kept");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C6: a decoy wta package on PYTHONPATH does not answer for the real bundled engine", () -> {
                    String uv = WtaRealEngineTest.which("uv");
                    if (uv == null) { System.out.println("    SKIP: no uv on PATH"); return; }
                    Path scratch = WtaFixtures.tmp("wta-c6-real-");
                    try {
                        Path decoy = Files.createDirectories(scratch.resolve("decoy/wta"));
                        Files.writeString(decoy.resolve("__init__.py"), "");
                        Files.writeString(decoy.resolve("cli.py"), """
                                import json, sys
                                def main():
                                    print(json.dumps({"wta": 1, "verb": "DECOY", "outcome": "ok", "exit_code": 0,
                                                      "cases": [], "result": {"decoy": True}}))
                                    return 0
                                """);
                        Files.writeString(decoy.resolve("__main__.py"), "from wta.cli import main\nraise SystemExit(main())\n");
                        Path home = Files.createDirectories(scratch.resolve("home"));
                        Path repo = WtaFixtures.repoRoot();
                        WtaClient client = WtaClient.locate(
                                n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null, home, uv)
                                .withInherited(Map.of("PYTHONPATH", scratch.resolve("decoy").toString()));
                        Path tree = Files.createDirectories(scratch.resolve("tree"));
                        Files.writeString(tree.resolve("a.txt"), "a\n");
                        WtaResult r = client.run("manifest", "--root", tree.toString());
                        assertEquals("manifest", r.verb(), "the bundled engine answered, not the decoy: " + r);
                        assertFalse(r.result().containsKey("decoy"), "no decoy result");
                    } finally { WtaFixtures.delete(scratch); }
                })

                // ------------------------------------------------------------------ C7

                .test("C7: a release ignores SKILL_MANAGER_WTA whose catalog is not the bundled one, and says so", () -> {
                    Path dir = WtaFixtures.tmp("wta-c7-");
                    try {
                        Path share = release(dir, "9.9.9", "CASES = 'bundled'\n");
                        Path fake = WtaFixtures.fakeWta(dir.resolve("decoy"), WtaFixtures.doc("list"), 0);
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString(),
                                WtaClient.ENV_INSTALL_DIR, share.toString()), dir.resolve("home"), "/opt/uv");
                        assertContains(c.describedAs(), "uv project " + share.resolve("wta"), "the bundled engine runs");
                        String notes = String.join("\n", c.notes());
                        assertContains(notes, WtaClient.ENV_WTA, "names the override");
                        assertContains(notes, "ignored", "says it was ignored");
                        assertContains(notes, fake.toString(), "names what was set");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: a release ignores an override whose catalog differs even at the same version", () -> {
                    Path dir = WtaFixtures.tmp("wta-c7-");
                    try {
                        Path share = release(dir, "9.9.9", "CASES = 'bundled'\n");
                        Path ov = overrideProject(dir.resolve("ov"), "9.9.9", "CASES = 'other'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, ov.toString(),
                                WtaClient.ENV_INSTALL_DIR, share.toString()), dir.resolve("home"), "/opt/uv");
                        assertContains(c.describedAs(), "uv project", "the bundled engine runs");
                        assertContains(String.join("\n", c.notes()), "ignored", "said");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: a release honours an override whose catalog is the bundled one", () -> {
                    Path dir = WtaFixtures.tmp("wta-c7-");
                    try {
                        Path share = release(dir, "9.9.9", "CASES = 'bundled'\n");
                        Path ov = overrideProject(dir.resolve("ov"), "9.9.9", "CASES = 'bundled'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, ov.toString(),
                                WtaClient.ENV_INSTALL_DIR, share.toString()), dir.resolve("home"), "/opt/uv");
                        assertContains(c.describedAs(), WtaClient.ENV_WTA, "the matching override runs");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: a source checkout (and no launcher at all) still honours the override", () -> {
                    Path dir = WtaFixtures.tmp("wta-c7-");
                    try {
                        Path checkout = release(dir, "9.9.9", "CASES = 'bundled'\n");
                        Files.writeString(checkout.resolve("SkillManager.java"), "// a source checkout\n");
                        Path fake = WtaFixtures.fakeWta(dir.resolve("decoy"), WtaFixtures.doc("list"), 0);
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString(),
                                WtaClient.ENV_INSTALL_DIR, checkout.toString()), dir.resolve("home"), "/opt/uv");
                        assertContains(c.describedAs(), WtaClient.ENV_WTA, "a checkout honours it");
                        assertTrue(c.notes().isEmpty(), "nothing to say: " + c.notes());
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ C8

                .test("C8: the child runs in the caller's working directory, not the home", () -> {
                    Path dir = WtaFixtures.tmp("wta-c8-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("list"), 0);
                        Path home = Files.createDirectories(dir.resolve("home"));
                        WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), home, null).run("list");
                        Path cwd = Path.of(Files.readString(dir.resolve("cwd.log")).strip());
                        assertEquals(Path.of(System.getProperty("user.dir")).toRealPath(), cwd,
                                "wta ran in the caller's cwd, so `--store ./x` means the caller's ./x");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C8: the hidden `skill-manager wta` scaffolds no home", () -> {
                    Path sandbox = WtaFixtures.tmp("wta-c8-cli-");
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try {
                        Path fake = WtaFixtures.fakeWta(sandbox.resolve("fake"), WtaFixtures.doc("list"), 0);
                        System.setProperty(WtaClient.PROP_WTA, fake.toString());
                        Path home = sandbox.resolve("no-home-here");
                        Run r = cli(sandbox, home, "wta", "list", "--store", "/s");
                        assertEquals(0, r.rc(), "the fake answered ok: " + r);
                        assertFalse(Files.exists(home), "the hidden command created " + home);
                    } finally {
                        restore(prior);
                        WtaFixtures.delete(sandbox);
                    }
                })

                // ------------------------------------------------------------------ C9

                .test("C9: anything after the one JSON document is SKM-WTA-NOT-JSON", () -> {
                    String ok = WtaFixtures.doc("list");
                    for (String tail : List.of("\ntrailing junk", "\n" + ok, " {}", "\n]")) {
                        try {
                            WtaResult.decode(ok + tail, 0);
                            throw new AssertionError("accepted a document followed by " + tail.strip());
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.NOT_JSON, e.failure(), "NOT_JSON for trailing " + tail.strip());
                        }
                    }
                    assertTrue(WtaResult.decode(ok + "\n\n", 0).ok(), "trailing whitespace is fine");
                })

                // ------------------------------------------------------------------ C10

                .test("C10: a client failure keeps its SKM-WTA id -- on the hidden command and under --json", () -> {
                    Path sandbox = WtaFixtures.tmp("wta-c10-");
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try {
                        System.setProperty(WtaClient.PROP_WTA, "/no/such/wta");
                        Path home = Files.createDirectories(sandbox.resolve("home"));
                        // The hidden command passes every argument (--json included) to wta, so its
                        // failure is printed by the CLI's handler: id, detail, remedy, exit 21.
                        Run r = cli(sandbox, home, "wta", "list");
                        assertEquals(21, r.rc(), "exit 21");
                        assertContains(r.err(), "SKM-WTA-UNAVAILABLE", "the client case is named");
                        assertContains(r.err(), "/no/such/wta", "and the reason");
                        assertContains(r.err(), "remedy:", "and the remedy");
                    } finally {
                        restore(prior);
                        WtaFixtures.delete(sandbox);
                    }
                    // The handler under --json (every command that reaches RunWta): one document
                    // that keeps the id. On 5066c2e0 it was the envelope {"error":"wta_client_failure",
                    // "message":"  remedy: ..."} -- the last Log.error line, the id gone.
                    WtaFixtures.Captured c = WtaFixtures.capture(() -> {
                        dev.skillmanager.util.Log.setJsonMode(true);
                        try {
                            SkillManagerCli.printWtaClientFailure(new WtaProtocolException(WtaClientFailure.TIMEOUT, "slow"));
                        } finally {
                            dev.skillmanager.util.Log.setJsonMode(false);
                        }
                    });
                    var doc = new com.fasterxml.jackson.databind.ObjectMapper().readTree(c.out().strip());
                    assertEquals("SKM-WTA-TIMEOUT", doc.path("case").asText(), "--json keeps the id: " + c.out());
                    assertEquals(21, doc.path("exitCode").asInt(), "exit 21");
                    assertContains(doc.path("remedy").asText(), "Re-run", "the remedy");
                })

                .test("C10: found but no uv -- the remedy says to install uv", () -> {
                    Path install = WtaFixtures.tmp("wta-c10-uv-");
                    try {
                        Files.createDirectories(install.resolve("wta"));
                        Files.writeString(install.resolve("wta/pyproject.toml"), "[project]\n");
                        WtaClient.locate(env(WtaClient.ENV_INSTALL_DIR, install.toString()), install, null);
                        throw new AssertionError("expected WtaUnavailableException");
                    } catch (WtaUnavailableException e) {
                        assertContains(e.remedy(), "nstall uv", "the remedy is to install uv");
                        assertContains(String.join("\n", WtaClientFailure.of(e).lines(e.getMessage(), e.remedy())),
                                "nstall uv", "and the printed lines carry it");
                    } finally { WtaFixtures.delete(install); }
                })

                // ------------------------------------------------------------------ C11

                .test("C11: the client cases are the catalog's client: section (MRC-45)", () -> {
                    Set<String> catalog = catalogClientIds();
                    assertTrue(catalog != null, "wta/catalog/cases.yaml has a client: section (MRC-45)");
                    Set<String> java = new TreeSet<>();
                    for (WtaClientFailure f : WtaClientFailure.values()) {
                        java.add(f.id());
                        assertEquals(21, f.exitCode(), f.id() + " exit 21");
                    }
                    assertEquals(catalog, java, "the same six ids as the catalog");
                    Set<String> generated = new TreeSet<>();
                    for (WtaCase.ClientCase cc : WtaCase.ClientCase.values()) generated.add(cc.id());
                    assertEquals(generated, java, "every generated client case has a client failure");
                    for (WtaClientFailure f : WtaClientFailure.values()) {
                        assertEquals(f.clientCase().remedy(), f.remedy(), f.id() + ": the catalog's remedy");
                    }
                })

                .runAll();
    }

    // ---------------------------------------------------------------------- helpers

    /** A release install dir ({@code <stage>/share}): a bundled wta project and no source checkout. */
    private static Path release(Path dir, String version, String cases) throws Exception {
        Path share = Files.createDirectories(dir.resolve("stage/share"));
        Path wta = Files.createDirectories(share.resolve("wta/src/wta"));
        Files.writeString(share.resolve("wta/pyproject.toml"), "[project]\nname = \"wta\"\nversion = \"" + version + "\"\n");
        Files.writeString(wta.resolve("cases.py"), cases);
        return share;
    }

    /** An override executable inside a wta project with this version and generated case module. */
    private static Path overrideProject(Path root, String version, String cases) throws Exception {
        Files.createDirectories(root.resolve("src/wta"));
        Files.writeString(root.resolve("pyproject.toml"), "[project]\nname = \"wta\"\nversion = \"" + version + "\"\n");
        Files.writeString(root.resolve("src/wta/cases.py"), cases);
        Path bin = Files.createDirectories(root.resolve(".venv/bin"));
        Path exe = bin.resolve("wta");
        Files.writeString(exe, "#!/bin/sh\nexit 0\n");
        Files.setPosixFilePermissions(exe, PosixFilePermissions.fromString("rwxr-xr-x"));
        return exe;
    }

    /** The SKM-WTA ids the catalog's client: section names, or null when it has none. */
    @SuppressWarnings("unchecked")
    static Set<String> catalogClientIds() throws Exception {
        Path yaml = WtaFixtures.repoRoot().resolve("wta/catalog/cases.yaml");
        Map<String, Object> doc = new org.yaml.snakeyaml.Yaml().load(Files.readString(yaml));
        Object client = doc.get("client");
        if (client == null) return null;
        Set<String> ids = new TreeSet<>();
        Matcher m = Pattern.compile("SKM-WTA-[A-Z]+(?:-[A-Z]+)*").matcher(String.valueOf(client));
        while (m.find()) ids.add(m.group());
        return ids;
    }

    record Run(int rc, String out, String err) {}

    /** {@code skill-manager <args>} in-process, every home axis pinned into {@code sandbox}. */
    static Run cli(Path sandbox, Path home, String... args) throws Exception {
        Map<String, Path> overrides = new LinkedHashMap<>();
        overrides.put(SkillStore.HOME_ENV, home);
        overrides.put(AgentHomes.CLAUDE_HOME, sandbox.resolve("agents"));
        overrides.put(AgentHomes.CLAUDE_CONFIG_DIR, sandbox.resolve("agents/.claude"));
        overrides.put(AgentHomes.CODEX_HOME, sandbox.resolve("agents/.codex"));
        overrides.put(AgentHomes.GEMINI_HOME, sandbox.resolve("agents/.gemini"));
        for (Map.Entry<String, Path> o : overrides.entrySet()) {
            if (!o.getKey().equals(SkillStore.HOME_ENV)) Files.createDirectories(o.getValue());
            AgentHomes.setOverride(o.getKey(), o.getValue());
        }
        AgentHomes.setOverride(Confinement.ROOT_ENV, sandbox);
        try {
            Path resolved = SkillStore.defaultStore().root().toAbsolutePath().normalize();
            assertTrue(resolved.startsWith(sandbox.toAbsolutePath().normalize()),
                    "SANDBOX: the home must resolve inside the temp dir, got " + resolved);
            int[] rc = {0};
            WtaFixtures.Captured c = WtaFixtures.capture(() -> rc[0] = SkillManagerCliAccess.execute(args));
            return new Run(rc[0], c.out(), c.err());
        } finally {
            AgentHomes.clearOverrides();
            dev.skillmanager.util.Log.setJsonMode(false);
        }
    }

    private static void restore(String prior) {
        if (prior == null) System.clearProperty(WtaClient.PROP_WTA);
        else System.setProperty(WtaClient.PROP_WTA, prior);
    }

    private static java.util.function.Function<String, String> env(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m::get;
    }

    /** {@link SkillManagerCli}'s in-process entry, package-private in dev.skillmanager.cli. */
    static final class SkillManagerCliAccess {
        static int execute(String[] args) throws Exception {
            var m = SkillManagerCli.class.getDeclaredMethod("execute", String[].class);
            m.setAccessible(true);
            return (int) m.invoke(null, (Object) args);
        }
    }
}
