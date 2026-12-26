package io.github.c17hometoolkit;

import java.util.List;

/**
 * Pure-Java policy for hook group install retries and runtime error tolerance.
 * No Android / Xposed dependencies so host-side unit tests can exercise it directly.
 */
public final class InstallStatusPolicy {
    public static final String NOT_STARTED = "NOT_STARTED";
    public static final String PENDING = "PENDING";
    public static final String INSTALLED = "INSTALLED";
    public static final String DEGRADED = "DEGRADED";
    public static final String DEFERRED = "DEFERRED";
    public static final String INACTIVE = "INACTIVE";
    public static final String FAILED = "FAILED";
    public static final String ROLLED_BACK = "ROLLED_BACK";

    /** Max install attempts per group per process (initial attempt + retries). */
    public static final int MAX_GROUP_ATTEMPTS = 4;
    /** Runtime hook-body errors tolerated before the legacy `failed` flag disables a hook. */
    public static final int RUNTIME_ERROR_TRIP_THRESHOLD = 10;

    private InstallStatusPolicy() {}

    /**
     * Settled groups are not retried on subsequent entry triggers:
     * INSTALLED/DEGRADED already have hooks bound; INACTIVE is an intentional non-target runtime.
     */
    public static boolean isSettled(String status) {
        return INSTALLED.equals(status) || DEGRADED.equals(status) || INACTIVE.equals(status);
    }

    public static boolean shouldAttempt(String currentStatus, int attemptsSoFar) {
        if (attemptsSoFar >= MAX_GROUP_ATTEMPTS) return false;
        if (currentStatus == null || currentStatus.isEmpty()) return true;
        return !isSettled(currentStatus);
    }

    /** True when a hook body has failed so often that we should permanently disable it. */
    public static boolean shouldTripFailure(int errorCount) {
        return errorCount >= RUNTIME_ERROR_TRIP_THRESHOLD;
    }

    /** Higher severity = worse health; used to compute overall status of a process. */
    public static int severityOf(String status) {
        if (FAILED.equals(status) || ROLLED_BACK.equals(status)) return 5;
        if (DEGRADED.equals(status)) return 4;
        if (DEFERRED.equals(status)) return 3;
        if (PENDING.equals(status) || NOT_STARTED.equals(status)) return 2;
        if (INSTALLED.equals(status) || INACTIVE.equals(status)) return 1;
        return 0;
    }

    public static String worstStatus(List<String> statuses) {
        String worst = null;
        int bestSeverity = -1;
        if (statuses != null) {
            for (String s : statuses) {
                int sev = severityOf(s);
                if (sev > bestSeverity) {
                    bestSeverity = sev;
                    worst = s;
                }
            }
        }
        return worst == null ? NOT_STARTED : worst;
    }

    public static String statusLabelZh(String status) {
        if (INSTALLED.equals(status)) return "正常";
        if (DEGRADED.equals(status)) return "部分降级";
        if (INACTIVE.equals(status)) return "未激活(门控)";
        if (DEFERRED.equals(status)) return "待条件重试";
        if (FAILED.equals(status)) return "安装失败";
        if (ROLLED_BACK.equals(status)) return "失败已回滚";
        if (PENDING.equals(status)) return "安装中";
        return "未开始";
    }

    /** Single-line bounded detail safe for LSPosed log and UI. */
    public static String sanitizeDetail(String text) {
        if (text == null) return "";
        String oneLine = text.replace('\r', ' ').replace('\n', ' ').trim();
        return oneLine.length() <= 240 ? oneLine : oneLine.substring(0, 240) + "...";
    }
}
