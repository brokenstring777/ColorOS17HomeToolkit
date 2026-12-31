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
    private ProgressBar statusProgress;
    private TextView statusBadge;
    private TextView statusHeadline;
    private TextView metaLauncherVersion;
    private TextView metaLauncherNote;
    private TextView metaFixesStatus;
    private View statusActionBox;
    private TextView statusActionText;
    private View healthToggleRow;
    private TextView healthToggleSummary;
    private ImageView healthToggleChevron;
    private View healthDetailContainer;
    private View fixesToggleRow;
    private ImageView fixesToggleChevron;
    private View fixesDetailContainer;
    private TextView healthSummary;
    private TextView healthSymbolLine;
    private LinearLayout healthGroups;
    private boolean healthExpanded;
    private boolean fixesExpanded;
    private boolean initialHealthCheckSettled;
    private volatile String lastHealthSnapshotJson = "";
    private final android.os.Handler healthUiHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable healthDelayedRefresh = this::refreshHealth;
    private final Runnable healthSecondRefresh = this::refreshHealth;
    private final Runnable settleHealthCheck = () -> {
        if (!initialHealthCheckSettled) {
            initialHealthCheckSettled = true;
            refreshHealth();
        }
    };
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
        statusProgress = findViewById(R.id.status_progress);
        statusBadge = findViewById(R.id.status_badge);
        statusHeadline = findViewById(R.id.status_headline);
        metaLauncherVersion = findViewById(R.id.meta_launcher_version);
        metaLauncherNote = findViewById(R.id.meta_launcher_note);
        metaFixesStatus = findViewById(R.id.meta_fixes_status);
        statusActionBox = findViewById(R.id.status_action_box);
        statusActionText = findViewById(R.id.status_action_text);
        healthToggleRow = findViewById(R.id.health_toggle_row);
        healthToggleSummary = findViewById(R.id.health_toggle_summary);
        healthToggleChevron = findViewById(R.id.health_toggle_chevron);
        healthDetailContainer = findViewById(R.id.health_detail_container);
        fixesToggleRow = findViewById(R.id.fixes_toggle_row);
        fixesToggleChevron = findViewById(R.id.fixes_toggle_chevron);
        fixesDetailContainer = findViewById(R.id.fixes_detail_container);
        healthSummary = findViewById(R.id.health_summary);
        healthSymbolLine = findViewById(R.id.health_symbol_line);
        healthGroups = findViewById(R.id.health_groups);

        healthToggleRow.setOnClickListener(view -> setHealthExpanded(!healthExpanded, true));
        fixesToggleRow.setOnClickListener(view -> setFixesExpanded(!fixesExpanded, true));
        setHealthExpanded(false, false);
        setFixesExpanded(false, false);

        findViewById(R.id.health_refresh).setOnClickListener(view -> {
            initialHealthCheckSettled = false;
            pingHookedProcesses();
            refreshHealth();
            healthUiHandler.removeCallbacks(healthDelayedRefresh);
            healthUiHandler.removeCallbacks(healthSecondRefresh);
            healthUiHandler.removeCallbacks(settleHealthCheck);
            healthUiHandler.postDelayed(healthDelayedRefresh, 350L);
            healthUiHandler.postDelayed(healthSecondRefresh, 650L);
            healthUiHandler.postDelayed(settleHealthCheck, 900L);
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
        healthUiHandler.removeCallbacks(healthDelayedRefresh);
        healthUiHandler.removeCallbacks(healthSecondRefresh);
        healthUiHandler.removeCallbacks(settleHealthCheck);
        healthUiHandler.postDelayed(healthDelayedRefresh, 350L);
        healthUiHandler.postDelayed(healthSecondRefresh, 650L);
        healthUiHandler.postDelayed(settleHealthCheck, 900L);
        healthUiHandler.postDelayed(healthAutoRefresh, 4000L);
    }

    @Override
    protected void onPause() {
        super.onPause();
        healthUiHandler.removeCallbacks(healthAutoRefresh);
        healthUiHandler.removeCallbacks(healthDelayedRefresh);
        healthUiHandler.removeCallbacks(healthSecondRefresh);
        healthUiHandler.removeCallbacks(settleHealthCheck);
    }

    private void setHealthExpanded(boolean expanded, boolean animate) {
        healthExpanded = expanded;
        toggleSection(healthToggleRow, healthDetailContainer, healthToggleChevron, expanded, animate);
    }

    private void setFixesExpanded(boolean expanded, boolean animate) {
        fixesExpanded = expanded;
        toggleSection(fixesToggleRow, fixesDetailContainer, fixesToggleChevron, expanded, animate);
    }

    private void toggleSection(View row, View container, ImageView chevron, boolean expanded, boolean animate) {
        container.setVisibility(expanded ? View.VISIBLE : View.GONE);
        float targetRotation = expanded ? 180f : 0f;
        float animScale = Settings.Global.getFloat(
                getContentResolver(), Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        chevron.animate().cancel();
        if (animate && animScale > 0f) {
            chevron.animate().rotation(targetRotation).setDuration(150L).start();
        } else {
            chevron.setRotation(targetRotation);
        }
        row.setStateDescription(getString(expanded ? R.string.details_collapse_hint : R.string.details_expand_hint));
    }

    private void renderLogsState() {
        boolean enabled = ModuleSettings.logsEnabled(this);
        suppressLogsCallback = true;
        logsSwitch.setChecked(enabled);
        suppressLogsCallback = false;
        logsSwitch.setContentDescription(getString(R.string.logs_title) + "："
                + getString(enabled ? R.string.logs_state_on : R.string.logs_state_off));
        logsSummary.setText(enabled ? R.string.logs_summary_compact_on : R.string.logs_summary_compact_off);
    }

    private void updateModuleCard() {
        PackageInfo launcher = findStockLauncher();
        if (launcher == null) {
            metaLauncherVersion.setText(R.string.status_launcher_missing);
            metaLauncherVersion.setTextColor(getColor(R.color.c17_warning));
            metaLauncherNote.setVisibility(View.GONE);
            applyBadge(R.string.status_launcher_missing, R.drawable.bg_badge_warning,
                    R.drawable.ic_info, R.color.c17_warning);
            statusHeadline.setText(R.string.module_summary_missing);
            return;
        }
        String versionName = launcher.versionName == null ? "?" : launcher.versionName;
        long launcherCode = launcher.getLongVersionCode();
        metaLauncherVersion.setText(versionName + " (" + launcherCode + ")");
        metaLauncherVersion.setTextColor(getColor(R.color.c17_text_primary));
        metaLauncherNote.setVisibility(LauncherSymbols.isKnownVersion(launcherCode) ? View.GONE : View.VISIBLE);
    }

    private void applyBadge(int textRes, int bgRes, int iconRes, int colorRes) {
        int color = getColor(colorRes);
        statusBadge.setText(textRes);
        statusBadge.setTextColor(color);
        statusBadge.setBackgroundResource(bgRes);
        statusBadge.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0);
        statusBadge.setCompoundDrawableTintList(ColorStateList.valueOf(color));
    }

    private void showStatusAction(String text, boolean warningStyle) {
        statusActionBox.setBackgroundResource(warningStyle ? R.drawable.bg_notice_warning : R.drawable.bg_notice);
        statusActionText.setText(text);
        statusActionBox.setVisibility(View.VISIBLE);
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
        recentsCurrent.setText(getString(R.string.recents_current_short, getString(label)));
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
                    + "\nrecommendedLsposedScope=" + launcherScope + " + android (stored as 'system' in LSPosed 2.x), optional " + LaunchBridgePolicy.NIAGARA_PKG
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
        for (String pkg : new String[]{"android", DefaultHomePolicy.STOCK, DefaultHomePolicy.STOCK_ALT, LaunchBridgePolicy.NIAGARA_PKG}) {
            try {
                Intent ping = new Intent(HealthTracker.ACTION_HEALTH_PING);
                ping.setPackage(pkg);
                if (Build.VERSION.SDK_INT >= 34) {
                    Bundle opts = android.app.BroadcastOptions.makeBasic()
                            .setShareIdentityEnabled(true).toBundle();
                    sendBroadcast(ping, null, opts);
                } else {
                    sendBroadcast(ping);
                }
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
        org.json.JSONObject niagaraRecord = null;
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
                        } else if ("niagara".equals(role) && (niagaraRecord == null
                                || rec.optLong("lastReportWallMs", 0) > niagaraRecord.optLong("lastReportWallMs", 0))) {
                            niagaraRecord = rec;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }

        ProcessStats launcherStats = inspectRecord(launcherRecord);
        ProcessStats systemStats = inspectRecord(systemRecord);
        ProcessStats niagaraStats = inspectRecord(niagaraRecord);
        if (launcherStats.reported && systemStats.reported && launcherStats.alive && systemStats.alive) {
            initialHealthCheckSettled = true;
        }
        boolean waitingForLive = HealthSummaryPolicy.isWaitingForLiveCheck(
                initialHealthCheckSettled,
                launcherStats.reported, launcherStats.alive,
                systemStats.reported, systemStats.alive);

        if (waitingForLive) {
            healthSummary.setText(R.string.status_summary_checking);
        } else {
            String launcherSummary = summarizeHealthRecord("系统桌面", launcherRecord);
            String systemSummary = summarizeHealthRecord("系统框架", systemRecord);
            String niagaraSummary = niagaraRecord != null
                    ? summarizeHealthRecord("Niagara(可选)", niagaraRecord)
                    : "Niagara(可选)：未勾选/未上报（零注入原生模式）";
            healthSummary.setText(launcherSummary + "\n" + systemSummary + "\n" + niagaraSummary);
        }

        renderHeroStatus(launcherRecord, systemRecord, launcherStats, systemStats, waitingForLive);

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
                boolean breakerTripped = env.optBoolean("breakerTripped", false);
                baseText += "\n增强熔断态：" + (breakerTripped
                        ? "已触发（已退回基础桥与防黑屏守卫）" : "正常（未触发）");
                healthSymbolLine.setText(baseText);
                healthSymbolLine.setVisibility(View.VISIBLE);
            } else {
                healthSymbolLine.setText("");
                healthSymbolLine.setVisibility(View.GONE);
            }
        } else {
            healthSymbolLine.setText("");
            healthSymbolLine.setVisibility(View.GONE);
        }

        healthGroups.removeAllViews();
        if (launcherRecord == null && systemRecord == null && niagaraRecord == null) {
            TextView empty = new TextView(this);
            empty.setText(R.string.details_no_report_yet);
            empty.setTextSize(12f);
            empty.setTextColor(getColor(R.color.c17_text_secondary));
            empty.setLineSpacing(dp(2), 1f);
            healthGroups.addView(empty);
        } else {
            if (launcherRecord != null) {
                appendGroupHeader("桌面进程分组");
                appendGroupsFromRecord(launcherRecord);
            }
            if (systemRecord != null) {
                appendGroupHeader("系统框架分组");
                appendGroupsFromRecord(systemRecord);
            }
            if (niagaraRecord != null) {
                appendGroupHeader("Niagara 可选作用域分组");
                appendGroupsFromRecord(niagaraRecord);
            } else {
                appendGroupHeader("Niagara 可选作用域（bitpit.launcher）");
                TextView optNote = new TextView(this);
                optNote.setText("未勾选或尚未上报，当前保持零注入原生启动模式（核心修复与回桌弹簧不受影响）。");
                optNote.setTextSize(11.5f);
                optNote.setTextColor(getColor(R.color.c17_text_secondary));
                optNote.setLineSpacing(dp(2), 1f);
                healthGroups.addView(optNote);
            }
        }
    }

    private static final class ProcessStats {
        boolean reported;
        boolean alive;
        int total;
        int ok;
        int bad;
        int degraded;
        int gated;
        final java.util.List<String> badLabels = new java.util.ArrayList<>();
        final java.util.List<String> degradedLabels = new java.util.ArrayList<>();
    }

    private ProcessStats inspectRecord(org.json.JSONObject rec) {
        ProcessStats s = new ProcessStats();
        if (rec == null) return s;
        s.reported = true;
        s.alive = rec.optBoolean("alive", false);
        org.json.JSONObject data = rec.optJSONObject("data");
        org.json.JSONArray groups = data == null ? null : data.optJSONArray("groups");
        if (groups == null) return s;
        for (int i = 0; i < groups.length(); i++) {
            org.json.JSONObject g = groups.optJSONObject(i);
            if (g == null) continue;
            s.total++;
            String status = g.optString("status", "");
            String label = g.optString("label", g.optString("id", "?"));
            int level = HealthSummaryPolicy.levelForStatus(status);
            if (level == HealthSummaryPolicy.LEVEL_OK) {
                s.ok++;
            } else if (level == HealthSummaryPolicy.LEVEL_ERROR) {
                s.bad++;
                s.badLabels.add(label);
            } else if (InstallStatusPolicy.INACTIVE.equals(status)) {
                s.gated++;
            } else if (level == HealthSummaryPolicy.LEVEL_WARN) {
                s.degraded++;
                s.degradedLabels.add(label);
            }
        }
        return s;
    }

    private String formatShortList(java.util.List<String> items) {
        if (items.isEmpty()) return "";
        int limit = Math.min(items.size(), 3);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < limit; i++) {
            if (i > 0) sb.append("、");
            sb.append(items.get(i));
        }
        if (items.size() > limit) {
            sb.append(" ").append(getString(R.string.status_more_items, items.size()));
        }
        return sb.toString();
    }

    private String formatProcessCompact(ProcessStats s) {
        if (!s.reported) return getString(R.string.status_proc_missing);
        if (s.bad > 0) return getString(R.string.status_proc_issue, s.bad);
        if (!s.alive) {
            return s.total > 0
                    ? getString(R.string.status_proc_offline, s.ok, s.total)
                    : getString(R.string.status_proc_offline_short);
        }
        if (s.degraded > 0) return getString(R.string.status_proc_warn, s.degraded);
        if (s.gated > 0) return getString(R.string.status_proc_gated, s.ok, s.gated);
        return getString(R.string.status_proc_ok, s.ok, s.total);
    }

    private void renderHeroStatus(org.json.JSONObject launcherRecord, org.json.JSONObject systemRecord,
                                  ProcessStats l, ProcessStats s, boolean waitingForLive) {
        int totalGroups = l.total + s.total;
        int totalOk = l.ok + s.ok;
        int totalBad = l.bad + s.bad;
        int totalDegraded = l.degraded + s.degraded;
        int totalGated = l.gated + s.gated;

        boolean launcherMissing = findStockLauncher() == null;
        if (statusProgress != null) {
            statusProgress.setVisibility(!launcherMissing && waitingForLive ? View.VISIBLE : View.GONE);
        }

        // Always keep collapsible row summary fresh and semantically colored.
        if (waitingForLive) {
            healthToggleSummary.setText(R.string.status_checking);
            healthToggleSummary.setTextColor(getColor(R.color.c17_text_secondary));
        } else if (!l.reported && !s.reported) {
            healthToggleSummary.setText(R.string.details_health_subtitle_waiting);
            healthToggleSummary.setTextColor(getColor(R.color.c17_text_secondary));
        } else if (totalBad > 0) {
            healthToggleSummary.setText(getString(R.string.details_health_subtitle_issue, totalBad));
            healthToggleSummary.setTextColor(getColor(R.color.c17_error));
        } else if (totalDegraded > 0) {
            healthToggleSummary.setText(getString(R.string.details_health_subtitle_warn, totalDegraded));
            healthToggleSummary.setTextColor(getColor(R.color.c17_warning));
        } else if (!l.reported || !s.reported) {
            healthToggleSummary.setText(R.string.status_proc_missing);
            healthToggleSummary.setTextColor(getColor(R.color.c17_warning));
        } else if (!l.alive || !s.alive) {
            healthToggleSummary.setText(!l.alive && !s.alive
                    ? R.string.status_proc_offline_short
                    : !l.alive ? R.string.status_toggle_launcher_offline
                    : R.string.status_toggle_system_offline);
            healthToggleSummary.setTextColor(getColor(R.color.c17_warning));
        } else {
            healthToggleSummary.setText(getString(R.string.details_health_subtitle_ok, totalOk, totalGroups - totalGated));
            healthToggleSummary.setTextColor(getColor(R.color.c17_success));
        }

        // Meta fixes line.
        if (waitingForLive) {
            metaFixesStatus.setText(R.string.status_meta_fixes_waiting);
            metaFixesStatus.setTextColor(getColor(R.color.c17_text_secondary));
        } else if (!l.reported && !s.reported) {
            metaFixesStatus.setText(R.string.status_proc_missing);
            metaFixesStatus.setTextColor(getColor(R.color.c17_error));
        } else if (l.reported && s.reported && l.alive && s.alive && totalBad == 0 && totalDegraded == 0) {
            metaFixesStatus.setText(getString(R.string.status_meta_fixes_ok, l.ok, s.ok));
            metaFixesStatus.setTextColor(getColor(R.color.c17_success));
        } else {
            metaFixesStatus.setText(getString(R.string.status_meta_fixes_partial,
                    formatProcessCompact(l), formatProcessCompact(s)));
            int colorRes = totalBad > 0 || !l.reported ? R.color.c17_error
                    : (totalDegraded > 0 || !s.reported || !l.alive || !s.alive) ? R.color.c17_warning
                    : R.color.c17_text_primary;
            metaFixesStatus.setTextColor(getColor(colorRes));
        }

        if (launcherMissing) {
            applyBadge(R.string.status_launcher_missing, R.drawable.bg_badge_warning,
                    R.drawable.ic_info, R.color.c17_warning);
            statusHeadline.setText(R.string.module_summary_missing);
            statusActionBox.setVisibility(View.GONE);
            return;
        }

        if (waitingForLive) {
            applyBadge(R.string.status_checking, R.drawable.bg_badge_neutral,
                    0, R.color.c17_text_secondary);
            statusHeadline.setText(R.string.status_summary_checking);
            statusActionBox.setVisibility(View.GONE);
            return;
        }

        if (!l.reported && !s.reported) {
            applyBadge(R.string.status_inactive, R.drawable.bg_badge_error,
                    R.drawable.ic_error, R.color.c17_error);
            statusHeadline.setText(R.string.status_summary_inactive_both);
            showStatusAction(getString(R.string.status_action_both), true);
            return;
        }

        if (!l.reported) {
            applyBadge(R.string.status_inactive, R.drawable.bg_badge_error,
                    R.drawable.ic_error, R.color.c17_error);
            statusHeadline.setText(R.string.status_summary_inactive_launcher);
            showStatusAction(getString(R.string.status_action_launcher), true);
            return;
        }

        if (!s.reported) {
            applyBadge(R.string.status_warning, R.drawable.bg_badge_warning,
                    R.drawable.ic_info, R.color.c17_warning);
            statusHeadline.setText(R.string.status_summary_inactive_system);
            showStatusAction(getString(R.string.status_action_system), false);
            return;
        }

        if (totalBad > 0) {
            java.util.List<String> allBad = new java.util.ArrayList<>(l.badLabels);
            allBad.addAll(s.badLabels);
            applyBadge(R.string.status_error, R.drawable.bg_badge_error,
                    R.drawable.ic_error, R.color.c17_error);
            statusHeadline.setText(getString(R.string.status_summary_issues, totalBad, formatShortList(allBad)));
            showStatusAction(getString(R.string.status_action_issues), true);
            return;
        }

        if (!l.alive || !s.alive) {
            applyBadge(R.string.status_warning, R.drawable.bg_badge_warning,
                    R.drawable.ic_info, R.color.c17_warning);
            String msg = (!l.alive && !s.alive)
                    ? getString(R.string.status_action_dead_both)
                    : !l.alive
                    ? getString(R.string.status_action_dead_launcher, l.ok, l.total)
                    : getString(R.string.status_action_dead_system, s.ok, s.total);
            statusHeadline.setText(msg);
            statusActionBox.setVisibility(View.GONE);
            return;
        }

        if (totalDegraded > 0) {
            java.util.List<String> allDegraded = new java.util.ArrayList<>(l.degradedLabels);
            allDegraded.addAll(s.degradedLabels);
            applyBadge(R.string.status_warning, R.drawable.bg_badge_warning,
                    R.drawable.ic_info, R.color.c17_warning);
            statusHeadline.setText(getString(R.string.status_summary_degraded,
                    totalDegraded, formatShortList(allDegraded)));
            showStatusAction(getString(R.string.status_action_degraded), false);
            return;
        }

        applyBadge(R.string.status_active, R.drawable.bg_badge,
                R.drawable.ic_check, R.color.c17_success);
        if (totalGated > 0) {
            statusHeadline.setText(getString(R.string.status_summary_gated, totalGated));
        } else {
            statusHeadline.setText(R.string.status_summary_all_ok);
        }
        statusActionBox.setVisibility(View.GONE);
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

            TextView statusTag = new TextView(this);
            statusTag.setText(zh);
            statusTag.setTextSize(11f);
            statusTag.setTextColor(color);
            statusTag.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
            statusTag.setPadding(dp(6), dp(2), dp(6), dp(2));
            statusTag.setBackgroundResource(level == HealthSummaryPolicy.LEVEL_OK ? R.drawable.bg_badge
                    : level == HealthSummaryPolicy.LEVEL_WARN ? R.drawable.bg_badge_warning
                    : level == HealthSummaryPolicy.LEVEL_ERROR ? R.drawable.bg_badge_error
                    : R.drawable.bg_badge_neutral);

            TextView labelView = new TextView(this);
            labelView.setText(label + " (" + g.optInt("hooks", 0) + " hooks, "
                    + g.optInt("attempts", 0) + "次)");
            labelView.setTextSize(12f);
            labelView.setTextColor(getColor(R.color.c17_text_primary));
            LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            labelLp.setMargins(dp(8), 0, 0, 0);
            labelView.setLayoutParams(labelLp);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rowLp.setMargins(0, dp(6), 0, dp(2));
            row.setLayoutParams(rowLp);
            row.addView(statusTag);
            row.addView(labelView);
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
                dLp.setMargins(dp(4), dp(2), 0, dp(4));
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
