package dev.skillmanager.wta;

import dev.skillmanager._lib.test.Tests;
import org.yaml.snakeyaml.Yaml;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static dev.skillmanager._lib.test.Tests.assertEquals;
import static dev.skillmanager._lib.test.Tests.assertFalse;
import static dev.skillmanager._lib.test.Tests.assertTrue;

/**
 * MRC-26 (#515): the generated {@link WtaCase} enum loads, every case carries an id,
 * class, severity, remedy and exit code, and it is the catalog in
 * {@code wta/catalog/cases.yaml} -- same ids, same order, same class and exit code.
 * (Staleness of the generated file itself is {@code gen_catalog.py --check}, run by
 * the wta pytest suite.)
 */
public final class WtaCaseTest {

    public static int run() throws Exception {
        return Tests.suite("WtaCaseTest")

                .test("every case has a WTA- id, a class, a severity, an invariant and a remedy", () -> {
                    assertTrue(WtaCase.values().length > 0, "the catalog has cases");
                    Set<String> ids = new HashSet<>();
                    for (WtaCase c : WtaCase.values()) {
                        assertTrue(c.id().matches("WTA-[A-Z0-9]+(-[A-Z0-9]+)+"), "id shape: " + c.id());
                        assertTrue(ids.add(c.id()), "unique id: " + c.id());
                        assertEquals(c.id().substring(4).replace('-', '_'), c.name(), "member name follows the id");
                        assertTrue(c.caseClass() != null && c.severity() != null, "class and severity: " + c.id());
                        assertFalse(c.invariant().isBlank(), "invariant: " + c.id());
                        assertFalse(c.remedy().isBlank(), "remedy: " + c.id());
                        assertFalse(c.trigger().isBlank(), "trigger: " + c.id());
                        assertFalse(c.operations().isEmpty(), "operations: " + c.id());
                        assertEquals(c.caseClass().exitCode(), c.exitCode(), "exit code comes from the class");
                    }
                })

                .test("refusal and error exit non-zero and differently; warning and adopted exit 0", () -> {
                    int refusal = WtaCase.CaseClass.REFUSAL.exitCode();
                    int error = WtaCase.CaseClass.ERROR.exitCode();
                    assertTrue(refusal != 0 && error != 0 && refusal != error, "refusal " + refusal + ", error " + error);
                    assertEquals(0, WtaCase.CaseClass.WARNING.exitCode(), "warning");
                    assertEquals(0, WtaCase.CaseClass.ADOPTED.exitCode(), "adopted");
                })

                .test("byId finds every case and nothing else", () -> {
                    for (WtaCase c : WtaCase.values()) {
                        assertEquals(c, WtaCase.byId(c.id()).orElse(null), "byId " + c.id());
                    }
                    assertTrue(WtaCase.byId("WTA-NO-SUCH-CASE").isEmpty(), "unknown id");
                    assertEquals(WtaCase.REF_UNREADABLE, WtaCase.byId("WTA-REF-UNREADABLE").orElse(null),
                            "the issue's example id");
                })

                .test("the enum is cases.yaml: same ids in the same order, same class and exit code", () -> {
                    Path yaml = Path.of("wta", "catalog", "cases.yaml");
                    if (!Files.isRegularFile(yaml)) {
                        System.out.println("  (not run from the repository root: cases.yaml not found)");
                        return;
                    }
                    Map<String, Object> raw;
                    try (Reader r = Files.newBufferedReader(yaml, StandardCharsets.UTF_8)) {
                        raw = new Yaml().load(r);
                    }
                    @SuppressWarnings("unchecked")
                    Map<String, Map<String, Object>> classes = (Map<String, Map<String, Object>>) raw.get("classes");
                    @SuppressWarnings("unchecked")
                    List<Map<String, Object>> cases = (List<Map<String, Object>>) raw.get("cases");
                    List<String> yamlIds = new ArrayList<>();
                    for (Map<String, Object> c : cases) {
                        String id = (String) c.get("id");
                        yamlIds.add(id);
                        WtaCase e = WtaCase.byId(id).orElse(null);
                        if (e == null) continue;
                        String cls = (String) c.get("class");
                        assertEquals(cls, e.caseClass().label(), "class of " + id);
                        assertEquals(classes.get(cls).get("exit_code"), e.exitCode(), "exit code of " + id);
                        assertEquals(c.get("severity"), e.severity().label(), "severity of " + id);
                    }
                    List<String> enumIds = new ArrayList<>();
                    for (WtaCase c : WtaCase.values()) enumIds.add(c.id());
                    assertEquals(yamlIds, enumIds,
                            "WtaCase.java is stale: run `uv run --project wta python wta/tools/gen_catalog.py`");
                })
                .runAll();
    }
}
