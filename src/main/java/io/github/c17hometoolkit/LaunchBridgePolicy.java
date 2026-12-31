package io.github.c17hometoolkit;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Pure-Java policy for M3 app-launch animation bridge (Niagara icon -> privileged RemoteTransition).
 * Zero Android dependency; covered directly by host JVM unit tests.
 */
final class LaunchBridgePolicy {
    static final String NIAGARA_PKG = "bitpit.launcher";
    static final String STOCK_LAUNCHER_PKG = "com.android.launcher";
    static final String STOCK_LAUNCHER_ALT_PKG = "com.oppo.launcher";

    static final String ACTION_MAIN = "android.intent.action.MAIN";
    static final String ACTION_CHOOSER = "android.intent.action.CHOOSER";
    static final int FLAG_ACTIVITY_LAUNCH_ADJACENT = 0x00001000;

    static final String PRIVATE_IPC_METHOD = "c17_m3_launch_bridge";
    static final String PRIVATE_PING_METHOD = "c17_m3_launch_ping";
    static final String GRID_CONTROL_AUTHORITY = "com.android.launcher.grid_control";

    static final String STATUS_OK = "ok";
    static final String STATUS_UNAUTH_UID = "unauth_uid";
    static final String STATUS_BREAKER_TRIPPED = "breaker_tripped";
    static final String STATUS_STALE_EXPIRED = "stale_expired";
    static final String STATUS_DUPLICATE = "duplicate_launch";
    static final String STATUS_INVALID_TS = "invalid_ts";
    static final String STATUS_INVALID_TARGET = "invalid_target";
    static final String STATUS_TIMEOUT = "timeout_40ms";
    static final String STATUS_REMOTE_ERROR = "remote_error";
    static final String STATUS_EXECUTOR_BUSY = "executor_busy";
    static final String STATUS_SERVICE_UNAVAILABLE = "service_unavailable";

    /** Hard server-side TTL cap: 38ms (eliminates late IPC double-launch after launcher restart). */
    static final long SERVER_TTL_NS = 38_000_000L;
    /** Hard client-side IPC wait timeout: 40ms. */
    static final long CLIENT_TIMEOUT_MS = 40L;
    /** Short same-component dedupe window to prevent double launches within 150ms. */
    static final long DEDUPE_WINDOW_NS = 150_000_000L;
    /** Exact click-timestamp replay rejection window (5s). */
    static final long EXACT_CLICK_REPLAY_NS = 5_000_000_000L;
    static final int MAX_DEDUPE_ENTRIES = 32;
    /** Maximum concurrent pending admitted launches awaiting RemoteTransition.startAnimation. */
    static final int MAX_PENDING_LAUNCHES = 4;
    /** TTL of a pending launch entry (1.5s) to avoid stale animation matches. */
    static final long PENDING_LAUNCH_TTL_NS = 1_500_000_000L;
    static final String MATCH_EXACT = "exact";
    static final String MATCH_PKG_FALLBACK = "pkg_fallback";
    static final String MATCH_NONE = "none";

    static final int MAX_ICON_BITMAP_DIM = 210;
    static final float DEFAULT_ICON_CORNER_RATIO = 0.23f;
    static final float MIN_EDGE_OPAQUE_RATIO = 0.35f;
    static final float MAX_CORNER_CROP_RATIO = 0.45f;
    static final float DEFAULT_DISPLAY_CORNER_FALLBACK_PX = 133.0f;

    static final double WINDOW_FADE_IN_START_MS = 4.0;
    static final double WINDOW_FADE_IN_END_MS = 48.0;
    static final double ICON_FADE_OUT_START_MS = 18.0;
    static final double ICON_FADE_OUT_END_MS = 95.0;
    static final double RATIO_SMOOTH_END_MS = 56.0;
    static final double RATIO_PROGRESS_EXPONENT = 1.35;

