package com.systool.util;

import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JVM 命令行与启动参数敏感信息脱敏工具。
 */
public final class SensitiveArgMasker {

    private static final String[] SENSITIVE_KEYWORDS = new String[]{
            "password", "passwd", "pwd", "secret", "token", "accesskey",
            "access_key", "secretkey", "secret_key", "apikey", "api_key",
            "credential", "privatekey", "private_key", "auth"
    };

    private static final Pattern KV_PATTERN = Pattern.compile(
            "((?:^|\\s)(?:-[Dd]|--)?[A-Za-z0-9_.-]*(?:password|passwd|pwd|secret|token|access_?key|secret_?key|api_?key|credential|private_?key)[A-Za-z0-9_.-]*\\s*=\\s*)(\"[^\"]*\"|'[^']*'|\\S+)",
            Pattern.CASE_INSENSITIVE);

    private SensitiveArgMasker() {
    }

    /**
     * 对整条命令行字符串进行敏感参数脱敏。
     */
    public static String maskCommandLine(String commandLine, boolean enabled) {
        if (commandLine == null || commandLine.isEmpty() || !enabled) {
            return commandLine == null ? "" : commandLine;
        }
        Matcher matcher = KV_PATTERN.matcher(commandLine);
        StringBuffer sb = new StringBuffer();
        while (matcher.find()) {
            String prefix = matcher.group(1);
            matcher.appendReplacement(sb, Matcher.quoteReplacement(prefix + "******"));
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 对单个参数或属性键值对脱敏。
     */
    public static String maskSingleArg(String arg, boolean enabled) {
        if (arg == null || arg.isEmpty() || !enabled) {
            return arg == null ? "" : arg;
        }
        int eqIdx = arg.indexOf('=');
        if (eqIdx > 0) {
            String key = arg.substring(0, eqIdx).toLowerCase(Locale.ROOT);
            if (containsSensitiveKeyword(key)) {
                return arg.substring(0, eqIdx + 1) + "******";
            }
        }
        return arg;
    }

    public static boolean containsSensitiveKeyword(String key) {
        if (key == null || key.isEmpty()) {
            return false;
        }
        String lower = key.toLowerCase(Locale.ROOT);
        for (int i = 0; i < SENSITIVE_KEYWORDS.length; i++) {
            if (lower.contains(SENSITIVE_KEYWORDS[i])) {
                return true;
            }
        }
        return false;
    }
}
