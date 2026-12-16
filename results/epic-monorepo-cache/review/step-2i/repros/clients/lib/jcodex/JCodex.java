///usr/bin/env jbang "$0" "$@" ; exit $?
//JAVA 21+
//SOURCES /private/tmp/claude-501/s/781985507452/scratchpad/review2i-clients/sm/src/main/java/**/*.java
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

import dev.skillmanager.agent.CodexPluginCopy;
import java.nio.file.*;

/** JCodex copyof <codexHome> <mp> <plugin> | keep <source> <copy> | stale <source> <copy> */
public class JCodex {
    public static void main(String[] a) throws Exception {
        switch (a[0]) {
            case "copyof" -> System.out.println("COPY=" + CodexPluginCopy.copyOf(Path.of(a[1]), a[2], a[3]).map(Path::toString).orElse("none"));
            case "keep" -> System.out.println("RESTORED=" + CodexPluginCopy.keepSymlinks(Path.of(a[1]), Path.of(a[2])));
            case "stale" -> System.out.println("STALE=" + CodexPluginCopy.stale(Path.of(a[1]), Path.of(a[2])).orElse("none"));
            default -> throw new IllegalArgumentException(a[0]);
        }
    }
}