    /** Locked to 1.0f to keep third-party Home Scrim flush against the static wallpaper layer. */
    static final float HOME_OPEN_MIN_SCALE = 1.0f;
    static final double HOME_OPEN_SCALE_DURATION_MS = 180.0;

    static final long LAUNCH_SETTLE_MIN_MS = 280L;
    static final long LAUNCH_SETTLE_MAX_MS = 350L;
    static final float LAUNCH_SETTLE_GAP_W_PX = 5.0f;
    static final float LAUNCH_SETTLE_GAP_H_PX = 10.0f;
    static final long WATCHDOG_TIMEOUT_MS = 4000L;

    /** Suppresses Niagara's top status-bar scrim gradient at homeLeash arrival (alpha=0f, INVISIBLE). */
    static final boolean HIDE_NIAGARA_TOP_SCRIM_ENABLED = true;
    static final String NIAGARA_TOP_SCRIM_RES_NAME = "scrim_view_top";
    static final String NIAGARA_TOP_SCRIM_RES_TYPE = "id";

    private static final double SQRT2_MINUS_1 = Math.sqrt(2.0) - 1.0;

    private LaunchBridgePolicy() {}

    static final class FilterResult {
        final boolean allowed;
        final String reason;

        FilterResult(boolean allowed, String reason) {
            this.allowed = allowed;
            this.reason = reason;
        }
    }

    static final class AdmissionResult {
        final boolean admitted;
        final String status;
        final long ageNs;

        AdmissionResult(boolean admitted, String status, long ageNs) {
            this.admitted = admitted;
            this.status = status;
            this.ageNs = ageNs;
        }
    }

    /** Guarantees at most one execution path (remote ACK or local native fallback), never both. */
    static final class SingleShotGate {
        private static final int UNDECIDED = 0;
        private static final int REMOTE = 1;
        private static final int LOCAL = 2;
        private final AtomicInteger state = new AtomicInteger(UNDECIDED);

        boolean tryAcquireRemote() {
            return state.compareAndSet(UNDECIDED, REMOTE);
        }

        boolean tryAcquireLocal() {
            return state.compareAndSet(UNDECIDED, LOCAL);
        }

        boolean isRemote() {
            return state.get() == REMOTE;
        }

        boolean isLocal() {
            return state.get() == LOCAL;
        }

        boolean isDecided() {
            return state.get() != UNDECIDED;
        }
    }

    /**
     * Thread-safe server-side admission gate enforcing:
     * dynamic HOME UID auth, circuit breaker, TTL <= 38ms, and short same-component deduplication.
     */
    static final class ServerAdmissionTracker {
        private static final class Entry {
            final long clickElapsedNs;
            final long admittedElapsedNs;

            Entry(long clickElapsedNs, long admittedElapsedNs) {
                this.clickElapsedNs = clickElapsedNs;
                this.admittedElapsedNs = admittedElapsedNs;
            }
        }

        private final long ttlNs;
        private final long dedupeWindowNs;
        private final LinkedHashMap<String, Entry> recent = new LinkedHashMap<>(16, 0.75f, true);

        ServerAdmissionTracker() {
            this(SERVER_TTL_NS, DEDUPE_WINDOW_NS);
        }

        ServerAdmissionTracker(long requestedTtlNs, long dedupeWindowNs) {
            // Hard safety ceiling: never allow TTL above 38ms.
            long clampedTtl = Math.max(1L, Math.min(requestedTtlNs, SERVER_TTL_NS));
            this.ttlNs = clampedTtl;
            this.dedupeWindowNs = Math.max(0L, dedupeWindowNs);
        }

        long ttlNs() {
            return ttlNs;
        }

        String precheck(int callingUid, int homeRoleUid, boolean breakerTripped) {
            if (homeRoleUid <= 0 || callingUid != homeRoleUid) {
                return STATUS_UNAUTH_UID;
            }
            if (breakerTripped) {
                return STATUS_BREAKER_TRIPPED;
            }
            return null;
        }

