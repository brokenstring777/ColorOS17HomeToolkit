package io.github.c17hometoolkit;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Insets;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;

public final class SettingsActivity extends Activity {
    private static final String SOURCE_URL = "https://github.com/brokenstring777/ColorOS17HomeToolkit";
    private static final Executor RECENTS_EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Executor HEALTH_EXECUTOR = Executors.newSingleThreadExecutor();

    private Button recentsStacked;
    private Button recentsTiled;
    private TextView recentsCurrent;
    private TextView recentsStatus;
    private View recentsStatusContainer;
    private ImageView recentsStatusIcon;
    private ProgressBar recentsProgress;
    private TextView moduleBadge;
    private TextView moduleSummary;
    private TextView healthSummary;
    private TextView healthSymbolLine;
    private LinearLayout healthGroups;
    private volatile String lastHealthSnapshotJson = "";
    private final android.os.Handler healthUiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable healthAutoRefresh = new Runnable() {
        @Override
        public void run() {
            refreshHealth();
            healthUiHandler.postDelayed(this, 4000L);
        }
    };
    private Switch logsSwitch;
    private TextView logsSummary;
    private boolean suppressLogsCallback;
    private int readGeneration;
    private boolean recentsOperationInProgress;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.settings);
        LinearLayout content = findViewById(R.id.content);
        content.setOnApplyWindowInsetsListener((view, insets) -> {
            Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            int padding = getResources().getDimensionPixelSize(R.dimen.c17_page_padding);
            // Recompute from the base token on every inset pass; rotation can reuse this view.
            view.setPadding(padding + bars.left, padding + bars.top,
                    padding + bars.right, padding + bars.bottom);
            return insets;
        });
        recentsStacked = findViewById(R.id.recents_stacked);
        recentsTiled = findViewById(R.id.recents_tiled);
        recentsCurrent = findViewById(R.id.recents_current);
        recentsStatus = findViewById(R.id.recents_status);
        recentsStatusContainer = findViewById(R.id.recents_status_container);
        recentsStatusIcon = findViewById(R.id.recents_status_icon);
        recentsProgress = findViewById(R.id.recents_progress);
        moduleBadge = findViewById(R.id.module_badge);
        moduleSummary = findViewById(R.id.module_summary);
        healthSummary = findViewById(R.id.health_summary);
        healthSymbolLine = findViewById(R.id.health_symbol_line);
        healthGroups = findViewById(R.id.health_groups);
        findViewById(R.id.health_refresh).setOnClickListener(view -> {
            pingHookedProcesses();
            refreshHealth();
            healthUiHandler.postDelayed(this::refreshHealth, 350L);
        });
        recentsStacked.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.STACKED));
        recentsTiled.setOnClickListener(view -> applyRecentsStyle(RecentsStyle.TILED));
        findViewById(R.id.copy_diagnostics).setOnClickListener(view -> copyDiagnostics());
        findViewById(R.id.open_source).setOnClickListener(view -> openSource());
        ((TextView) findViewById(R.id.version_line)).setText(getString(R.string.version_line, moduleVersion()));

        bindFixRow(R.id.fix_trigger_panel, R.string.always_on_trigger_panel);
        bindFixRow(R.id.fix_landscape, R.string.always_on_fix_landscape);
        bindFixRow(R.id.fix_home_surface, R.string.always_on_defer_home_surface);
        bindFixRow(R.id.fix_default_home, R.string.always_on_keep_default_home);
        bindFixRow(R.id.fix_niagara, R.string.always_on_niagara_a11y);
        bindFixRow(R.id.fix_gestures, R.string.always_on_skip_gestures);
        bindFixRow(R.id.fix_skip_buttons, R.string.always_on_skip_buttons);

        logsSwitch = findViewById(R.id.logs_switch);
        logsSummary = findViewById(R.id.logs_summary);
        // Push persisted local switch state to Settings.Global via the live system_server relay on open.
        ModuleSettings.pushLogsBroadcast(this, ModuleSettings.logsEnabled(this));
        logsSwitch.setOnCheckedChangeListener((button, checked) -> {
            if (suppressLogsCallback) return;
            ModuleSettings.setLogsEnabled(this, checked);
            renderLogsState();
        });
        renderLogsState();
        updateModuleCard();
        pingHookedProcesses();
        refreshHealth();
        healthUiHandler.postDelayed(this::refreshHealth, 350L);
    }

    private void bindFixRow(int rowId, int textId) {
        View row = findViewById(rowId);
        TextView text = row.findViewById(R.id.fix_text);
        text.setText(textId);
        row.setContentDescription(text.getText());
        // Static information stays in normal reading order without adding focus stops.
        row.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        row.setFocusable(false);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderLogsState();
        updateModuleCard();
        pingHookedProcesses();
        refreshHealth();
        refreshRecentsStyle();
        healthUiHandler.removeCallbacks(healthAutoRefresh);
        healthUiHandler.postDelayed(this::refreshHealth, 350L);
        healthUiHandler.postDelayed(healthAutoRefresh, 4000L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        healthUiHandler.removeCallbacks(healthAutoRefresh);
    }

    private void renderLogsState() {
        boolean enabled = ModuleSettings.logsEnabled(this);
        suppressLogsCallback = true;
        logsSwitch.setChecked(enabled);
        suppressLogsCallback = false;
        logsSwitch.setContentDescription(getString(R.string.logs_title) + "："
                + getString(enabled ? R.string.logs_state_on : R.string.logs_state_off));
        logsSummary.setText(enabled ? R.string.logs_summary : R.string.logs_summary_off);
    }

    private void updateModuleCard() {
        PackageInfo launcher = findStockLauncher();
        if (launcher == null) {
            moduleBadge.setText(R.string.module_launcher_missing);
            moduleBadge.setTextColor(getColor(R.color.c17_warning));
            moduleBadge.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_info, 0, 0, 0);
            moduleSummary.setText(R.string.module_summary_missing);
            return;
        }
        moduleBadge.setText(R.string.module_detected);
        moduleBadge.setTextColor(getColor(R.color.c17_success));
        moduleBadge.setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_check, 0, 0, 0);
        String versionName = launcher.versionName == null ? "?" : launcher.versionName;
        moduleSummary.setText(getString(R.string.module_summary, launcher.packageName,
                versionName, launcher.getLongVersionCode()));
        long launcherCode = launcher.getLongVersionCode();
        if (!LauncherSymbols.isKnownVersion(launcherCode)) {
            moduleSummary.append("\n\n" + getString(R.string.module_version_mismatch,
                    versionName, launcher.getLongVersionCode()));
        }
    }

    private static final class ReadResult {
        final String style;
        final boolean readable;

        ReadResult(String style, boolean readable) {
            this.style = style;
            this.readable = readable;
        }
    }

    private void refreshRecentsStyle() {
        if (recentsOperationInProgress) return;
        int generation = ++readGeneration;
        setControlsEnabled(false);
        recentsProgress.setVisibility(View.VISIBLE);
        recentsCurrent.setText(R.string.recents_reading);
        clearSelection();
        showStatus(R.string.recents_reading, R.drawable.ic_progress, false);
        recentsStatusContainer.setVisibility(View.GONE);
        RECENTS_EXECUTOR.execute(() -> {
            ReadResult result = readRecentsStyle();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || generation != readGeneration) return;
                renderRecentsRead(result);
                recentsStatusContainer.setVisibility(result.readable ? View.GONE : View.VISIBLE);
            });
        });
    }

    private ReadResult readRecentsStyle() {
        try {
            return new ReadResult(Settings.Secure.getString(getContentResolver(), RecentsStyle.KEY), true);
        } catch (RuntimeException e) {
            return new ReadResult(null, false);
        }
    }

    private void renderRecentsRead(ReadResult result) {
        recentsProgress.setVisibility(View.GONE);
        setControlsEnabled(true);
        if (!result.readable) {
            clearSelection();
            recentsCurrent.setText(R.string.recents_read_unavailable);
            showStatus(R.string.recents_read_unavailable, R.drawable.ic_error, true);
            return;
        }
        int label = RecentsStyle.STACKED.equals(result.style) ? R.string.recents_stacked
                : RecentsStyle.TILED.equals(result.style) ? R.string.recents_tiled
                : result.style == null ? R.string.recents_default : R.string.recents_unknown;
        recentsCurrent.setText(getString(R.string.recents_current, getString(label)));
        recentsStacked.setSelected(RecentsStyle.STACKED.equals(result.style));
        recentsTiled.setSelected(RecentsStyle.TILED.equals(result.style));
        updateSelectionDescriptions();
        updateSelectionIcons();
    }

    private void applyRecentsStyle(String style) {
        if (recentsOperationInProgress) return;
        recentsOperationInProgress = true;
        readGeneration++;
        setControlsEnabled(false);
        recentsProgress.setVisibility(View.VISIBLE);
        showStatus(R.string.recents_applying, R.drawable.ic_progress, false);
        String launcher = stockLauncherPackage();
        RECENTS_EXECUTOR.execute(() -> {
            RecentsStyle.Result result = RecentsStyle.apply(style, launcher, PrivilegedShell::run);
            ReadResult read = readRecentsStyle();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                recentsOperationInProgress = false;
                renderRecentsRead(read);
                int message;
                int icon = R.drawable.ic_check;
                boolean error = false;
                switch (result) {
                    case APPLIED:
                        message = R.string.recents_applied;
                        break;
                    case RELOAD_FAILED:
                        message = R.string.recents_reload_failed;
                        icon = R.drawable.ic_info;
                        error = true;
                        break;
                    case ROOT_UNAVAILABLE:
                        message = R.string.recents_root_unavailable;
                        icon = R.drawable.ic_error;
                        error = true;
                        break;
                    case TIMED_OUT:
                        message = R.string.recents_timed_out;
                        icon = R.drawable.ic_error;
                        error = true;
                        break;
                    default:
                        message = R.string.recents_write_failed;
                        icon = R.drawable.ic_error;
                        error = true;
                }
                if (!read.readable) {
                    recentsCurrent.setText(R.string.recents_read_unavailable);
                    showStatus(message, icon, true);
                    recentsStatus.append("\n" + getString(R.string.recents_read_unavailable));
                } else {
                    showStatus(message, icon, error);
                }
            });
        });
    }

    private void showStatus(int message, int icon, boolean error) {
        recentsStatusContainer.setVisibility(View.VISIBLE);
        recentsStatusContainer.setSelected(error);
        recentsStatus.setActivated(!error);
        recentsStatus.setText(message);
        recentsStatusIcon.setImageResource(icon);
        recentsStatusIcon.setImageTintList(ColorStateList.valueOf(getColor(
                error ? R.color.c17_status_error : R.color.c17_status_success)));
        recentsStatus.setTextColor(getColor(error ? R.color.c17_error : R.color.c17_text_primary));
    }

    private void setControlsEnabled(boolean enabled) {
        recentsStacked.setEnabled(enabled);
        recentsTiled.setEnabled(enabled);
    }

    private void clearSelection() {
        recentsStacked.setSelected(false);
        recentsTiled.setSelected(false);
        updateSelectionDescriptions();
        updateSelectionIcons();
    }

    private void updateSelectionIcons() {
        int padding = getResources().getDimensionPixelSize(R.dimen.c17_button_icon_padding);
        recentsStacked.setCompoundDrawablesRelativeWithIntrinsicBounds(
                recentsStacked.isSelected() ? R.drawable.ic_check : 0, 0, 0, 0);
        recentsTiled.setCompoundDrawablesRelativeWithIntrinsicBounds(
                recentsTiled.isSelected() ? R.drawable.ic_check : 0, 0, 0, 0);
        recentsStacked.setCompoundDrawablePadding(padding);
        recentsTiled.setCompoundDrawablePadding(padding);
    }

    private void updateSelectionDescriptions() {
        recentsStacked.setContentDescription(getString(R.string.recents_stacked)
                + (recentsStacked.isSelected() ? getString(R.string.recents_selected) : ""));
        recentsTiled.setContentDescription(getString(R.string.recents_tiled)
                + (recentsTiled.isSelected() ? getString(R.string.recents_selected) : ""));
    }

    /** Stock launcher package installed on this device; the first one is the reload fallback. */
    private String stockLauncherPackage() {
        PackageInfo launcher = findStockLauncher();
        return launcher != null ? launcher.packageName : RecentsStyle.LAUNCHER_PACKAGES[0];
    }

    private PackageInfo findStockLauncher() {
        for (String pkg : RecentsStyle.LAUNCHER_PACKAGES) {
            try {
                return getPackageManager().getPackageInfo(pkg, 0);
            } catch (PackageManager.NameNotFoundException | SecurityException ignored) {
                // Try the next candidate.
            }
        }
        return null;
    }

    private String readDefaultHomePackage() {
        try {
            String raw = Settings.Secure.getString(getContentResolver(),
                    NiagaraCompatPolicy.DEFAULT_HOME_KEY);
            if (raw == null) return "?";
            android.content.ComponentName home = android.content.ComponentName.unflattenFromString(raw);
            return home == null ? raw : home.getPackageName();
        } catch (SecurityException ignored) {
            return "unreadable";
        }
    }

    private String moduleVersion() {
        try {
            PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            return pi.versionName + " (" + pi.getLongVersionCode() + ")";
        } catch (PackageManager.NameNotFoundException e) {
            return "?";
        }
    }

    private void copyDiagnostics() {
        HEALTH_EXECUTOR.execute(() -> {
            String freshHealth = fetchHealthSnapshotJson();
            String finalSnapshot = freshHealth != null ? freshHealth : lastHealthSnapshotJson;
            String style;
            try {
                style = Settings.Secure.getString(getContentResolver(), RecentsStyle.KEY);
            } catch (SecurityException e) {
                style = "unreadable";
            }
            PackageInfo launcher = findStockLauncher();
            String launcherPackage = launcher != null ? launcher.packageName : "?";
            String launcherScope = launcher != null ? launcherPackage : "com.android.launcher / com.oppo.launcher";
            String report = "ColorOS 17 Home Toolkit " + moduleVersion()
                    + "\ndevice=" + Build.MODEL + " sdk=" + Build.VERSION.SDK_INT
                    + " rom=" + Build.DISPLAY
                    + "\nstockLauncher=" + launcherPackage
                    + " versionName=" + (launcher == null || launcher.versionName == null ? "?" : launcher.versionName)
                    + " versionCode=" + (launcher == null ? "?" : Long.toString(launcher.getLongVersionCode()))
                    + "\ndefaultHome=" + readDefaultHomePackage()
                    + "\nrecentsStyle=" + (style == null ? "default" : style)
                    + "\nrecommendedLsposedScope=" + launcherScope + " + android (stored as 'system' in LSPosed 2.x)"
                    + "\nhookHealthSnapshot=" + (finalSnapshot == null || finalSnapshot.isEmpty()
                            ? "(unavailable: module UI process not enabled in LSPosed or providers not running)" : finalSnapshot);
            runOnUiThread(() -> {
                ClipboardManager clipboard = getSystemService(ClipboardManager.class);
                if (clipboard == null || isFinishing() || isDestroyed()) {
                    Toast.makeText(this, R.string.diagnostics_failed, Toast.LENGTH_LONG).show();
                    return;
                }
                clipboard.setPrimaryClip(ClipData.newPlainText("C17HomeToolkit", report));
                Toast.makeText(this, R.string.diagnostics_copied, Toast.LENGTH_SHORT).show();
            });
        });
    }

    private String fetchHealthSnapshotJson() {
        try {
            android.os.Bundle res = getContentResolver().call(
                    android.net.Uri.parse("content://" + HealthProvider.URI_AUTHORITY), HealthProvider.METHOD_SNAPSHOT, null, null);
            if (res != null && res.getBoolean("ok", false)) {
                String json = res.getString("snapshot");
                if (json != null && !json.isEmpty()) {
                    lastHealthSnapshotJson = json;
                    return json;
                }
            }
        } catch (Throwable ignored) {
            // Provider may not be running yet or package UID not allowed before module is enabled.
        }
        return null;
    }

    private void pingHookedProcesses() {
        for (String pkg : new String[]{"android", DefaultHomePolicy.STOCK, DefaultHomePolicy.STOCK_ALT}) {
            try {
                Intent ping = new Intent(HealthTracker.ACTION_HEALTH_PING);
                ping.setPackage(pkg);
                sendBroadcast(ping);
            } catch (Throwable ignored) {
            }
        }
    }

    private void refreshHealth() {
        HEALTH_EXECUTOR.execute(() -> {
            final String json = fetchHealthSnapshotJson();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                renderHealth(json);
            });
        });
    }

    private void renderHealth(String jsonText) {
        org.json.JSONObject launcherRecord = null;
        org.json.JSONObject systemRecord = null;
        try {
            if (jsonText != null && !jsonText.isEmpty()) {
                org.json.JSONArray records = new org.json.JSONObject(jsonText).optJSONArray("records");
                if (records != null) {
                    for (int i = 0; i < records.length(); i++) {
                        org.json.JSONObject rec = records.optJSONObject(i);
                        org.json.JSONObject data = rec == null ? null : rec.optJSONObject("data");
                        if (data == null) continue;
                        String role = data.optString("role", "");
                        if ("launcher".equals(role) && (launcherRecord == null
                                || rec.optLong("lastReportWallMs", 0) > launcherRecord.optLong("lastReportWallMs", 0))) {
                            launcherRecord = rec;
                        } else if ("system_server".equals(role) && (systemRecord == null
                                || rec.optLong("lastReportWallMs", 0) > systemRecord.optLong("lastReportWallMs", 0))) {
                            systemRecord = rec;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        String launcherSummary = summarizeHealthRecord("系统桌面", launcherRecord);
        String systemSummary = summarizeHealthRecord("系统框架", systemRecord);
        healthSummary.setText(launcherSummary + "\n" + systemSummary);

        if (launcherRecord != null) {
            org.json.JSONObject data = launcherRecord.optJSONObject("data");
            org.json.JSONObject env = data != null ? data.optJSONObject("env") : null;
            if (env != null) {
                String versionName = env.optString("launcherVersionName", "?");
                long versionCode = env.optLong("launcherVersionCode", 0L);
                String baseText = getString(R.string.health_symbol_format,
                        versionName, versionCode, env.optString("symbolLabel", "unknown"),
                        env.optInt("symbolNonEmpty", 0), env.optInt("symbolTotal", 0),
                        countInstalledGroups(launcherRecord), countHookGroups(launcherRecord));
                String shapeSummary = env.optString("symbolShapeSummary", "");
                if (shapeSummary != null && !shapeSummary.isEmpty()) {
                    baseText += "\n形状自检：" + shapeSummary;
                }
                String resolveSummary = env.optString("symbolResolveSummary", "");
                if (resolveSummary != null && !resolveSummary.isEmpty()) {
                    baseText += "\n符号来源：" + resolveSummary;
                }
                String failedKeys = env.optString("symbolShapeFailedKeys", "");
                if (failedKeys != null && !failedKeys.isEmpty()) {
                    baseText += "\n未通过键：" + failedKeys;
                }
                healthSymbolLine.setText(baseText);
            } else {
                healthSymbolLine.setText("");
            }
        } else {
            healthSymbolLine.setText("");
        }

        healthGroups.removeAllViews();
        if (launcherRecord != null) appendGroupHeader("桌面进程分组");
        appendGroupsFromRecord(launcherRecord);
        if (systemRecord != null) {
            appendGroupHeader("系统框架分组");
            appendGroupsFromRecord(systemRecord);
        }
    }

    private String summarizeHealthRecord(String label, org.json.JSONObject rec) {
        if (rec == null) {
            return HealthSummaryPolicy.summarizeProcess(label, false, false, null);
        }
        org.json.JSONObject data = rec.optJSONObject("data");
        org.json.JSONArray groups = data == null ? null : data.optJSONArray("groups");
        java.util.List<String> statuses = new java.util.ArrayList<>();
        if (groups != null) {
            for (int i = 0; i < groups.length(); i++) {
                org.json.JSONObject g = groups.optJSONObject(i);
                if (g != null) statuses.add(g.optString("status", ""));
            }
        }
        boolean alive = rec.optBoolean("alive", false);
        return HealthSummaryPolicy.summarizeProcess(label, true, alive, statuses);
    }

    private int countHookGroups(org.json.JSONObject rec) {
        org.json.JSONObject data = rec.optJSONObject("data");
        org.json.JSONArray groups = data == null ? null : data.optJSONArray("groups");
        if (groups == null) return 0;
        int n = 0;
        for (int i = 0; i < groups.length(); i++) {
            org.json.JSONObject g = groups.optJSONObject(i);
            if (g != null && !"l_entry_triggers".equals(g.optString("id", ""))) n++;
        }
        return n;
    }

    private int countInstalledGroups(org.json.JSONObject rec) {
        org.json.JSONObject data = rec.optJSONObject("data");
        org.json.JSONArray groups = data == null ? null : data.optJSONArray("groups");
        if (groups == null) return 0;
        int n = 0;
        for (int i = 0; i < groups.length(); i++) {
            org.json.JSONObject g = groups.optJSONObject(i);
            if (g != null && !"l_entry_triggers".equals(g.optString("id", ""))
                    && InstallStatusPolicy.INSTALLED.equals(g.optString("status", ""))) n++;
        }
        return n;
    }

    private void appendGroupHeader(String title) {
        TextView header = new TextView(this);
        header.setText(title);
        header.setTextSize(13f);
        header.setTextColor(getColor(R.color.c17_text_primary));
        header.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(8), 0, dp(4));
        header.setLayoutParams(lp);
        healthGroups.addView(header);
    }

    private void appendGroupsFromRecord(org.json.JSONObject rec) {
        org.json.JSONObject data = rec.optJSONObject("data");
        org.json.JSONArray groups = data == null ? null : data.optJSONArray("groups");
        if (groups == null || groups.length() == 0) return;
        for (int i = 0; i < groups.length(); i++) {
            org.json.JSONObject g = groups.optJSONObject(i);
            if (g == null) continue;
            String id = g.optString("id", "?");
            String label = g.optString("label", id);
            String status = g.optString("status", "");
            String zh = InstallStatusPolicy.statusLabelZh(status);
            int level = HealthSummaryPolicy.levelForStatus(status);
            int color = getColor(level == HealthSummaryPolicy.LEVEL_OK ? R.color.c17_success
                    : level == HealthSummaryPolicy.LEVEL_WARN ? R.color.c17_warning
                    : level == HealthSummaryPolicy.LEVEL_ERROR ? R.color.c17_error
                    : R.color.c17_text_secondary);

            TextView row = new TextView(this);
            row.setText("[" + zh + "] " + label + " (" + g.optInt("hooks", 0) + " hooks, "
                    + g.optInt("attempts", 0) + "次)");
            row.setTextSize(12.5f);
            row.setTextColor(color);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.setMargins(0, dp(3), 0, 0);
            row.setLayoutParams(rowLp);
            healthGroups.addView(row);

            String detail = g.optString("detail", "");
            int runtimeErrors = g.optInt("runtimeErrors", 0);
            if ((detail != null && !detail.isEmpty() && !detail.startsWith("hooks="))
                    || runtimeErrors > 0) {
                TextView detailView = new TextView(this);
                detailView.setText(detail + (runtimeErrors > 0 ? " | 运行期异常累计 " + runtimeErrors + " 次" : ""));
                detailView.setTextSize(11f);
                detailView.setTextColor(getColor(R.color.c17_text_secondary));
                detailView.setMaxLines(3);
                detailView.setEllipsize(android.text.TextUtils.TruncateAt.END);
                LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dLp.setMargins(0, dp(1), 0, dp(3));
                detailView.setLayoutParams(dLp);
                healthGroups.addView(detailView);
            }
        }
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void openSource() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(SOURCE_URL)));
        } catch (ActivityNotFoundException e) {
            Toast.makeText(this, R.string.no_browser, Toast.LENGTH_LONG).show();
        }
    }
}
