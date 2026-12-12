///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES src/main/java/**/*.java
//SOURCES src/test/java/**/*.java
//JAVA_OPTIONS -Dorg.slf4j.simpleLogger.defaultLogLevel=warn
//JAVA_OPTIONS -Dorg.slf4j.simpleLogger.showThreadName=false
//JAVA_OPTIONS -Dorg.slf4j.simpleLogger.showDateTime=false
//JAVA_OPTIONS -Dorg.slf4j.simpleLogger.levelInBrackets=true
//JAVA_OPTIONS --enable-native-access=ALL-UNNAMED
//DEPS org.slf4j:slf4j-api:2.0.16
//DEPS info.picocli:picocli:4.7.6
//DEPS org.yaml:snakeyaml:2.3
//DEPS com.fasterxml.jackson.core:jackson-annotations:2.20
//DEPS com.fasterxml.jackson.core:jackson-databind:2.20.2
//DEPS com.fasterxml.jackson.dataformat:jackson-dataformat-yaml:2.20.2
//DEPS org.tomlj:tomlj:1.1.1
//DEPS org.apache.commons:commons-compress:1.27.1
//DEPS org.eclipse.jgit:org.eclipse.jgit:6.10.0.202406032230-r
//DEPS io.modelcontextprotocol.sdk:mcp:1.1.1
//DEPS org.slf4j:slf4j-simple:2.0.16
//DEPS io.opentelemetry:opentelemetry-sdk-extension-autoconfigure:1.62.0
//DEPS io.opentelemetry:opentelemetry-exporter-otlp:1.62.0

/**
 * The suites MRC-21 (#504) touched, on their own, or the suites named on the
 * command line ({@code jbang RunMrc21.java dev.skillmanager.store.HomeCloneTest}).
 *
 * <p>Shipped for the reason RunHis11..22 are: the ticket's evidence names this
 * runner. {@code jbang RunTests.java} remains the full suite.
 */
public class RunMrc21 {
    private static final String[] SUITES = {
            "dev.skillmanager.policy.CacheApplyReportTest",
            "dev.skillmanager.monorepo.MonoRepoCacheClassTest",
            "dev.skillmanager.monorepo.MonoRepoDerivedDataTest",
            "dev.skillmanager.monorepo.MonoRepoSyncPublishTest",
            "dev.skillmanager.monorepo.MonoRepoInstallTest",
            "dev.skillmanager.artifacts.ArtifactBuildTest",
            "dev.skillmanager.artifacts.LazyArtifactHomeTest",
            "dev.skillmanager.project.PluginEnablementsTest",
            "dev.skillmanager.effects.HandlerSubstitutabilityTest",
            "dev.skillmanager.store.CloneCacheProfileTest",
            "dev.skillmanager.commands.CacheCommandTest",
            "dev.skillmanager.store.PathMentionTest",
    };

    public static void main(String[] args) throws Exception {
        System.setProperty("skill-manager.harness-cli.disabled", "true");
        int failures = 0;
        for (String suite : args.length > 0 ? args : SUITES) {
            failures += (int) Class.forName(suite).getMethod("run").invoke(null);
        }
        System.out.println(failures == 0 ? "\nALL PASSED" : "\nFAILURES: " + failures);
        System.exit(failures == 0 ? 0 : 1);
    }
}
