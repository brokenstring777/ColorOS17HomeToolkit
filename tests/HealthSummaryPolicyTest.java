package io.github.c17hometoolkit;

import java.util.Arrays;
import java.util.Collections;

public final class HealthSummaryPolicyTest {
    public static void main(String[] args) {
        check(HealthSummaryPolicy.levelForStatus(InstallStatusPolicy.INSTALLED) == HealthSummaryPolicy.LEVEL_OK, "ok level");
        check(HealthSummaryPolicy.levelForStatus(InstallStatusPolicy.ROLLED_BACK) == HealthSummaryPolicy.LEVEL_ERROR, "error level");
        check(HealthSummaryPolicy.levelForStatus(InstallStatusPolicy.INACTIVE) == HealthSummaryPolicy.LEVEL_WARN, "warn level");
        check(HealthSummaryPolicy.levelForStatus(null) == HealthSummaryPolicy.LEVEL_NEUTRAL, "null level");

        String missing = HealthSummaryPolicy.summarizeProcess("系统桌面", false, false, null);
        check(missing.contains("未收到上报"), "unreported hint mentions no report");
        String ok = HealthSummaryPolicy.summarizeProcess("系统桌面", true, true,
                Arrays.asList(InstallStatusPolicy.INSTALLED, InstallStatusPolicy.INSTALLED));
        check(ok.contains("2/2 组正常"), "all healthy summary: " + ok);
        String degraded = HealthSummaryPolicy.summarizeProcess("系统框架", true, true,
                Arrays.asList(InstallStatusPolicy.INSTALLED, InstallStatusPolicy.INACTIVE, InstallStatusPolicy.ROLLED_BACK));
        check(degraded.contains("1 组异常"), "failure count shown: " + degraded);
        String dead = HealthSummaryPolicy.summarizeProcess("系统桌面", true, false, Collections.emptyList());
        check(dead.contains("已退出"), "dead process warning shown");

        check(HealthSummaryPolicy.isWaitingForLiveCheck(false, false, false, false, false), "wait when nothing reported");
        check(HealthSummaryPolicy.isWaitingForLiveCheck(false, true, false, true, false), "wait when disk snapshot offline");
        check(HealthSummaryPolicy.isWaitingForLiveCheck(false, true, true, true, false), "wait when system still reconnecting");
        check(HealthSummaryPolicy.isWaitingForLiveCheck(false, true, true, false, false), "wait when system not yet reported");
        check(!HealthSummaryPolicy.isWaitingForLiveCheck(false, true, true, true, true), "no wait when both live");
        check(!HealthSummaryPolicy.isWaitingForLiveCheck(true, true, false, true, false), "no wait after settle timeout");
        check(!HealthSummaryPolicy.isWaitingForLiveCheck(true, false, false, false, false), "no wait after settle timeout with no report");
        System.out.println("HealthSummaryPolicyTest passed");
    }

    private static void check(boolean cond, String message) {
        if (!cond) throw new AssertionError(message);
    }
}