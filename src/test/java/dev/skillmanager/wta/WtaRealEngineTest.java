package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-32 (#521): {@link WtaClient} against the REAL {@code wta/} uv project of this
 * checkout, located the way a launcher locates it ({@code SKILL_MANAGER_INSTALL_DIR}) and
 * run for a scratch home -- its venv lands in that home. Needs {@code uv} on PATH (the CI
 * unit-tests job installs it); fails rather than skips without it.
 */
public final class WtaRealEngineTest {

    public static int run() throws Exception {
        return Tests.suite("WtaRealEngineTest")

                .test("real wta: ok, refused (WTA-NOT-INSTALLED) and usage (WTA-USAGE-INVALID), through the client", () -> {
                    Path scratch = WtaFixtures.tmp("wta-real-");
                    try {
                        Path home = Files.createDirectories(scratch.resolve("home"));
                        String uv = which("uv");
                        assertTrue(uv != null, "uv on PATH (the bundled wta runs under uv)");
                        Path repo = WtaFixtures.repoRoot();
                        WtaClient client = WtaClient.locate(
                                n -> WtaClient.ENV_INSTALL_DIR.equals(n) ? repo.toString() : null, home, null, uv);
                        assertEquals(List.of(uv, "run", "--frozen", "--no-dev", "--quiet", "--project",
                                repo.resolve("wta").toString(), "wta"), client.command(), "the bundled project via uv");

                        Path tree = Files.createDirectories(scratch.resolve("tree"));
                        Files.writeString(tree.resolve("a.txt"), "a\n");
                        WtaResult ok = client.run("manifest", "--root", tree.toString());
                        assertTrue(ok.ok(), "manifest is ok: " + ok);
                        assertEquals("manifest", ok.verb(), "verb");
                        assertTrue(Files.isDirectory(WtaClient.venvFor(home)), "the venv is in the home: " + WtaClient.venvFor(home));

                        Path absent = scratch.resolve("no-such-checkout");
                        WtaResult refused = client.run("remove", "--checkout", absent.toString());
                        assertEquals(WtaResult.Outcome.REFUSED, refused.outcome(), "refused: " + refused);
                        assertEquals(WtaCase.NOT_INSTALLED, refused.stopping().orElseThrow().wtaCase(), "WTA-NOT-INSTALLED");
                        assertEquals(20, refused.exitCode(), "exit 20 from the catalog");
                        EffectReceipt r = WtaEffects.receipt(new SkillEffect.RunWta(List.of("remove")), refused);
                        assertEquals(EffectStatus.FAILED, r.status(), "an effect outcome");
                        assertEquals(List.of(WtaCase.NOT_INSTALLED), r.wtaCases(), "carrying the case");

                        WtaResult usage = client.run("no-such-verb");
                        assertEquals(WtaCase.USAGE_INVALID, usage.stopping().orElseThrow().wtaCase(), "WTA-USAGE-INVALID");
                        System.out.println("    [real wta] " + WtaCaseRendering.headline(refused));
                    } finally {
                        WtaFixtures.delete(scratch);
                    }
                })

                .runAll();
    }

    static String which(String tool) {
        String path = System.getenv("PATH");
        if (path == null) return null;
        for (String dir : path.split(File.pathSeparator)) {
            if (dir.isEmpty()) continue;
            Path p = Path.of(dir, tool);
            if (Files.isExecutable(p)) return p.toString();
        }
        return null;
    }
}
