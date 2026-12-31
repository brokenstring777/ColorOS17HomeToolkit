package io.github.c17hometoolkit;

import java.util.List;

/** Pure-Java health summary and status severity mapping for the settings UI. */
public final class HealthSummaryPolicy {
    public static final int LEVEL_NEUTRAL = 0;
    public static final int LEVEL_OK = 1;
    public static final int LEVEL_WARN = 2;
    public static final int LEVEL_ERROR = 3;

    private HealthSummaryPolicy() {}

    public static int levelForStatus(String status) {
        if (InstallStatusPolicy.INSTALLED.equals(status)) return LEVEL_OK;
        if (InstallStatusPolicy.DEGRADED.equals(status) || InstallStatusPolicy.DEFERRED.equals(status)
                || InstallStatusPolicy.INACTIVE.equals(status)) {
            return LEVEL_WARN;
        }
        if (InstallStatusPolicy.FAILED.equals(status) || InstallStatusPolicy.ROLLED_BACK.equals(status)) {
            return LEVEL_ERROR;
        }
        return LEVEL_NEUTRAL;
    }

    /**
     * True while the UI should display a neutral checking/reconnecting transition instead of
     * flashing a stale offline warning on cold start. Disk-loaded snapshots start with alive=false
     * until hooked processes reply to the initial health ping.
     */
    public static boolean isWaitingForLiveCheck(boolean settled, boolean launcherReported,
                                                boolean launcherAlive, boolean systemReported,
                                                boolean systemAlive) {
        if (settled) return false;
        return !launcherReported || !launcherAlive || !systemReported || !systemAlive;
    }

    /** One-line summary for a hooked process such as launcher or system_server. */
    public static String summarizeProcess(String roleLabel, boolean reported, boolean alive,
                                          List<String> statuses) {
        if (!reported) {
            return roleLabel + "：未收到上报（检查 LSPosed 是否启用并勾选该作用域；框架侧需重启手机）";
        }
        int ok = 0;
        int bad = 0;
        int warn = 0;
        int total = 0;
        if (statuses != null) {
            for (String s : statuses) {
                total++;
                int level = levelForStatus(s);
                if (level == LEVEL_OK) ok++;
                else if (level == LEVEL_ERROR) bad++;
                else if (level == LEVEL_WARN) warn++;
            }
        }
        StringBuilder sb = new StringBuilder();
        sb.append(roleLabel).append("：");
        if (!alive) sb.append("上次上报进程已退出/未重连，");
        if (bad > 0) {
            sb.append(bad).append(" 组异常");
            if (warn > 0) sb.append("、").append(warn).append(" 组降级/未激活");
            sb.append("（共 ").append(total).append(" 组）");
        } else if (warn > 0) {
            sb.append(ok).append(" 组正常、").append(warn).append(" 组降级/门控未激活");
        } else {
            sb.append(total).append("/").append(total).append(" 组正常");
        }
        return sb.toString();
    }
}