package com.gathin.tvhome;

import android.app.ActivityManager;
import android.app.Dialog;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Glass-style "Apps recientes" (Alt+Tab) modal for the top bar.
 * Shows recently used apps (combining UsageStatsManager when granted and LastOpened),
 * lets the user switch to any app with OK, open App Info / Force Stop with long-press OK,
 * or free background RAM across all user apps (excluding launcher and VPN) with "Cerrar todas".
 * Runs strictly on demand when opened: zero background services or polling.
 */
final class RecentAppsDialog {
    private static final String PREFS = "recent_apps_state";
    private static final String KEY_CLEARED_AT = "cleared_at";
    private static final int MAX_RECENTS = 6;

    private static Dialog activeDialog;

    private RecentAppsDialog() {}

    static void dismissCurrent() {
        if (activeDialog != null && activeDialog.isShowing()) {
            try {
                activeDialog.dismiss();
            } catch (Exception ignored) {
            }
        }
        activeDialog = null;
    }

    private static final class RecentEntry {
        final String pkg;
        final String label;
        final Drawable icon;
        final long lastUsed;

        RecentEntry(String pkg, String label, Drawable icon, long lastUsed) {
            this.pkg = pkg;
            this.label = label;
            this.icon = icon;
            this.lastUsed = lastUsed;
        }
    }

    static void show(Context context, String vpnApp, boolean reducedMotion) {
        dismissCurrent();
        float dp = context.getResources().getDisplayMetrics().density;

        Dialog dialog = new Dialog(context);
        activeDialog = dialog;
        dialog.setOnDismissListener(d -> {
            if (activeDialog == dialog) activeDialog = null;
        });
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        int padH = Math.round(26 * dp);
        int padV = Math.round(22 * dp);
        root.setPadding(padH, padV, padH, padV);

        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setColor(0xEB101522);
        panelBg.setCornerRadius(22 * dp);
        panelBg.setStroke(Math.round(1 * dp), 0x38FFFFFF);
        root.setBackground(panelBg);

        // Header row: Title + RAM pill + "Cerrar todas" button
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.bottomMargin = Math.round(18 * dp);
        header.setLayoutParams(hlp);

        TextView title = new TextView(context);
        title.setText(R.string.recent_apps);
        title.setTextColor(Color.WHITE);
        title.setTextSize(21);
        title.setTypeface(UiFont.get(context, R.string.font_medium));
        header.addView(title);

        TextView ramBadge = new TextView(context);
        ramBadge.setText(formatFreeRam(context));
        ramBadge.setTextColor(0xCCFFFFFF);
        ramBadge.setTextSize(12);
        ramBadge.setTypeface(UiFont.get(context, R.string.font_medium));
        int rbH = Math.round(10 * dp);
        int rbV = Math.round(4 * dp);
        ramBadge.setPadding(rbH, rbV, rbH, rbV);
        GradientDrawable rbBg = new GradientDrawable();
        rbBg.setColor(0x22FFFFFF);
        rbBg.setCornerRadius(12 * dp);
        ramBadge.setBackground(rbBg);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.setMarginStart(Math.round(12 * dp));
        ramBadge.setLayoutParams(rblp);
        header.addView(ramBadge);

        View spacer = new View(context);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
        header.addView(spacer);

        TextView btnCloseAll = new TextView(context);
        btnCloseAll.setId(View.generateViewId());
        btnCloseAll.setText("Cerrar todas  ✕");
        btnCloseAll.setTextSize(13.5f);
        btnCloseAll.setTypeface(UiFont.get(context, R.string.font_medium));
        int cbH = Math.round(16 * dp);
        int cbV = Math.round(8 * dp);
        btnCloseAll.setPadding(cbH, cbV, cbH, cbV);
        btnCloseAll.setFocusable(true);
        btnCloseAll.setFocusableInTouchMode(true);
        btnCloseAll.setBackground(closeAllBackground(dp));
        btnCloseAll.setTextColor(new android.content.res.ColorStateList(
                new int[][]{new int[]{android.R.attr.state_focused}, new int[0]},
                new int[]{0xFFD93025, 0xFFFFFFFF}));
        btnCloseAll.setOnFocusChangeListener((v, focused) -> v.animate()
                .scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f)
                .setDuration(reducedMotion ? Motion.REDUCED_MS : 140).start());
        header.addView(btnCloseAll);

