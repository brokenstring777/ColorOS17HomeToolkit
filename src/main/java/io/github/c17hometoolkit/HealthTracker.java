package io.github.c17hometoolkit;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Per-process health aggregator. Collects install group results, symbol table metadata and
 * runtime error counts, then reports them asynchronously to HealthProvider in the module app.
 * A static Binder token is passed on each report so HealthProvider can use linkToDeath
 * instead of periodic wakeups to know when this hooked process dies.
 */
final class HealthTracker {
    static final String ACTION_HEALTH_PING = "io.github.c17hometoolkit.action.HEALTH_PING";
    private static final String MODULE_PACKAGE = "io.github.c17hometoolkit";
    private static final IBinderHolder ALIVE_HOLDER = new IBinderHolder();
    private static final AtomicInteger SEQ = new AtomicInteger();
    private static final AtomicBoolean REPORT_SCHEDULED = new AtomicBoolean();
    private static final ExecutorService REPORT_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "C17HealthReport");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean PING_RECEIVER_REGISTERED = new AtomicBoolean();
    private static final android.net.Uri MODULE_SETTINGS_URI =
            android.net.Uri.parse("content://io.github.c17hometoolkit.settings");
    private static volatile long lastProviderPushFailLogMs = 0L;
    private static volatile boolean providerPushOkLogged = false;

    private static final Map<String, GroupRecord> GROUPS = new ConcurrentHashMap<>();
    private static final Map<String, AtomicInteger> RUNTIME_ERRORS = new ConcurrentHashMap<>();
    private static final Map<String, String> LAST_RUNTIME_ERROR = new ConcurrentHashMap<>();

    private static volatile Context appContext;
    private static volatile String role = "unknown";
    private static volatile String processName = "";
    private static volatile String launcherVersionName = "?";
    private static volatile long launcherVersionCode = 0L;
    private static volatile String symbolLabel = "unknown";
    private static volatile boolean symbolKnown = false;
    private static volatile boolean symbolComplete = false;
    private static volatile int symbolNonEmpty = 0;
    private static volatile int symbolTotal = 0;
    private static volatile String symbolShapeSummary = "";
    private static volatile int symbolShapeFailed = 0;
    private static volatile long symbolShapeMs = -1L;
    private static volatile String symbolShapeFailedKeys = "";
    private static volatile String symbolResolveSummary = "";
    private static volatile String symbolSourceCounts = "";
    private static volatile boolean breakerTripped = false;
    private static volatile long lastReportFailureLogMs = 0L;

    private static final class IBinderHolder {
        final android.os.IBinder binder = new Binder();
    }

    private static final class GroupRecord {
        final String id;
        final String label;
        final String status;
        final int hooks;
        final int attempts;
        final String detail;
        final long updatedAt;
        final int seq;

        GroupRecord(String id, String label, String status, int hooks, int attempts, String detail, int seq) {
            this.id = id;
            this.label = label;
            this.status = status;
            this.hooks = hooks;
            this.attempts = attempts;
            this.detail = detail == null ? "" : detail;
            this.updatedAt = System.currentTimeMillis();
            this.seq = seq;
        }
    }

    private HealthTracker() {}

    static void attachContext(Context context, String roleName) {
        if (context != null) {
            Context app = context.getApplicationContext();
            appContext = app != null ? app : context;
        }
        if (roleName != null) role = roleName;
        if ("system_server".equals(role)) {
            processName = "system_server";
        } else if (processName.isEmpty() || processName.startsWith("pid-")) {
            String p = resolveProcessName();
            if (p != null && !p.startsWith("pid-")) processName = p;
            else if (processName.isEmpty()) processName = p != null ? p : ("pid-" + Process.myPid());
        }
        if (appContext != null) {
            registerPingReceiver(appContext);
            reportAsync();
        }
    }

    /** Responds to explicit on-demand pings from SettingsActivity; zero idle background wakeups. */
    private static void registerPingReceiver(Context ctx) {
        if (!PING_RECEIVER_REGISTERED.compareAndSet(false, true)) return;
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    if (intent == null || !ACTION_HEALTH_PING.equals(intent.getAction())) return;
                    if (Build.VERSION.SDK_INT >= 34) {
                        String fromPkg = getSentFromPackage();
                        int fromUid = getSentFromUid();
                        if (fromUid != Process.SYSTEM_UID && fromUid != 0 && fromUid != 2000
                                && !MODULE_PACKAGE.equals(fromPkg)) {
                            return;
                        }
                    }
                    reportAsync();
                }
            };
            IntentFilter filter = new IntentFilter(ACTION_HEALTH_PING);
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
            } else {
                ctx.registerReceiver(receiver, filter);
            }
        } catch (Throwable ignored) {
            PING_RECEIVER_REGISTERED.set(false);
        }
    }

    private static boolean tryPushViaResolver(android.content.ContentResolver cr, Bundle extras) {
        Bundle res = cr.call(MODULE_SETTINGS_URI, "health_report", null, extras);
        return res != null && res.getBoolean("ok", false);
    }

    private static void sendReportNow() {
        Context appCtx = appContext;
        if (appCtx == null) return;
        String json = toJsonObject().toString();
        android.content.Intent intent = new android.content.Intent(HealthReportReceiver.ACTION_REPORT);
        intent.setComponent(new android.content.ComponentName(
                "io.github.c17hometoolkit", "io.github.c17hometoolkit.HealthReportReceiver"));
        // Deliver explicit health reports even when the module package is in stopped state
        // (e.g. after adb install -r or before SettingsActivity is launched).
        intent.addFlags(android.content.Intent.FLAG_INCLUDE_STOPPED_PACKAGES
                | android.content.Intent.FLAG_RECEIVER_FOREGROUND);
        intent.putExtra("processName", processName);
        intent.putExtra("json", json);
        Bundle aliveExtras = new Bundle();
        aliveExtras.putBinder("alive", ALIVE_HOLDER.binder);
        intent.putExtras(aliveExtras);
        if (Build.VERSION.SDK_INT >= 34) {
            Bundle opts = android.app.BroadcastOptions.makeBasic()
                    .setShareIdentityEnabled(true).toBundle();
            appCtx.sendBroadcast(intent, null, opts);
        } else {
            appCtx.sendBroadcast(intent);
        }

        // Direct synchronous Binder IPC via SettingsProvider on this REPORT_EXECUTOR background thread:
        // executes inside module provider even when module process is FRZ (cached freeze), bypassing
        // BroadcastConsumerDeferApply queue. Package context of module itself supplies matching opPackage.
        Bundle reportExtras = new Bundle();
        reportExtras.putString("processName", processName);
        reportExtras.putString("json", json);
        reportExtras.putBinder("alive", ALIVE_HOLDER.binder);
        Throwable appErr = null;
        Throwable pkgErr = null;
        String okMode = "";
        boolean okPush = false;
        for (int attempt = 0; attempt < 2 && !okPush; attempt++) {
            if (attempt == 1) {
                try { Thread.sleep(900L); } catch (InterruptedException ignored) { }
            }
            if (Process.myUid() == Process.SYSTEM_UID) {
                try {
                    if (tryPushViaResolver(appCtx.getContentResolver(), reportExtras)) {
                        okPush = true;
                        okMode = "system_direct";
                    }
                } catch (Throwable t) {
                    appErr = t;
                }
                break;
            }
            // Primary: genuine launcher context (opPackageName=com.android.launcher matches callingUid).
            try {
                if (tryPushViaResolver(appCtx.getContentResolver(), reportExtras)) {
                    okPush = true;
                    okMode = "appctx";
                }
            } catch (Throwable t) {
                appErr = t;
            }
            if (okPush) break;
            // Secondary fallback: package context of module itself.
            try {
                Context selfPkgCtx = appCtx.createPackageContext(MODULE_PACKAGE, 0);
                if (tryPushViaResolver(selfPkgCtx.getContentResolver(), reportExtras)) {
                    okPush = true;
                    okMode = "pkgctx_flags0";
                }
            } catch (Throwable t) {
                pkgErr = t;
            }
        }
        if (okPush) {
            if (!providerPushOkLogged && HookSettings.logsEnabled()) {
                providerPushOkLogged = true;
                android.util.Log.i("C17M1", "HEALTH_PROVIDER_PUSH_OK mode=" + okMode);
            }
        } else {
            Throwable firstErr = appErr != null ? appErr : pkgErr;
            long now = System.currentTimeMillis();
            if (firstErr != null && now - lastProviderPushFailLogMs > 20_000L) {
                lastProviderPushFailLogMs = now;
                String ea = appErr != null ? (appErr.getClass().getSimpleName() + ": " + appErr.getMessage()) : "null";
                String ep = pkgErr != null ? (pkgErr.getClass().getSimpleName() + ": " + pkgErr.getMessage()) : "null";
                android.util.Log.w("C17M1", "HEALTH_PROVIDER_CALL_ERR appErr=[" + ea + "] pkgErr=[" + ep + "]");
            }
        }
    }

    static void recordSymbolShape(String summary, int failedCount, long elapsedMs, String failedKeys) {
        symbolShapeSummary = summary != null ? summary : "";
        symbolShapeFailed = failedCount;
        symbolShapeMs = elapsedMs;
        symbolShapeFailedKeys = failedKeys != null ? failedKeys : "";
    }

    static void recordSymbolResolution(String sourceSummary, String sourceCounts) {
        symbolResolveSummary = sourceSummary != null ? sourceSummary : "";
        symbolSourceCounts = sourceCounts != null ? sourceCounts : "";
    }

    static void recordBreakerState(boolean tripped) {
        breakerTripped = tripped;
    }

    static void configureLauncher(Context app, long versionCode, String versionName, LauncherSymbols symbols) {
        attachContext(app, "launcher");
        launcherVersionCode = versionCode;
        if (versionName != null) launcherVersionName = versionName;
        if (symbols != null) {
            // Provenance is exact only when the table's own versionCode equals the running launcher versionCode.
            boolean exact = symbols.versionCode == versionCode;
            symbolLabel = exact ? symbols.versionLabel + " (已验证)"
                    : symbols.versionLabel + " 先验表(未验证)";
            symbolKnown = exact;
            symbolComplete = symbols.isComplete();
            countSymbolStrings(symbols);
        }
    }

    static void configureSystemServer(Context context) {
        attachContext(context, "system_server");
        updateLauncherPackageInfo(context);
    }

    static void updateLauncherPackageInfo(Context context) {
        if (context == null) return;
        try {
            PackageInfo pi = context.getPackageManager().getPackageInfo("com.android.launcher", 0);
            launcherVersionName = pi.versionName == null ? "?" : pi.versionName;
            launcherVersionCode = pi.getLongVersionCode();
        } catch (Throwable ignored) {
            // Launcher package info may not be ready yet; keep previous values.
        }
    }

    private static void countSymbolStrings(LauncherSymbols symbols) {
        int total = 0;
        int nonEmpty = 0;
        try {
            for (Field f : LauncherSymbols.class.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType() != String.class
                        || "versionLabel".equals(f.getName())) continue;
                total++;
                Object v = f.get(symbols);
                if (v instanceof String && !((String) v).isEmpty()) nonEmpty++;
            }
        } catch (Throwable ignored) {
        }
        symbolTotal = total;
        symbolNonEmpty = nonEmpty;
    }

    private static String resolveProcessName() {
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object value = at.getDeclaredMethod("currentProcessName").invoke(null);
            if (value != null && !value.toString().isEmpty()) return value.toString();
        } catch (Throwable ignored) {
        }
        return "pid-" + Process.myPid();
    }

    static String statusOf(String groupId) {
        GroupRecord r = GROUPS.get(groupId);
        return r == null ? InstallStatusPolicy.NOT_STARTED : r.status;
    }

    static int attemptsOf(String groupId) {
        GroupRecord r = GROUPS.get(groupId);
        return r == null ? 0 : r.attempts;
    }

    static void recordGroup(String groupId, String label, String status, int hooks, int attempts,
                            String detail, boolean report) {
        GROUPS.compute(groupId, (k, old) -> new GroupRecord(
                k, label, status, hooks, attempts, detail, old == null ? SEQ.getAndIncrement() : old.seq));
        if (report) reportAsync();
    }

    static void noteRuntimeError(String groupId, int errorCount, boolean tripped, Throwable error) {
        RUNTIME_ERRORS.computeIfAbsent(groupId, k -> new AtomicInteger()).set(errorCount);
        if (error != null) {
            LAST_RUNTIME_ERROR.put(groupId, InstallStatusPolicy.sanitizeDetail(String.valueOf(error)));
        }
        if (tripped) {
            GroupRecord old = GROUPS.get(groupId);
            if (old != null) {
                String label = old.label;
                recordGroup(groupId, label, InstallStatusPolicy.DEGRADED, old.hooks, old.attempts,
                        "运行期异常熔断(累计" + errorCount + "次): "
                                + (LAST_RUNTIME_ERROR.get(groupId) != null ? LAST_RUNTIME_ERROR.get(groupId) : ""), true);
                return;
            }
        }
        reportAsync();
    }

    static boolean hasUnsettledGroups() {
        for (GroupRecord r : GROUPS.values()) {
            if (!InstallStatusPolicy.isSettled(r.status)) return true;
        }
        return false;
    }

    static JSONObject toJsonObject() {
        try {
            JSONObject root = new JSONObject();
            root.put("role", role);
            root.put("processName", processName.isEmpty() ? ("pid-" + Process.myPid()) : processName);
            root.put("pid", Process.myPid());
            root.put("reportedAt", System.currentTimeMillis());

            JSONObject env = new JSONObject();
            env.put("launcherVersionName", launcherVersionName);
            env.put("launcherVersionCode", launcherVersionCode);
            env.put("symbolLabel", symbolLabel);
            env.put("symbolKnown", symbolKnown);
            env.put("symbolComplete", symbolComplete);
            env.put("symbolNonEmpty", symbolNonEmpty);
            env.put("symbolTotal", symbolTotal);
            env.put("symbolShapeSummary", symbolShapeSummary);
            env.put("symbolShapeFailed", symbolShapeFailed);
            env.put("symbolShapeMs", symbolShapeMs);
            env.put("symbolShapeFailedKeys", symbolShapeFailedKeys);
            env.put("symbolResolveSummary", symbolResolveSummary);
            env.put("symbolSourceCounts", symbolSourceCounts);
            if ("launcher".equals(role)) {
                env.put("breakerTripped", breakerTripped);
            }
            root.put("env", env);

            List<GroupRecord> sorted = new ArrayList<>(GROUPS.values());
            sorted.sort(Comparator.comparingInt(r -> r.seq));
            JSONArray arr = new JSONArray();
            for (GroupRecord r : sorted) {
                JSONObject item = new JSONObject();
                item.put("id", r.id);
                item.put("label", r.label);
                item.put("status", r.status);
                item.put("hooks", r.hooks);
                item.put("attempts", r.attempts);
                item.put("detail", r.detail);
                item.put("updatedAt", r.updatedAt);
                AtomicInteger rc = RUNTIME_ERRORS.get(r.id);
                item.put("runtimeErrors", rc == null ? 0 : rc.get());
                arr.put(item);
            }
            root.put("groups", arr);
            return root;
        } catch (Throwable ignored) {
            return new JSONObject();
        }
    }

    static void reportAsync() {
        Context ctx = appContext;
        if (ctx == null) return;
        if (!REPORT_SCHEDULED.compareAndSet(false, true)) return;
        REPORT_EXECUTOR.execute(() -> {
            try {
                Thread.sleep(200L);
            } catch (InterruptedException ignored) {
            }
            REPORT_SCHEDULED.set(false);
            try {
                sendReportNow();
            } catch (Throwable error) {
                long now = System.currentTimeMillis();
                if (now - lastReportFailureLogMs > 60_000L) {
                    lastReportFailureLogMs = now;
                    HookSettings.logError("C17HomeToolkit[health] report to HealthProvider failed (next retry on change): " + error);
                }
            }
        });
    }
}
