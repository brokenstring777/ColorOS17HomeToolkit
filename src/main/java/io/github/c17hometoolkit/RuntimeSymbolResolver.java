package io.github.c17hometoolkit;

import android.content.Context;
import android.os.SystemClock;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Orchestrates symbol validation and bounded repair before launcher hooks are installed.
 *
 * <p>Fast path: when the selected builtin/prior table passes SymbolShape on all non-null keys,
 * no cache or filesystem IO is performed and BUILTIN symbols are returned unchanged.
 *
 * <p>Repair path (only for non-null keys failing shape): L1 disk cache (keyed by versionCode +
 * APK SHA-256 + schema version, every cached value re-verified by SymbolShape) -> bounded pure
 * reflection prober (unique candidate only). Remaining unresolved keys are left untouched for
 * each hook group's own self-verification and reported with exact key names and reasons.
 */
final class RuntimeSymbolResolver {
    private static final String CACHE_DIR = "c17_sym_cache";
    private static final int MAX_CACHE_FILES_KEPT = 4;
    private static volatile String cachedApkSha;

    static final class Resolution {
        final LauncherSymbols symbols;
        final String shapeSummary;
        final int failedCount;
        final long shapeMs;
        final String shapeFailedKeys;
        final String sourceSummary;
        final String sourceCounts;
        final long totalMs;

        Resolution(LauncherSymbols symbols, String shapeSummary, int failedCount, long shapeMs,
                   String shapeFailedKeys, String sourceSummary, String sourceCounts, long totalMs) {
            this.symbols = symbols;
            this.shapeSummary = shapeSummary;
            this.failedCount = failedCount;
            this.shapeMs = shapeMs;
            this.shapeFailedKeys = shapeFailedKeys;
            this.sourceSummary = sourceSummary;
            this.sourceCounts = sourceCounts;
            this.totalMs = totalMs;
        }
    }

    private RuntimeSymbolResolver() {}

