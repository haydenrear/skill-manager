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
import java.nio.file.*;
import java.util.*;

/** Mirrors WtaCommand.call() after client.run: decode wta's doc, print stdout JSON? no -- print exactly the stderr lines WtaCommand prints, then EXIT=<code>. */
public class JAnn {
    public static void main(String[] a) throws Exception {
        if (a[0].equals("confirm")) {
            System.out.println(WtaCaseRendering.confirmCommand(List.of(Arrays.copyOfRange(a, 1, a.length)), "d1g3st"));
            return;
        }
        String doc = Files.readString(Path.of(a[0]));
        List<String> args = List.of(Arrays.copyOfRange(a, 1, a.length));
        try {
            WtaResult r = WtaResult.decode(doc, 0);
            List<String> self = new ArrayList<>(List.of("skill-manager", "wta"));
            self.addAll(args);
            for (String line : WtaCaseRendering.announcement(r, self)) System.out.println(line);
            if (r.ok()) for (WtaFinding f : r.cases()) for (String line : WtaCaseRendering.lines(f)) System.out.println(line);
            System.out.println("EXIT=" + r.exitCode() + " outcome=" + r.outcome().label());
        } catch (WtaProtocolException e) {
            System.out.println("FAILURE " + e.failure().id() + " : " + e.getMessage());
        }
    }
}
