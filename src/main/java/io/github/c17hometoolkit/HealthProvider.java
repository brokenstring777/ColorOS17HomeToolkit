package io.github.c17hometoolkit;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Process;
import android.util.AtomicFile;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Health snapshot registry accessed via SettingsProvider (read-only snapshot for the UI)
 * and fed by HealthReportReceiver explicit broadcasts (which bypass PMS package-visibility
 * queries that block launcher from resolving our ContentProvider authority).
 */
final class HealthProvider {
    static final String URI_AUTHORITY = "io.github.c17hometoolkit.settings";
    static final String METHOD_SNAPSHOT = "health_snapshot";
    static final String METHOD_REPORT = "health_report";

    private static final String[] LAUNCHER_PACKAGES = {"com.android.launcher", "com.oppo.launcher", LaunchBridgePolicy.NIAGARA_PKG};
    private static final int MAX_JSON_CHARS = 512 * 1024;

    private static final Map<String, Holder> HOLDERS = new HashMap<>();
    private static final Object LOCK = new Object();
    private static volatile ExecutorService diskExecutor;
    private static volatile File stateFile;
    private static volatile boolean loaded;
    private static volatile Context appContextRef;

    private static final class Holder {
        String json;
        String semanticJson;
        long updatedAt;
        long lastReportedAt;
        IBinder binder;
        IBinder.DeathRecipient recipient;
        boolean linked;
    }

    private HealthProvider() {}

    static boolean isAllowedBroadcastSender(Context context, int uid) {
        if (uid < 0) return false;
        setContext(context);
        return isAllowedCallerUid(uid, false);
    }

