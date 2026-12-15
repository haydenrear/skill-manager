///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES /private/tmp/claude-501/s/781985507452/scratchpad/review2g-clients/sm/src/main/java/**/*.java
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

import dev.skillmanager.wta.*;
import dev.skillmanager.commands.WtaCommand;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

/** `skill-manager wta <args>` minus the home check: locate (SKILL_MANAGER_WTA=a[0]), refuseOlderEngine, run, render. */
public class JRun {
    public static void main(String[] a) throws Exception {
        System.setErr(System.out);
        Map<String,String> env = Map.of("SKILL_MANAGER_WTA", a[0]);
        List<String> args = List.of(Arrays.copyOfRange(a, 1, a.length));
        try {
            WtaClient c = WtaClient.locate(env::get, Path.of(System.getenv("SKILL_MANAGER_HOME")), null).withTimeout(Duration.ofSeconds(60));
            WtaCommand.refuseOlderEngine(c, args);
            WtaResult r = c.run(args);
            System.out.println("EXIT=" + WtaCommand.render(r, args));
        } catch (WtaUnavailableException e) {
            System.out.println("UNAVAILABLE " + e.getMessage()); System.out.println("EXIT=21");
        } catch (WtaProtocolException e) {
            System.out.println("FAILURE " + e.failure().id() + " : " + e.getMessage()); System.out.println("EXIT=21");
        }
    }
}