        root.addView(header);

        // Content container (HorizontalScrollView of cards OR empty state)
        HorizontalScrollView scroll = new HorizontalScrollView(context);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);
        int scrollPad = Math.round(6 * dp);
        scroll.setPadding(scrollPad, scrollPad, scrollPad, scrollPad);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        scroll.setLayoutParams(slp);

        LinearLayout cardsRow = new LinearLayout(context);
        cardsRow.setOrientation(LinearLayout.HORIZONTAL);
        cardsRow.setGravity(Gravity.CENTER_VERTICAL);
        cardsRow.setClipChildren(false);
        cardsRow.setClipToPadding(false);
        scroll.addView(cardsRow);
        root.addView(scroll);

        TextView emptyView = new TextView(context);
        emptyView.setText("No hay apps recientes abiertas");
        emptyView.setTextColor(0x99FFFFFF);
        emptyView.setTextSize(15);
        emptyView.setTypeface(UiFont.get(context, R.string.font_regular));
        emptyView.setGravity(Gravity.CENTER);
        int empV = Math.round(44 * dp);
        emptyView.setPadding(0, empV, 0, empV);
        emptyView.setVisibility(View.GONE);
        root.addView(emptyView);

        // Footer hint
        TextView hint = new TextView(context);
        hint.setText("OK: Abrir   ·   Mantener OK: Info / Forzar cierre   ·   Atrás: Salir");
        hint.setTextColor(0x88FFFFFF);
        hint.setTextSize(12);
        hint.setTypeface(UiFont.get(context, R.string.font_regular));
        hint.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.topMargin = Math.round(16 * dp);
        hint.setLayoutParams(flp);
        root.addView(hint);

        // Populate cards
        List<RecentEntry> recents = loadRecentApps(context, vpnApp);
        View firstCard = null;
        if (recents.isEmpty()) {
            scroll.setVisibility(View.GONE);
            emptyView.setVisibility(View.VISIBLE);
        } else {
            for (int i = 0; i < recents.size(); i++) {
                RecentEntry entry = recents.get(i);
                View card = buildAppCard(context, dp, entry, btnCloseAll.getId(), reducedMotion, dialog);
                if (i == 0) {
                    card.setId(View.generateViewId());
                    firstCard = card;
                }
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        Math.round(134 * dp), Math.round(150 * dp));
                if (i > 0) clp.setMarginStart(Math.round(12 * dp));
                card.setLayoutParams(clp);
                cardsRow.addView(card);
            }
            btnCloseAll.setNextFocusDownId(firstCard.getId());
        }

        // "Cerrar todas" click action
        btnCloseAll.setOnClickListener(v -> {
            long beforeMb = getFreeRamMb(context);
            killAllBackgroundApps(context, vpnApp);
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putLong(KEY_CLEARED_AT, System.currentTimeMillis()).apply();
            cardsRow.removeAllViews();
            scroll.setVisibility(View.GONE);
            emptyView.setText("Apps en segundo plano cerradas");
            emptyView.setVisibility(View.VISIBLE);
            btnCloseAll.setNextFocusDownId(View.NO_ID);
            btnCloseAll.requestFocus();

            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                long afterMb = getFreeRamMb(context);
                long freedMb = afterMb - beforeMb;
                String ram = afterMb + " MB libres";
                ramBadge.setText(ram);
                String msg = freedMb > 5
                        ? "+" + freedMb + " MB liberados · " + ram
                        : "Apps cerradas · " + ram;
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show();
            }, 350);
        });

        dialog.setContentView(root);
        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.68f;
            int screenW = context.getResources().getDisplayMetrics().widthPixels;
            lp.width = Math.min(Math.round(680 * dp), Math.round(screenW * 0.84f));
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
        }

        final View initialFocus = firstCard != null ? firstCard : btnCloseAll;
        dialog.setOnShowListener(d -> initialFocus.post(initialFocus::requestFocus));
        dialog.show();
    }

    private static View buildAppCard(Context context, float dp, RecentEntry entry,
                                     int closeAllId, boolean reducedMotion, Dialog dialog) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        int pad = Math.round(12 * dp);
        card.setPadding(pad, pad, pad, pad);
        card.setFocusable(true);
        card.setFocusableInTouchMode(true);
        card.setNextFocusUpId(closeAllId);
        card.setBackground(cardBackground(dp));

        ImageView icon = new ImageView(context);
        int iconSize = Math.round(58 * dp);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(iconSize, iconSize);
        ilp.bottomMargin = Math.round(10 * dp);
        icon.setLayoutParams(ilp);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setImageDrawable(entry.icon);
        card.addView(icon);

        TextView name = new TextView(context);
        name.setText(entry.label);
        name.setTextColor(Color.WHITE);
        name.setTextSize(13.5f);
        name.setTypeface(UiFont.get(context, R.string.font_medium));
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        name.setGravity(Gravity.CENTER);
        card.addView(name);

        TextView ago = new TextView(context);
        ago.setText(formatAgo(entry.lastUsed));
        ago.setTextColor(0x99FFFFFF);
        ago.setTextSize(11.5f);
        ago.setTypeface(UiFont.get(context, R.string.font_regular));
        ago.setSingleLine(true);
        ago.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        alp.topMargin = Math.round(2 * dp);
        ago.setLayoutParams(alp);
        card.addView(ago);

        card.setOnFocusChangeListener((v, focused) -> v.animate()
                .scaleX(focused ? 1.05f : 1f).scaleY(focused ? 1.05f : 1f)
                .setDuration(reducedMotion ? Motion.REDUCED_MS : 140).start());

        card.setOnClickListener(v -> {
            dialog.dismiss();
            openApp(context, entry.pkg);
        });

        card.setOnLongClickListener(v -> {
            dialog.dismiss();
            Intent info = SystemSettings.appInfo(context, entry.pkg);
            if (info != null) {
                try {
                    context.startActivity(info);
                } catch (Exception ignored) {
                }
            }
            return true;
        });

        card.setOnKeyListener((v, keyCode, event) -> {
            if (event.getAction() == KeyEvent.ACTION_DOWN && keyCode == KeyEvent.KEYCODE_MENU) {
                dialog.dismiss();
                Intent info = SystemSettings.appInfo(context, entry.pkg);
                if (info != null) {
                    try {
                        context.startActivity(info);
                    } catch (Exception ignored) {
                    }
                }
                return true;
            }
            return false;
        });

        return card;
    }

    private static StateListDrawable cardBackground(float dp) {
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(0x30FFFFFF);
        focused.setCornerRadius(16 * dp);
        focused.setStroke(Math.round(2.5f * dp), Color.WHITE);
        bg.addState(new int[]{android.R.attr.state_focused}, focused);

        GradientDrawable rest = new GradientDrawable();
        rest.setColor(0x1AFFFFFF);
        rest.setCornerRadius(16 * dp);
        rest.setStroke(Math.round(1 * dp), 0x2BFFFFFF);
        bg.addState(new int[0], rest);
        return bg;
    }

    private static StateListDrawable closeAllBackground(float dp) {
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focused = new GradientDrawable();
        focused.setColor(Color.WHITE);
        focused.setCornerRadius(18 * dp);
        bg.addState(new int[]{android.R.attr.state_focused}, focused);

        GradientDrawable rest = new GradientDrawable();
        rest.setColor(0x2EFF453A);
        rest.setCornerRadius(18 * dp);
        rest.setStroke(Math.round(1 * dp), 0x80FF453A);
        bg.addState(new int[0], rest);
        return bg;
    }

    private static List<RecentEntry> loadRecentApps(Context context, String vpnApp) {
        long now = System.currentTimeMillis();
        long bootTime = now - SystemClock.elapsedRealtime();
        long clearedAt = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getLong(KEY_CLEARED_AT, 0L);
        // Only apps actually opened since the last reboot AND since the last "Cerrar todas".
        long cutoff = Math.max(bootTime, clearedAt);

        Map<String, Long> timestamps = new HashMap<>();

        // 1. Exact real-time foreground events via UsageEvents (no daily-bucket lag, no dead pre-boot apps)
        try {
            UsageStatsManager usm = (UsageStatsManager) context.getSystemService(Context.USAGE_STATS_SERVICE);
            if (usm != null && now > cutoff) {
                UsageEvents events = usm.queryEvents(cutoff, now);
                if (events != null) {
                    UsageEvents.Event ev = new UsageEvents.Event();
                    while (events.hasNextEvent()) {
                        events.getNextEvent(ev);
                        int type = ev.getEventType();
                        if (type == UsageEvents.Event.ACTIVITY_RESUMED
                                || type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                            long t = ev.getTimeStamp();
                            if (t > cutoff) {
                                String pkg = ev.getPackageName();
                                Long prev = timestamps.get(pkg);
                                if (prev == null || t > prev) timestamps.put(pkg, t);
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }

        // 2. Merge with LastOpened (always works even if GET_USAGE_STATS is not granted)
        try {
            SharedPreferences lo = context.getSharedPreferences("last_opened", Context.MODE_PRIVATE);
            for (Map.Entry<String, ?> e : lo.getAll().entrySet()) {
                if (e.getValue() instanceof Long) {
                    long t = (Long) e.getValue();
                    if (t > cutoff) {
                        Long prev = timestamps.get(e.getKey());
                        if (prev == null || t > prev) timestamps.put(e.getKey(), t);
                    }
                }
            }
        } catch (Exception ignored) {
        }

        Set<String> excluded = excludedPackages(context, vpnApp);
        PackageManager pm = context.getPackageManager();
        List<RecentEntry> result = new ArrayList<>();

        for (Map.Entry<String, Long> e : timestamps.entrySet()) {
            String pkg = e.getKey();
            if (excluded.contains(pkg)) continue;
            if (launchIntent(pm, pkg) == null) continue;
            try {
                ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                // Skip apps that Android already marks as stopped (definitely not in RAM)
                if ((ai.flags & ApplicationInfo.FLAG_STOPPED) != 0) continue;
                String label = pm.getApplicationLabel(ai).toString();
                Drawable icon = pm.getApplicationIcon(ai);
                result.add(new RecentEntry(pkg, label, icon, e.getValue()));
            } catch (PackageManager.NameNotFoundException ignored) {
            }
        }

        Collections.sort(result, (a, b) -> Long.compare(b.lastUsed, a.lastUsed));
        if (result.size() > MAX_RECENTS) {
            return new ArrayList<>(result.subList(0, MAX_RECENTS));
        }
        return result;
    }

    private static int killAllBackgroundApps(Context context, String vpnApp) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return 0;
        PackageManager pm = context.getPackageManager();
        Set<String> excluded = excludedPackages(context, vpnApp);
        int count = 0;

        // Kill background processes of all launchable installed apps (excluding launcher and VPN)
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        for (ApplicationInfo ai : apps) {
            String pkg = ai.packageName;
            if (excluded.contains(pkg)) continue;
            if (launchIntent(pm, pkg) == null) continue;
            try {
                am.killBackgroundProcesses(pkg);
                count++;
            } catch (Exception ignored) {
            }
        }
        return count;
    }

    private static Set<String> excludedPackages(Context context, String vpnApp) {
        Set<String> excluded = new HashSet<>();
        excluded.add(context.getPackageName());
        if (vpnApp != null && !vpnApp.isEmpty()) excluded.add(vpnApp);
        excluded.add("com.tailscale.ipn");
        excluded.add("com.android.tv.settings");
        excluded.add("com.android.settings");
        excluded.add("com.google.android.tvlauncher");
        excluded.add("com.google.android.apps.tv.launcherx");
        return excluded;
    }

    private static Intent launchIntent(PackageManager pm, String pkg) {
        Intent i = pm.getLeanbackLaunchIntentForPackage(pkg);
        if (i == null) i = pm.getLaunchIntentForPackage(pkg);
        return i;
    }

    private static void openApp(Context context, String pkg) {
        Intent i = launchIntent(context.getPackageManager(), pkg);
        if (i == null) return;
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        LastOpened.record(context, pkg);
        try {
            context.startActivity(i);
        } catch (Exception ignored) {
        }
    }

    private static long getFreeRamMb(Context context) {
        ActivityManager am = (ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
        if (am == null) return 0;
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return mi.availMem / (1024L * 1024L);
    }

    private static String formatFreeRam(Context context) {
        return getFreeRamMb(context) + " MB libres";
    }

    private static String formatAgo(long when) {
        long diffSec = Math.max(0L, (System.currentTimeMillis() - when) / 1000L);
        if (diffSec < 60) return "ahora";
        long mins = diffSec / 60;
        if (mins < 60) return "hace " + mins + " min";
        long hours = mins / 60;
        if (hours < 24) return "hace " + hours + " h";
        return "hace " + (hours / 24) + " d";
    }
}
