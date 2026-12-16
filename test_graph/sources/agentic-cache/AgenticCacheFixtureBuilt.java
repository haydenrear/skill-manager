///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES AgenticCacheSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the PROJECT home every worktree home in this graph is cloned from.
 *
 * <h2>The fixture</h2>
 *
 * <p>Four units, installed by the real CLI into a home built from nothing, one
 * per way a home comes to hold provisioned bytes:
 *
 * <ul>
 *   <li>{@code ac-env-one}, {@code ac-env-two} — each declares a
 *       <b>skill-script environment</b>: an installer that writes
 *       {@code cache/skill-script-<unit>-<tool>/} with 32 MiB of incompressible
 *       payload, and a {@code bin/cli} wrapper into it.</li>
 *   <li>{@code ac-uv-tool} — a <b>uv tool</b> ({@code pip:cowsay==6.1}), which
 *       bootstraps the bundled uv into {@code pm/} and installs into
 *       {@code venvs/}.</li>
 *   <li>{@code ac-npm-cli} — an <b>npm CLI dependency</b>
 *       ({@code npm:semver@7.6.3}), which bootstraps the bundled node into
 *       {@code pm/} and installs into {@code npm/}.</li>
 * </ul>
 *
 * <p>No fixture unit declares a {@code tar:} dependency, so {@code tools/}
 * stays empty and the report says so with a zero rather than leaving the class
 * out.
 *
 * <h2>Network</h2>
 *
 * <p>The two package-manager units reach PyPI, the npm registry, and the uv and
 * node release downloads — the same hosts {@code smoke} already reaches through
 * {@code examples/hello-skill}. Both packages are a few tens of kilobytes with
 * no dependencies; the bundled node is the large download, and it is the real
 * cost of the {@code pm} class, which a clone carries.
 *
 * <h2>What is asserted</h2>
 *
 * <p>That the fixture is what the report will say it is: four installs exited
 * zero and every class the units declare is on disk. A reading taken over a
 * home whose installs quietly did nothing would be a very cheap baseline.
 */
public class AgenticCacheFixtureBuilt {

    static final NodeSpec SPEC = NodeSpec.of("agentic.cache.fixture.built")
            .kind(NodeSpec.Kind.FIXTURE)
            .dependsOn("agentic.cache.instrument.checked")
            .tags("agentic-cache", "fixture")
            .timeout("900s")
            .output("projectHome", "string")
            .output("packageCache", "string");

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String refusal = AgenticCacheSupport.whyNotMeasurable(ctx);
            if (refusal != null) return NodeResult.fail(SPEC.id(), refusal);
            Path root = AgenticCacheSupport.root(ctx);
            Path ws = AgenticCacheSupport.workspace(AgenticCacheSupport.projectWorkspace(ctx));
            Path store = AgenticCacheSupport.storeOf(ws);
            AgenticCacheSupport.writePermissivePolicy(store);
            Path packageCache = AgenticCacheSupport.packageCache(ctx);
            Files.createDirectories(packageCache);

            Path units = root.resolve("units");
            Path envOne = AgenticCacheSupport.scaffoldEnvUnit(units,
                    AgenticCacheSupport.ENV_ONE, AgenticCacheSupport.ENV_ONE_TOOL);
            Path envTwo = AgenticCacheSupport.scaffoldEnvUnit(units,
                    AgenticCacheSupport.ENV_TWO, AgenticCacheSupport.ENV_TWO_TOOL);
            Path uvUnit = AgenticCacheSupport.scaffoldPackageUnit(units,
                    AgenticCacheSupport.UV_UNIT, "pip:" + AgenticCacheSupport.UV_PACKAGE,
                    AgenticCacheSupport.UV_DIST);
            Path npmUnit = AgenticCacheSupport.scaffoldPackageUnit(units,
                    AgenticCacheSupport.NPM_UNIT, "npm:" + AgenticCacheSupport.NPM_PACKAGE,
                    AgenticCacheSupport.NPM_BIN);

            long freeStart = AgenticCacheSupport.freeKib(root);
            List<AgenticCacheSupport.Step> steps = new ArrayList<>();
            long free = freeStart;
            for (Path unit : List.of(envOne, envTwo, uvUnit, npmUnit)) {
                AgenticCacheSupport.Step step = AgenticCacheSupport.step(ctx,
                        "install-" + unit.getFileName(), free, root, store,
                        "install", unit.toString(), "--yes");
                steps.add(step);
                free = step.freeAfterKib();
            }
            AgenticCacheSupport.Step describe = AgenticCacheSupport.step(ctx, "home-describe-write",
                    free, root, store,
                    "home", "describe", "--home", store.toString(),
                    "--home-root", ws.toString(), "--write");
            steps.add(describe);

            // `install` starts a virtual MCP gateway for the home. Nothing in
            // this graph uses it, it appends to gateway.log every few seconds
            // (#297), and it would hold the run's volume open at release.
            ProcessRecord gatewayDown = AgenticCacheSupport.gatewayDown(ctx, "gateway-down");