        synchronized AdmissionResult admit(int callingUid, int homeRoleUid, boolean breakerTripped,
                                           long clickElapsedNs, long nowElapsedNs,
                                           String targetPkg, String targetCls) {
            String blocked = precheck(callingUid, homeRoleUid, breakerTripped);
            if (blocked != null) {
                return new AdmissionResult(false, blocked, -1L);
            }
            if (!isSafeServerTarget(targetPkg, targetCls)) {
                return new AdmissionResult(false, STATUS_INVALID_TARGET, -1L);
            }
            if (clickElapsedNs <= 0L || nowElapsedNs < clickElapsedNs) {
                return new AdmissionResult(false, STATUS_INVALID_TS, -1L);
            }
            long ageNs = nowElapsedNs - clickElapsedNs;
            if (ageNs > ttlNs) {
                return new AdmissionResult(false, STATUS_STALE_EXPIRED, ageNs);
            }
            pruneExpired(nowElapsedNs);
            String key = targetPkg + "/" + targetCls;
            Entry prev = recent.get(key);
            if (prev != null) {
                long sinceAdmit = nowElapsedNs - prev.admittedElapsedNs;
                if (prev.clickElapsedNs == clickElapsedNs && sinceAdmit < EXACT_CLICK_REPLAY_NS) {
                    return new AdmissionResult(false, STATUS_DUPLICATE, ageNs);
                }
                if (sinceAdmit >= 0L && sinceAdmit < dedupeWindowNs) {
                    return new AdmissionResult(false, STATUS_DUPLICATE, ageNs);
                }
            }
            recent.put(key, new Entry(clickElapsedNs, nowElapsedNs));
            while (recent.size() > MAX_DEDUPE_ENTRIES) {
                Iterator<Map.Entry<String, Entry>> it = recent.entrySet().iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            return new AdmissionResult(true, STATUS_OK, ageNs);
        }

        /** Rollback one admitted click only when its exact click timestamp still matches. */
        synchronized void forgetIfSame(String targetPkg, String targetCls, long clickElapsedNs) {
            if (targetPkg == null || targetCls == null) return;
            String key = targetPkg + "/" + targetCls;
            Entry prev = recent.get(key);
            if (prev != null && prev.clickElapsedNs == clickElapsedNs) {
                recent.remove(key);
            }
        }

        private void pruneExpired(long nowElapsedNs) {
            long maxKeep = Math.max(dedupeWindowNs, EXACT_CLICK_REPLAY_NS);
            Iterator<Map.Entry<String, Entry>> it = recent.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<String, Entry> e = it.next();
                long age = nowElapsedNs - e.getValue().admittedElapsedNs;
                if (age < 0L || age > maxKeep) {
                    it.remove();
                }
            }
        }
    }

    /** Result of matching an incoming RemoteTransition startAnimation to a pending admitted launch. */
    static final class PendingMatch<T> {
        final T payload;
        final String mode;

        PendingMatch(T payload, String mode) {
            this.payload = payload;
            this.mode = mode;
        }

        static <T> PendingMatch<T> none() {
            return new PendingMatch<>(null, MATCH_NONE);
        }
    }

    /**
     * Thread-safe bounded store of admitted launches awaiting their RemoteTransition callback.
     * Supports exact pkg/cls matching, FIFO same-package fallback, TTL pruning, reference-identity
     * rollback, and eviction by oldest admittedElapsedNs.
     */
    static final class PendingLaunchStore<T> {
        private static final class Entry<T> {
            final String pkg;
            final String cls;
            final long admittedElapsedNs;
            final T payload;

            Entry(String pkg, String cls, long admittedElapsedNs, T payload) {
                this.pkg = pkg;
                this.cls = cls;
                this.admittedElapsedNs = admittedElapsedNs;
                this.payload = payload;
            }
        }