    static Resolution resolve(LauncherSymbols base, Context app, long versionCode, ClassLoader loader) {
        long start = SystemClock.elapsedRealtime();
        Map<String, String> baseValues = SymbolShapePolicy.valuesMap(base);
        SymbolShapePolicy.CheckResult baseCheck = SymbolShapePolicy.checkTable(base, loader);
        long precheckMs = SystemClock.elapsedRealtime() - start;

        List<String> pending = new ArrayList<>(baseCheck.failedReasons.keySet());
        Map<String, String> overrides = new LinkedHashMap<>();
        Map<String, String> provenSource = new LinkedHashMap<>(); // key -> CACHE or PROBE
        Map<String, String> failureReasons = new LinkedHashMap<>(baseCheck.failedReasons);

        if (!pending.isEmpty()) {
            try {
                Map<String, String> working = new LinkedHashMap<>(baseValues);
                File dir = new File(app.getFilesDir(), CACHE_DIR);
                String sha = launcherApkSha(app);
                File cacheFile = new File(dir, "symbols_" + versionCode + ".cache");

                // 1. L1 cache candidates (re-verified key by key against live runtime shapes).
                SymbolCachePolicy.DecodeResult cached = readCache(cacheFile);
                if (SymbolCachePolicy.isUsableFor(cached, versionCode, sha)) {
                    List<String> stillPending = new ArrayList<>();
                    for (String key : pending) {
                        String cv = cached.entries.get(key);
                        if (cv != null && SymbolShapePolicy.R_OK.equals(
                                SymbolShapePolicy.checkKey(key, cv, working, loader))) {
                            overrides.put(key, cv);
                            working.put(key, cv);
                            provenSource.put(key, SymbolProbePolicy.SOURCE_CACHE);
                            failureReasons.remove(key);
                        } else {
                            stillPending.add(key);
                        }
                    }
                    pending = stillPending;
                }

                // 2. Bounded pure-reflection probing for remaining failing keys.
                if (!pending.isEmpty()) {
                    SymbolProbePolicy.Budget budget = new SymbolProbePolicy.Budget(600, 600L,
                            new SymbolProbePolicy.Clock() {
                                @Override public long nowMs() {
                                    return SystemClock.elapsedRealtime();
                                }
                            });
                    List<String> recovered = new ArrayList<>();
                    for (String key : pending) {
                        SymbolProbePolicy.Choice choice = SymbolProbePolicy.probeKey(key, working, loader, budget);
                        if (choice.value != null) {
                            // Verify on final working map via canonical shape checker before adopting.
                            String st = SymbolShapePolicy.checkKey(key, choice.value, working, loader);
                            if (SymbolShapePolicy.R_OK.equals(st)) {
                                overrides.put(key, choice.value);
                                working.put(key, choice.value);
                                provenSource.put(key, SymbolProbePolicy.SOURCE_PROBE);
                                failureReasons.remove(key);
                                recovered.add(key);
                            } else {
                                failureReasons.put(key, "POST_CHECK_FAIL");
                            }
                        } else {
                            failureReasons.put(key, choice.reason);
                        }
                    }

                    // Persist only proven candidates (cache hits + newly probed values).
                    if (!overrides.isEmpty()) {
                        Map<String, String> toStore = new LinkedHashMap<>(overrides);
                        writeCacheAtomically(dir, cacheFile, versionCode, sha, toStore);
                    }
                    if (!recovered.isEmpty()) {
                        HookSettings.log("SymbolResolve: runtime prober recovered " + recovered.size()
                                + " keys: " + joinList(recovered, 12));
                    }
                }
            } catch (Throwable t) {
                HookSettings.log("SymbolResolve: repair pass aborted safely: " + t);
            }
        }

        boolean repaired = !overrides.isEmpty();
        LauncherSymbols effective = repaired ? base.withStringOverrides(overrides) : base;
        SymbolShapePolicy.CheckResult finalCheck = repaired
                ? SymbolShapePolicy.checkTable(effective, loader)
                : baseCheck;
        Map<String, String> effectiveValues = repaired ? SymbolShapePolicy.valuesMap(effective) : baseValues;
        long totalMs = SystemClock.elapsedRealtime() - start;

        Map<String, String> sourceByKey = new LinkedHashMap<>();
        for (String key : SymbolShapePolicy.declaredStringKeys()) {
            if (finalCheck.failedReasons.containsKey(key)) {
                sourceByKey.put(key, SymbolProbePolicy.SOURCE_FAILED);
            } else if (provenSource.containsKey(key)) {
                sourceByKey.put(key, provenSource.get(key));
            } else {
                String v = effectiveValues.get(key);
                sourceByKey.put(key, (v == null || v.isEmpty())
                        ? SymbolProbePolicy.SOURCE_NULL : SymbolProbePolicy.SOURCE_BUILTIN);
            }
        }

        Map<String, String> failedWithReason = new LinkedHashMap<>();
        for (Map.Entry<String, String> e : finalCheck.failedReasons.entrySet()) {
            String reason = failureReasons.containsKey(e.getKey()) ? failureReasons.get(e.getKey()) : e.getValue();
            failedWithReason.put(e.getKey(), reason);
        }
        String failedPreview = formatReasons(failedWithReason, 12);
        String sourceCounts = SymbolProbePolicy.summarizeSourceCounts(sourceByKey);
        String sourceSummary = buildSourceSummary(sourceByKey, totalMs, pending.size() > 0 || !overrides.isEmpty());
        return new Resolution(effective, finalCheck.shortSummary(), finalCheck.failed,
                totalMs, failedPreview, sourceSummary, sourceCounts, totalMs);
    }

    private static String buildSourceSummary(Map<String, String> sourceByKey, long totalMs, boolean attemptedRepair) {
        int b = 0, c = 0, p = 0, f = 0, n = 0;
        for (String s : sourceByKey.values()) {
            if (SymbolProbePolicy.SOURCE_CACHE.equals(s)) c++;
            else if (SymbolProbePolicy.SOURCE_PROBE.equals(s)) p++;
            else if (SymbolProbePolicy.SOURCE_FAILED.equals(s)) f++;
            else if (SymbolProbePolicy.SOURCE_NULL.equals(s)) n++;
            else b++;
        }
        if (!attemptedRepair) {
            return "BUILTIN " + b + " · 空值 " + n + " · 无需补缺 · " + totalMs + "ms";
        }
        return "BUILTIN " + b + " · 缓存 " + c + " · 反射找回 " + p + " · 失败 " + f
                + " · 空值 " + n + " · " + totalMs + "ms";
    }

