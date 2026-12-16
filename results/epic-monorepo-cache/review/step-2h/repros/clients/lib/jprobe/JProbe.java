///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES /private/tmp/claude-501/s/781985507452/scratchpad/review2h-clients/sm/src/main/java/**/*.java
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
import java.nio.file.*;
import java.time.Duration;
import java.util.*;

public class JProbe {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("decode")) {
            String doc = Files.readString(Path.of(a[1]));
            try {
                WtaResult r = WtaResult.decode(doc, Integer.parseInt(a[2]));
                System.out.println("RESULT outcome=" + r.outcome().label() + " ok=" + r.ok() + " exit=" + r.exitCode()
                        + " verb=" + r.verb() + " cases=" + r.wtaCases() + " unknown=" + r.unknownCases().size());
            } catch (WtaProtocolException e) {
                System.out.println("FAILURE " + e.failure().id() + " exit=" + e.failure().exitCode() + " : " + e.getMessage());
            }
            return;
        }
        if (a[0].equals("run")) {
            Map<String,String> env = Map.of("SKILL_MANAGER_WTA", a[2]);
            WtaClient c = WtaClient.locate(env::get, Path.of(System.getenv("SKILL_MANAGER_HOME")), null)
                    .withTimeout(Duration.ofSeconds(Long.parseLong(a[1])));
            long t0 = System.nanoTime();
            try {
                WtaResult r = c.run(List.of(Arrays.copyOfRange(a, 3, a.length)));
                System.out.println("RESULT outcome=" + r.outcome().label() + " ok=" + r.ok() + " exit=" + r.exitCode());
            } catch (java.io.IOException e) {
                WtaClientFailure f = WtaClientFailure.of(e);
                System.out.println("FAILURE " + (f == null ? "untyped " + e.getClass().getName() : f.id()) + " : " + e.getMessage());
            }
            System.out.printf("ELAPSED %.1fs%n", (System.nanoTime() - t0) / 1e9);
            System.exit(0);
        }
    }
}