        private final int maxEntries;
        private final long ttlNs;
        // Insertion order preserves FIFO admission order for same-package fallback.
        private final LinkedHashMap<String, Entry<T>> entries = new LinkedHashMap<>();

        PendingLaunchStore(int maxEntries, long ttlNs) {
            this.maxEntries = Math.max(1, maxEntries);
            this.ttlNs = Math.max(0L, ttlNs);
        }

        synchronized boolean put(String pkg, String cls, long admittedElapsedNs, T payload) {
            if (pkg == null || pkg.isEmpty() || cls == null || cls.isEmpty() || payload == null) {
                return false;
            }
            pruneExpired(admittedElapsedNs);
            String key = pkg + "/" + cls;
            // Refreshing the same key removes the old entry and inserts at the newest position.
            entries.remove(key);
            entries.put(key, new Entry<>(pkg, cls, admittedElapsedNs, payload));
            while (entries.size() > maxEntries) {
                String oldestKey = null;
                long oldestNs = Long.MAX_VALUE;
                for (Map.Entry<String, Entry<T>> e : entries.entrySet()) {
                    long ns = e.getValue().admittedElapsedNs;
                    if (oldestKey == null || ns < oldestNs) {
                        oldestKey = e.getKey();
                        oldestNs = ns;
                    }
                }
                if (oldestKey == null) break;
                entries.remove(oldestKey);
            }
            return true;
        }

        synchronized boolean removeIfSame(String pkg, String cls, T expected) {
            if (pkg == null || cls == null || expected == null) return false;
            String key = pkg + "/" + cls;
            Entry<T> e = entries.get(key);
            if (e != null && e.payload == expected) {
                entries.remove(key);
                return true;
            }
            return false;
        }

        synchronized PendingMatch<T> consumeBestMatch(String actualPkg, String actualCls, long nowElapsedNs) {
            pruneExpired(nowElapsedNs);
            if (actualPkg == null || actualPkg.isEmpty() || actualCls == null || actualCls.isEmpty()) {
                return PendingMatch.none();
            }
            String exactKey = actualPkg + "/" + actualCls;
            Entry<T> exact = entries.get(exactKey);
            if (exact != null && nowElapsedNs >= exact.admittedElapsedNs) {
                entries.remove(exactKey);
                return new PendingMatch<>(exact.payload, MATCH_EXACT);
            }
            for (Map.Entry<String, Entry<T>> e : entries.entrySet()) {
                Entry<T> cand = e.getValue();
                if (actualPkg.equals(cand.pkg) && nowElapsedNs >= cand.admittedElapsedNs) {
                    entries.remove(e.getKey());
                    return new PendingMatch<>(cand.payload, MATCH_PKG_FALLBACK);
                }
            }
            return PendingMatch.none();
        }

        private void pruneExpired(long nowElapsedNs) {
            Iterator<Map.Entry<String, Entry<T>>> it = entries.entrySet().iterator();
            while (it.hasNext()) {
                if (nowElapsedNs - it.next().getValue().admittedElapsedNs > ttlNs) {
                    it.remove();
                }
            }
        }
    }

    static boolean isLauncherOrSelf(String pkg) {
        return NIAGARA_PKG.equals(pkg)
                || STOCK_LAUNCHER_PKG.equals(pkg)
                || STOCK_LAUNCHER_ALT_PKG.equals(pkg);
    }

