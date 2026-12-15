package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-48 (#551): the Java client trusts only a complete answer to the verb it ran, and never
 * waits past its deadline. The step-2c review's Java findings
 * ({@code results/epic-monorepo-cache/review/step-2c/repros/clients/}), each a regression test
 * that fails on 4ae9b7ba:
 *
 * <ul>
 *   <li>R2C-C2: a document with no {@code cases} decoded as a clean ok, and a non-object
 *       {@code result} as {@code {}}.</li>
 *   <li>R2C-C5: the document's {@code verb} was never checked against the verb run.</li>
 *   <li>R2C-C7: the timeout covered only the process's exit, not reading its pipes -- a child
 *       holding stdout kept {@code run()} blocked for the child's whole life.</li>
 *   <li>R2C-C6: the client remedies are the catalog's Java ones (MRC-47's per-client remedies).</li>
 *   <li>DEF-MRC47-004: a failed step (WTA-STEP-FAILED, MRC-49) is never ok; a warning (WTA-BRANCH-KEPT) is kept on an ok result.</li>
 *   <li>Nits: {@code "wta": 1.9} was accepted; duplicate keys took the last value.</li>
 * </ul>
 */
public final class WtaTrustTest {

    private static final String OK = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,"
            + "\"cases\":[],\"result\":{}}";

