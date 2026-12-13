package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-32 (#521): the check that fails when a refusal string in a path migrated onto wta is
 * not a catalog case ({@link WtaRefusalLint}). Run over this repository it is the gate; the
 * fixture cases prove it catches what it claims to and lets the cataloged forms through.
 */
public final class WtaRefusalLintTest {

    public static int run() throws Exception {
        return Tests.suite("WtaRefusalLintTest")

                .test("the repository: no violation in any migrated path", () -> {
                    List<WtaRefusalLint.Violation> v = WtaRefusalLint.check(WtaFixtures.repoRoot());
                    assertTrue(v.isEmpty(), "violations: " + v);
                })

                .test("MRC-32 migrates nothing and allowlists nothing", () -> {
                    assertEquals(List.of(), WtaRefusalLint.MIGRATED_PATHS, "no migrated path yet (MRC-34..37 add them)");
                    assertEquals(Set.of(), WtaRefusalLint.ALLOWLIST, "the allowlist starts empty");
                })

                .test("a refusal string that is not a case is a violation; cataloged forms pass", () -> {
                    Path root = WtaFixtures.tmp("wta-lint-");
                    try {
                        Files.createDirectories(root.resolve("src"));
                        Files.writeString(root.resolve("src/Migrated.java"), """
                                class Migrated {
                                    // throw new IOException("a comment is not a refusal");
                                    void a() throws Exception {
                                        throw new IOException("checkout has unpushed work, refusing");
                                    }
                                    EffectReceipt b(SkillEffect e) {
                                        return EffectReceipt.failedAndHalt(e,
                                                "store is busy, try later");
                                    }
                                    void c() { throw new IllegalStateException(WtaCase.WORK_STASH.id() + " refused"); }
                                    void d() { Log.error("WTA-WORK-STASH: the stash holds entries"); }
                                    void e() { Log.error("WTA-NOT-A-CASE: made up"); }
                                    void f() { Log.error("%s", line); }
                                    void g() { Log.error("known legacy refusal"); }
                                    /* Log.error("inside a block comment"); */
                                }
                                """);
                        List<WtaRefusalLint.Violation> v = WtaRefusalLint.check(root,
                                List.of("src/Migrated.java"), Set.of("known legacy refusal"));
                        String all = v.toString();
                        assertEquals(3, v.size(), "three violations: " + all);
                        assertContains(all, "Migrated.java:4: a refusal string that is not a catalog case: \"checkout has unpushed work, refusing\"", "exception message");
                        assertContains(all, "Migrated.java:7: a refusal string that is not a catalog case: \"store is busy, try later\"", "multi-line receipt");
                        assertContains(all, "WTA-NOT-A-CASE is not a catalog case", "an id the catalog lacks");
                    } finally { WtaFixtures.delete(root); }
                })

                .test("a stale allowlist entry and a missing migrated path are violations", () -> {
                    Path root = WtaFixtures.tmp("wta-lint-");
                    try {
                        List<WtaRefusalLint.Violation> v = WtaRefusalLint.check(root,
                                List.of("src/Gone.java"), Set.of("nobody says this any more"));
                        String all = v.toString();
                        assertEquals(2, v.size(), all);
                        assertContains(all, "a migrated path that does not exist", "missing path");
                        assertContains(all, "an allowlist entry no migrated path contains", "stale allowlist");
                    } finally { WtaFixtures.delete(root); }
                })

                .runAll();
    }
}