    static boolean isSystemDialogOrPermissionPkg(String pkg) {
        if (pkg == null) return false;
        return "com.android.intentresolver".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg)
                || "com.google.android.permissioncontroller".equals(pkg)
                || "com.oplus.securitypermission".equals(pkg)
                || "android".equals(pkg)
                || "com.android.systemui".equals(pkg);
    }

    static boolean isSafeServerTarget(String pkg, String cls) {
        if (pkg == null || pkg.isEmpty() || cls == null || cls.isEmpty()) return false;
        if (isLauncherOrSelf(pkg)) return false;
        if (isSystemDialogOrPermissionPkg(pkg)) return false;
        return true;
    }

    /**
     * Unified Niagara-side launch filter. Allows both {@code isIntent=false}
     * ({@code LauncherApps.startMainActivity}) and {@code isIntent=true} regular explicit
     * {@code ACTION_MAIN} non-launcher components.
     */
    static FilterResult evaluateLaunchFilter(boolean isMainThread,
                                             boolean isIntent,
                                             boolean isShortcut,
                                             String intentAction,
                                             int intentFlags,
                                             String targetPkg,
                                             String targetCls,
                                             boolean hasLaunchBounds,
                                             int windowingMode,
                                             boolean specialOptions,
                                             boolean hasValidIconRect) {
        if (!isMainThread) return new FilterResult(false, "non_main_thread");
        if (isShortcut) return new FilterResult(false, "shortcut");
        if (!hasValidIconRect) return new FilterResult(false, "invalid_icon_rect");
        if (targetPkg == null || targetPkg.isEmpty()) return new FilterResult(false, "missing_pkg");
        if (targetCls == null || targetCls.isEmpty()) return new FilterResult(false, "missing_cls");
        if (isLauncherOrSelf(targetPkg)) return new FilterResult(false, "self_or_launcher");
        if (ACTION_CHOOSER.equals(intentAction) || isSystemDialogOrPermissionPkg(targetPkg)) {
            return new FilterResult(false, "chooser_or_permission");
        }
        if ((intentFlags & FLAG_ACTIVITY_LAUNCH_ADJACENT) != 0) {
            return new FilterResult(false, "launch_adjacent");
        }
        if (hasLaunchBounds) return new FilterResult(false, "launch_bounds");
        // Android WindowConfiguration: 0=UNDEFINED, 1=FULLSCREEN; anything else is split/freeform/pip.
        if (windowingMode != 0 && windowingMode != 1) {
            return new FilterResult(false, "multi_window_mode");
        }
        if (specialOptions) return new FilterResult(false, "special_options");
        if (isIntent && !ACTION_MAIN.equals(intentAction)) {
            return new FilterResult(false, "non_main_intent_action");
        }
        return new FilterResult(true, STATUS_OK);
    }

    static boolean isValidIconRect(float left, float top, float right, float bottom,
                                   int screenW, int screenH) {
        if (!Float.isFinite(left) || !Float.isFinite(top)
                || !Float.isFinite(right) || !Float.isFinite(bottom)) {
            return false;
        }
        float w = right - left;
        float h = bottom - top;
        if (w < 40f || h < 40f || w > 520f || h > 520f) return false;
        if (screenW > 0 && screenH > 0) {
            if (right <= 0f || bottom <= 0f || left >= screenW || top >= screenH) return false;
            // Reject full-row bounds (e.g. 1048x216) when width/height aspect is wildly non-icon.
            float aspect = Math.max(w / h, h / w);
            if (aspect > 1.6f) return false;
        }
        return true;
    }

    static boolean shouldFallbackToLocal(String status, boolean timedOut, boolean exception) {
        if (timedOut || exception) return true;
        if (STATUS_OK.equals(status)) return false;
        if (STATUS_DUPLICATE.equals(status)) return false;
        return true;
    }

    static int[] computeIconScaleDim(int srcW, int srcH) {
        if (srcW <= 0 || srcH <= 0) return new int[]{0, 0};
        int maxEdge = Math.max(srcW, srcH);
        if (maxEdge <= MAX_ICON_BITMAP_DIM) return new int[]{srcW, srcH};
        float scale = (float) MAX_ICON_BITMAP_DIM / (float) maxEdge;
        int dstW = Math.max(1, Math.round(srcW * scale));
        int dstH = Math.max(1, Math.round(srcH * scale));
        return new int[]{dstW, dstH};
    }

    /**
     * Estimates screen corner radius for an icon. Transparent / wireframe icon packs
     * (low edgeOpaqueRatio) fall back to {@code 0.23 * min(iconW, iconH)} so internal
     * lines cannot masquerade as rounded corners.
     */
    static float estimateIconCornerRadius(boolean isAdaptiveIcon,
                                          float adaptiveMaskRadiusPx,
                                          float iconW,
                                          float iconH,
                                          float edgeOpaqueRatio,
                                          float diagonalOpaqueCornerDistPx) {
        if (!Float.isFinite(iconW) || !Float.isFinite(iconH) || iconW <= 0f || iconH <= 0f) {
            return 0f;
        }
        float minDim = Math.min(iconW, iconH);
        float fallbackR = minDim * DEFAULT_ICON_CORNER_RATIO;
        if (isAdaptiveIcon) {
            if (Float.isFinite(adaptiveMaskRadiusPx)
                    && adaptiveMaskRadiusPx >= minDim * 0.12f
                    && adaptiveMaskRadiusPx <= minDim * MAX_CORNER_CROP_RATIO) {
                return adaptiveMaskRadiusPx;
            }
            return fallbackR;
        }
        if (!Float.isFinite(edgeOpaqueRatio) || edgeOpaqueRatio < MIN_EDGE_OPAQUE_RATIO) {
            return fallbackR;
        }
        if (!Float.isFinite(diagonalOpaqueCornerDistPx) || diagonalOpaqueCornerDistPx < 0f) {
            return fallbackR;
        }
        double estimated = diagonalOpaqueCornerDistPx / SQRT2_MINUS_1;
        if (estimated > minDim * MAX_CORNER_CROP_RATIO) {
            return fallbackR;
        }
        if (estimated < minDim * 0.04f) {
            return minDim * 0.04f;
        }
        return (float) estimated;
    }

    /** Buffer-space corner radius clamped to avoid SurfaceFlinger distortion at small scales. */
    static float clampedBufferCornerRadius(float screenCornerR, float scale, float cropW, float cropH) {
        if (!Float.isFinite(screenCornerR) || !Float.isFinite(scale)
                || !Float.isFinite(cropW) || !Float.isFinite(cropH)) {
            return 0f;
        }
        if (screenCornerR <= 0f || scale <= 0.001f || cropW <= 0f || cropH <= 0f) {
            return 0f;
        }
        float raw = screenCornerR / scale;
        float cap = Math.min(cropW, cropH) * MAX_CORNER_CROP_RATIO;
        return Math.min(raw, cap);
    }

    /** Icon layer alpha envelope: holds solid 0..18ms, smoothsteps out 18..95ms, exact 0 at >=95ms. */
    static float iconAlphaAt(double elapsedMs) {
        if (!Double.isFinite(elapsedMs) || elapsedMs <= ICON_FADE_OUT_START_MS) return 1.0f;
        if (elapsedMs >= ICON_FADE_OUT_END_MS) return 0.0f;
        double u = (elapsedMs - ICON_FADE_OUT_START_MS) / (ICON_FADE_OUT_END_MS - ICON_FADE_OUT_START_MS);
        return (float) (1.0 - Ios27SpringSpec.smoothstep(u));
    }

    /** Window layer alpha envelope: smooth reveal across 4..48ms to eliminate harsh frame-0 pop. */
    static float windowAlphaAt(double elapsedMs) {
        if (!Double.isFinite(elapsedMs) || elapsedMs <= WINDOW_FADE_IN_START_MS) return 0.0f;
        if (elapsedMs >= WINDOW_FADE_IN_END_MS) return 1.0f;
        double u = (elapsedMs - WINDOW_FADE_IN_START_MS) / (WINDOW_FADE_IN_END_MS - WINDOW_FADE_IN_START_MS);
        return (float) Ios27SpringSpec.smoothstep(u);
    }

    /**
     * Smooths aspect ratio during the first 0..56ms so expanding square icons do not appear
     * vertically stretched at 8..16ms, then blends seamlessly into ck2's rawRatio.
     */
    static float smoothOpeningRatio(float rawRatio, float startRatio, float targetRatio,
                                    double elapsedMs, double widthProgress) {
        if (!Float.isFinite(rawRatio) || !Float.isFinite(startRatio) || !Float.isFinite(targetRatio)) {
            return targetRatio;
        }
        if (targetRatio <= startRatio || !Double.isFinite(elapsedMs)) return rawRatio;
        if (elapsedMs >= RATIO_SMOOTH_END_MS) return rawRatio;
        double p = clamp(widthProgress, 0.0, 1.0);
        double guided = startRatio + (targetRatio - startRatio) * Math.pow(p, RATIO_PROGRESS_EXPONENT);
        double blend = Ios27SpringSpec.smoothstep(clamp(elapsedMs / RATIO_SMOOTH_END_MS, 0.0, 1.0));
        double limited = Math.min(rawRatio, guided);
        double out = limited + (rawRatio - limited) * blend;
        return (float) clamp(out, startRatio, targetRatio);
    }

    /** Opening width progress for icon -> full screen (0 at iconW, 1 at fullW). */
    static double openingWidthProgress(double iconW, double curW, double fullW) {
        if (!Double.isFinite(iconW) || !Double.isFinite(curW) || !Double.isFinite(fullW)) return 1.0;
        double denom = fullW - iconW;
        if (denom <= 0.0) return 1.0;
        return clamp((curW - iconW) / denom, 0.0, 1.0);
    }

    /**
     * Opening Home scale: locked to 1.0f (HOME_OPEN_MIN_SCALE = 1.0f) so a bright top wallpaper
     * never exposes the translucent Niagara Scrim edge as a downward-moving seam.
     */
    static float openingHomeScaleAt(double elapsedMs) {
        if (!Double.isFinite(elapsedMs) || elapsedMs <= 0.0 || HOME_OPEN_MIN_SCALE >= 0.999f) {
            return 1.0f;
        }
        if (elapsedMs >= HOME_OPEN_SCALE_DURATION_MS) return HOME_OPEN_MIN_SCALE;
        double u = elapsedMs / HOME_OPEN_SCALE_DURATION_MS;
        return (float) (1.0 - (1.0 - HOME_OPEN_MIN_SCALE) * Ios27SpringSpec.smoothstep(u));
    }

    static boolean isLaunchSettled(double elapsedMs, float drawW, float drawH, float fullW, float fullH) {
        if (elapsedMs >= LAUNCH_SETTLE_MAX_MS) return true;
        return elapsedMs >= LAUNCH_SETTLE_MIN_MS
                && drawW >= fullW - LAUNCH_SETTLE_GAP_W_PX
                && drawH >= fullH - LAUNCH_SETTLE_GAP_H_PX;
    }

    /**
     * Gate controlling suppression of Niagara's {@code scrim_view_top} gradient inside
     * {@code bitpit.launcher}. Requires a dynamically resolved positive resource id so
     * missing resources or {@code View.NO_ID (-1)} safely skip suppression.
     */
    static boolean shouldSuppressNiagaraTopScrim(String processPackage, int scrimTopResId) {
        return HIDE_NIAGARA_TOP_SCRIM_ENABLED
                && NIAGARA_PKG.equals(processPackage)
                && scrimTopResId > 0;
    }

    /** Returns true only when {@code viewId} matches the resolved {@code scrim_view_top} id. */
    static boolean shouldSuppressNiagaraTopScrimView(String processPackage, int scrimTopResId, int viewId) {
        return shouldSuppressNiagaraTopScrim(processPackage, scrimTopResId) && viewId == scrimTopResId;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