    public static int run() throws Exception {
        return Tests.suite("WtaTrustTest")

                // ------------------------------------------------------------------ C2

                .test("C2: a document with no cases is DISAGREES, never ok (R2C-C2-java.sh)", () -> {
                    disagrees("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,\"result\":{}}", "cases");
                    disagrees("{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"ok\",\"exit_code\":0,\"cases\":null,\"result\":{}}",
                            "cases");
                })

                .test("C2: result must be an object, and present", () -> {
                    disagrees(OK.replace("\"result\":{}", "\"result\":[1,2]"), "result");
                    disagrees(OK.replace(",\"result\":{}", ""), "result");
                    disagrees(OK.replace("\"result\":{}", "\"result\":null"), "result");
                })

                .test("C2: every case is an object with an id and a class", () -> {
                    String refused = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"refused\",\"exit_code\":20,"
                            + "\"cases\":[%s],\"result\":{}}";
                    disagrees(String.format(refused, "\"WTA-WT-LOCKED\""), "case");
                    disagrees(String.format(refused, "{\"id\":\"WTA-WT-LOCKED\"}"), "class");
                    disagrees(String.format(refused, "{\"class\":\"refusal\"}"), "id");
                })

                .test("C2: the verb is a string and present", () -> {
                    disagrees(OK.replace("\"verb\":\"close-out\",", ""), "verb");
                    disagrees(OK.replace("\"verb\":\"close-out\"", "\"verb\":7"), "verb");
                })

                .test("nit: the schema is the integer 1 -- not 1.9, 1.0 or \"1\"", () -> {
                    disagrees(OK.replace("\"wta\":1,", "\"wta\":1.9,"), "schema");
                    disagrees(OK.replace("\"wta\":1,", "\"wta\":1.0,"), "schema");
                    disagrees(OK.replace("\"wta\":1,", "\"wta\":\"1\","), "schema");
                })

                .test("nit: exit_code is an integer -- not 0.0 or \"0\"", () -> {
                    disagrees(OK.replace("\"exit_code\":0", "\"exit_code\":0.0"), "exit_code");
                    disagrees(OK.replace("\"exit_code\":0", "\"exit_code\":\"0\""), "exit_code");
                })

                .test("nit: a duplicated key is DISAGREES, not the last value", () -> {
                    String dup = "{\"wta\":1,\"verb\":\"close-out\",\"outcome\":\"refused\",\"exit_code\":20,"
                            + "\"cases\":[{\"id\":\"WTA-WT-LOCKED\",\"class\":\"refusal\"}],"
                            + "\"outcome\":\"ok\",\"exit_code\":0,\"cases\":[],\"result\":{}}";
                    disagrees(dup, "duplicate");
                })

                .test("a complete document still decodes", () -> {
                    WtaResult r = WtaResult.decode(OK, 0, "close-out");
                    assertTrue(r.ok(), "ok");
                    assertEquals("close-out", r.verb(), "verb");
                })

                // ------------------------------------------------------------------ C5

                .test("C5: a document for another verb is DISAGREES (R2C-C5.sh, Java side)", () -> {
                    String manifest = OK.replace("\"verb\":\"close-out\"", "\"verb\":\"manifest\"");
                    try {
                        WtaResult.decode(manifest, 0, "close-out");
                        throw new AssertionError("expected DISAGREES");
                    } catch (WtaProtocolException e) {
                        assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES");
                        assertContains(e.getMessage(), "manifest", "names the verb answered");
                        assertContains(e.getMessage(), "close-out", "names the verb run");
                    }
                })

                .test("C5: run() checks the document's verb against its first argument", () -> {
                    Path dir = WtaFixtures.tmp("wta-c5-");
                    try {
                        Path fake = WtaFixtures.fakeWta(dir, OK.replace("\"verb\":\"close-out\"", "\"verb\":\"manifest\""), 0);
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, fake.toString()), dir, null);
                        try {
                            c.run("close-out", "--check", "--home", "/h");
                            throw new AssertionError("expected DISAGREES");
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES");
                        }
                        WtaFixtures.setAnswer(dir, OK, 0);
                        // A confirmed run: without --yes an ok close-out is DISAGREES (MRC-52, R2E-C3).
                        assertTrue(c.run("close-out", "--home", "/h", "--yes", "--plan", "p").ok(), "the right verb is ok");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ C7

                .test("C7: a child holding stdout does not outlive the deadline (R2C-C7.sh)", () -> {
                    Path dir = WtaFixtures.announces(WtaFixtures.tmp("wta-c7-"));
                    try {
                        Path pid = dir.resolve("child.pid");
                        Path holder = script(dir, "holder", "sleep 25 &\necho $! > '" + pid + "'\necho '" + OK + "'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, holder.toString()), dir, null)
                                .withTimeout(Duration.ofSeconds(2));
                        long t0 = System.nanoTime();
                        try {
                            c.run("close-out", "--check");
                            throw new AssertionError("expected SKM-WTA-TIMEOUT");
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.TIMEOUT, e.failure(), "TIMEOUT");
                        }
                        double secs = (System.nanoTime() - t0) / 1e9;
                        assertTrue(secs < 5, "run() returned after " + secs + "s on a 2 s timeout");
                        assertTrue(gone(pid), "the child that held stdout was killed with wta's process group");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: a wta that never exits is killed at the deadline with every process it started", () -> {
                    Path dir = WtaFixtures.announces(WtaFixtures.tmp("wta-c7b-"));
                    try {
                        Path pid = dir.resolve("child.pid");
                        Path hang = script(dir, "hang", "sleep 300 &\necho $! > '" + pid + "'\nwait\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, hang.toString()), dir, null)
                                .withTimeout(Duration.ofSeconds(1));
                        long t0 = System.nanoTime();
                        try {
                            c.run("close-out", "--check");
                            throw new AssertionError("expected SKM-WTA-TIMEOUT");
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.TIMEOUT, e.failure(), "TIMEOUT");
                        }
                        assertTrue((System.nanoTime() - t0) / 1e9 < 4, "returned near the deadline");
                        assertTrue(gone(pid), "its child was killed");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: stdout over the cap is SKM-WTA-NOT-JSON, not an unbounded read", () -> {
                    Path dir = WtaFixtures.announces(WtaFixtures.tmp("wta-cap-"));
                    try {
                        Path big = script(dir, "big", "head -c 200000 /dev/zero | tr '\\0' ' '\necho '" + OK + "'\n");
                        WtaClient c = WtaClient.locate(env(WtaClient.ENV_WTA, big.toString()), dir, null)
                                .withOutputCap(64 * 1024);
                        try {
                            c.run("close-out");
                            throw new AssertionError("expected SKM-WTA-NOT-JSON");
                        } catch (WtaProtocolException e) {
                            assertEquals(WtaClientFailure.NOT_JSON, e.failure(), "NOT_JSON");
                            assertContains(e.getMessage(), "cap", "says the output passed the cap");
                        }
                        assertEquals(16L * 1024 * 1024, WtaClient.DEFAULT_OUTPUT_CAP, "the default cap is 16 MiB");
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("C7: a valid answer with a lot of stderr is still read", () -> {
                    Path dir = WtaFixtures.announces(WtaFixtures.tmp("wta-err-"));
                    try {
                        Path noisy = script(dir, "noisy", "head -c 300000 /dev/zero | tr '\\0' 'e' >&2\necho '" + OK + "'\n");
                        WtaResult r = WtaClient.locate(env(WtaClient.ENV_WTA, noisy.toString()), dir, null)
                                .withTimeout(Duration.ofSeconds(20)).run("close-out", "--yes", "--plan", "p");
                        assertTrue(r.ok(), "ok");
                    } finally { WtaFixtures.delete(dir); }
                })

                // ------------------------------------------------------------------ C6 (pending MRC-47)

                .test("C6: the client remedies are the catalog's Java ones", () -> {
                    assertContains(WtaClientFailure.UNAVAILABLE.remedy(), "SKILL_MANAGER_WTA", "Java's override");
                    for (WtaClientFailure f : WtaClientFailure.values()) {
                        assertFalse(f.remedy().contains("SKT_WTA"), f.id() + " names skt's variable");
                    }
                })

                // ------------------------------------------------------------------ DEF-MRC47-004

                .test("DEF-MRC47-004: a failed step is never ok -- error, exit 21, the case kept", () -> {
                    String doc = WtaFixtures.doc("close-out", WtaCase.STEP_FAILED);
                    WtaResult r = WtaResult.decode(doc, 21, "close-out");
                    assertFalse(r.ok(), "not ok");
                    assertEquals(21, r.exitCode(), "exit 21");
                    assertEquals(WtaCase.STEP_FAILED, r.stopping().orElseThrow().wtaCase(), "the stopping case");
                })

                .test("MRC-50: WTA-BRANCH-KEPT (a moved branch kept, MRC-49) is reported on an ok result, not a failure", () -> {
                    WtaResult r = WtaResult.decode(WtaFixtures.doc("close-out", WtaCase.BRANCH_KEPT), 0, "close-out");
                    assertTrue(r.ok(), "completed");
                    assertEquals(java.util.List.of(WtaCase.BRANCH_KEPT), r.wtaCases(), "the case is reported");
                })

                .runAll();
    }

    private static void disagrees(String doc, String needle) throws Exception {
        try {
            WtaResult r = WtaResult.decode(doc, null, "close-out");
            throw new AssertionError("expected DISAGREES (" + needle + "), decoded " + r.outcome() + " ok=" + r.ok()
                    + " for " + doc);
        } catch (WtaProtocolException e) {
            assertEquals(WtaClientFailure.DISAGREES, e.failure(), "DISAGREES for " + doc + ": " + e.getMessage());
            assertContains(e.getMessage(), needle, "names " + needle);
        }
    }

    private static Path script(Path dir, String name, String body) throws IOException {
        Path p = dir.resolve(name);
        Files.writeString(p, "#!/bin/bash\n" + body);
        Files.setPosixFilePermissions(p, PosixFilePermissions.fromString("rwxr-xr-x"));
        return p;
    }

    /** Whether the pid in {@code pidFile} is gone within 3 s (killed, then reaped by init). */
    private static boolean gone(Path pidFile) throws Exception {
        long pid = Long.parseLong(Files.readString(pidFile).strip());
        long end = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < end) {
            var h = ProcessHandle.of(pid);
            if (h.isEmpty() || !h.get().isAlive()) return true;
            Thread.sleep(50);
        }
        ProcessHandle.of(pid).ifPresent(ProcessHandle::destroyForcibly);
        return false;
    }

    private static java.util.function.Function<String, String> env(String... kv) {
        Map<String, String> m = new java.util.HashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m::get;
    }
}
