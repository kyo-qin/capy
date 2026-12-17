package com.capy.otlp;

import com.capy.config.AppConfig;

import java.math.BigDecimal;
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

    public static Path getExtensionPath(Path agent) {
        return agent.resolveSibling("capy-request-stack.jar");
    }

    public static List<String> forReceiver(OtlpReceiver receiver, Path agent) {
        return forReceiver(receiver, agent, AppConfig.DEFAULT_OTLP_SAMPLE_RATE);
    }

    public static List<String> forReceiver(OtlpReceiver receiver, Path agent, double sampleRate) {
        double normalized = (Double.isFinite(sampleRate) && sampleRate > 0.0 && sampleRate <= 1.0)
                ? sampleRate : AppConfig.DEFAULT_OTLP_SAMPLE_RATE;
        List<String> arguments = new ArrayList<String>(Arrays.asList(
                "-javaagent:" + quote(agent),
                "-Dotel.exporter.otlp.endpoint=" + receiver.getEndpoint(),
                "-Dotel.exporter.otlp.protocol=http/protobuf",
                "-Dotel.exporter.otlp.compression=gzip",
                "-Dotel.traces.exporter=otlp",
                "-Dotel.metrics.exporter=otlp",
                "-Dotel.logs.exporter=none"));
        if (normalized >= 1.0) {
            arguments.add("-Dotel.traces.sampler=parentbased_always_on");
        } else {
            arguments.add("-Dotel.traces.sampler=parentbased_traceidratio");
            arguments.add("-Dotel.traces.sampler.arg=" + formatSampleRate(normalized));
        }
        Path extension = getExtensionPath(agent);
        if (Files.isRegularFile(extension)) {
            arguments.add("-Dotel.javaagent.extensions=" + quote(extension));
        }
        return arguments;
    }

    private static String formatSampleRate(double rate) {
        return BigDecimal.valueOf(rate).stripTrailingZeros().toPlainString();
    }

    private static String quote(Path path) {
        String raw = path.toString();
        if (isShellSafePath(raw)) {
            return raw;
        }
        return "'" + raw.replace("'", "'\\''") + "'";
    }

    private static boolean isShellSafePath(String value) {
        if (value.isEmpty()) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean safe = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '/' || c == '.' || c == '_' || c == '-' || c == ':' || c == '@' || c == '+';
            if (!safe) {
                return false;
            }
        }
        return true;
    }
}
