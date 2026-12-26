package io.github.c17hometoolkit;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XC_MethodHook;

/**
 * Tracks Xposed hook registrations per functional group so an install group is atomic:
 * on failure any partially registered hooks are rolled back, and subsequent entry triggers
 * can retry unsettled groups up to InstallStatusPolicy.MAX_GROUP_ATTEMPTS.
 */
final class HookInstall {
    private static final String TAG = "C17HomeToolkit[health] ";
    private static final Object LOCK = new Object();
    private static final ThreadLocal<ArrayList<Session>> STACK = new ThreadLocal<>();

    /** Strong references to active (installed) unhooks for the lifetime of the process. */
    private static final Map<String, List<XC_MethodHook.Unhook>> ACTIVE_UNHOOKS = new ConcurrentHashMap<>();
    private static final Map<AtomicBoolean, Integer> RUNTIME_ERROR_COUNTS = new IdentityHashMap<>();

    interface Body {
        void run() throws Throwable;
    }

    private static final class Session {
        final String groupId;
        final List<XC_MethodHook.Unhook> unhooks = new ArrayList<>();
        String inactiveReason;
        String deferReason;
        String degradeReason;
        String failReason;
        Throwable failureError;

        Session(String groupId) {
            this.groupId = groupId;
        }
    }

    private HookInstall() {}

    private static Session current() {
        ArrayList<Session> stack = STACK.get();
        return (stack == null || stack.isEmpty()) ? null : stack.get(stack.size() - 1);
    }

    /** Register an Unhook with the currently running install group (if any). */
    static XC_MethodHook.Unhook track(XC_MethodHook.Unhook unhook) {
        Session s = current();
        if (s != null) {
            if (unhook != null) {
                s.unhooks.add(unhook);
            } else {
                s.failReason = "hook registration returned null Unhook";
            }
        }
        return unhook;
    }

    /** Track all hooks returned by hookAllMethods / hookAllConstructors; preserves Set return value. */
    static Set<XC_MethodHook.Unhook> trackAll(Set<XC_MethodHook.Unhook> unhooks) {
        Session s = current();
        if (s != null) {
            if (unhooks == null || unhooks.isEmpty()) {
                s.degradeReason = appendReason(s.degradeReason, "hookAllMethods matched 0 overloads");
            } else {
                for (XC_MethodHook.Unhook u : unhooks) {
                    if (u != null) s.unhooks.add(u);
                }
            }
        }
        return unhooks;
    }

    /** Runtime/target gate intentionally not met -> INACTIVE (non-retryable). */
    static void inactive(String reason) {
        Session s = current();
        if (s != null) s.inactiveReason = reason;
    }

    /** Temporarily not ready (e.g. static field/context still null) -> DEFERRED (retryable). */
    static void defer(String reason) {
        Session s = current();
        if (s != null) s.deferReason = reason;
    }

    /** Optional sub-capability unavailable while main hooks remain usable -> DEGRADED. */
    static void degrade(String reason) {
        Session s = current();
        if (s != null) s.degradeReason = appendReason(s.degradeReason, reason);
    }

    static void fail(String reason) {
        Session s = current();
        if (s != null) s.failReason = reason;
        else HookSettings.logError(TAG + "fail outside group: " + reason);
    }

    static void fail(Throwable error) {
        Session s = current();
        if (s != null) {
            s.failReason = String.valueOf(error);
            s.failureError = error;
        } else {
            HookSettings.logError(TAG + "exception outside group", error);
        }
    }

