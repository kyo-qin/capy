package com.capy.ai;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;

/**
 * 中高危运维指令本地追加审计日志器（默认写入导出目录下的 capy-ops-audit.log）。
 */
public class OpsAuditLogger {

    public static final String AUDIT_FILE_NAME = "capy-ops-audit.log";

    public enum Outcome {
        APPROVED,
        DENIED,
        CANCELLED,
        POLICY_BLOCKED
    }

    /**
     * 审计日志专有记录 DTO。
     */
    public static final class OpsAuditEntry {
        private final long timestampMs;
        private final int sessionSeq;
        private final ToolRiskLevel riskLevel;
        private final String commandSummary;
        private final String reason;
        private final Outcome outcome;
        private final int exitCode;
        private final long durationMs;
        private final String note;

        public OpsAuditEntry(
                long timestampMs,
                int sessionSeq,
                ToolRiskLevel riskLevel,
                String commandSummary,
                String reason,
                Outcome outcome,
                int exitCode,
                long durationMs,
                String note) {
            this.timestampMs = timestampMs;
            this.sessionSeq = sessionSeq;
            this.riskLevel = riskLevel == null ? ToolRiskLevel.DENY : riskLevel;
            this.commandSummary = commandSummary == null ? "" : commandSummary;
            this.reason = reason == null ? "" : reason;
            this.outcome = outcome == null ? Outcome.POLICY_BLOCKED : outcome;
            this.exitCode = exitCode;
            this.durationMs = Math.max(0L, durationMs);
            this.note = note == null ? "" : note;
        }

        public long getTimestampMs() {
            return timestampMs;
        }

        public int getSessionSeq() {
            return sessionSeq;
        }

        public ToolRiskLevel getRiskLevel() {
            return riskLevel;
        }

        public String getCommandSummary() {
            return commandSummary;
        }

        public String getReason() {
            return reason;
        }

        public Outcome getOutcome() {
            return outcome;
        }

        public int getExitCode() {
            return exitCode;
        }

        public long getDurationMs() {
            return durationMs;
        }

        public String getNote() {
            return note;
        }
    }

    private final File auditFile;

    public OpsAuditLogger(String exportDir) {
        String dir = (exportDir == null || exportDir.trim().isEmpty()) ? "./reports" : exportDir.trim();
        this.auditFile = new File(dir, AUDIT_FILE_NAME);
    }

    public File getAuditFile() {
        return auditFile;
    }

    public synchronized void record(OpsAuditEntry entry) {
        if (entry == null) {
            return;
        }
        try {
            File parent = auditFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            String line = formatEntryLine(entry);
            BufferedWriter writer = new BufferedWriter(new OutputStreamWriter(
                    new FileOutputStream(auditFile, true), StandardCharsets.UTF_8));
            try {
                writer.write(line);
                writer.newLine();
                writer.flush();
            } finally {
                writer.close();
            }
        } catch (IOException ignored) {
            // 审计落盘异常静默降级，避免中断用户排查流程
        }
    }

    private static String formatEntryLine(OpsAuditEntry entry) {
        SimpleDateFormat fmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS");
        String ts = fmt.format(new Date(entry.getTimestampMs()));
        StringBuilder sb = new StringBuilder(160);
        sb.append(ts)
                .append(" | session=#").append(entry.getSessionSeq())
                .append(" | risk=").append(entry.getRiskLevel().name())
                .append(" | outcome=").append(entry.getOutcome().name())
                .append(" | exit=").append(entry.getExitCode())
                .append(" | cost=").append(entry.getDurationMs()).append("ms")
                .append(" | cmd=").append(sanitizeField(entry.getCommandSummary()))
                .append(" | reason=").append(sanitizeField(entry.getReason()));
        if (!entry.getNote().isEmpty()) {
            sb.append(" | note=").append(sanitizeField(entry.getNote()));
        }
        return sb.toString();
    }

    private static String sanitizeField(String value) {
        if (value == null || value.isEmpty()) {
            return "-";
        }
        return value.replace('\r', ' ').replace('\n', ' ').replace('|', '/').trim();
    }
}