    private static String formatReasons(Map<String, String> reasons, int max) {
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (Map.Entry<String, String> e : reasons.entrySet()) {
            if (sb.length() > 0) sb.append(",");
            sb.append(e.getKey()).append(":").append(e.getValue());
            if (++count >= max) {
                if (reasons.size() > max) sb.append("...");
                break;
            }
        }
        return sb.toString();
    }

    private static String joinList(List<String> items, int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size() && i < max; i++) {
            if (sb.length() > 0) sb.append(",");
            sb.append(items.get(i));
        }
        if (items.size() > max) sb.append("...");
        return sb.toString();
    }

    private static SymbolCachePolicy.DecodeResult readCache(File f) {
        try {
            if (f == null || !f.isFile() || f.length() <= 0 || f.length() > 128 * 1024L) return null;
            InputStream in = new FileInputStream(f);
            try {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[4096];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                return SymbolCachePolicy.decode(new String(bos.toByteArray(), StandardCharsets.UTF_8));
            } finally {
                in.close();
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeCacheAtomically(File dir, File target, long versionCode, String sha,
                                             Map<String, String> entries) {
        FileOutputStream out = null;
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return;
            String text = SymbolCachePolicy.encode(versionCode, sha, entries);
            byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
            File tmp = new File(dir, target.getName() + ".tmp");
            out = new FileOutputStream(tmp);
            out.write(bytes);
            out.getFD().sync();
            out.close();
            out = null;
            File bak = new File(dir, target.getName() + ".bak");
            if (target.isFile()) renameQuiet(target, bak);
            if (!renameQuiet(tmp, target) && target.isFile()) {
                // rename fallback (some filesystems fail on overwrite)
                target.delete();
                renameQuiet(tmp, target);
            }
            pruneOldCaches(dir);
        } catch (Throwable t) {
            HookSettings.log("SymbolResolve: cache write skipped: " + t);
        } finally {
            try { if (out != null) out.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean renameQuiet(File from, File to) {
        try {
            if (to.isFile() && !to.delete()) return false;
            return from.renameTo(to);
        } catch (Throwable t) {
            return false;
        }
    }

    private static void pruneOldCaches(File dir) {
        try {
            File[] files = dir.listFiles();
            if (files == null || files.length <= MAX_CACHE_FILES_KEPT) return;
            java.util.Arrays.sort(files, new java.util.Comparator<File>() {
                @Override public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (int i = MAX_CACHE_FILES_KEPT; i < files.length; i++) files[i].delete();
        } catch (Throwable ignored) {
        }
    }

    private static String launcherApkSha(Context app) {
        String memo = cachedApkSha;
        if (memo != null) return memo;
        String path = app.getApplicationInfo().sourceDir;
        String hex = sha256File(new File(path));
        if (hex != null) cachedApkSha = hex;
        return hex != null ? hex : "0000000000000000";
    }

    /**
     * Fast APK fingerprint (file size + mtime + first/last 64 KiB including ZIP EOCD) hashed with
     * SHA-256. Runs in ~1ms on main thread instead of hashing the entire 50+ MB launcher APK.
     */
    private static String sha256File(File f) {
        java.io.RandomAccessFile raf = null;
        try {
            long len = f.length();
            if (len <= 0L) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update((len + ":" + f.lastModified() + ":").getBytes(StandardCharsets.UTF_8));
            raf = new java.io.RandomAccessFile(f, "r");
            final int sample = 65536;
            byte[] buf = new byte[sample];
            int headRead = raf.read(buf, 0, (int) Math.min(len, sample));
            if (headRead > 0) md.update(buf, 0, headRead);
            if (len > sample) {
                long tailPos = Math.max(headRead, len - sample);
                raf.seek(tailPos);
                int tailRead = raf.read(buf, 0, (int) Math.min(sample, len - tailPos));
                if (tailRead > 0) md.update(buf, 0, tailRead);
            }
            byte[] digest = md.digest();
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) sb.append(String.format(java.util.Locale.US, "%02x", b & 0xff));
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            try { if (raf != null) raf.close(); } catch (Throwable ignored) {}
        }
    }
}
