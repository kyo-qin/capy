package com.capy.report;

import org.benf.cfr.reader.api.CfrDriver;
import org.benf.cfr.reader.api.ClassFileSource;
import org.benf.cfr.reader.api.OutputSinkFactory;
import org.benf.cfr.reader.api.SinkReturns;
import org.benf.cfr.reader.bytecode.analysis.parse.utils.Pair;

import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

/**
 * 业务字节码自动定位与 CFR 内存反编译服务：
 * 支持指定构建产物的 JAR、类目录和 Spring Boot Fat JAR（BOOT-INF/classes 与嵌套 BOOT-INF/lib）
 * 及普通目录/JAR，零侵入提取热点业务类的可读 Java 源码供 AI 深度诊断。
 */
final class OtlpBusinessCodeResolver {

    static final int DEFAULT_MAX_CLASSES = 6;
    private static final int MAX_CHARS_PER_CLASS = 3400;
    private static final int MAX_TOTAL_CODE_CHARS = 15000;
    private static final int MAX_NESTED_JAR_BYTES = 64 * 1024 * 1024;
    private static final long SCAN_BUDGET_NANOS = 8_000_000_000L;
    private static final long RESOLVE_BUDGET_NANOS = 15_000_000_000L;
    private static final long SINGLE_DECOMPILE_TIMEOUT_MS = 4000L;

    /**
     * 从包名提取业务关键字时忽略的通用顶级段，避免误把所有含 com/org 的三方包当成业务模块。
     */
    private static final Set<String> GENERIC_PKG_SEGMENTS = new LinkedHashSet<String>(Arrays.asList(
            "com", "org", "cn", "net", "io", "gov", "edu", "top", "app", "java", "javax", "jakarta",
            "service", "controller", "dao", "mapper", "impl", "util", "utils", "model", "entity",
            "dto", "vo", "config", "common", "core", "api", "web", "biz", "boot", "starter", "client", "server"));

    private static final Pattern BINARY_CLASS_NAME = Pattern.compile(
            "\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*(?:\\.\\p{javaJavaIdentifierStart}\\p{javaJavaIdentifierPart}*)*");

    private static final Pattern PROXY_SUFFIX_PATTERN = Pattern.compile(
            "(\\$\\$EnhancerBySpringCGLIB\\$\\$.*|\\$\\$FastClassBySpringCGLIB\\$\\$.*"
                    + "|\\$\\$SpringCGLIB\\$\\$.*|\\$HibernateProxy\\$.*|\\$\\$_jvst.*|\\$ByteBuddy\\$.*)");

    /**
     * 明显属于监控 Agent 或 Capy 自身的 JAR，自动发现时跳过。
     */
    private static final String[] IGNORED_AGENT_JARS = {
            "opentelemetry-javaagent", "capy-request-stack", "capy.jar",
            "tingyun-agent", "skywalking-agent", "pinpoint-bootstrap", "arthas-", "dd-java-agent"
    };

    /**
     * 明显属于通用第三方框架的嵌套 LIB，扫描 BOOT-INF/lib 时跳过以大幅提速。
     */
    private static final String[] SKIPPED_NESTED_LIB_PREFIXES = {
            "spring-", "tomcat-", "netty-", "jackson-", "mysql-connector", "postgresql-",
            "ojdbc", "mariadb-", "druid-", "hikaricp-", "slf4j-", "logback-", "log4j-",
            "guava-", "commons-", "httpclient", "httpcore", "okhttp", "okio", "hutool-",
            "fastjson", "gson-", "protobuf-", "grpc-", "lettuce-", "jedis-", "redisson-",
            "mybatis-", "hibernate-", "jakarta.", "javax.", "lombok-", "junit-", "mockito-",
            "bytebuddy-", "asm-", "cglib-", "javassist-", "caffeine-", "ehcache-",
            "zookeeper-", "curator-", "kafka-", "amqp-", "rabbit-", "rocketmq-", "dubbo-",
            "nacos-", "apollo-", "sentinel-", "seata-", "micrometer-", "opentelemetry-",
            "brave-", "zipkin-", "swagger-", "springfox-", "springdoc-", "validation-api",
            "bcpkix-", "bcprov-", "poi-", "snakeyaml-", "antlr", "jansi-", "lanterna-", "cfr-",
            "aws-", "aliyun-", "elasticsearch-", "lucene-", "reactor-", "rxjava", "aspectj",
            "kotlin-", "scala-", "groovy-", "quartz-", "shiro-", "freemarker-", "thymeleaf-",
            "velocity-", "xmlbeans-", "xerces", "xalan", "pdfbox-", "itext", "jjwt-", "jooq-"
    };

    /**
     * 待反编译的热点业务类目标（专有 DTO）。
     */
    static final class HotCodeTarget {
        final String className;
        final List<String> methods;
        final List<Integer> lineNumbers;
        final List<String> contexts;
        final long weightNanos;

