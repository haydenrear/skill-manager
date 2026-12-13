package dev.skillmanager.wta;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.skillmanager._lib.harness.TestHarness;
import dev.skillmanager._lib.test.Tests;
import dev.skillmanager.cli.SkillManagerCli;
import dev.skillmanager.effects.ConsoleProgramRenderer;
import dev.skillmanager.effects.Continuation;
import dev.skillmanager.effects.ContextFact;
import dev.skillmanager.effects.EffectReceipt;
import dev.skillmanager.effects.EffectStatus;
import dev.skillmanager.effects.SkillEffect;
import dev.skillmanager.util.Log;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static dev.skillmanager._lib.test.Tests.assertContains;
import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-32 (#521): a wta case is an effect outcome the agent reads.
 *
 * <ul>
 *   <li>EVERY catalog case maps to a receipt (status and continuation by its class), a
 *       {@link ContextFact.WtaCaseMet} carrying the {@link WtaCase}, and the catalog's exit
 *       code -- and renders as id, one-line explanation and remedy in text and --json.
 *       These loop over {@link WtaCase#values()}, so a case added to the catalog is covered
 *       the moment it is generated.</li>
 *   <li>{@link SkillEffect.RunWta} runs through the real interpreter with a fake wta.</li>
 *   <li>A case whose effect is new takes one handler ({@link WtaCaseHandlers}).</li>
 *   <li>Outside a program, {@code SkillManagerCli} renders a {@link WtaCaseException} the same
 *       way and exits with the catalog's code.</li>
 * </ul>
 *
 * <p>Adding a case: one entry in {@code wta/catalog/cases.yaml} (regenerate), one test below
 * the {@code add-a-case} marker, and a handler only if its effect is new.
 */
public final class WtaEffectsTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final SkillEffect EFFECT = new SkillEffect.RunWta(List.of("remove", "--checkout", "/x"));

    public static int run() throws Exception {
        Tests.Suite suite = Tests.suite("WtaEffectsTest")

                .test("every catalog case maps to a receipt by its class, with the catalog's exit code", () -> {
                    for (WtaCase c : WtaCase.values()) {
                        EffectReceipt r = WtaEffects.receipt(EFFECT, WtaResult.of("remove", List.of(WtaFinding.of(c)), Map.of()));
                        assertEquals(List.of(c), r.wtaCases(), "receipt carries the WtaCase: " + c.id());
                        boolean stops = c.caseClass() == WtaCase.CaseClass.REFUSAL || c.caseClass() == WtaCase.CaseClass.ERROR;
                        assertEquals(stops ? EffectStatus.FAILED : EffectStatus.OK, r.status(), "status: " + c.id());
                        assertEquals(stops ? Continuation.HALT : Continuation.CONTINUE, r.continuation(), "continuation: " + c.id());
                        int halt = r.facts().stream().filter(f -> f instanceof ContextFact.HaltWithExitCode)
                                .mapToInt(f -> ((ContextFact.HaltWithExitCode) f).code()).findFirst().orElse(0);
                        assertEquals(c.exitCode(), halt, "HaltWithExitCode is the catalog's: " + c.id());
                        assertEquals(c.exitCode(), WtaEffects.exitCode(List.of(r)), "exit code from receipts: " + c.id());
                        if (stops) assertContains(r.errorMessage(), c.id(), "halt message names the case: " + c.id());
                    }
                })

                .test("a refusal outranks an error, an error outranks a warning", () -> {
                    WtaResult r = WtaResult.of("remove", List.of(WtaFinding.of(WtaCase.PRUNE_SIBLING_KEPT),
                            WtaFinding.of(WtaCase.OP_STEP_FAILED), WtaFinding.of(WtaCase.WORK_STASH)), Map.of());
                    assertEquals(WtaResult.Outcome.REFUSED, r.outcome(), "refused");
                    assertEquals(WtaCase.WORK_STASH, r.stopping().orElseThrow().wtaCase(), "the refusal stops it");
                    assertEquals(WtaCase.CaseClass.REFUSAL.exitCode(), WtaEffects.exitCode(List.of(WtaEffects.receipt(EFFECT, r))), "20");
                })

                .test("every catalog case renders in text as id, one-line explanation and remedy", () -> {
                    for (WtaCase c : WtaCase.values()) {
                        String out = renderText(c);
                        assertContains(out, c.id() + ": " + c.title(), "id and explanation on one line: " + c.id());
                        assertContains(out, "remedy: " + c.remedy(), "remedy: " + c.id());
                        assertContains(out, "/scratch/" + c.id().toLowerCase(), "subject: " + c.id());
                        String prefix = switch (c.caseClass()) {
                            case REFUSAL, ERROR -> "✗ ";
                            case WARNING -> "! ";
                            case ADOPTED -> "✓ ";
                        };
                        assertContains(out, prefix + "wta remove: " + c.id(), "severity marker by class: " + c.id());
                    }
                    System.out.println("    [program renderer, text]\n" + indent(renderText(WtaCase.WORK_STASH)));
                })

                .test("every catalog case renders in --json, in the receipt's facts and the summary", () -> {
                    for (WtaCase c : WtaCase.values()) {
                        JsonNode doc = JSON.readTree(renderJson(c));
                        JsonNode fact = doc.path("receipts").get(0).path("facts").get(0);
                        assertEquals("WtaCaseMet", fact.path("type").asText(), "fact type: " + c.id());
                        assertEquals(c.id(), fact.path("id").asText(), "fact id: " + c.id());
                        assertEquals(c.title(), fact.path("title").asText(), "fact title: " + c.id());
                        assertEquals(c.remedy(), fact.path("remedy").asText(), "fact remedy: " + c.id());
                        assertEquals(c.caseClass().label(), fact.path("class").asText(), "fact class: " + c.id());
                        assertEquals(c.exitCode(), fact.path("exitCode").asInt(), "fact exitCode: " + c.id());
                        assertFalse(fact.has("wtaCase"), "the enum name is not leaked as a field: " + c.id());
                        JsonNode s = doc.path("summary").path("wtaCases").get(0);
                        assertEquals(c.id(), s.path("id").asText(), "summary id: " + c.id());
                        assertEquals(c.remedy(), s.path("remedy").asText(), "summary remedy: " + c.id());
                        assertEquals("remove", s.path("verb").asText(), "summary verb: " + c.id());
                    }
                    System.out.println("    [program renderer, --json]\n" + indent(renderJson(WtaCase.WORK_STASH)));
                })

                .test("RunWta runs the home's wta through the interpreter; a refusal halts the program", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try (TestHarness h = TestHarness.create()) {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("remove", WtaCase.WORK_UNPUSHED_BRANCH), 20);
                        System.setProperty(WtaClient.PROP_WTA, fake.toString());
                        List<EffectReceipt> rs = h.runAll(List.of(
                                new SkillEffect.RunWta(List.of("remove", "--checkout", "/x")),
                                new SkillEffect.LoadOutstandingErrors()));
                        assertEquals(EffectStatus.FAILED, rs.get(0).status(), "refusal is FAILED");
                        assertEquals(List.of(WtaCase.WORK_UNPUSHED_BRANCH), rs.get(0).wtaCases(), "the case is on the receipt");
                        assertEquals(EffectStatus.SKIPPED, rs.get(1).status(), "the program halted after the refusal");
                        assertEquals(20, WtaEffects.exitCode(rs), "exit code 20 from the catalog");
                    } finally {
                        if (prior == null) System.clearProperty(WtaClient.PROP_WTA); else System.setProperty(WtaClient.PROP_WTA, prior);
                        WtaFixtures.delete(dir);
                    }
                })

                .test("RunWta with an unreadable wta answer is FAILED with the reason and no case", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    String prior = System.getProperty(WtaClient.PROP_WTA);
                    try (TestHarness h = TestHarness.create()) {
                        Path fake = WtaFixtures.fakeWta(dir, "not json", 1);
                        System.setProperty(WtaClient.PROP_WTA, fake.toString());
                        EffectReceipt r = h.run(new SkillEffect.RunWta(List.of("list")));
                        assertEquals(EffectStatus.FAILED, r.status(), "failed");
                        assertTrue(r.wtaCases().isEmpty(), "no case invented");
                        assertContains(r.errorMessage(), "not one JSON document", "reason");
                    } finally {
                        if (prior == null) System.clearProperty(WtaClient.PROP_WTA); else System.setProperty(WtaClient.PROP_WTA, prior);
                        WtaFixtures.delete(dir);
                    }
                })

                .test("a case with a new effect takes ONE handler, and its facts land on the receipt", () -> {
                    Path dir = WtaFixtures.tmp("wta-fake-");
                    try (TestHarness h = TestHarness.create()) {
                        Path fake = WtaFixtures.fakeWta(dir, WtaFixtures.doc("prune", WtaCase.PRUNE_SIBLING_KEPT), 0);
                        WtaClient client = WtaClient.locate(n -> WtaClient.ENV_WTA.equals(n) ? fake.toString() : null,
                                h.store().root(), null, null);
                        WtaCaseHandlers handlers = WtaCaseHandlers.defaultHandlers().with(WtaCase.PRUNE_SIBLING_KEPT,
                                (f, r, ctx) -> List.of(new ContextFact.AuditRecorded("kept " + f.subject())));
                        EffectReceipt r = WtaEffects.run(EFFECT, List.of("prune"), client, handlers, h.context());
                        assertEquals(EffectStatus.OK, r.status(), "a warning completes");
                        assertTrue(r.facts().contains(new ContextFact.AuditRecorded("kept /scratch/wta-prune-sibling-kept")),
                                "the handler's fact: " + r.facts());
                    } finally { WtaFixtures.delete(dir); }
                })

                .test("outside a program, the CLI renders a WtaCaseException the same way and exits 20", () -> {
                    WtaResult r = WtaResult.of("remove", List.of(new WtaFinding(WtaCase.WORK_STASH,
                            "/home/x/repos/r.git", "stash@{0}: WIP on main", WtaCase.WORK_STASH.remedy())), Map.of());
                    WtaFixtures.Captured text = WtaFixtures.capture(() ->
                            assertEquals(20, SkillManagerCli.printWtaCaseFailure(new WtaCaseException(r)), "exit 20"));
                    assertContains(text.err(), "✗ wta remove: WTA-WORK-STASH: the stash holds entries -- /home/x/repos/r.git", "case line");
                    assertContains(text.err(), "remedy: " + WtaCase.WORK_STASH.remedy(), "remedy line");
                    System.out.println("    [rendered text]\n" + indent(text.err()));
                    boolean was = Log.isJsonMode();
                    Log.setJsonMode(true);
                    try {
                        WtaFixtures.Captured json = WtaFixtures.capture(() -> SkillManagerCli.printWtaCaseFailure(new WtaCaseException(r)));
                        JsonNode doc = JSON.readTree(json.out());
                        assertEquals("wta_refused", doc.path("error").asText(), "error code");
                        assertEquals(20, doc.path("exitCode").asInt(), "exitCode");
                        JsonNode c = doc.path("wta").path("cases").get(0);
                        assertEquals("WTA-WORK-STASH", c.path("id").asText(), "case id");
                        assertEquals(WtaCase.WORK_STASH.title(), c.path("title").asText(), "explanation");
                        assertEquals(WtaCase.WORK_STASH.remedy(), c.path("remedy").asText(), "remedy");
                        System.out.println("    [rendered --json]\n" + indent(json.out()));
                    } finally {
                        Log.setJsonMode(was);
                    }
                });

        // ---- add-a-case: one test per case with case-specific behaviour, above this line's end.
        // A new catalog case needs nothing here unless it has behaviour of its own; the loops
        // above already map and render it. tools/add-a-case.sh appends its example here.
        suite = suite.test("example: WTA-WORK-STASH names the stash in its remedy", () -> {
            assertContains(WtaCase.WORK_STASH.remedy(), "stash", "remedy talks about the stash");
            assertEquals(WtaCase.CaseClass.REFUSAL, WtaCase.WORK_STASH.caseClass(), "a refusal");
        });
        // add-a-case: new case tests go above this line

        return suite.runAll();
    }

    private static List<EffectReceipt> receiptsFor(WtaCase c) {
        WtaFinding f = new WtaFinding(c, "/scratch/" + c.id().toLowerCase(), "evidence", c.remedy());
        return List.of(WtaEffects.receipt(EFFECT, WtaResult.of("remove", List.of(f), Map.of())));
    }

    private static String renderText(WtaCase c) throws Exception {
        try (TestHarness h = TestHarness.create()) {
            ConsoleProgramRenderer r = new ConsoleProgramRenderer(h.store(), null, false);
            return WtaFixtures.capture(() -> {
                for (EffectReceipt rc : receiptsFor(c)) r.onReceipt(rc);
                r.onComplete();
            }).all();
        }
    }

    private static String renderJson(WtaCase c) throws Exception {
        try (TestHarness h = TestHarness.create()) {
            ConsoleProgramRenderer r = new ConsoleProgramRenderer(h.store(), null, true);
            return WtaFixtures.capture(() -> {
                for (EffectReceipt rc : receiptsFor(c)) r.onReceipt(rc);
                r.onComplete();
            }).out();
        }
    }

    private static String indent(String s) {
        return ("      " + s.strip()).replace("\n", "\n      ");
    }
}