    /**
     * Executes one install group atomically. Re-entrant safe for nested groups.
     * Returns true when the group is healthy enough to consider bound (INSTALLED).
     */
    static boolean runGroup(String groupId, String label, int expectedMinHooks, Body body) {
        synchronized (LOCK) {
            String prevStatus = HealthTracker.statusOf(groupId);
            int prevAttempts = HealthTracker.attemptsOf(groupId);
            if (!InstallStatusPolicy.shouldAttempt(prevStatus, prevAttempts)) {
                return InstallStatusPolicy.INSTALLED.equals(HealthTracker.statusOf(groupId));
            }
            Session session = new Session(groupId);
            ArrayList<Session> stack = STACK.get();
            if (stack == null) {
                stack = new ArrayList<>();
                STACK.set(stack);
            }
            stack.add(session);
            HealthTracker.recordGroup(groupId, label, InstallStatusPolicy.PENDING,
                    0, prevAttempts + 1, "installing", false);
            try {
                body.run();
            } catch (Throwable error) {
                session.failReason = String.valueOf(error);
                session.failureError = error;
            } finally {
                stack.remove(stack.size() - 1);
                if (stack.isEmpty()) STACK.remove();
            }

            int attemptsNow = prevAttempts + 1;
            String status;
            String detail;
            List<XC_MethodHook.Unhook> kept = new ArrayList<>();
            int expected = Math.max(1, expectedMinHooks);

            if (session.inactiveReason != null && session.failReason == null) {
                rollback(session.unhooks);
                status = InstallStatusPolicy.INACTIVE;
                detail = InstallStatusPolicy.sanitizeDetail(session.inactiveReason);
            } else if (session.deferReason != null && session.failReason == null
                    && session.unhooks.isEmpty()) {
                status = InstallStatusPolicy.DEFERRED;
                detail = InstallStatusPolicy.sanitizeDetail(session.deferReason);
            } else if (session.failReason != null || session.unhooks.size() < expected) {
                int rolled = rollback(session.unhooks);
                status = rolled > 0 ? InstallStatusPolicy.ROLLED_BACK : InstallStatusPolicy.FAILED;
                String reason = session.failReason != null ? session.failReason
                        : ("hooks=" + session.unhooks.size() + " < expected=" + expected
                        + (session.deferReason != null ? " defer=" + session.deferReason : ""));
                detail = InstallStatusPolicy.sanitizeDetail(reason
                        + (rolled > 0 ? " (rolled back " + rolled + " hooks)" : ""));
            } else {
                kept.addAll(session.unhooks);
                String degrade = session.degradeReason;
                String defer = session.deferReason;
                if (degrade != null || defer != null) {
                    status = InstallStatusPolicy.DEGRADED;
                    detail = InstallStatusPolicy.sanitizeDetail(appendReason(degrade, defer));
                } else {
                    status = InstallStatusPolicy.INSTALLED;
                    detail = "hooks=" + kept.size();
                }
            }

            if (!kept.isEmpty()) ACTIVE_UNHOOKS.put(groupId, Collections.unmodifiableList(kept));
            else ACTIVE_UNHOOKS.remove(groupId);

            HealthTracker.recordGroup(groupId, label, status, kept.size(), attemptsNow, detail, true);
            String logLine = TAG + "[" + groupId + "] " + status + " label=\"" + label
                    + "\" hooks=" + kept.size() + " attempt=" + attemptsNow + "/" + InstallStatusPolicy.MAX_GROUP_ATTEMPTS
                    + (detail.isEmpty() ? "" : " detail=" + detail);
            switch (status) {
                case InstallStatusPolicy.INSTALLED:
                    HookSettings.log(logLine);
                    break;
                case InstallStatusPolicy.INACTIVE:
                case InstallStatusPolicy.DEFERRED:
                    HookSettings.log(logLine);
                    break;
                case InstallStatusPolicy.FAILED:
                case InstallStatusPolicy.ROLLED_BACK:
                    HookSettings.logError(logLine, session.failureError);
                    break;
                case InstallStatusPolicy.DEGRADED:
                    HookSettings.logError(logLine);
                    break;
                default:
                    break;
            }
            return InstallStatusPolicy.INSTALLED.equals(status);
        }
    }

    private static int rollback(List<XC_MethodHook.Unhook> unhooks) {
        int count = 0;
        for (int i = unhooks.size() - 1; i >= 0; i--) {
            XC_MethodHook.Unhook u = unhooks.get(i);
            if (u == null) continue;
            try {
                u.unhook();
                count++;
            } catch (Throwable ignored) {
                // Best-effort rollback; a failed unhook is also reported via log below on first pass.
            }
        }
        return count;
    }

    /**
     * Replaces legacy `failed.compareAndSet(false, true)` one-shot self-disable.
     * Counts runtime hook-body exceptions; only trips `failedFlag` once the count reaches
     * RUNTIME_ERROR_TRIP_THRESHOLD, and always reports/logs the error even when logs are off.
     */
    static void noteRuntimeError(String groupId, AtomicBoolean failedFlag, Throwable error) {
        int count;
        boolean trip;
        synchronized (RUNTIME_ERROR_COUNTS) {
            Integer prev = RUNTIME_ERROR_COUNTS.get(failedFlag);
            count = prev == null ? 1 : prev + 1;
            RUNTIME_ERROR_COUNTS.put(failedFlag, count);
            trip = !failedFlag.get() && InstallStatusPolicy.shouldTripFailure(count);
            if (trip) failedFlag.set(true);
        }
        if (count <= 3 || trip || count % 25 == 0) {
            HookSettings.logError(TAG + "runtime error in group=" + groupId + " (count=" + count + ", trip=" + trip + ")", error);
        }
        HealthTracker.noteRuntimeError(groupId, count, trip, error);
    }

    private static String appendReason(String a, String b) {
        if (a == null || a.isEmpty()) return b;
        if (b == null || b.isEmpty()) return a;
        return a + "; " + b;
    }
}