        HotCodeTarget(
                String className,
                List<String> methods,
                List<Integer> lineNumbers,
                List<String> contexts,
                long weightNanos) {
            this.className = className == null ? "" : className;
            this.methods = methods == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(methods));
            this.lineNumbers = lineNumbers == null ? Collections.<Integer>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Integer>(lineNumbers));
            this.contexts = contexts == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(contexts));
            this.weightNanos = weightNanos;
        }
    }

    /**
     * 单个业务类的反编译结果（专有 DTO）。
     */
    static final class DecompiledSnippet {
        final String className;
        final String sourceLocation;
        final List<String> hotMethods;
        final List<Integer> hotLines;
        final String code;
        final boolean truncated;

        DecompiledSnippet(
                String className,
                String sourceLocation,
                List<String> hotMethods,
                List<Integer> hotLines,
                String code,
                boolean truncated) {
            this.className = className == null ? "" : className;
            this.sourceLocation = sourceLocation == null ? "" : sourceLocation;
            this.hotMethods = hotMethods == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(hotMethods));
            this.hotLines = hotLines == null ? Collections.<Integer>emptyList()
                    : Collections.unmodifiableList(new ArrayList<Integer>(hotLines));
            this.code = code == null ? "" : code;
            this.truncated = truncated;
        }
    }

    /**
     * 业务代码定位与反编译汇总结果（专有 DTO）。
     */
    static final class CodeResolveResult {
        final List<String> scannedSources;
        final List<DecompiledSnippet> snippets;
        final List<String> missingClasses;
        final String statusNote;

        CodeResolveResult(
                List<String> scannedSources,
                List<DecompiledSnippet> snippets,
                List<String> missingClasses,
                String statusNote) {
            this.scannedSources = scannedSources == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(scannedSources));
            this.snippets = snippets == null ? Collections.<DecompiledSnippet>emptyList()
                    : Collections.unmodifiableList(new ArrayList<DecompiledSnippet>(snippets));
            this.missingClasses = missingClasses == null ? Collections.<String>emptyList()
                    : Collections.unmodifiableList(new ArrayList<String>(missingClasses));
            this.statusNote = statusNote == null ? "" : statusNote;
        }

        boolean hasCode() {
            return !snippets.isEmpty();
        }
    }

    /**
     * 内存加载后的类字节码包（主类 + 相关内部类），供 CFR 直接读取。
     */
    private static final class LoadedClassBundle {
        final String mainInternalPath;
        final String sourceLocation;
        final Map<String, byte[]> classBytesByPath;

        LoadedClassBundle(String mainInternalPath, String sourceLocation, Map<String, byte[]> classBytesByPath) {
            this.mainInternalPath = mainInternalPath;
            this.sourceLocation = sourceLocation;
            this.classBytesByPath = classBytesByPath;
        }
    }

    /**
     * 单个待查找目标类的内部描述符（批量单遍扫描使用）。
     */
    private static final class LookupRequest {
        final HotCodeTarget target;
        final String primaryClass;
        final String fallbackClass;
        final String primaryEntry;
        final String primaryInnerPrefix;
        final String fallbackEntry;
        final String fallbackInnerPrefix;
        LoadedClassBundle foundBundle;
        String resolvedClassName;
        boolean ambiguous;

        LookupRequest(HotCodeTarget target, String primaryClass, String fallbackClass) {
            this.target = target;
            this.primaryClass = primaryClass;
            this.fallbackClass = fallbackClass;
            String pBase = primaryClass.replace('.', '/');
            this.primaryEntry = pBase + ".class";
            this.primaryInnerPrefix = pBase + "$";
            if (!fallbackClass.equals(primaryClass)) {
                String fBase = fallbackClass.replace('.', '/');
                this.fallbackEntry = fBase + ".class";
                this.fallbackInnerPrefix = fBase + "$";
            } else {
                this.fallbackEntry = null;
                this.fallbackInnerPrefix = null;
            }
        }

        boolean isResolved() {
            return foundBundle != null && !ambiguous;
        }

        LookupRequest copy() {
            return new LookupRequest(target, primaryClass, fallbackClass);
        }

        void merge(LookupRequest match) {
            if (match.ambiguous) {
                ambiguous = true;
            } else if (match.foundBundle != null) {
                if (foundBundle == null) {
                    foundBundle = match.foundBundle;
                    resolvedClassName = match.resolvedClassName;
                } else if (!sameBytecode(foundBundle, match.foundBundle)) {
                    ambiguous = true;
                }
            }
        }
    }

    private OtlpBusinessCodeResolver() {
    }

    static CodeResolveResult resolve(List<HotCodeTarget> targets, List<String> configuredCodePaths) {
        return resolve(targets, Collections.<String>emptyList(), configuredCodePaths, null, () -> false);
    }

    static CodeResolveResult resolve(
            List<HotCodeTarget> targets,
            List<String> appPackages,
            List<String> configuredCodePaths,
            Consumer<String> progressCallback,
            BooleanSupplier cancelled) {
        if (targets == null || targets.isEmpty()) {
            return new CodeResolveResult(
                    Collections.<String>emptyList(),
                    Collections.<DecompiledSnippet>emptyList(),
                    Collections.<String>emptyList(),
                    "本次压测未命中可反编译的业务类热点帧。");
        }

        // 去重构建批量查找清单：若显式指定了业务包，严格只反编译业务包内的类
        List<LookupRequest> requests = new ArrayList<LookupRequest>();
        Set<String> seenPrimary = new LinkedHashSet<String>();
        for (HotCodeTarget target : targets) {
            String normalizedClass = normalizeClassName(target.className);
            String topLevelClass = toTopLevelClassName(normalizedClass);
            if (!BINARY_CLASS_NAME.matcher(normalizedClass).matches()) {
                continue;
            }
            if (!matchesAppPackages(topLevelClass, appPackages) && !matchesAppPackages(normalizedClass, appPackages)) {
                continue;
            }
            String dedupKey = normalizedClass.equals(topLevelClass) ? topLevelClass : normalizedClass;
            if (seenPrimary.add(dedupKey)) {
                requests.add(new LookupRequest(target, topLevelClass, normalizedClass));
            }
        }
        if (requests.isEmpty()) {
            return new CodeResolveResult(
                    Collections.<String>emptyList(),
                    Collections.<DecompiledSnippet>emptyList(),
                    Collections.<String>emptyList(),
                    "本次压测未命中指定业务包下的热点类（可在 TUI 按 p 调整业务包前缀）。");
        }

        long resolveDeadline = System.nanoTime() + RESOLVE_BUDGET_NANOS;
        notifyProgress(progressCallback, "[2/4] 正在定位被测应用 JAR / 类路径…");
        List<Path> sources = configuredCodeSources(configuredCodePaths);
        List<String> sourceNames = new ArrayList<String>(sources.size());
        for (Path p : sources) {
            sourceNames.add(p.toAbsolutePath().toString());
        }
        if (sources.isEmpty()) {
            List<String> missing = new ArrayList<String>(requests.size());
            for (LookupRequest req : requests) {
                missing.add(req.target.className);
            }
            return new CodeResolveResult(
                    sourceNames,
                    Collections.<DecompiledSnippet>emptyList(),
                    missing,
                    "未找到指定的构建产物。可在 TUI 按 c 或通过 --code-path 指定本次压测部署的 JAR 或类目录。");
        }

        // 提取业务模块关键词与允许的包前缀（用于优先仅扫业务子模块 JAR + 非业务包秒级早退）
        Set<String> businessKeywords = extractBusinessKeywords(requests, appPackages);

        // 单遍扫描所有代码源，避免对 Fat JAR 反复解压
        long scanDeadline = Math.min(resolveDeadline, System.nanoTime() + SCAN_BUDGET_NANOS);
        notifyProgress(progressCallback, "[2/4] 正在扫描 " + sources.size() + " 个代码来源，定位 " + requests.size() + " 个业务类…");
        boolean scanTimedOut;
        try {
            scanTimedOut = batchLocateBundles(
                    requests, sources, businessKeywords, scanDeadline, progressCallback, cancelled);
        } catch (IOException e) {
            return new CodeResolveResult(sourceNames, Collections.emptyList(), Collections.emptyList(), e.getMessage());
        }

        List<DecompiledSnippet> snippets = new ArrayList<DecompiledSnippet>();
        List<String> missing = new ArrayList<String>();
        Set<String> decompiledClasses = new LinkedHashSet<String>();
        int remainingChars = MAX_TOTAL_CODE_CHARS;
        int resolvedCount = 0;
        for (LookupRequest req : requests) {
            if (req.isResolved()) {
                resolvedCount++;
            }
        }

        int currentIdx = 0;
        List<String> ambiguous = new ArrayList<String>();
        for (LookupRequest req : requests) {
            if (cancelled.getAsBoolean()) {
                break;
            }
            if (req.ambiguous) {
                ambiguous.add(req.target.className);
            }
            if (scanTimedOut || remainingChars < 400 || System.nanoTime() > resolveDeadline) {
                missing.add(req.target.className);
                continue;
            }
            if (!req.isResolved()) {
                missing.add(req.target.className);
                continue;
            }
            if (!decompiledClasses.add(req.resolvedClassName)) {
                continue;
            }
            currentIdx++;
            String simpleName = req.resolvedClassName.contains(".")
                    ? req.resolvedClassName.substring(req.resolvedClassName.lastIndexOf('.') + 1)
                    : req.resolvedClassName;
            notifyProgress(progressCallback, "[2/4] 正在反编译业务类 (" + currentIdx + "/" + resolvedCount + ")：" + simpleName + "…");
            String rawJava = decompileWithTimeout(req.foundBundle, SINGLE_DECOMPILE_TIMEOUT_MS);
            if (rawJava == null || rawJava.trim().isEmpty()) {
                missing.add(req.target.className);
                continue;
            }
            int budget = Math.min(MAX_CHARS_PER_CLASS, remainingChars);
            TrimmedCode trimmed = trimDecompiledSource(rawJava, req.target.methods, budget);
            snippets.add(new DecompiledSnippet(
                    req.resolvedClassName,
                    req.foundBundle.sourceLocation,
                    req.target.methods,
                    req.target.lineNumbers,
                    trimmed.code,
                    trimmed.truncated));
            remainingChars -= trimmed.code.length();
        }

        String note;
        if (snippets.isEmpty()) {
            note = scanTimedOut ? "扫描未能在读取限制内完成，请指定更精确的构建产物。"
                    : "指定的构建产物未提供可用的热点业务类。";
        } else {
            note = "已从 " + sources.size() + " 个指定来源反编译 " + snippets.size() + " 个热点业务类"
                    + (missing.isEmpty() ? "。" : "（另有 " + missing.size() + " 个类未定位或超时跳过）。");
        }
        if (!ambiguous.isEmpty()) {
            note += " 同名类存在不同字节码，已跳过：" + String.join("、", ambiguous) + "。";
        }
        return new CodeResolveResult(sourceNames, snippets, missing, note);
    }

    private static void notifyProgress(Consumer<String> callback, String message) {
        if (callback != null && message != null) {
            try {
                callback.accept(message);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 剥离 Spring CGLIB / Hibernate / ByteBuddy 等运行时动态代理类名后缀，还原真实业务类名。
     */
    static String normalizeClassName(String rawClassName) {
        if (rawClassName == null) {
            return "";
        }
        String trimmed = rawClassName.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        Matcher m = PROXY_SUFFIX_PATTERN.matcher(trimmed);
        if (m.find()) {
            trimmed = trimmed.substring(0, m.start());
        }
        return trimmed;
    }

    /**
     * 将内部类名（如 com.a.Foo$Bar）还原为其顶层宿主类（com.a.Foo），便于一次性完整反编译宿主类及所有内部类。
     */
    static String toTopLevelClassName(String className) {
        if (className == null || className.isEmpty()) {
            return "";
        }
        int dollar = className.indexOf('$');
        return dollar > 0 ? className.substring(0, dollar) : className;
    }

    private static List<Path> configuredCodeSources(List<String> paths) {
        Set<Path> result = new LinkedHashSet<Path>();
        if (paths != null) {
            for (String path : paths) {
                addPathSpec(result, path);
            }
        }
        return new ArrayList<Path>(result);
    }

    private static boolean sameBytecode(LoadedClassBundle first, LoadedClassBundle second) {
        if (!first.classBytesByPath.keySet().equals(second.classBytesByPath.keySet())) {
            return false;
        }
        for (Map.Entry<String, byte[]> entry : first.classBytesByPath.entrySet()) {
            if (!Arrays.equals(entry.getValue(), second.classBytesByPath.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    private static void addPathSpec(Set<Path> out, String rawSpec) {
        if (rawSpec == null) {
            return;
        }
        String spec = stripQuotes(rawSpec.trim());
        if (spec.isEmpty()) {
            return;
        }
        // 处理如 "*.jar" 或 "/opt/app/*.jar" 或 "lib/*" 通配符
        if (spec.contains("*")) {
            int lastSep = Math.max(spec.lastIndexOf('/'), spec.lastIndexOf('\\'));
            String dirPart = lastSep >= 0 ? spec.substring(0, lastSep) : "";
            String globPart = lastSep >= 0 ? spec.substring(lastSep + 1) : spec;
            Path dir = resolvePath(dirPart.isEmpty() ? "." : dirPart);
            if (dir != null && Files.isDirectory(dir)) {
                try (DirectoryStream<Path> stream = Files.newDirectoryStream(dir, globPart)) {
                    for (Path entry : stream) {
                        addSingleValidSource(out, entry);
                    }
                } catch (IOException ignored) {
                }
            }
            return;
        }
        Path resolved = resolvePath(spec);
        addSingleValidSource(out, resolved);
    }

    private static void addSingleValidSource(Set<Path> out, Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        Path normalized = path.toAbsolutePath().normalize();
        String fileName = normalized.getFileName() == null ? "" : normalized.getFileName().toString().toLowerCase(Locale.ROOT);
        if (Files.isRegularFile(normalized)) {
            if (!(fileName.endsWith(".jar") || fileName.endsWith(".war"))) {
                return;
            }
            if (isIgnoredAgentJar(fileName)) {
                return;
            }
            out.add(normalized);
        } else if (Files.isDirectory(normalized)) {
            out.add(normalized);
        }
    }

    private static Path resolvePath(String spec) {
        try {
            return Paths.get(spec).toAbsolutePath().normalize();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static boolean isIgnoredAgentJar(String lowerFileName) {
        for (String ignored : IGNORED_AGENT_JARS) {
            if (lowerFileName.contains(ignored)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSkippedNestedLib(String lowerFileName) {
        for (String prefix : SKIPPED_NESTED_LIB_PREFIXES) {
            if (lowerFileName.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean matchesAppPackages(String className, List<String> appPackages) {
        if (appPackages == null || appPackages.isEmpty()) {
            return true;
        }
        for (String raw : appPackages) {
            if (raw == null) {
                continue;
            }
            String pkg = raw.trim();
            while (pkg.endsWith(".")) {
                pkg = pkg.substring(0, pkg.length() - 1).trim();
            }
            if (!pkg.isEmpty() && className.startsWith(pkg + ".")) {
                return true;
            }
        }
        return false;
    }

    /**
     * 从业务包前缀与热点业务类名提取公司/项目/模块关键词，用于优先识别 BOOT-INF/lib 中的业务子模块 JAR。
     */
    private static Set<String> extractBusinessKeywords(List<LookupRequest> requests, List<String> appPackages) {
        Set<String> keywords = new LinkedHashSet<String>();
        if (appPackages != null) {
            for (String pkg : appPackages) {
                addPackageKeywords(pkg, keywords);
            }
        }
        for (LookupRequest req : requests) {
            int lastDot = req.primaryClass.lastIndexOf('.');
            if (lastDot > 0) {
                addPackageKeywords(req.primaryClass.substring(0, lastDot), keywords);
            }
        }
        return keywords;
    }

    private static void addPackageKeywords(String pkg, Set<String> out) {
        if (pkg == null || pkg.trim().isEmpty()) {
            return;
        }
        for (String seg : pkg.toLowerCase(Locale.ROOT).split("[.\\-_]+")) {
            if (seg.length() >= 3 && !GENERIC_PKG_SEGMENTS.contains(seg)) {
                out.add(seg);
            }
        }
    }

    /**
     * 提取允许扫描的内部包目录前缀（如 com/ifsp/），嵌套 JAR 扫描时若前若干类全不在该前缀下则立即早退跳过。
     */
    private static boolean matchesBusinessJarName(
            String lowerJarName,
            Set<String> businessKeywords,
            Set<String> hostArchiveKeywords) {
        for (String kw : businessKeywords) {
            if (lowerJarName.contains(kw)) {
                return true;
            }
        }
        for (String kw : hostArchiveKeywords) {
            if (lowerJarName.contains(kw)) {
                return true;
            }
        }
        return false;
    }

    private static Set<String> extractHostArchiveKeywords(String archiveName) {
        Set<String> out = new LinkedHashSet<String>();
        if (archiveName == null || archiveName.isEmpty()) {
            return out;
        }
        String base = archiveName.toLowerCase(Locale.ROOT);
        if (base.endsWith(".jar") || base.endsWith(".war")) {
            base = base.substring(0, base.length() - 4);
        }
        String[] parts = base.split("[-_\\.]+");
        for (int i = 0; i < Math.min(parts.length, 3); i++) {
            String seg = parts[i];
            if (seg.length() >= 3 && !Character.isDigit(seg.charAt(0)) && !GENERIC_PKG_SEGMENTS.contains(seg)) {
                out.add(seg);
            }
        }
        return out;
    }

    private static boolean batchLocateBundles(
            List<LookupRequest> requests,
            List<Path> sources,
            Set<String> businessKeywords,
            long deadline,
            Consumer<String> progressCallback,
            BooleanSupplier cancelled) throws IOException {
        for (Path source : sources) {
            if (cancelled.getAsBoolean() || System.nanoTime() > deadline) {
                return true;
            }
            List<LookupRequest> matches = new ArrayList<LookupRequest>(requests.size());
            for (LookupRequest request : requests) {
                matches.add(request.copy());
            }
            if (Files.isDirectory(source)) {
                for (LookupRequest match : matches) {
                    LoadedClassBundle bundle = findDirectClassInDirectory(source, match.primaryEntry);
                    match.resolvedClassName = match.primaryClass;
                    if (bundle == null && match.fallbackEntry != null) {
                        bundle = findDirectClassInDirectory(source, match.fallbackEntry);
                        match.resolvedClassName = match.fallbackClass;
                    }
                    match.foundBundle = bundle;
                }
            } else if (locateInArchiveBatch(source, matches, businessKeywords, deadline, progressCallback, cancelled)) {
                return true;
            }
            for (int i = 0; i < requests.size(); i++) {
                requests.get(i).merge(matches.get(i));
            }
        }
        return cancelled.getAsBoolean() || System.nanoTime() > deadline;
    }

    private static boolean allResolved(List<LookupRequest> requests) {
        for (LookupRequest req : requests) {
            if (!req.isResolved()) {
                return false;
            }
        }
        return true;
    }

    private static LoadedClassBundle findDirectClassInDirectory(Path rootDir, String mainEntry) {
        String[] roots = {"", "BOOT-INF/classes/", "WEB-INF/classes/"};
        for (String sub : roots) {
            Path classFile = sub.isEmpty() ? rootDir.resolve(mainEntry) : rootDir.resolve(sub + mainEntry);
            if (Files.isRegularFile(classFile)) {
                try {
                    Map<String, byte[]> bytesMap = new LinkedHashMap<String, byte[]>();
                    bytesMap.put(mainEntry, Files.readAllBytes(classFile));
                    Path parent = classFile.getParent();
                    String simpleBase = classFile.getFileName().toString();
                    String simpleInnerPrefix = simpleBase.substring(0, simpleBase.length() - 6) + "$";
                    if (parent != null && Files.isDirectory(parent)) {
                        try (DirectoryStream<Path> ds = Files.newDirectoryStream(parent, simpleInnerPrefix + "*.class")) {
                            for (Path innerFile : ds) {
                                if (Files.isRegularFile(innerFile)) {
                                    String innerName = innerFile.getFileName().toString();
                                    String relDir = mainEntry.contains("/")
                                            ? mainEntry.substring(0, mainEntry.lastIndexOf('/') + 1) : "";
                                    bytesMap.put(relDir + innerName, Files.readAllBytes(innerFile));
                                }
                            }
                        }
                    }
                    return new LoadedClassBundle(mainEntry, classFile.toAbsolutePath().toString(), bytesMap);
                } catch (IOException ignored) {
                }
            }
        }
        return null;
    }

    private static boolean locateInArchiveBatch(
            Path archivePath,
            List<LookupRequest> requests,
            Set<String> businessKeywords,
            long scanDeadlineNanos,
            Consumer<String> progressCallback,
            BooleanSupplier cancelled) throws IOException {
        String archiveName = archivePath.getFileName() == null ? archivePath.toString() : archivePath.getFileName().toString();
        Set<String> hostKeywords = extractHostArchiveKeywords(archiveName);
        try (ZipFile zip = new ZipFile(archivePath.toFile())) {
            // 1. O(1) 直接匹配普通 JAR / Spring Boot BOOT-INF/classes / WAR WEB-INF/classes
            String[] prefixes = {"", "BOOT-INF/classes/", "WEB-INF/classes/"};
            List<LookupRequest> directHits = new ArrayList<LookupRequest>();
            Map<LookupRequest, String> hitPrefixMap = new HashMap<LookupRequest, String>();
            Map<LookupRequest, String> hitInnerPrefixMap = new HashMap<LookupRequest, String>();
            for (LookupRequest req : requests) {
                if (req.isResolved()) {
                    continue;
                }
                boolean matched = false;
                for (String prefix : prefixes) {
                    ZipEntry entry = zip.getEntry(prefix + req.primaryEntry);
                    if (entry != null && !entry.isDirectory()) {
                        Map<String, byte[]> bytesMap = new LinkedHashMap<String, byte[]>();
                        bytesMap.put(req.primaryEntry, readZipEntryBytes(zip, entry));
                        req.foundBundle = new LoadedClassBundle(
                                req.primaryEntry, archiveName + "!/" + prefix + req.primaryEntry, bytesMap);
                        req.resolvedClassName = req.primaryClass;
                        directHits.add(req);
                        hitPrefixMap.put(req, prefix);
                        hitInnerPrefixMap.put(req, prefix + req.primaryInnerPrefix);
                        matched = true;
                        break;
                    }
                }
                if (!matched && req.fallbackEntry != null) {
                    for (String prefix : prefixes) {
                        ZipEntry entry = zip.getEntry(prefix + req.fallbackEntry);
                        if (entry != null && !entry.isDirectory()) {
                            Map<String, byte[]> bytesMap = new LinkedHashMap<String, byte[]>();
                            bytesMap.put(req.fallbackEntry, readZipEntryBytes(zip, entry));
                            req.foundBundle = new LoadedClassBundle(
                                    req.fallbackEntry, archiveName + "!/" + prefix + req.fallbackEntry, bytesMap);
                            req.resolvedClassName = req.fallbackClass;
                            directHits.add(req);
                            hitPrefixMap.put(req, prefix);
                            hitInnerPrefixMap.put(req, prefix + req.fallbackInnerPrefix);
                            break;
                        }
                    }
                }
            }

            // 单遍遍历 ZipFile 条目：补齐直接命中类的内部类 + 将嵌套 JAR 分为「业务模块优先」与「兜底」两档
            List<ZipEntry> priorityNestedJars = new ArrayList<ZipEntry>();
            List<ZipEntry> fallbackNestedJars = new ArrayList<ZipEntry>();
            boolean needNested = !allResolved(requests);
            if (!directHits.isEmpty() || needNested) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                while (all.hasMoreElements()) {
                    if (cancelled.getAsBoolean() || System.nanoTime() > scanDeadlineNanos) {
                        return true;
                    }
                    ZipEntry candidate = all.nextElement();
                    if (candidate.isDirectory()) {
                        continue;
                    }
                    String name = candidate.getName();
                    if (!directHits.isEmpty() && name.endsWith(".class")) {
                        for (LookupRequest hit : directHits) {
                            String fullInnerPrefix = hitInnerPrefixMap.get(hit);
                            if (name.startsWith(fullInnerPrefix)) {
                                String pref = hitPrefixMap.get(hit);
                                hit.foundBundle.classBytesByPath.put(
                                        name.substring(pref.length()), readZipEntryBytes(zip, candidate));
                            }
                        }
                    }
                    if (needNested && name.endsWith(".jar")
                            && (name.startsWith("BOOT-INF/lib/") || name.startsWith("WEB-INF/lib/"))) {
                        String nestedJarName = name.substring(name.lastIndexOf('/') + 1);
                        String lowerNested = nestedJarName.toLowerCase(Locale.ROOT);
                        if (!isSkippedNestedLib(lowerNested) && !isIgnoredAgentJar(lowerNested)) {
                            if (candidate.getSize() > MAX_NESTED_JAR_BYTES) {
                                return true;
                            }
                            if (matchesBusinessJarName(lowerNested, businessKeywords, hostKeywords)) {
                                priorityNestedJars.add(candidate);
                            } else {
                                fallbackNestedJars.add(candidate);
                            }
                        }
                    }
                }
            }

            if (needNested) {
                priorityNestedJars.addAll(fallbackNestedJars);
                if (!priorityNestedJars.isEmpty()) {
                    notifyProgress(progressCallback, "[2/4] 正在核对 " + archiveName + " 的嵌套 JAR…");
                }
                List<LookupRequest> nestedTargets = new ArrayList<LookupRequest>();
                for (LookupRequest request : requests) {
                    if (!request.isResolved()) {
                        nestedTargets.add(request);
                    }
                }
                for (ZipEntry nestedEntry : priorityNestedJars) {
                    if (cancelled.getAsBoolean() || System.nanoTime() > scanDeadlineNanos) {
                        return true;
                    }
                    List<LookupRequest> matches = new ArrayList<LookupRequest>(nestedTargets.size());
                    for (LookupRequest request : nestedTargets) {
                        matches.add(request.copy());
                    }
                    boolean finished = locateInNestedJarStreamBatch(zip.getInputStream(nestedEntry),
                            archiveName + "!/" + nestedEntry.getName(), matches, scanDeadlineNanos, cancelled);
                    if (!finished) {
                        return true;
                    }
                    for (int i = 0; i < nestedTargets.size(); i++) {
                        nestedTargets.get(i).merge(matches.get(i));
                    }
                }
            }
        } catch (IOException e) {
            throw new IOException("无法核对构建产物：" + archiveName, e);
        }
        return false;
    }

    private static boolean locateInNestedJarStreamBatch(
            InputStream jarStream,
            String nestedLabel,
            List<LookupRequest> requests,
            long deadline,
            BooleanSupplier cancelled) throws IOException {
        Map<LookupRequest, Map<String, byte[]>> primaryMatches = null;
        Map<LookupRequest, Map<String, byte[]>> fallbackMatches = null;
        try (ZipInputStream zis = new ZipInputStream(jarStream)) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (cancelled.getAsBoolean() || System.nanoTime() > deadline) {
                    return false;
                }
                if (entry.isDirectory()) {
                    continue;
                }
                String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                byte[] cachedBytes = null;
                for (LookupRequest req : requests) {
                    if (req.isResolved()) {
                        continue;
                    }
                    if (name.equals(req.primaryEntry) || name.startsWith(req.primaryInnerPrefix)) {
                        if (cachedBytes == null) {
                            cachedBytes = readStreamBytes(zis);
                        }
                        if (primaryMatches == null) {
                            primaryMatches = new HashMap<LookupRequest, Map<String, byte[]>>();
                        }
                        Map<String, byte[]> map = primaryMatches.get(req);
                        if (map == null) {
                            map = new LinkedHashMap<String, byte[]>();
                            primaryMatches.put(req, map);
                        }
                        map.put(name, cachedBytes);
                    }
                    if (req.fallbackEntry != null
                            && (name.equals(req.fallbackEntry) || name.startsWith(req.fallbackInnerPrefix))) {
                        if (cachedBytes == null) {
                            cachedBytes = readStreamBytes(zis);
                        }
                        if (fallbackMatches == null) {
                            fallbackMatches = new HashMap<LookupRequest, Map<String, byte[]>>();
                        }
                        Map<String, byte[]> map = fallbackMatches.get(req);
                        if (map == null) {
                            map = new LinkedHashMap<String, byte[]>();
                            fallbackMatches.put(req, map);
                        }
                        map.put(name, cachedBytes);
                    }
                }
            }
        }
        if (primaryMatches != null) {
            for (Map.Entry<LookupRequest, Map<String, byte[]>> e : primaryMatches.entrySet()) {
                LookupRequest req = e.getKey();
                if (!req.isResolved() && e.getValue().containsKey(req.primaryEntry)) {
                    req.foundBundle = new LoadedClassBundle(
                            req.primaryEntry, nestedLabel + "!/" + req.primaryEntry, e.getValue());
                    req.resolvedClassName = req.primaryClass;
                }
            }
        }
        if (fallbackMatches != null) {
            for (Map.Entry<LookupRequest, Map<String, byte[]>> e : fallbackMatches.entrySet()) {
                LookupRequest req = e.getKey();
                if (!req.isResolved() && req.fallbackEntry != null && e.getValue().containsKey(req.fallbackEntry)) {
                    req.foundBundle = new LoadedClassBundle(
                            req.fallbackEntry, nestedLabel + "!/" + req.fallbackEntry, e.getValue());
                    req.resolvedClassName = req.fallbackClass;
                }
            }
        }
        return true;
    }

    /**
     * 带单类超时保护的 CFR 反编译（防止超大类或特殊字节码阻塞整个压测分析流程）。
     */
    private static String decompileWithTimeout(final LoadedClassBundle bundle, long timeoutMs) {
        ExecutorService single = Executors.newSingleThreadExecutor(task -> {
            Thread t = new Thread(task, "capy-cfr-decompile");
            t.setDaemon(true);
            return t;
        });
        try {
            Future<String> future = single.submit(new Callable<String>() {
                @Override
                public String call() {
                    return decompileWithCfr(bundle);
                }
            });
            return future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            return "";
        } finally {
            single.shutdownNow();
        }
    }

    private static byte[] readZipEntryBytes(ZipFile zip, ZipEntry entry) throws IOException {
        try (InputStream in = zip.getInputStream(entry)) {
            return readStreamBytes(in);
        }
    }

    private static byte[] readStreamBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(4096);
        byte[] buf = new byte[4096];
        int n;
        while ((n = in.read(buf)) >= 0) {
            if (n > 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    /**
     * 使用 CFR 0.152 将内存中的 .class 字节码反编译为干净的 Java 源码。
     */
    static String decompileWithCfr(final LoadedClassBundle bundle) {
        final StringBuilder result = new StringBuilder();
        Map<String, String> options = new HashMap<String, String>();
        options.put("comments", "false");
        options.put("showversion", "false");
        options.put("silent", "true");
        options.put("hideutf", "false");
        options.put("decodelambdas", "true");
        options.put("sugarenums", "true");

        ClassFileSource source = new ClassFileSource() {
            @Override
            public void informAnalysisRelativePathDetail(String usePath, String classFilePath) {
            }

            @Override
            public Collection<String> addJar(String jarPath) {
                return Collections.emptyList();
            }

            @Override
            public String getPossiblyRenamedPath(String path) {
                return path;
            }

            @Override
            public Pair<byte[], String> getClassFileContent(String path) throws IOException {
                if (path != null) {
                    byte[] data = bundle.classBytesByPath.get(path);
                    if (data != null) {
                        return Pair.make(data, path);
                    }
                    String normalized = path.startsWith("/") ? path.substring(1) : path;
                    data = bundle.classBytesByPath.get(normalized);
                    if (data != null) {
                        return Pair.make(data, normalized);
                    }
                }
                throw new FileNotFoundException(path);
            }
        };

        OutputSinkFactory sinkFactory = new OutputSinkFactory() {
            @Override
            public List<SinkClass> getSupportedSinks(SinkType sinkType, Collection<SinkClass> available) {
                if (sinkType == SinkType.JAVA && available.contains(SinkClass.DECOMPILED)) {
                    return Collections.singletonList(SinkClass.DECOMPILED);
                }
                return Collections.singletonList(SinkClass.STRING);
            }

            @Override
            @SuppressWarnings("unchecked")
            public <T> Sink<T> getSink(SinkType sinkType, SinkClass sinkClass) {
                if (sinkType == SinkType.JAVA && sinkClass == SinkClass.DECOMPILED) {
                    return (Sink<T>) new Sink<SinkReturns.Decompiled>() {
                        @Override
                        public void write(SinkReturns.Decompiled decompiled) {
                            if (decompiled != null && decompiled.getJava() != null) {
                                result.append(decompiled.getJava());
                            }
                        }
                    };
                }
                if (sinkType == SinkType.JAVA && sinkClass == SinkClass.STRING) {
                    return (Sink<T>) new Sink<String>() {
                        @Override
                        public void write(String s) {
                            if (s != null) {
                                result.append(s);
                            }
                        }
                    };
                }
                return new Sink<T>() {
                    @Override
                    public void write(T ignored) {
                    }
                };
            }
        };

        try {
            CfrDriver driver = new CfrDriver.Builder()
                    .withOverrideClassFileSource(source)
                    .withOutputSink(sinkFactory)
                    .withOptions(options)
                    .build();
            driver.analyse(Collections.singletonList(bundle.mainInternalPath));
            return result.toString().trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static final class TrimmedCode {
        final String code;
        final boolean truncated;

        TrimmedCode(String code, boolean truncated) {
            this.code = code;
            this.truncated = truncated;
        }
    }

    /**
     * 对反编译出的源码做轻量清洗与热点方法聚焦裁剪：
     * 1. 折叠超长 import 列表避免浪费 Token；
     * 2. 类源码较短时全量保留；超长时保留类声明/字段并精准提取命中热点方法体。
     */
    static TrimmedCode trimDecompiledSource(String rawJava, List<String> hotMethods, int maxChars) {
        String cleaned = compactImports(rawJava);
        if (cleaned.length() <= maxChars) {
            return new TrimmedCode(cleaned, false);
        }

        String[] lines = cleaned.split("\n", -1);
        StringBuilder out = new StringBuilder(maxChars + 256);

        // 保留类头部（package + 类声明 + 字段定义，最多到第一个方法声明之前或前 35 行）
        int classStart = findClassHeaderEnd(lines);
        int headerLines = Math.min(classStart, 35);
        for (int i = 0; i < headerLines; i++) {
            out.append(lines[i]).append('\n');
        }

        // 优先提取命中热点方法的代码块
        boolean extractedHot = false;
        if (hotMethods != null && !hotMethods.isEmpty()) {
            Set<Integer> emittedStarts = new LinkedHashSet<Integer>();
            for (String method : hotMethods) {
                if (method == null || method.trim().isEmpty()) {
                    continue;
                }
                String cleanMethod = method.trim();
                if (cleanMethod.startsWith("lambda$")) {
                    // lambda$methodName$0 → 还原宿主方法名
                    String[] parts = cleanMethod.split("\\$");
                    if (parts.length >= 2 && !parts[1].isEmpty()) {
                        cleanMethod = parts[1];
                    }
                }
                int[] range = findMethodLineRange(lines, headerLines, cleanMethod);
                if (range != null && emittedStarts.add(range[0])) {
                    StringBuilder methodBuf = new StringBuilder();
                    methodBuf.append("\n    // === 压测热点方法: ").append(cleanMethod).append(" ===\n");
                    for (int ln = range[0]; ln <= range[1] && ln < lines.length; ln++) {
                        methodBuf.append(lines[ln]).append('\n');
                    }
                    if (out.length() + methodBuf.length() <= maxChars) {
                        out.append(methodBuf);
                        extractedHot = true;
                    } else if (out.length() < maxChars - 200) {
                        int allow = maxChars - out.length() - 40;
                        out.append(methodBuf.substring(0, Math.min(allow, methodBuf.length())))
                                .append("\n    // ...（方法体过长已截断）\n");
                        extractedHot = true;
                        break;
                    }
                }
            }
        }

        if (!extractedHot) {
            // 找不到精确方法签名时，按预算保留前段源码
            String prefix = cleaned.substring(0, Math.min(maxChars - 32, cleaned.length()));
            int lastNewline = prefix.lastIndexOf('\n');
            if (lastNewline > maxChars / 2) {
                prefix = prefix.substring(0, lastNewline);
            }
            return new TrimmedCode(prefix + "\n// ...（完整类源码较长，已按预算截断）", true);
        }

        out.append("}\n// ...（已聚焦保留类字段与压测热点方法，省略其余无关方法）");
        return new TrimmedCode(out.toString().trim(), true);
    }

    private static String compactImports(String rawJava) {
        String normalized = rawJava.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);
        List<String> imports = new ArrayList<String>();
        StringBuilder body = new StringBuilder(normalized.length());
        String pkgLine = "";
        for (String line : lines) {
            String trimmed = line.trim();
            if (trimmed.startsWith("package ") && pkgLine.isEmpty()) {
                pkgLine = line;
            } else if (trimmed.startsWith("import ")) {
                imports.add(trimmed);
            } else {
                body.append(line).append('\n');
            }
        }
        StringBuilder out = new StringBuilder(normalized.length());
        if (!pkgLine.isEmpty()) {
            out.append(pkgLine).append('\n');
        }
        if (imports.size() <= 10) {
            for (String imp : imports) {
                out.append(imp).append('\n');
            }
        } else {
            out.append("// 省略 ").append(imports.size()).append(" 行 import 声明\n");
        }
        out.append(body.toString().trim());
        return out.toString();
    }

    private static int findClassHeaderEnd(String[] lines) {
        boolean seenClass = false;
        for (int i = 0; i < lines.length; i++) {
            String t = lines[i].trim();
            if (!seenClass && (t.contains(" class ") || t.contains(" interface ") || t.contains(" enum ")
                    || t.startsWith("class ") || t.startsWith("public class ") || t.startsWith("final class "))) {
                seenClass = true;
                continue;
            }
            if (seenClass && t.contains("(") && (t.endsWith("{") || t.contains(") throws ") || t.endsWith(")"))) {
                // 回退保留方法上的注解行
                int start = i;
                while (start > 0 && lines[start - 1].trim().startsWith("@")) {
                    start--;
                }
                return start;
            }
        }
        return Math.min(lines.length, 30);
    }

    private static int[] findMethodLineRange(String[] lines, int searchFrom, String methodName) {
        Pattern sigPattern = Pattern.compile("\\b" + Pattern.quote(methodName) + "\\s*\\(");
        for (int i = Math.max(0, searchFrom); i < lines.length; i++) {
            String line = lines[i];
            String trimmed = line.trim();
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("return ")
                    || trimmed.startsWith("if ") || trimmed.startsWith("for ") || trimmed.startsWith("while ")) {
                continue;
            }
            // 方法声明通常带访问修饰符、返回类型，且不以分号结尾（或紧跟 throws / {）
            if (!sigPattern.matcher(line).find()) {
                continue;
            }
            if (trimmed.endsWith(";") || trimmed.contains("." + methodName + "(")) {
                continue;
            }
            int start = i;
            while (start > searchFrom && lines[start - 1].trim().startsWith("@")) {
                start--;
            }
            int depth = 0;
            boolean opened = false;
            for (int j = i; j < lines.length; j++) {
                String cur = lines[j];
                boolean inStr = false;
                for (int k = 0; k < cur.length(); k++) {
                    char ch = cur.charAt(k);
                    if (ch == '"' && (k == 0 || cur.charAt(k - 1) != '\\')) {
                        inStr = !inStr;
                    } else if (!inStr) {
                        if (ch == '{') {
                            depth++;
                            opened = true;
                        } else if (ch == '}') {
                            depth--;
                        }
                    }
                }
                if (opened && depth <= 0) {
                    return new int[]{start, j};
                }
            }
            return new int[]{start, Math.min(lines.length - 1, start + 80)};
        }
        return null;
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2
                && ((value.startsWith("'") && value.endsWith("'"))
                || (value.startsWith("\"") && value.endsWith("\"")))) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    /**
     * 将反编译结果格式化为喂给大模型的 Markdown 源码上下文片段。
     */
    static CodeResolveResult appendAiContext(StringBuilder context, CodeResolveResult result, int budget) {
        if (result == null) {
            return null;
        }
        StringBuilder codeSection = new StringBuilder();
        List<DecompiledSnippet> sent = new ArrayList<DecompiledSnippet>();
        for (DecompiledSnippet snippet : result.snippets) {
            String methodNames = String.join(", ", snippet.hotMethods);
            String lines = snippet.hotLines.toString();
            String heading = "### " + OtlpReportExporter.shortAiField(snippet.className, 180)
                    + (methodNames.isEmpty() ? "" : "（热点方法: " + OtlpReportExporter.shortAiField(methodNames, 140) + "）")
                    + "\n- 压测栈行号: " + OtlpReportExporter.shortAiField(lines, 120) + "\n";
            String block = heading + "```java\n" + snippet.code + "\n```\n\n";
            if (codeSection.length() + block.length() <= budget - 620) {
                sent.add(snippet);
                codeSection.append(block);
            }
        }
        String note = OtlpReportExporter.shortAiField(result.statusNote, 460);
        if (sent.size() != result.snippets.size()) {
            note += " 模型上下文包含其中 " + sent.size() + " 个完整片段。";
        }
        if (!sent.isEmpty()) {
            context.append("## 热点业务代码反编译源码\n").append("- ").append(note).append('\n')
                    .append(codeSection);
        }
        return new CodeResolveResult(result.scannedSources, sent, result.missingClasses, note);
    }
}