    static void setContext(Context context) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        appContextRef = app != null ? app : context;
    }

    static Bundle handleCall(Context context, String method) {
        return handleCall(context, method, null);
    }

    static Bundle handleCall(Context context, String method, Bundle extras) {
        ensureInit(context);
        if (METHOD_REPORT.equals(method)) {
            // Direct Binder IPC push from HealthTracker (launcher / system_server / module itself).
            int reportUid = Binder.getCallingUid();
            if (!isAllowedCallerUid(reportUid, false)) return errorBundle("caller uid not allowed");
            boolean stored = handleBroadcast(context, extras);
            if (!stored) return errorBundle("report rejected or stale");
            if (HookSettings.logsEnabled()) {
                String pn = extras != null ? extras.getString("processName") : null;
                android.util.Log.i("C17M1", "HEALTH_PROVIDER_STORE via=ipc proc=" + pn);
            }
            Bundle okReport = new Bundle();
            okReport.putBoolean("ok", true);
            return okReport;
        }
        if (!METHOD_SNAPSHOT.equals(method)) {
            return errorBundle("unsupported health method: " + method);
        }
        int callingUid = Binder.getCallingUid();
        if (!isAllowedCallerUid(callingUid, true)) return errorBundle("caller uid not allowed");
        JSONObject root = new JSONObject();
        try {
            long now = System.currentTimeMillis();
            root.put("now", now);
            JSONArray arr = new JSONArray();
            synchronized (LOCK) {
                for (Map.Entry<String, Holder> e : HOLDERS.entrySet()) {
                    if (e.getKey() != null && e.getKey().startsWith("pid-")) continue;
                    Holder h = e.getValue();
                    JSONObject item = new JSONObject();
                    item.put("key", e.getKey());
                    item.put("alive", h.linked);
                    item.put("lastReportWallMs", h.updatedAt);
                    item.put("ageMs", Math.max(0L, now - h.updatedAt));
                    item.put("data", new JSONObject(h.json));
                    arr.put(item);
                }
            }
            root.put("records", arr);
        } catch (JSONException e) {
            return errorBundle("snapshot json error");
        }
        // Ensure disk health_snapshot.json reflects the exact latest in-memory state at query time
        // (e.g. SettingsActivity refresh after ACTION_HEALTH_PING convergence).
        synchronized (LOCK) {
            persistNowLocked();
        }
        Bundle result = new Bundle();
        result.putBoolean("ok", true);
        result.putString("snapshot", root.toString());
        return result;
    }

    /** Called from HealthReportReceiver on a worker thread. */
    static boolean handleBroadcast(Context context, Bundle extras) {
        if (extras == null) return false;
        ensureInit(context);
        String processKey = extras.getString("processName");
        String jsonText = extras.getString("json");
        if (processKey == null || processKey.isEmpty() || processKey.length() > 128) return false;
        if (jsonText == null || jsonText.isEmpty() || jsonText.length() > MAX_JSON_CHARS) return false;
        JSONObject parsed;
        try {
            parsed = new JSONObject(jsonText);
            String role = parsed.optString("role", "");
            if (!"launcher".equals(role) && !"system_server".equals(role) && !"niagara".equals(role)) return false;
            JSONArray groups = parsed.optJSONArray("groups");
            if (groups != null && groups.length() > 50) return false;
        } catch (JSONException e) {
            return false;
        }
        if ("system_server".equals(parsed.optString("role", ""))) {
            processKey = "system_server";
        }
        long reportedAt = parsed.optLong("reportedAt", 0L);
        String rawJson = parsed.toString();
        parsed.remove("reportedAt");
        String semanticJson = parsed.toString();
        return storeReport(processKey, rawJson, semanticJson, extras.getBinder("alive"), reportedAt);
    }

    private static boolean storeReport(String processKey, String jsonText, String semanticJson,
                                       IBinder binderToken, long reportedAt) {
        synchronized (LOCK) {
            Holder h = HOLDERS.get(processKey);
            // Reject stale deferred broadcast replays arriving after a newer provider IPC report.
            if (h != null && reportedAt > 0L && h.lastReportedAt > 0L && reportedAt < h.lastReportedAt) {
                return false;
            }
            boolean isNew = false;
            if (h == null) {
                h = new Holder();
                HOLDERS.put(processKey, h);
                isNew = true;
            }
            boolean prevLinked = h.linked;
            if (h.binder != binderToken) {
                unlinkQuietly(h);
                h.binder = binderToken;
                h.linked = false;
                h.recipient = createRecipient(processKey, binderToken);
            }
            if (binderToken != null && !h.linked) {
                try {
                    binderToken.linkToDeath(h.recipient, 0);
                    h.linked = true;
                } catch (Throwable ignored) {
                    h.linked = false;
                }
            }
            boolean contentChanged = isNew || !semanticJson.equals(h.semanticJson) || prevLinked != h.linked;
            h.json = jsonText;
            h.semanticJson = semanticJson;
            h.updatedAt = System.currentTimeMillis();
            if (reportedAt > h.lastReportedAt) h.lastReportedAt = reportedAt;
            if (contentChanged) {
                persistAsyncLocked();
            }
            return true;
        }
    }

    private static void ensureInit(Context context) {
        if (context == null || loaded) return;
        synchronized (LOCK) {
            if (loaded) return;
            setContext(context);
            Context app = appContextRef != null ? appContextRef : context;
            if (diskExecutor == null) {
                diskExecutor = Executors.newSingleThreadExecutor(r -> {
                    Thread t = new Thread(r, "C17HealthDisk");
                    t.setDaemon(true);
                    return t;
                });
            }
            stateFile = new File(app.getFilesDir(), "health_snapshot.json");
            loadFromDiskLocked(stateFile);
            loaded = true;
        }
    }

    private static void loadFromDiskLocked(File file) {
        try {
            if (!file.exists()) return;
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (FileInputStream in = new AtomicFile(file).openRead()) {
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) != -1) {
                    buf.write(chunk, 0, n);
                    if (buf.size() > MAX_JSON_CHARS * 2) return;
                }
            }
            String raw = buf.toString(StandardCharsets.UTF_8.name());
            JSONObject root = new JSONObject(raw);
            JSONObject recs = root.optJSONObject("records");
            if (recs == null) return;
            for (Iterator<String> it = recs.keys(); it.hasNext(); ) {
                String key = it.next();
                if (key != null && key.startsWith("pid-")) continue;
                JSONObject entry = recs.optJSONObject(key);
                if (entry == null) continue;
                JSONObject data = entry.optJSONObject("data");
                if (data == null) continue;
                Holder h = new Holder();
                h.json = data.toString();
                h.updatedAt = entry.optLong("updatedAt", System.currentTimeMillis());
                h.linked = false;
                HOLDERS.put(key, h);
            }
        } catch (Throwable ignored) {
            // Corrupt state file is non-fatal.
        }
    }

    private static IBinder.DeathRecipient createRecipient(String key, IBinder expectedBinder) {
        if (expectedBinder == null) return null;
        return new IBinder.DeathRecipient() {
            @Override
            public void binderDied() {
                synchronized (LOCK) {
                    Holder h = HOLDERS.get(key);
                    if (h != null && h.binder == expectedBinder) {
                        h.linked = false;
                        persistAsyncLocked();
                    }
                }
            }
        };
    }

    private static void unlinkQuietly(Holder h) {
        if (h.binder != null && h.recipient != null && h.linked) {
            try {
                h.binder.unlinkToDeath(h.recipient, 0);
            } catch (Throwable ignored) {
            }
        }
        h.linked = false;
    }

    private static boolean isAllowedCallerUid(int uid, boolean snapshot) {
        if (uid == Process.myUid() || uid == Process.SYSTEM_UID) return true;
        if (snapshot && (uid == 0 || uid == 2000)) return true;
        Context ctx = appContextRef;
        if (ctx != null) {
            PackageManager pm = ctx.getPackageManager();
            for (String pkg : LAUNCHER_PACKAGES) {
                try {
                    ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                    if (info != null && info.uid == uid) return true;
                } catch (Throwable ignored) {
                    // Missing optional package (e.g. com.oppo.launcher) must not skip later entries.
                }
            }
        }
        return false;
    }

    private static Bundle errorBundle(String msg) {
        Bundle b = new Bundle();
        b.putBoolean("ok", false);
        b.putString("error", msg);
        return b;
    }

    private static void persistNowLocked() {
        if (stateFile == null) return;
        byte[] payload;
        try {
            JSONObject root = new JSONObject();
            JSONObject recs = new JSONObject();
            root.put("savedAt", System.currentTimeMillis());
            for (Map.Entry<String, Holder> e : HOLDERS.entrySet()) {
                JSONObject entry = new JSONObject();
                entry.put("updatedAt", e.getValue().updatedAt);
                entry.put("data", new JSONObject(e.getValue().json));
                recs.put(e.getKey(), entry);
            }
            root.put("records", recs);
            payload = root.toString().getBytes(StandardCharsets.UTF_8);
        } catch (Throwable t) {
            return;
        }
        AtomicFile atomicFile = new AtomicFile(stateFile);
        FileOutputStream out = null;
        try {
            out = atomicFile.startWrite();
            out.write(payload);
            out.flush();
            atomicFile.finishWrite(out);
        } catch (Throwable t) {
            if (out != null) {
                try { atomicFile.failWrite(out); } catch (Throwable ignored) {}
            }
        }
    }

    private static void persistAsyncLocked() {
        final ExecutorService exec = diskExecutor;
        final File target = stateFile;
        if (exec == null || target == null) return;
        JSONObject root = new JSONObject();
        JSONObject recs = new JSONObject();
        try {
            root.put("savedAt", System.currentTimeMillis());
            for (Map.Entry<String, Holder> e : HOLDERS.entrySet()) {
                JSONObject entry = new JSONObject();
                entry.put("updatedAt", e.getValue().updatedAt);
                entry.put("data", new JSONObject(e.getValue().json));
                recs.put(e.getKey(), entry);
            }
            root.put("records", recs);
        } catch (JSONException e) {
            return;
        }
        final byte[] payload = root.toString().getBytes(StandardCharsets.UTF_8);
        try {
            exec.execute(() -> {
                AtomicFile atomicFile = new AtomicFile(target);
                FileOutputStream out = null;
                try {
                    out = atomicFile.startWrite();
                    out.write(payload);
                    out.flush();
                    atomicFile.finishWrite(out);
                } catch (Throwable t) {
                    if (out != null) {
                        try { atomicFile.failWrite(out); } catch (Throwable ignored) {}
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }
}
