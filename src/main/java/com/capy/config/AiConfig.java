package com.capy.config;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * OpenAI Chat Completions 兼容接口配置（默认对接 DeepSeek 公网地址，支持自定义地址、密钥与模型）。
 */
public class AiConfig {

    public static final String DEFAULT_API_URL = "https://api.deepseek.com/v1/chat/completions";
    public static final String DEFAULT_MODEL = "deepseek-chat";
    public static final int DEFAULT_CONNECT_TIMEOUT_MS = 15000;
    public static final int DEFAULT_READ_TIMEOUT_MS = 180000;

    private final String apiUrl;
    private final String endpointUrl;
    private final String apiKey;
    private final String model;
    private final int connectTimeoutMs;
    private final int readTimeoutMs;

    public AiConfig(String apiUrl, String apiKey, String model) {
        this(apiUrl, apiKey, model, DEFAULT_CONNECT_TIMEOUT_MS, DEFAULT_READ_TIMEOUT_MS);
    }

    public AiConfig(
            String apiUrl,
            String apiKey,
            String model,
            int connectTimeoutMs,
            int readTimeoutMs) {
        String normalizedEndpoint = normalizeEndpointUrl(apiUrl);
        this.apiUrl = (apiUrl == null || apiUrl.trim().isEmpty()) ? DEFAULT_API_URL : apiUrl.trim();
        this.endpointUrl = normalizedEndpoint;
        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.model = (model == null || model.trim().isEmpty()) ? DEFAULT_MODEL : model.trim();
        this.connectTimeoutMs = connectTimeoutMs > 0 ? connectTimeoutMs : DEFAULT_CONNECT_TIMEOUT_MS;
        this.readTimeoutMs = readTimeoutMs > 0 ? readTimeoutMs : DEFAULT_READ_TIMEOUT_MS;
    }

    /**
     * 按优先级解析 AI 配置：命令行参数 > JVM 系统属性 > 环境变量 > 本地 .env.local > 默认值。
     */
    public static AiConfig resolve(String cliUrl, String cliKey, String cliModel) {
        Map<String, String> dotEnv = loadLocalEnvFile();
        String url = firstNonEmpty(
                cliUrl,
                System.getProperty("capy.ai.url"),
                System.getenv("CAPY_AI_URL"),
                System.getProperty("systool.ai.url"),
                System.getenv("SYSTOOL_AI_URL"),
                System.getenv("OPENAI_BASE_URL"),
                dotEnv.get("CAPY_AI_URL"),
                dotEnv.get("SYSTOOL_AI_URL"),
                dotEnv.get("OPENAI_BASE_URL"),
                DEFAULT_API_URL);
        String key = firstNonEmpty(
                cliKey,
                System.getProperty("capy.ai.key"),
                System.getenv("CAPY_AI_KEY"),
                System.getProperty("systool.ai.key"),
                System.getenv("SYSTOOL_AI_KEY"),
                System.getenv("OPENAI_API_KEY"),
                dotEnv.get("CAPY_AI_KEY"),
                dotEnv.get("SYSTOOL_AI_KEY"),
                dotEnv.get("OPENAI_API_KEY"),
                "");
        String model = firstNonEmpty(
                cliModel,
                System.getProperty("capy.ai.model"),
                System.getenv("CAPY_AI_MODEL"),
                System.getProperty("systool.ai.model"),
                System.getenv("SYSTOOL_AI_MODEL"),
                dotEnv.get("CAPY_AI_MODEL"),
                dotEnv.get("SYSTOOL_AI_MODEL"),
                DEFAULT_MODEL);
        return new AiConfig(url, key, model);
    }

    /**
     * 兜底自动读取当前工作目录或 capy.jar 同级/上级目录的 .env.local（即使直接 java -jar 启动也能加载 AI 参数）。
     */
    private static Map<String, String> loadLocalEnvFile() {
        List<Path> candidates = new ArrayList<Path>();
        candidates.add(Paths.get(".env.local").toAbsolutePath().normalize());
        try {
            Path codeLocation = Paths.get(AiConfig.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path baseDir = Files.isDirectory(codeLocation) ? codeLocation : codeLocation.getParent();
            if (baseDir != null) {
                candidates.add(baseDir.resolve(".env.local").normalize());
                if (baseDir.getParent() != null) {
                    candidates.add(baseDir.getParent().resolve(".env.local").normalize());
                }
            }
        } catch (URISyntaxException | SecurityException | IllegalArgumentException ignored) {
        }
        for (Path candidate : candidates) {
            if (candidate != null && Files.isRegularFile(candidate)) {
                return parseEnvFile(candidate);
            }
        }
        return Collections.emptyMap();
    }

    static Map<String, String> parseEnvFile(Path file) {
        Map<String, String> values = new LinkedHashMap<String, String>();
        try {
            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
            for (String raw : lines) {
                String line = raw.trim();
                if (line.isEmpty() || line.startsWith("#")) {
                    continue;
                }
                if (line.startsWith("export ")) {
                    line = line.substring(7).trim();
                }
                int eq = line.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String k = line.substring(0, eq).trim();
                String v = line.substring(eq + 1).trim();
                if (v.length() >= 2 && ((v.startsWith("\"") && v.endsWith("\""))
                        || (v.startsWith("'") && v.endsWith("'")))) {
                    v = v.substring(1, v.length() - 1);
                }
                if (!k.isEmpty() && !v.isEmpty()) {
                    values.put(k, v);
                }
            }
        } catch (IOException ignored) {
        }
        return values;
    }

    /**
     * 规范化 OpenAI Chat Completions 接口地址：
     * 兼容基础域名（如 https://api.deepseek.com）、带 /v1 后缀、以及完整的 /v1/chat/completions。
     */
    public static String normalizeEndpointUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) {
            return DEFAULT_API_URL;
        }
        String trimmed = rawUrl.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.isEmpty()) {
            return DEFAULT_API_URL;
        }
        if (trimmed.endsWith("/chat/completions")) {
            return trimmed;
        }
        if (trimmed.endsWith("/v1")) {
            return trimmed + "/chat/completions";
        }
        return trimmed + "/v1/chat/completions";
    }

    private static String firstNonEmpty(String... candidates) {
        if (candidates == null) {
            return "";
        }
        for (int i = 0; i < candidates.length; i++) {
            String candidate = candidates[i];
            if (candidate != null && !candidate.trim().isEmpty()) {
                return candidate.trim();
            }
        }
        return "";
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public String getEndpointUrl() {
        return endpointUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public String getModel() {
        return model;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public boolean isConfigured() {
        return !apiKey.isEmpty() && !endpointUrl.isEmpty();
    }

    /**
     * 返回脱敏后的 API Key，仅保留首尾少量字符用于界面展示确认。
     */
    public String getMaskedApiKey() {
        if (apiKey.isEmpty()) {
            return "(未配置)";
        }
        if (apiKey.length() <= 8) {
            return "******";
        }
        return apiKey.substring(0, 4) + "..." + apiKey.substring(apiKey.length() - 4);
    }
}
