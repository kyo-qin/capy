package com.capy.otlp;

import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class OtlpAgentArguments {

    private OtlpAgentArguments() {
    }

    public static Path getAgentPath() throws URISyntaxException {
        return Paths.get(OtlpAgentArguments.class.getProtectionDomain().getCodeSource().getLocation().toURI())
                .resolveSibling("opentelemetry-javaagent.jar").toAbsolutePath();
    }

    public static List<String> forReceiver(OtlpReceiver receiver, Path agent) {
        List<String> arguments = new ArrayList<String>(Arrays.asList(
                "-javaagent:" + quote(agent),
                "-Dotel.exporter.otlp.endpoint=" + receiver.getEndpoint(),
                "-Dotel.exporter.otlp.protocol=http/protobuf",
                "-Dotel.traces.exporter=otlp",
                "-Dotel.metrics.exporter=otlp",
                "-Dotel.logs.exporter=none"));
        Path extension = agent.resolveSibling("capy-request-stack.jar");
        if (Files.isRegularFile(extension)) {
            arguments.add("-Dotel.javaagent.extensions=" + quote(extension));
        }
        return arguments;
    }

    private static String quote(Path path) {
        return "'" + path.toString().replace("'", "'\\''") + "'";
    }
}
