package com.systool.collector;

import com.systool.model.JavaProcessInfo;
import com.systool.util.OsDetector;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 六级无 PATH 依赖的 JDK 诊断工具自动定位器（jps/jstack/jstat/jcmd/jmap）。
 */
public class JdkToolLocator {

    /**
     * 工具定位结果（含命中的绝对路径、来源及缺失时的已扫描路径列表）。
     */
    public static final class ToolLocateResult {
        private final String toolName;
        private final String executablePath;
        private final String sourceNote;
        private final List<String> searchedDirs;

        public ToolLocateResult(
                String toolName,
                String executablePath,
                String sourceNote,
                List<String> searchedDirs) {
            this.toolName = toolName;
            this.executablePath = executablePath == null ? "" : executablePath;
            this.sourceNote = sourceNote == null ? "" : sourceNote;
            this.searchedDirs = searchedDirs == null
                    ? new ArrayList<String>()
                    : searchedDirs;
        }

        public boolean isFound() {
            return !executablePath.isEmpty();
        }

        public String getToolName() {
            return toolName;
        }

        public String getExecutablePath() {
            return executablePath;
        }

        public String getSourceNote() {
            return sourceNote;
        }

        public List<String> getSearchedDirs() {
            return searchedDirs;
        }
    }

    private static final class CandidateDir {
        private final File dir;
        private final String source;

        private CandidateDir(File dir, String source) {
            this.dir = dir;
            this.source = source;
        }
    }

    private final String explicitJdkHome;

    public JdkToolLocator(String explicitJdkHome) {
        this.explicitJdkHome = explicitJdkHome == null ? "" : explicitJdkHome.trim();
    }

    /**
     * 按六级优先级查找 JDK 工具：
     * 1) --jdk-home 显式指定
     * 2) 目标进程 java 可执行路径反推（优先匹配目标进程同版本 JDK）
     * 3) 当前运行 systool 的 JVM java.home 及其 ../bin
     * 4) 环境变量 JAVA_HOME/bin
     * 5) 系统 PATH
     * 6) Linux / macOS 常见 JDK 安装目录扫描
     */
    public ToolLocateResult locate(String toolName, JavaProcessInfo targetProc) {
        List<CandidateDir> candidates = buildCandidates(targetProc);
        List<String> searched = new ArrayList<String>();
        Set<String> seenPaths = new LinkedHashSet<String>();

        for (int i = 0; i < candidates.size(); i++) {
            CandidateDir c = candidates.get(i);
            String normDir = normalizePath(c.dir);
            if (!seenPaths.add(normDir)) {
                continue;
            }
            searched.add(normDir);
            File exe = new File(c.dir, toolName);
            if (exe.isFile() && exe.canExecute()) {
                return new ToolLocateResult(toolName, exe.getAbsolutePath(), c.source, searched);
            }
        }
        return new ToolLocateResult(toolName, "", "未在以下路径找到 " + toolName, searched);
    }

