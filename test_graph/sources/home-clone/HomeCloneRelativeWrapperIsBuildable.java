///usr/bin/env jbang "$0" "$@" ; exit $?
//SOURCES ../../sdk/java/src/main/java/com/hayden/testgraphsdk/sdk/*.java
//SOURCES HomeCloneSupport.java

import com.hayden.testgraphsdk.sdk.Node;
import com.hayden.testgraphsdk.sdk.NodeResult;
import com.hayden.testgraphsdk.sdk.NodeSpec;
import com.hayden.testgraphsdk.sdk.ProcessRecord;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * MRC-21 (#504), MAN-1: a skill-script tool whose wrapper names its tree
 * RELATIVE to the home survives a clone as something an agent can act on.
 *
 * <p>{@code test_graph/fixtures/skill-script-skill} writes the wrapper the
 * shim contract asks for: the home derived from the wrapper's own location,
 * the tree named {@code rel="cache/…"}. A clone leaves the tree out. The
 * wrapper used to be carried verbatim, so the tool failed with
 * {@code No such file or directory}, {@code build} answered "already current"
 * and {@code home verify} passed. No node ran a skill-script entry point in a
 * fresh clone.
 *
 * <p>This one does, in a source home and a clone of its own:
 *
 * <ol>
 *   <li>the entry point in the clone is a cold shim: exit 86, the artifact
 *       id, the {@code skill-manager build} line, and never the kernel's
 *       words;</li>
 *   <li>{@code build <id>} with no {@code --force} builds it, and does not
 *       answer "already current";</li>
 *   <li>the tool then runs from the clone's own tree, and {@code home verify}
 *       passes.</li>
 * </ol>
 *
 * <p>Control: in the source home the same entry point runs before the clone
 * is made, so a fixture that never produced a working tool cannot pass.
 */
public class HomeCloneRelativeWrapperIsBuildable {
    static final String ID = "home.clone.relative.wrapper.is.buildable";
    static final String TOOL = "skill-script-touched";
    static final String ARTIFACT = "cli-shim:skill-script/" + TOOL;

    static final NodeSpec SPEC = NodeSpec.of(ID)
            .kind(NodeSpec.Kind.ASSERTION)
            .dependsOn("env.prepared")
            .tags("home-clone", "toolchain", "cold-shim")
            .sideEffects("fs:tmp")
            .timeout("300s")
            // Not replayable: both homes are made here.
            .rerun(false);

    public static void main(String[] args) {
        Node.run(args, SPEC, ctx -> {
            String sandbox = ctx.get("env.prepared", "home").orElse(null);
            if (sandbox == null) return NodeResult.fail(ID, "missing upstream context");
            // Under the run's own sandbox, as the fixture node's homes are: a
            // directory beside it would outlive the run and be met by the next.
            Path base = Path.of(sandbox, "mrc21-relative-wrapper");
            Path source = base.resolve("source").resolve(".skill-manager");
            Path clone = base.resolve("clone").resolve(".skill-manager");
            Files.createDirectories(source);
            Path fixture = HomeCloneSupport.repoRoot().resolve("test_graph/fixtures/skill-script-skill");

            ProcessRecord install = HomeCloneSupport.smIntoOwnAgentHomes(ctx, "install", source.toString(),
                    "install", "file:" + fixture, "--yes");
            Path sourceShim = source.resolve("bin/cli").resolve(TOOL);
            String wrapper = HomeCloneSupport.read(sourceShim);
            boolean controlWrapperIsRelative = wrapper != null && wrapper.contains("rel=\"cache/")
                    && !wrapper.contains(source.toString());
            ProcessRecord runsInSource = HomeCloneSupport.exec(ctx, "run-in-source", source.toString(),
                    List.of(sourceShim.toString()));
            boolean controlToolRunsInTheSource = runsInSource.exitCode() == 0
                    && HomeCloneSupport.log(ctx, "run-in-source").contains(TOOL);

            ProcessRecord cloned = HomeCloneSupport.smIntoOwnAgentHomes(ctx, "home-clone", source.toString(),
                    "home", "clone", "--from", source.toString(), "--to", clone.toString());
            Path cloneShim = clone.resolve("bin/cli").resolve(TOOL);
            boolean treeLeftOut = !Files.exists(clone.resolve("cache").resolve(
                    "skill-script-skill-script-skill-" + TOOL));

            ProcessRecord cold = HomeCloneSupport.exec(ctx, "run-cold", clone.toString(),
                    List.of(cloneShim.toString()));
            String coldOut = HomeCloneSupport.log(ctx, "run-cold");
            boolean entryPointIsAColdShim = cold.exitCode() == 86
                    && coldOut.contains("skill-manager build")
                    && coldOut.contains(ARTIFACT)
                    && !coldOut.contains("No such file or directory");

            ProcessRecord build = HomeCloneSupport.smIntoOwnAgentHomes(ctx, "build", clone.toString(),
                    "build", ARTIFACT, "--yes");
            String buildOut = HomeCloneSupport.log(ctx, "build");
            boolean buildRebuildsWithoutForce = build.exitCode() == 0
                    && buildOut.contains("1 built")
                    && !buildOut.contains("pass --force");

            ProcessRecord warm = HomeCloneSupport.exec(ctx, "run-built", clone.toString(),
                    List.of(cloneShim.toString()));
            boolean toolRunsFromTheClone = warm.exitCode() == 0
                    && HomeCloneSupport.log(ctx, "run-built").contains(TOOL)
                    && Files.isDirectory(clone.resolve("cache"))
                    && !String.valueOf(HomeCloneSupport.read(cloneShim)).contains(source.toString());
            ProcessRecord verify = HomeCloneSupport.smIntoOwnAgentHomes(ctx, "verify", clone.toString(),
                    "home", "verify", "--home", clone.toString(), "--against", source.toString());

            boolean pass = install.exitCode() == 0 && controlWrapperIsRelative && controlToolRunsInTheSource
                    && cloned.exitCode() == 0 && treeLeftOut && entryPointIsAColdShim
                    && buildRebuildsWithoutForce && toolRunsFromTheClone && verify.exitCode() == 0;
            return (pass ? NodeResult.pass(ID)
                    : NodeResult.fail(ID, "install rc=" + install.exitCode() + " clone rc=" + cloned.exitCode()
                            + " cold rc=" + cold.exitCode() + " build rc=" + build.exitCode()
                            + " run rc=" + warm.exitCode() + " verify rc=" + verify.exitCode()
                            + " cold said: " + (coldOut.length() > 300 ? coldOut.substring(0, 300) : coldOut)))
                    .process(install).process(runsInSource).process(cloned).process(cold)
                    .process(build).process(warm).process(verify)
                    .assertion("setup_fixture_installs", install.exitCode() == 0)
                    .assertion("control_the_wrapper_names_its_tree_relative_to_the_home", controlWrapperIsRelative)
                    .assertion("control_the_tool_runs_in_the_source_home", controlToolRunsInTheSource)
                    .assertion("home_clone_exits_zero", cloned.exitCode() == 0)
                    .assertion("the_clone_left_the_tree_out", treeLeftOut)
                    .assertion("the_entry_point_in_the_clone_is_a_cold_shim_naming_build", entryPointIsAColdShim)
                    .assertion("build_rebuilds_it_without_force", buildRebuildsWithoutForce)
                    .assertion("the_tool_then_runs_from_the_clone", toolRunsFromTheClone)
                    .assertion("home_verify_passes_on_the_built_clone", verify.exitCode() == 0);
        });
    }
}