            long wallMs = 0;
            boolean every_fixture_unit_installed = true;
            List<Map<String, Object>> stepJson = new ArrayList<>();
            for (AgenticCacheSupport.Step step : steps) {
                wallMs += step.wallMs();
                stepJson.add(step.json());
                if (step.record().exitCode() != 0) every_fixture_unit_installed = false;
            }
            long dfDeltaKib = freeStart - describe.freeAfterKib();

            boolean every_declared_artifact_is_on_disk =
                    AgenticCacheSupport.everyDeclaredArtifactIsBuilt(store);
            List<String> populated = AgenticCacheSupport.populated(store);
            boolean the_bundled_package_managers_are_in_pm = populated.contains("pm")
                    && Files.isDirectory(store.resolve("pm/uv"))
                    && Files.isDirectory(store.resolve("pm/node"));

            Map<String, Path> references = new LinkedHashMap<>();
            references.put(AgenticCacheSupport.REF_PACKAGE_CACHE, packageCache);
            Map<String, Object> census = AgenticCacheSupport.census(store, references);
            boolean the_probe_answered_for_every_file =
                    AgenticCacheSupport.number(census.get("probe_errors")) == 0;

            List<Map<String, Object>> unitJson = new ArrayList<>();
            unitJson.add(unit(AgenticCacheSupport.ENV_ONE, AgenticCacheSupport.CLASS_SKILL_SCRIPT,
                    "skill-script:" + AgenticCacheSupport.ENV_ONE_TOOL));
            unitJson.add(unit(AgenticCacheSupport.ENV_TWO, AgenticCacheSupport.CLASS_SKILL_SCRIPT,
                    "skill-script:" + AgenticCacheSupport.ENV_TWO_TOOL));
            unitJson.add(unit(AgenticCacheSupport.UV_UNIT, AgenticCacheSupport.CLASS_UV_TOOLS,
                    "pip:" + AgenticCacheSupport.UV_PACKAGE));
            unitJson.add(unit(AgenticCacheSupport.NPM_UNIT, AgenticCacheSupport.CLASS_NPM,
                    "npm:" + AgenticCacheSupport.NPM_PACKAGE));

            Map<String, Object> projectHome = new LinkedHashMap<>();
            projectHome.put("home", store.toString());
            projectHome.put("wall_ms", wallMs);
            projectHome.put("df_delta_kib", dfDeltaKib);
            projectHome.put("load_average_1m", AgenticCacheSupport.loadAverage());
            projectHome.put("steps", stepJson);
            projectHome.put("provisioned_class_dirs", populated);
            projectHome.put("census", census);

            Map<String, Object> fragment = new LinkedHashMap<>();
            fragment.put("units", unitJson);
            fragment.put("skill_script_payload_bytes", AgenticCacheSupport.ENV_PAYLOAD_BYTES);
            fragment.put("package_cache", "per-run: UV_CACHE_DIR, npm_config_cache and "
                    + "PIP_CACHE_DIR point under the run's own root, so the project home's "
                    + "build is cold and each worktree home's build is warm");
            fragment.put("project_home", projectHome);
            AgenticCacheSupport.writeFragment(ctx, "fixture", fragment);

            // Asserted, not only measured (#482-4): a gateway left running
            // holds the run's volume open at release.
            boolean the_gateway_was_stopped = gatewayDown.exitCode() == 0;

            boolean pass = every_fixture_unit_installed && every_declared_artifact_is_on_disk
                    && the_bundled_package_managers_are_in_pm
                    && the_probe_answered_for_every_file
                    && the_gateway_was_stopped;
            NodeResult result = pass
                    ? NodeResult.pass(SPEC.id())
                    : NodeResult.fail(SPEC.id(), "steps=" + stepJson + " populated=" + populated
                            + " gatewayDownExit=" + gatewayDown.exitCode()
                            + " everyDeclaredArtifactOnDisk=" + every_declared_artifact_is_on_disk
                            + " probeErrors=" + census.get("probe_errors")
                            + " samples=" + census.get("probe_error_samples"));
            for (AgenticCacheSupport.Step step : steps) result = result.process(step.record());
            return result
                    .process(gatewayDown)
                    .metric("gatewayDownExit", gatewayDown.exitCode())
                    .assertion("the_gateway_was_stopped", the_gateway_was_stopped)
                    .assertion("every_fixture_unit_installed", every_fixture_unit_installed)
                    .assertion("every_declared_artifact_is_on_disk",
                            every_declared_artifact_is_on_disk)
                    .assertion("the_bundled_package_managers_are_in_pm",
                            the_bundled_package_managers_are_in_pm)
                    .assertion("the_probe_answered_for_every_file",
                            the_probe_answered_for_every_file)
                    .metric("projectHomeWallMs", wallMs)
                    .metric("projectHomeDfDeltaKib", dfDeltaKib)
                    .publish("projectHome", store.toString())
                    .publish("packageCache", packageCache.toString());
        });
    }

    private static Map<String, Object> unit(String name, String cacheClass, String spec) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", name);
        out.put("class", cacheClass);
        out.put("cli_dependency", spec);
        return out;
    }
}