    public String describeToolchain(JavaProcessInfo targetProc) {
        String[] tools = new String[]{"jps", "jstack", "jstat", "jcmd", "jmap"};
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < tools.length; i++) {
            if (i > 0) {
                sb.append(" | ");
            }
            ToolLocateResult r = locate(tools[i], targetProc);
            sb.append(tools[i]).append(':');
            if (r.isFound()) {
                sb.append(r.getSourceNote());
            } else {
                sb.append("缺失");
            }
        }
        return sb.toString();
    }

    private List<CandidateDir> buildCandidates(JavaProcessInfo targetProc) {
        List<CandidateDir> list = new ArrayList<CandidateDir>();

        // 1. --jdk-home 显式指定
        if (!explicitJdkHome.isEmpty()) {
            addJdkRoot(list, new File(explicitJdkHome), "参数--jdk-home");
        }

        // 2. 目标进程自身 java 可执行路径反推
        if (targetProc != null && !targetProc.getExecutablePath().isEmpty()) {
            File exe = new File(targetProc.getExecutablePath());
            File binDir = exe.getParentFile();
            if (binDir != null) {
                list.add(new CandidateDir(binDir, "目标进程bin"));
                File home = binDir.getParentFile();
                if (home != null && "jre".equalsIgnoreCase(home.getName())) {
                    File outer = home.getParentFile();
                    if (outer != null) {
                        list.add(new CandidateDir(new File(outer, "bin"), "目标进程上级JDK"));
                    }
                }
            }
        }

        // 3. 当前运行 JVM java.home
        String javaHomeProp = System.getProperty("java.home");
        if (javaHomeProp != null && !javaHomeProp.trim().isEmpty()) {
            addJdkRoot(list, new File(javaHomeProp.trim()), "当前JVM");
        }

        // 4. 环境变量 JAVA_HOME
        String envJavaHome = System.getenv("JAVA_HOME");
        if (envJavaHome != null && !envJavaHome.trim().isEmpty()) {
            addJdkRoot(list, new File(envJavaHome.trim()), "JAVA_HOME");
        }

        // 5. 系统 PATH
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null && !pathEnv.trim().isEmpty()) {
            String[] dirs = pathEnv.split(File.pathSeparator);
            for (int i = 0; i < dirs.length; i++) {
                if (!dirs[i].trim().isEmpty()) {
                    list.add(new CandidateDir(new File(dirs[i].trim()), "PATH"));
                }
            }
        }

        // 6. 常见安装目录扫描
        scanCommonJdkDirs(list);
        return list;
    }

    private static void addJdkRoot(List<CandidateDir> list, File root, String label) {
        list.add(new CandidateDir(new File(root, "bin"), label));
        if ("jre".equalsIgnoreCase(root.getName()) && root.getParentFile() != null) {
            list.add(new CandidateDir(new File(root.getParentFile(), "bin"), label + "(上级JDK)"));
        }
        list.add(new CandidateDir(root, label));
    }

    private static void scanCommonJdkDirs(List<CandidateDir> list) {
        if (OsDetector.isLinux()) {
            scanSubDirs(list, "/usr/lib/jvm", "系统目录/usr/lib/jvm", false);
            scanSubDirs(list, "/usr/java", "系统目录/usr/java", false);
            scanSubDirs(list, "/opt", "系统目录/opt", true);
            scanSubDirs(list, "/usr/local", "系统目录/usr/local", true);
        } else if (OsDetector.isMacOs()) {
            File macJvms = new File("/Library/Java/JavaVirtualMachines");
            if (macJvms.isDirectory()) {
                File[] children = macJvms.listFiles();
                if (children != null) {
                    for (int i = 0; i < children.length; i++) {
                        list.add(new CandidateDir(
                                new File(children[i], "Contents/Home/bin"), "macOS系统JVM"));
                    }
                }
            }
            String home = System.getProperty("user.home", "");
            if (!home.isEmpty()) {
                scanSubDirs(list, home + "/.sdkman/candidates/java", "SDKMAN", false);
            }
        }
    }

    private static void scanSubDirs(List<CandidateDir> list, String basePath, String label, boolean jdkOnly) {
        File base = new File(basePath);
        if (!base.isDirectory()) {
            return;
        }
        File[] children = base.listFiles();
        if (children == null) {
            return;
        }
        for (int i = 0; i < children.length; i++) {
            File child = children[i];
            if (!child.isDirectory()) {
                continue;
            }
            String lower = child.getName().toLowerCase(Locale.ROOT);
            if (jdkOnly && !lower.contains("jdk") && !lower.contains("java")) {
                continue;
            }
            list.add(new CandidateDir(new File(child, "bin"), label));
        }
    }

    private static String normalizePath(File dir) {
        try {
            return dir.getCanonicalPath();
        } catch (IOException e) {
            return dir.getAbsolutePath();
        }
    }
}
