package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-32 (#521): {@link WtaClient} finds the bundled wta from a home and decodes its JSON,
 * strictly. A fake wta (a shell script) stands in for the engine; the real {@code wta/} uv
 * project is {@link WtaRealEngineTest}.
 */
public final class WtaClientTest {

    public static int run() throws Exception {
        return Tests.suite("WtaClientTest")

                .test("an explicit SKILL_MANAGER_WTA is run with the args, and ok decodes", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("list"), 0);
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir.resolve("home"), null);
                        WtaResult r = c.run("list", "--store", "/s");
                        assertTrue(r.ok(), "ok outcome");
                        assertEquals(0, r.exitCode(), "exit 0");
                        assertEquals("list", r.verb(), "verb");
                        assertEquals("fixture", r.result().get("note"), "result carried");
                        assertEquals("list --store /s\n", Files.readString(dir.resolve("argv.log")), "argv passed as given");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("a refusal is a RESULT with the catalog case, its remedy and exit 20", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("remove", WtaCase.WORK_STASH), 20);
                        WtaResult r = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null).run("remove");
                        assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), "refused");
                        assertEquals(20, r.exitCode(), "catalog exit code");
                        assertEquals(List.of(WtaCase.WORK_STASH), r.wtaCases(), "the case");
                        assertEquals(WtaCase.WORK_STASH, r.stopping().orElseThrow().wtaCase(), "stopping case");
                        assertEquals(WtaCase.WORK_STASH.remedy(), r.cases().get(0).remedy(), "remedy");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("runOrThrow raises WtaCaseException carrying the result", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("remove", WtaCase.OP_STEP_FAILED), 21);
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null);
                        try {
                            c.runOrThrow(List.of("remove"));
                            throw new AssertionError("expected WtaCaseException");
                        } catch (WtaCaseException e) {
                            assertEquals(21, e.exitCode(), "error exit");
                            assertContains(e.getMessage(), "WTA-OP-STEP-FAILED", "message names the case");
                        }
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("an id the catalog does not have is kept and named, never a guessed refusal (C6)", () -> {
                    String bad = "{\"wta\":1,\"verb\":\"remove\",\"outcome\":\"refused\",\"exit_code\":20,"
                            + "\"cases\":[{\"id\":\"WTA-NO-SUCH-CASE\",\"class\":\"refusal\",\"severity\":\"data-loss\","
                            + "\"title\":\"t\",\"subject\":\"\",\"detail\":\"\",\"remedy\":\"r\"}],\"result\":{}}";
                    WtaResult r = WtaResult.decode(bad, 20);
                    assertTrue(r.cases().isEmpty(), "no catalog case is invented for it");
                    assertEquals("WTA-NO-SUCH-CASE", r.unknownCases().get(0).id(), "kept as an unknown case");
                    assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), "wta's outcome");
                    assertTrue(r.stopping().isEmpty(), "no catalog case stops it");
                    String doc = WtaFixtures.doc("remove", WtaCase.WORK_STASH).replace("\"refused\"", "\"ok\"")
                            .replace("\"exit_code\":20", "\"exit_code\":0");
                    expectProtocol(() -> WtaResult.decode(doc.replace("\"cases\":[", "\"cases\":[{\"id\":\"WTA-X-Y\",\"class\":\"refusal\"},")),
                            "outcome");
                })

                .test("class, outcome and exit code must be the catalog's", () -> {
                    String wrongClass = WtaFixtures.doc("remove", WtaCase.WORK_STASH).replace("\"refusal\"", "\"warning\"");
                    expectProtocol(() -> WtaResult.decode(wrongClass), "class");
                    String wrongExit = WtaFixtures.doc("remove", WtaCase.WORK_STASH).replace("\"exit_code\":20", "\"exit_code\":0");
                    expectProtocol(() -> WtaResult.decode(wrongExit), "exit_code");
                    String wrongOutcome = WtaFixtures.doc("remove", WtaCase.WORK_STASH).replace("\"refused\"", "\"ok\"");
                    expectProtocol(() -> WtaResult.decode(wrongOutcome), "outcome");
                    String wrongSchema = WtaFixtures.doc("list").replace("\"wta\":1", "\"wta\":2");
                    expectProtocol(() -> WtaResult.decode(wrongSchema), "schema");
                    expectProtocol(() -> WtaResult.decode("Traceback (most recent call last):"), "not one JSON document");
                    expectProtocol(() -> WtaResult.decode(""), "printed nothing");
                })

                .test("a process exit that disagrees with the document is a protocol error naming stderr", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("list"), 3);
                        expectProtocol(() -> WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null).run("list"),
                                "fake wta on stderr");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("an explicit pin that is not executable is refused, not skipped", () -> {
                    try {
                        WtaClient.locate(env(WtaClient.ENV_WTA, "/no/such/wta"), Path.of("/tmp/h"), "uv");
                        throw new AssertionError("expected WtaUnavailableException");
                    } catch (WtaUnavailableException e) {
                        assertContains(e.getMessage(), "/no/such/wta", "names the pin");
                    }
                })

                .test("the bundled project under SKILL_MANAGER_INSTALL_DIR runs through uv, venv in the home", () -> {
                    Path install = WtaFixtures.tmp("wta-install-");
                    try {
                        Files.createDirectories(install.resolve("wta"));
                        Files.writeString(install.resolve("wta/pyproject.toml"), "[project]\nname = \"wta\"\n");
                        Path home = install.resolve("home");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_INSTALL_DIR, install.toString()), home, "/opt/uv");
                        assertEquals(List.of("/opt/uv", "run", "--frozen", "--no-dev", "--quiet", "--project",
                                install.resolve("wta").toString(), "wta"), c.command(), "uv run --project <install>/wta wta");
                        assertEquals(home.resolve("cache/wta/" + WtaClient.version() + "/venv").toString(),
                                c.environment().get("UV_PROJECT_ENVIRONMENT"), "the venv is the home's, per version");
                    } finally { WtaFixtures.delete(install); }
                })

                .test("a source checkout is found only through SKILL_MANAGER_INSTALL_DIR (C7: no cwd probe)", () -> {
                    Path checkout = WtaFixtures.tmp("wta-checkout-");
                    try {
                        Files.createDirectories(checkout.resolve("wta"));
                        Files.writeString(checkout.resolve("wta/pyproject.toml"), "[project]\nname = \"wta\"\n");
                        Files.writeString(checkout.resolve("SkillManager.java"), "// marker\n");
                        try {
                            WtaClient.locate(env(), checkout.resolve("home"), "uv");
                            throw new AssertionError("with no launcher variable there is no wta, whatever the cwd");
                        } catch (WtaUnavailableException e) {
                            assertContains(e.getMessage(), WtaClient.ENV_INSTALL_DIR + ": unset", "probe reported");
                        }
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_INSTALL_DIR, checkout.toString()),
                                checkout.resolve("home"), "uv");
                        assertContains(c.describedAs(), checkout.resolve("wta").toString(), "the checkout's wta");
                    } finally { WtaFixtures.delete(checkout); }
                })

                .test("no wta anywhere: refused, naming every probe and the remedy", () -> {
                    Path empty = WtaFixtures.tmp("wta-none-");
                    try {
                        WtaClient.locate(env(WtaClient.ENV_INSTALL_DIR, empty.toString()), empty, null);
                        throw new AssertionError("expected WtaUnavailableException");
                    } catch (WtaUnavailableException e) {
                        assertContains(e.getMessage(), WtaClient.ENV_WTA + ": unset", "explicit probe");
                        assertContains(e.getMessage(), empty.resolve("wta") + ": no pyproject.toml", "install-dir probe");
                        assertContains(e.getMessage(), "set " + WtaClient.ENV_WTA, "remedy");
                    } finally { WtaFixtures.delete(empty); }
                })

                .test("found but no uv: says so rather than 'not found'", () -> {
                    Path install = WtaFixtures.tmp("wta-install-");
                    try {
                        Files.createDirectories(install.resolve("wta"));
                        Files.writeString(install.resolve("wta/pyproject.toml"), "[project]\n");
                        WtaClient.locate(env(WtaClient.ENV_INSTALL_DIR, install.toString()), install, null);
                        throw new AssertionError("expected WtaUnavailableException");
                    } catch (WtaUnavailableException e) {
                        assertContains(e.getMessage(), "no uv", "names the missing uv");
                    } finally { WtaFixtures.delete(install); }
                })

                .test("the bundled wta is pinned to this skill-manager's version", () -> {
                    String py = Files.readString(WtaFixtures.repoRoot().resolve("wta/pyproject.toml"));
                    var m = java.util.regex.Pattern.compile("(?m)^version\\s*=\\s*\"([^\"]+)\"").matcher(py);
                    assertTrue(m.find(), "wta/pyproject.toml has a version");
                    assertEquals(WtaClient.version(), m.group(1),
                            "wta/pyproject.toml version == SkillManagerCli.RELEASE (release-please must bump both)");
                    assertFalse(WtaClient.version().isBlank(), "a version");
                })

                .runAll();
    }

    private static java.util.function.Function<String, String> env(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m::get;
    }

    @FunctionalInterface
    private interface Call { Object call() throws Exception; }

    private static void expectProtocol(Call c, String needle) throws Exception {
        try {
            c.call();
            throw new AssertionError("expected WtaProtocolException containing '" + needle + "'");
        } catch (WtaProtocolException e) {
            assertContains(e.getMessage(), needle, "protocol error says " + needle);
        }
    }
}
