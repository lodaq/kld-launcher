package app.kld.launcher;

import android.app.Activity;
import android.app.ActivityManager;
import android.app.AppOpsManager;
import android.app.KeyguardManager;
import android.app.role.RoleManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherActivityInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ShortcutInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.hardware.biometrics.BiometricManager;
import android.hardware.biometrics.BiometricPrompt;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewTreeObserver;
import android.view.ViewConfiguration;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class MainActivity extends Activity {
    private static final int BG = 0xFF000000;
    static final int TEXT = 0xFFFFFFFF, SEC = 0xFF8A8A8A, DIV = 0xFF222222;
    private static final int DOCK_MAX = 5, DOCK_CELLS = DOCK_MAX + 1, MAX_SHORTCUTS = 5;
    private static final int SCREEN_MAIN = 0, SCREEN_SETTINGS = 1, SCREEN_HIDDEN = 2, SCREEN_SORT_DOCK = 3,
            SCREEN_APP_MENU = 4, SCREEN_APP_LIMITS = 5, SCREEN_APP_LIMIT = 6, SCREEN_RENAME = 7,
            SCREEN_WIDGETS = 8;
    private static final int REQ_HOME = 1, REQ_OWNER = 2;
    private static final int[] LIMIT_MINS = {0, 1, 5, 10, 15, 30, 45, 60, 90, 120, 180, 240};
    private static final String GEAR_KEY = "_gear";

    static final class App { String key, label; ComponentName cn; UserHandle user; int launches; }
    private static final class RowTag {
        String key, label, timeText;
        Drawable icon;
        TextView name, time;
        int nameColor = TEXT;
        float alpha = 1f;
    }

    private final HashMap<String, App> byKey = new HashMap<>();
    private final HashSet<String> pkgs = new HashSet<>();
    private final ArrayList<App> shown = new ArrayList<>();   // the App list (not docked, not hidden)
    private final ArrayList<String> dock = new ArrayList<>(); // docked keys, no gaps
    private final HashSet<String> hidden = new HashSet<>();
    private final HashMap<String, Integer> appLimits = new HashMap<>();
    private final HashMap<String, Long> usageMs = new HashMap<>();
    private final HashMap<String, String> rightLabels = new HashMap<>();
    private final HashSet<String> blockedKeys = new HashSet<>();
    private final ImageView[] cells = new ImageView[DOCK_CELLS];
    private final LruCache<String, Drawable> dockCache = new LruCache<>(DOCK_MAX + 4);
    private SharedPreferences counts, labels, customLabels, prefs, limits;
    private PackageManager pm;
    private ActivityManager am;
    private AppOpsManager aom;
    private UsageStatsManager usm;
    private LauncherApps la;
    private UserManager um;
    private Handler mainHandler;
    private LauncherApps.Callback pkgCb;
    private LruCache<String, Drawable> iconCache; // non-null only while Show icons is On
    private Drawable iconPlaceholder;
    private LinearLayout main;
    private ListView list;
    private BaseAdapter adapter, appLimitsAdapter;
    private boolean icons, showUsage, pendingUsagePerm, pendingLimitsPerm, clones, singleApp, sortAlpha, dirty, reload,
            sortFromSettings, limitFromAppMenu, hasSyncedUsage;
    private App pendingLimitApp, limitApp, renameApp, menuApp;
    private Runnable pendingOwnerAction;
    private String loadedLoc = "";
    private int screen, gearPos, listIconPx, dockIconPx;
    private volatile int iconGen, iconWorkingGen = -1, usageGen, usageWorkingGen = -1, loadGen, loadWorkingGen = -1;
    private long lastUsageUptime, lastUsageDayStart;
    private float density;
    private ReminderScreens reminders;
    private final Runnable updateReminders = () -> {
        if (reminders.busy()) return;
        if (hasWindowFocus() && !openUrgent() && screen == SCREEN_WIDGETS) reminders.resume();
    };
    private final SharedPreferences.OnSharedPreferenceChangeListener reminderChanges = (store, key) -> {
        mainHandler.removeCallbacks(updateReminders);
        mainHandler.post(updateReminders);
    };
    private float swipeX, swipeY;
    private boolean trackingSwipe, handledSwipe;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        pm = getPackageManager();
        am = getSystemService(ActivityManager.class);
        aom = getSystemService(AppOpsManager.class);
        usm = getSystemService(UsageStatsManager.class);
        la = getSystemService(LauncherApps.class);
        um = getSystemService(UserManager.class);
        mainHandler = new Handler(Looper.getMainLooper());
        density = getResources().getDisplayMetrics().density;
        listIconPx = dp(32);
        dockIconPx = dp(40);
        iconPlaceholder = new ColorDrawable(0);
        iconPlaceholder.setBounds(0, 0, listIconPx, listIconPx);
        counts = getSharedPreferences("c", 0);
        labels = getSharedPreferences("l", 0);
        customLabels = getSharedPreferences("names", 0);
        prefs = getSharedPreferences("s", 0); // keys: "icons", "usage", "clones", "single", "sort_az", "dock", "gear", "hidden"
        limits = getSharedPreferences("lim", 0); // app key -> daily limit in minutes
        icons = prefs.getBoolean("icons", false);
        showUsage = prefs.getBoolean("usage", false);
        clones = prefs.getBoolean("clones", false);
        singleApp = prefs.getBoolean("single", false);
        sortAlpha = prefs.getBoolean("sort_az", false);
        gearPos = Math.max(0, Math.min(DOCK_MAX, prefs.getInt("gear", 0)));
        hidden.addAll(prefs.getStringSet("hidden", Collections.emptySet()));
        for (Map.Entry<String, ?> e : limits.getAll().entrySet()) {
            if (e.getValue() instanceof Integer) {
                int mins = (Integer) e.getValue();
                if (mins > 0) appLimits.put(e.getKey(), mins);
            }
        }
        main = buildMain();
        setContentView(main);
        if (la != null) {
            pkgCb = new LauncherApps.Callback() {
                public void onPackageRemoved(String p, UserHandle u) { invalidatePkg(p); }
                public void onPackageAdded(String p, UserHandle u) { invalidatePkg(p); }
                public void onPackageChanged(String p, UserHandle u) { invalidatePkg(p); }
                public void onPackagesAvailable(String[] ps, UserHandle u, boolean r) {
                    for (String p : ps) invalidatePkg(p);
                }
                public void onPackagesUnavailable(String[] ps, UserHandle u, boolean r) {
                    for (String p : ps) invalidatePkg(p);
                }
            };
            try { la.registerCallback(pkgCb); } catch (Exception ignored) { pkgCb = null; }
        }
        reminderScreens();
        boolean requestHome = !openUrgent() && !openReminder(getIntent()) && b == null;
        loadAsync();
        View decor = getWindow().getDecorView();
        decor.getViewTreeObserver().addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                decor.getViewTreeObserver().removeOnPreDrawListener(this);
                mainHandler.post(() -> {
                    if (requestHome) askDefaultHome();
                    Context context = getApplicationContext();
                    ReminderDelivery.runInBackground(() -> {
                        ReminderDelivery.refresh(context, false);
                        PrayerTimes.schedule(context);
                    });
                });
                return true;
            }
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (screen == SCREEN_MAIN || byKey.isEmpty()) syncIfNeeded();
    }

    @Override protected void onResume() {
        super.onResume();
        if (openUrgent()) return;
        if (reminders != null && screen == SCREEN_WIDGETS) {
            refreshReminders();
            reminders.resume();
        }
        if (screen == SCREEN_SETTINGS && pendingUsagePerm) {
            pendingUsagePerm = false;
            if (hasUsagePermission()) {
                showUsage = true;
                lastUsageUptime = 0;
                prefs.edit().putBoolean("usage", true).apply();
                showSettings();
            }
        } else if (pendingLimitsPerm) {
            pendingLimitsPerm = false;
            App target = pendingLimitApp;
            pendingLimitApp = null;
            if (hasUsagePermission()) {
                lastUsageUptime = 0;
                syncUsage();
                if (target != null) showAppLimit(target, limitFromAppMenu);
                else showAppLimits();
            }
        } else if (screen == SCREEN_MAIN) {
            syncIfNeeded();
        } else if (screen == SCREEN_APP_MENU && reload && !isAppPresent(menuApp)) {
            showMain();
        } else if (screen == SCREEN_APP_LIMITS) {
            syncUsage();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == 4 && reminders != null) {
            boolean granted = checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED;
            reminders.locationPermissionResult(granted);
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && screen == SCREEN_MAIN && (reload || dirty || (icons && iconCache == null))) syncIfNeeded();
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if ((level >= TRIM_MEMORY_MODERATE || level == TRIM_MEMORY_RUNNING_CRITICAL)
                && (!hasWindowFocus() || screen != SCREEN_MAIN)) {
            ++iconGen;
            if (iconCache != null) {
                iconCache = null;
                for (int i = 0, c = list.getChildCount(); i < c; i++) {
                    RowTag rt = (RowTag) list.getChildAt(i).getTag();
                    if (rt != null) {
                        rt.icon = null;
                        rt.name.setCompoundDrawablesRelative(null, null, null, null);
                    }
                }
            }
            if (level >= TRIM_MEMORY_COMPLETE) {
                ++usageGen;
                clearUsageState();
                dockCache.evictAll();
                for (ImageView cell : cells) {
                    if (!GEAR_KEY.equals(cell.getTag())) {
                        cell.setImageDrawable(null);
                        cell.setTag(null);
                    }
                }
                dirty = true;
            }
        }
    }

    @Override protected void onDestroy() {
        ++iconGen;
        ++usageGen;
        ++loadGen;
        if (la != null && pkgCb != null) {
            try { la.unregisterCallback(pkgCb); } catch (Exception ignored) { }
        }
        if (mainHandler != null) mainHandler.removeCallbacksAndMessages(null);
        if (reminders != null) ReminderDelivery.store(this).unregisterOnSharedPreferenceChangeListener(reminderChanges);
        iconCache = null;
        dockCache.evictAll();
        super.onDestroy();
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (openUrgent() || openReminder(intent)) return;
        if (screen != SCREEN_MAIN) showMain();
        list.setSelection(0);
    }

    @Override public void onBackPressed() {
        if (openUrgent()) return;
        if (screen == SCREEN_WIDGETS) reminders.back();
        else if (screen == SCREEN_HIDDEN || screen == SCREEN_APP_LIMITS) showSettings();
        else if (screen == SCREEN_RENAME) {
            hideKeyboard();
            if (renameApp != null) showAppMenu(renameApp);
            else showMain();
        } else if (screen == SCREEN_APP_LIMIT) {
            if (limitFromAppMenu && limitApp != null) showAppMenu(limitApp);
            else showAppLimits();
        } else if (screen == SCREEN_SORT_DOCK) {
            if (sortFromSettings) showSettings();
            else showMain();
        } else if (screen == SCREEN_SETTINGS || screen == SCREEN_APP_MENU) {
            showMain();
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            handledSwipe = false;
            swipeX = event.getX();
            swipeY = event.getY();
            trackingSwipe = screen == SCREEN_MAIN
                    || (screen == SCREEN_WIDGETS && reminders.onList());
            if (screen == SCREEN_MAIN && (swipeY >= main.getHeight() - main.getPaddingBottom() - dp(56)
                    || (main.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL ? swipeX < dp(28)
                    : swipeX > main.getWidth() - dp(28)))) trackingSwipe = false;
        }
        if (handledSwipe) return true;
        if (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_CANCEL) trackingSwipe = false;
        if (trackingSwipe && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            float dx = event.getX() - swipeX;
            float dy = Math.abs(event.getY() - swipeY);
            if (dy > ViewConfiguration.get(this).getScaledTouchSlop() && dy > Math.abs(dx)) trackingSwipe = false;
            if (trackingSwipe && Math.abs(dx) > dp(64) && Math.abs(dx) > 2 * dy
                    && (screen == SCREEN_MAIN || dx < 0)) {
                MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
                trackingSwipe = false;
                handledSwipe = true;
                if (screen != SCREEN_MAIN) showMain();
                else if (dx > 0) showWidgets();
                return true;
            }
        }
        return super.dispatchTouchEvent(event);
    }

    private ReminderScreens reminderScreens() {
        if (reminders == null) {
            reminders = new ReminderScreens(this);
            ReminderDelivery.store(this).registerOnSharedPreferenceChangeListener(reminderChanges);
        }
        return reminders;
    }

    boolean openUrgent() {
        for (org.json.JSONObject item : ReminderDelivery.all(this)) {
            long due = item.optLong("pending");
            if (item.optBoolean("urgent") && due > 0) {
                reminderScreens().read(item.optString("id"), due);
                return true;
            }
        }
        return false;
    }

    private boolean openReminder(Intent intent) {
        return intent != null && ReminderDelivery.OPEN.equals(intent.getAction()) && reminderScreens().open(intent);
    }

    private void refreshReminders() {
        Context context = getApplicationContext();
        ReminderDelivery.runInBackground(() -> ReminderDelivery.refresh(context, false));
    }

    private void showWidgets() {
        refreshReminders();
        reminderScreens().list();
    }

    boolean isShowingReminderScreen() {
        return screen == SCREEN_WIDGETS && !isFinishing() && !isDestroyed();
    }

    void showReminderScreen(LinearLayout root) {
        screen = SCREEN_WIDGETS;
        setContentView(root);
    }

    // Asks to become the default Home app. Does nothing once it is the default.
    private void askDefaultHome() {
        try {
            if (Build.VERSION.SDK_INT >= 29) {
                RoleManager rm = getSystemService(RoleManager.class);
                if (rm.isRoleAvailable(RoleManager.ROLE_HOME) && !rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                    startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME);
                }
            } else {
                ResolveInfo r = pm.resolveActivity(
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0);
                if (r == null || r.activityInfo == null || !getPackageName().equals(r.activityInfo.packageName)) {
                    startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
                }
            }
        } catch (Exception ignored) { }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == 5 && resultCode == RESULT_OK && data != null && data.getData() != null) {
            reminderScreens().importCollections(data.getData());
        }
        if (requestCode == REQ_OWNER) {
            Runnable action = pendingOwnerAction;
            pendingOwnerAction = null;
            if (resultCode == RESULT_OK && action != null) action.run();
        }
    }

    // ---- screens ----

    private LinearLayout buildMain() {
        final int pad = dp(16);
        LinearLayout m = column();
        list = plainList();
        adapter = new BaseAdapter() {
            public int getCount() { return shown.size(); }
            public Object getItem(int i) { return shown.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                LinearLayout r = (LinearLayout) v;
                RowTag rt;
                if (r == null) {
                    r = new LinearLayout(MainActivity.this);
                    r.setGravity(Gravity.CENTER_VERTICAL);
                    r.setPadding(pad, dp(8), pad, dp(8));
                    r.setMinimumHeight(dp(48));

                    TextView name = new TextView(MainActivity.this);
                    name.setTextSize(20);
                    name.setTextColor(TEXT);
                    name.setSingleLine(true);
                    name.setEllipsize(TextUtils.TruncateAt.END);
                    name.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                    name.setCompoundDrawablePadding(pad);
                    r.addView(name, new LinearLayout.LayoutParams(0, -2, 1));

                    TextView time = new TextView(MainActivity.this);
                    time.setTextSize(14);
                    time.setTextColor(SEC);
                    time.setSingleLine(true);
                    time.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                    time.setPaddingRelative(pad, 0, 0, 0);
                    time.setVisibility(View.GONE);
                    r.addView(time);

                    rt = new RowTag();
                    rt.name = name;
                    rt.time = time;
                    r.setTag(rt);
                } else {
                    rt = (RowTag) r.getTag();
                }
                App a = shown.get(i);
                rt.key = a.key;
                if (!a.label.equals(rt.label)) {
                    rt.label = a.label;
                    rt.name.setText(a.label);
                }
                boolean blocked = blockedKeys.contains(a.key);
                int targetColor = blocked ? SEC : TEXT;
                if (rt.nameColor != targetColor) {
                    rt.nameColor = targetColor;
                    rt.name.setTextColor(targetColor);
                }
                float targetAlpha = blocked ? 0.5f : 1f;
                if (rt.alpha != targetAlpha) {
                    rt.alpha = targetAlpha;
                    r.setAlpha(targetAlpha);
                }
                Drawable target = null;
                if (iconCache != null) {
                    Drawable d = iconCache.get(a.key);
                    target = d != null ? d : iconPlaceholder;
                }
                if (rt.icon != target) {
                    rt.icon = target;
                    rt.name.setCompoundDrawablesRelative(target, null, null, null);
                }
                String tt = rightLabels.get(a.key);
                int vis = tt != null ? View.VISIBLE : View.GONE;
                if (rt.time.getVisibility() != vis) rt.time.setVisibility(vis);
                if (tt != null && !tt.equals(rt.timeText)) {
                    rt.timeText = tt;
                    rt.time.setText(tt);
                }
                return r;
            }
        };
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, i, id) -> launch(shown.get(i)));
        list.setOnItemLongClickListener((p, v, i, id) -> { showAppMenu(shown.get(i)); return true; });
        m.addView(wrapWithScrollbar(list), new LinearLayout.LayoutParams(-1, 0, 1));

        m.addView(rule());

        LinearLayout bar = new LinearLayout(this);
        for (int i = 0; i < DOCK_CELLS; i++) {
            final int cell = i;
            ImageView s = new ImageView(this);
            s.setOnClickListener(v -> {
                if (cell == gearPos) showSettings();
                else {
                    int slot = slotFor(cell);
                    if (slot < dock.size()) launch(byKey.get(dock.get(slot)));
                }
            });
            s.setOnLongClickListener(v -> {
                if (cell == gearPos) {
                    showSortDock(false);
                    return true;
                }
                int slot = slotFor(cell);
                if (slot < dock.size()) {
                    App a = byKey.get(dock.get(slot));
                    if (a != null) showAppMenu(a);
                    return true;
                }
                return false;
            });
            cells[i] = s;
            bar.addView(s, new LinearLayout.LayoutParams(0, -1, 1));
        }
        m.addView(bar, new LinearLayout.LayoutParams(-1, dp(56)));
        return m;
    }

    void showMain() {
        screen = SCREEN_MAIN;
        appLimitsAdapter = null;
        limitApp = null;
        renameApp = null;
        menuApp = null;
        pendingOwnerAction = null;
        setContentView(main);
        if (reload) {
            reload = dirty = false;
            load();
            bind();
        } else if (dirty) {
            dirty = false;
            bind();
        } else if (icons != (iconCache != null)) {
            if (icons) {
                ensureIconCache();
                adapter.notifyDataSetChanged();
                preloadIcons();
            } else {
                ++iconGen;
                iconCache = null;
                adapter.notifyDataSetChanged();
            }
        }
        syncUsage();
    }

    private void showSettings() {
        screen = SCREEN_SETTINGS;
        appLimitsAdapter = null;
        limitApp = null;
        LinearLayout s = column();
        addRow(s, "Settings", "", null);
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        addRow(items, "Show icons", icons ? "On" : "Off", v -> {
            icons = !icons;
            prefs.edit().putBoolean("icons", icons).apply();
            setRowValue(v, icons ? "On" : "Off");
        });
        addRow(items, "Show time today", (showUsage && hasUsagePermission()) ? "On" : "Off", v -> {
            if (!hasUsagePermission()) {
                pendingUsagePerm = true;
                openUsageAccessSettings();
                return;
            }
            showUsage = !showUsage;
            pendingUsagePerm = false;
            clearUsageState();
            dirty = true;
            ++usageGen;
            prefs.edit().putBoolean("usage", showUsage).apply();
            setRowValue(v, showUsage ? "On" : "Off");
        });
        addRow(items, "Show clones", clones ? "On" : "Off", v -> {
            clones = !clones;
            reload = true;
            prefs.edit().putBoolean("clones", clones).apply();
            setRowValue(v, clones ? "On" : "Off");
        });
        addRow(items, "Close previous app", singleApp ? "On" : "Off", v -> {
            singleApp = !singleApp;
            prefs.edit().putBoolean("single", singleApp).apply();
            setRowValue(v, singleApp ? "On" : "Off");
        });
        addRow(items, "Hidden apps", String.valueOf(hidden.size()), v -> showHidden());
        addRow(items, "App limits", appLimitsSettingsValue(), v -> openLimits(null));
        addRow(items, "Sort order", sortAlpha ? "A to Z" : "Most used", v -> {
            sortAlpha = !sortAlpha;
            dirty = true;
            prefs.edit().putBoolean("sort_az", sortAlpha).apply();
            setRowValue(v, sortAlpha ? "A to Z" : "Most used");
        });
        addRow(items, "Sort dock", "", v -> showSortDock(true));
        addRow(items, "Widgets", "", v -> showWidgets());
        addRow(items, "Manage apps", "", v -> {
            try { startActivity(new Intent(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS)); }
            catch (Exception ignored) { }
        });
        addRow(items, "Phone performance boost", "", v ->
                boostPerformance((TextView) ((LinearLayout) v).getChildAt(1)));
        addScrolled(s, items);
        setContentView(s);
    }

    private void openLimits(final App a) {
        verifyOwner(() -> {
            if (!hasUsagePermission()) {
                pendingLimitsPerm = true;
                pendingLimitApp = a;
                limitFromAppMenu = a != null;
                openUsageAccessSettings();
            } else if (a != null) {
                showAppLimit(a, true);
            } else {
                showAppLimits();
            }
        });
    }

    private void boostPerformance(final TextView status) {
        status.setText("Boosting");
        trimBackground(getPackageName(), true, () -> mainHandler.post(() -> {
            if (screen == SCREEN_SETTINGS && status.isAttachedToWindow()) status.setText("Done");
        }));
    }

    private void showHidden() {
        screen = SCREEN_HIDDEN;
        reloadIfNeeded();
        final ArrayList<App> all = new ArrayList<>(byKey.values());
        Collections.sort(all, (x, y) -> {
            boolean hx = hidden.contains(x.key), hy = hidden.contains(y.key);
            return hx != hy ? (hx ? -1 : 1) : x.label.compareToIgnoreCase(y.label);
        });
        LinearLayout s = column();
        s.addView(row("Hidden apps", "", null));
        s.addView(rule());
        ListView hl = plainList();
        hl.setAdapter(new BaseAdapter() {
            public int getCount() { return all.size(); }
            public Object getItem(int i) { return all.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                LinearLayout r = v != null ? (LinearLayout) v : (LinearLayout) row("", "", null);
                App a = all.get(i);
                ((TextView) r.getChildAt(0)).setText(a.label);
                ((TextView) r.getChildAt(1)).setText(hidden.contains(a.key) ? "Hidden" : "");
                return r;
            }
        });
        hl.setOnItemClickListener((p, v, i, id) -> {
            App a = all.get(i);
            boolean nowHidden;
            if (hidden.contains(a.key)) {
                hidden.remove(a.key);
                nowHidden = false;
            } else {
                hidden.add(a.key);
                nowHidden = true;
                if (dock.remove(a.key)) saveDock();
            }
            prefs.edit().putStringSet("hidden", new HashSet<>(hidden)).apply();
            dirty = true;
            setRowValue(v, nowHidden ? "Hidden" : "");
        });
        s.addView(wrapWithScrollbar(hl), new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(s);
    }

    private void showSortDock(boolean fromSettings) {
        screen = SCREEN_SORT_DOCK;
        sortFromSettings = fromSettings;
        reloadIfNeeded();
        LinearLayout s = column();
        s.addView(row("Sort dock", "", null));
        s.addView(rule());
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        refreshSortDock(body);
        s.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(s);
    }

    private void refreshSortDock(LinearLayout body) {
        body.removeAllViews();
        int pad = dp(16), btnPad = dp(12);
        for (int i = 0; i < DOCK_CELLS; i++) {
            final int cell = i;
            boolean isGear = cell == gearPos;
            int slot = slotFor(cell);
            App a = !isGear && slot < dock.size() ? byKey.get(dock.get(slot)) : null;

            LinearLayout r = new LinearLayout(this);
            r.setMinimumHeight(dp(48));
            r.setGravity(Gravity.CENTER_VERTICAL);
            r.setPadding(pad, pad, btnPad, pad);

            TextView label = new TextView(this);
            label.setTextSize(18);
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            if (isGear) {
                label.setTextColor(TEXT);
                label.setText("Settings");
            } else if (a != null) {
                label.setTextColor(TEXT);
                label.setText(a.label);
            } else {
                label.setTextColor(SEC);
                label.setText("Empty");
            }
            r.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

            if (isGear || a != null) {
                boolean canLeft = cell > 0;
                boolean canRight = isGear ? cell < DOCK_CELLS - 1
                        : (cell + 1 == gearPos || (cell + 1 < DOCK_CELLS && slotFor(cell + 1) < dock.size()));
                if (canLeft) {
                    r.addView(actionButton("Up", btnPad, v -> {
                        moveDockCell(cell, -1);
                        refreshSortDock(body);
                    }));
                }
                if (canRight) {
                    r.addView(actionButton("Down", btnPad, v -> {
                        moveDockCell(cell, 1);
                        refreshSortDock(body);
                    }));
                }
            }
            body.addView(r);
            body.addView(rule());
        }
    }

    TextView actionButton(String text, int padH, View.OnClickListener click) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(14);
        b.setTextColor(SEC);
        b.setGravity(Gravity.CENTER);
        b.setMinimumHeight(dp(48));
        b.setPadding(padH, 0, padH, 0);
        b.setOnClickListener(click);
        return b;
    }

    private void moveDockCell(int cell, int delta) {
        int next = cell + delta;
        if (next < 0 || next >= DOCK_CELLS) return;
        if (cell == gearPos) {
            gearPos = next;
            prefs.edit().putInt("gear", gearPos).apply();
        } else if (next == gearPos) {
            gearPos = cell;
            prefs.edit().putInt("gear", gearPos).apply();
        } else {
            int s1 = slotFor(cell), s2 = slotFor(next);
            if (s1 < dock.size() && s2 < dock.size()) {
                Collections.swap(dock, s1, s2);
                saveDock();
            } else {
                return;
            }
        }
        dirty = true;
    }

    private void showAppLimits() {
        screen = SCREEN_APP_LIMITS;
        limitApp = null;
        reloadIfNeeded();
        final ArrayList<App> all = new ArrayList<>();
        for (App a : byKey.values()) {
            if (a.user == null) all.add(a);
        }
        Collections.sort(all, (x, y) -> {
            boolean lx = appLimits.containsKey(x.key), ly = appLimits.containsKey(y.key);
            return lx != ly ? (lx ? -1 : 1) : x.label.compareToIgnoreCase(y.label);
        });
        final int pad = dp(16);
        LinearLayout s = column();
        s.addView(row("App limits", "", null));
        s.addView(rule());
        ListView lv = plainList();
        appLimitsAdapter = new BaseAdapter() {
            public int getCount() { return all.size(); }
            public Object getItem(int i) { return all.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View v, ViewGroup p) {
                LinearLayout r = v != null ? (LinearLayout) v : (LinearLayout) row("", "", null);
                App a = all.get(i);
                TextView name = (TextView) r.getChildAt(0);
                TextView val = (TextView) r.getChildAt(1);
                name.setText(a.label);
                String txt = appLimitRowValue(a);
                val.setText(txt);
                val.setPaddingRelative(txt.isEmpty() ? 0 : pad, 0, 0, 0);
                return r;
            }
        };
        lv.setAdapter(appLimitsAdapter);
        lv.setOnItemClickListener((p, v, i, id) -> showAppLimit(all.get(i), false));
        s.addView(wrapWithScrollbar(lv), new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(s);
        syncUsage();
    }

    private void showAppLimit(final App a, final boolean fromAppMenu) {
        screen = SCREEN_APP_LIMIT;
        limitApp = a;
        limitFromAppMenu = fromAppMenu;
        appLimitsAdapter = null;
        int cur = limitMinutes(a);
        String status = "";
        if (blockedKeys.contains(a.key)) status = "Blocked";
        else if (hasUsagePermission()) {
            long used = usageMsVal(a.cn.getPackageName());
            if (used >= 1000L) status = "Used " + formatDuration(used);
        }
        LinearLayout s = column();
        addRow(s, a.label, status, null);

        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        for (final int mins : LIMIT_MINS) {
            String label = mins == 0 ? "Off" : formatMinutes(mins);
            String val = cur == mins ? "Current" : "";
            addRow(items, label, val, v -> {
                setAppLimit(a, mins);
                if (fromAppMenu) showAppMenu(a);
                else showAppLimits();
            });
        }
        addScrolled(s, items);
        setContentView(s);
    }

    private void showAppMenu(final App a) {
        screen = SCREEN_APP_MENU;
        appLimitsAdapter = null;
        limitApp = null;
        renameApp = null;
        menuApp = a;
        LinearLayout s = column();
        addRow(s, a.label, "", null);

        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);

        if (Build.VERSION.SDK_INT >= 25 && la != null && !isBlocked(a)) {
            addShortcuts(items, a);
        }

        int dockIdx = dock.indexOf(a.key);
        if (dockIdx >= 0) {
            if (dockIdx > 0) {
                addRow(items, "Move left", "", v -> {
                    Collections.swap(dock, dockIdx, dockIdx - 1);
                    saveDock();
                    dirty = true;
                    showMain();
                });
            }
            if (dockIdx < dock.size() - 1) {
                addRow(items, "Move right", "", v -> {
                    Collections.swap(dock, dockIdx, dockIdx + 1);
                    saveDock();
                    dirty = true;
                    showMain();
                });
            }
            addRow(items, "Unpin from dock", "", v -> {
                dock.remove(dockIdx);
                saveDock();
                dirty = true;
                showMain();
            });
        } else if (dock.size() < DOCK_MAX) {
            addRow(items, "Pin to dock", "", v -> {
                dock.add(a.key);
                saveDock();
                dirty = true;
                showMain();
            });
        } else {
            addRow(items, "Pin to dock", "Dock full", null);
        }

        if (a.user == null) {
            addRow(items, "Daily limit", appLimitMenuValue(a), v -> openLimits(a));
        }

        addRow(items, "Rename", customLabels.contains(a.key) ? "Custom" : "", v -> showRename(a));

        addRow(items, "App info", "", v -> {
            try {
                if (a.user != null && la != null) {
                    la.startAppDetailsActivity(a.cn, a.user, null, null);
                } else {
                    startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", a.cn.getPackageName(), null)));
                }
            } catch (Exception ignored) { }
        });

        if (a.user == null && isRemovable(a.cn.getPackageName())) {
            addRow(items, "Uninstall", "", v -> {
                try {
                    startActivity(new Intent(Intent.ACTION_DELETE,
                            Uri.fromParts("package", a.cn.getPackageName(), null)));
                } catch (Exception ignored) { }
            });
        }

        addScrolled(s, items);
        setContentView(s);
    }

    private void showRename(final App a) {
        screen = SCREEN_RENAME;
        renameApp = a;
        int pad = dp(16);
        LinearLayout s = column();
        s.addView(row("Rename", a.label, null));
        s.addView(rule());

        final EditText et = new EditText(this);
        et.setBackground(null);
        et.setTextColor(TEXT);
        et.setHintTextColor(SEC);
        et.setTextSize(20);
        et.setSingleLine(true);
        et.setMinimumHeight(dp(48));
        et.setPadding(pad, pad, pad, pad);
        String sys = labels.getString(a.key, null);
        et.setHint(sys != null ? sys : a.label);
        et.setText(a.label);
        et.setSelection(et.getText().length());
        et.setImeOptions(EditorInfo.IME_ACTION_DONE);
        et.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveRename(a, et.getText().toString());
                return true;
            }
            return false;
        });
        s.addView(et, new LinearLayout.LayoutParams(-1, -2));
        s.addView(rule());

        s.addView(row("Save", "", v -> saveRename(a, et.getText().toString())));
        s.addView(rule());
        if (customLabels.contains(a.key)) {
            s.addView(row("Reset to default", "", v -> resetRename(a)));
            s.addView(rule());
        }
        setContentView(s);
        et.requestFocus();
        et.post(() -> {
            InputMethodManager imm = getSystemService(InputMethodManager.class);
            if (imm != null) imm.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT);
        });
    }

    private void saveRename(App a, String raw) {
        hideKeyboard();
        String next = raw == null ? "" : raw.trim();
        if (next.isEmpty()) return;
        customLabels.edit().putString(a.key, next).apply();
        a.label = next;
        dirty = true;
        showAppMenu(a);
    }

    private void resetRename(App a) {
        hideKeyboard();
        customLabels.edit().remove(a.key).apply();
        String sys = labels.getString(a.key, null);
        if (sys != null) a.label = sys;
        else reload = true;
        dirty = true;
        showAppMenu(a);
    }

    void hideKeyboard() {
        View v = getCurrentFocus();
        InputMethodManager imm = getSystemService(InputMethodManager.class);
        if (imm != null && v != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private void addShortcuts(LinearLayout items, App a) {
        if (Build.VERSION.SDK_INT < 25 || la == null) return;
        try {
            if (!la.hasShortcutHostPermission()) return;
            UserHandle uh = a.user != null ? a.user : Process.myUserHandle();
            int flags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST
                    | LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED;
            LauncherApps.ShortcutQuery q = new LauncherApps.ShortcutQuery()
                    .setPackage(a.cn.getPackageName())
                    .setActivity(a.cn)
                    .setQueryFlags(flags);
            List<ShortcutInfo> raw = la.getShortcuts(q, uh);
            if (raw == null || raw.isEmpty()) {
                q.setActivity(null);
                raw = la.getShortcuts(q, uh);
            }
            if (raw == null || raw.isEmpty()) return;
            ArrayList<ShortcutInfo> enabled = new ArrayList<>();
            for (ShortcutInfo si : raw) {
                if (si.isEnabled()) enabled.add(si);
            }
            if (enabled.isEmpty()) return;
            Collections.sort(enabled, (x, y) -> {
                boolean mx = x.isDeclaredInManifest(), my = y.isDeclaredInManifest();
                return mx != my ? (mx ? -1 : 1) : Integer.compare(x.getRank(), y.getRank());
            });
            int count = Math.min(MAX_SHORTCUTS, enabled.size());
            int dpi = getResources().getDisplayMetrics().densityDpi;
            int iconPx = dp(24);
            for (int i = 0; i < count; i++) {
                final ShortcutInfo si = enabled.get(i);
                CharSequence lbl = si.getShortLabel();
                if (TextUtils.isEmpty(lbl)) lbl = si.getLongLabel();
                if (TextUtils.isEmpty(lbl)) continue;
                View r = row(lbl.toString(), "", v -> {
                    try { la.startShortcut(si, null, null); } catch (Exception ignored) { }
                    closePrevious(a.cn.getPackageName());
                    showMain();
                });
                if (icons) {
                    Drawable d = la.getShortcutIconDrawable(si, dpi);
                    if (d != null) {
                        d.setBounds(0, 0, iconPx, iconPx);
                        TextView tv = (TextView) ((LinearLayout) r).getChildAt(0);
                        tv.setCompoundDrawablePadding(dp(12));
                        tv.setCompoundDrawablesRelative(d, null, null, null);
                    }
                }
                items.addView(r);
                items.addView(rule());
            }
        } catch (Exception ignored) { }
    }

    private boolean isRemovable(String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            return (ai.flags & ApplicationInfo.FLAG_SYSTEM) == 0
                    || (ai.flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    // ---- data ----

    private int slotFor(int cell) { return cell < gearPos ? cell : cell - 1; }

    private void saveDock() {
        prefs.edit().putString("dock", TextUtils.join(",", dock)).apply();
    }

    private void sortShown() {
        Collections.sort(shown, (x, y) -> {
            boolean bx = blockedKeys.contains(x.key), by = blockedKeys.contains(y.key);
            if (bx != by) return bx ? 1 : -1;
            if (!sortAlpha && x.launches != y.launches) return Integer.compare(y.launches, x.launches);
            return x.label.compareToIgnoreCase(y.label);
        });
    }

    private void bind() {
        shown.clear();
        for (App app : byKey.values()) {
            if (!dock.contains(app.key) && !hidden.contains(app.key)) shown.add(app);
        }
        refreshLimitState();
        sortShown();
        ++iconGen;
        if (icons) {
            ensureIconCache();
        } else {
            iconCache = null;
        }
        adapter.notifyDataSetChanged();
        bindDock();
        preloadIcons();
    }

    private void bindDock() {
        int p = dp(8);
        for (int i = 0; i < DOCK_CELLS; i++) {
            if (i == gearPos) {
                if (!GEAR_KEY.equals(cells[i].getTag())) {
                    cells[i].setTag(GEAR_KEY);
                    cells[i].setScaleType(ImageView.ScaleType.CENTER);
                    cells[i].setPadding(0, 0, 0, 0);
                    cells[i].setImageResource(R.drawable.ic_settings);
                    cells[i].setContentDescription("Settings");
                }
                if (cells[i].getImageAlpha() != 255) cells[i].setImageAlpha(255);
                continue;
            }
            int slot = slotFor(i);
            App a = slot < dock.size() ? byKey.get(dock.get(slot)) : null;
            String k = a == null ? null : a.key;
            Drawable d = k == null ? null : dockCache.get(k);
            boolean blocked = a != null && blockedKeys.contains(k);
            String desc = a == null ? null : (blocked ? a.label + ", blocked" : a.label);
            if (!Objects.equals(k, cells[i].getTag()) || GEAR_KEY.equals(cells[i].getTag())
                    || (d != null && cells[i].getDrawable() != d)
                    || !Objects.equals(desc, cells[i].getContentDescription())) {
                cells[i].setTag(k);
                cells[i].setScaleType(ImageView.ScaleType.CENTER_INSIDE);
                cells[i].setPadding(p, p, p, p);
                cells[i].setImageDrawable(d);
                cells[i].setContentDescription(desc);
            }
            int targetAlpha = blocked ? 90 : 255;
            if (cells[i].getImageAlpha() != targetAlpha) cells[i].setImageAlpha(targetAlpha);
        }
    }

    private static final class LoadResult {
        final String loc;
        final HashMap<String, App> byKey = new HashMap<>();
        final HashSet<String> pkgs = new HashSet<>();
        final ArrayList<String> dock = new ArrayList<>();
        LoadResult(String loc) { this.loc = loc; }
    }

    private LoadResult loadData(String loc, boolean includeClones, HashSet<String> hiddenCopy) {
        LoadResult res = new LoadResult(loc);
        Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        // Cached names are only valid for the language they were loaded in.
        if (!loc.equals(labels.getString("_loc", ""))) labels.edit().clear().putString("_loc", loc).apply();
        SharedPreferences.Editor ed = null;
        for (ResolveInfo r : pm.queryIntentActivities(q, 0)) {
            ActivityInfo a = r.activityInfo;
            if (a.packageName.equals(getPackageName())) continue;
            res.pkgs.add(a.packageName);
            App app = new App();
            app.cn = new ComponentName(a.packageName, a.name);
            app.key = app.cn.flattenToShortString();
            String sysLabel = labels.getString(app.key, null);
            if (sysLabel == null) {
                sysLabel = r.loadLabel(pm).toString();
                if (ed == null) ed = labels.edit();
                ed.putString(app.key, sysLabel);
            }
            String custom = customLabels.getString(app.key, null);
            app.label = (custom != null && !custom.isEmpty()) ? custom : sysLabel;
            app.launches = counts.getInt(app.key, 0);
            res.byKey.put(app.key, app);
        }

        if (includeClones && la != null && um != null) {
            UserHandle me = Process.myUserHandle();
            try {
                for (UserHandle u : Build.VERSION.SDK_INT >= 26 ? la.getProfiles() : um.getUserProfiles()) {
                    if (u.equals(me)) continue;
                    long sn = um.getSerialNumberForUser(u);
                    for (LauncherActivityInfo info : la.getActivityList(null, u)) {
                        ComponentName cn = info.getComponentName();
                        if (cn.getPackageName().equals(getPackageName())) continue;
                        App app = new App();
                        app.cn = cn;
                        app.user = u;
                        app.key = sn + "#" + cn.flattenToShortString();
                        String sysLabel = labels.getString(app.key, null);
                        if (sysLabel == null) {
                            CharSequence raw = info.getLabel();
                            String base = raw == null ? cn.getClassName() : raw.toString();
                            String badged = pm.getUserBadgedLabel(base, u).toString();
                            sysLabel = badged.equals(base) ? base + " (Clone)" : badged;
                            if (ed == null) ed = labels.edit();
                            ed.putString(app.key, sysLabel);
                        }
                        String custom = customLabels.getString(app.key, null);
                        app.label = (custom != null && !custom.isEmpty()) ? custom : sysLabel;
                        app.launches = counts.getInt(app.key, 0);
                        res.byKey.put(app.key, app);
                    }
                }
            } catch (Exception ignored) { }
        }
        if (ed != null) ed.apply();

        String saved = prefs.getString("dock", "");
        if (!saved.isEmpty()) {
            for (String k : saved.split(",")) {
                if (res.byKey.containsKey(k) && !hiddenCopy.contains(k) && !res.dock.contains(k) && res.dock.size() < DOCK_MAX) {
                    res.dock.add(k);
                }
            }
        }
        String joined = TextUtils.join(",", res.dock);
        if (!joined.equals(saved)) prefs.edit().putString("dock", joined).apply(); // uninstalled/hidden apps drop out
        return res;
    }

    private void applyLoadResult(LoadResult res) {
        loadedLoc = res.loc;
        byKey.clear();
        byKey.putAll(res.byKey);
        pkgs.clear();
        pkgs.addAll(res.pkgs);
        dock.clear();
        dock.addAll(res.dock);
    }

    private void load() {
        ++loadGen;
        String loc = getResources().getConfiguration().getLocales().get(0).toLanguageTag();
        applyLoadResult(loadData(loc, clones, hidden));
    }

    private void loadAsync() {
        final int gen = ++loadGen;
        loadWorkingGen = gen;
        final String loc = getResources().getConfiguration().getLocales().get(0).toLanguageTag();
        final boolean includeClones = clones;
        final HashSet<String> hiddenCopy = new HashSet<>(hidden);
        Thread w = new Thread(() -> {
            LoadResult res = null;
            try {
                res = loadData(loc, includeClones, hiddenCopy);
            } finally {
                final LoadResult loaded = res;
                mainHandler.post(() -> {
                    if (loadWorkingGen == gen) loadWorkingGen = -1;
                    if (gen != loadGen || isDestroyed() || loaded == null) return;
                    reload = dirty = false;
                    applyLoadResult(loaded);
                    bind();
                    syncUsage();
                });
            }
        }, "kld-load");
        w.setPriority(Thread.MAX_PRIORITY);
        w.start();
    }

    private void syncIfNeeded() {
        String loc = getResources().getConfiguration().getLocales().get(0).toLanguageTag();
        if (!loc.equals(loadedLoc)) reload = true;
        if (byKey.isEmpty() || reload) {
            if (loadWorkingGen != loadGen) {
                reload = dirty = false;
                loadAsync();
            }
            if (byKey.isEmpty()) return;
        } else if (dirty) {
            dirty = false;
            bind();
        } else if (icons && iconCache == null) {
            ++iconGen;
            ensureIconCache();
            adapter.notifyDataSetChanged();
            preloadIcons();
        } else {
            preloadIcons();
        }
        syncUsage();
    }

    private void invalidatePkg(String pkg) {
        if (pkg == null) return;
        SharedPreferences.Editor ed = null;
        for (App a : byKey.values()) {
            if (pkg.equals(a.cn.getPackageName())) {
                if (iconCache != null) iconCache.remove(a.key);
                dockCache.remove(a.key);
                if (labels.contains(a.key)) {
                    if (ed == null) ed = labels.edit();
                    ed.remove(a.key);
                }
            }
        }
        if (ed != null) ed.apply();
        boolean wasReload = reload;
        reload = true;
        if (screen == SCREEN_APP_MENU && menuApp != null && pkg.equals(menuApp.cn.getPackageName())
                && !isAppPresent(menuApp)) {
            mainHandler.post(() -> {
                if (!isDestroyed() && screen == SCREEN_APP_MENU && !isAppPresent(menuApp)) showMain();
            });
        } else if (!wasReload && screen == SCREEN_MAIN && hasWindowFocus()) {
            mainHandler.post(() -> {
                if (!isDestroyed() && screen == SCREEN_MAIN && hasWindowFocus() && reload) syncIfNeeded();
            });
        }
    }

    private boolean isAppPresent(App a) {
        if (a == null) return false;
        if (a.user != null && la != null) {
            try { return la.isPackageEnabled(a.cn.getPackageName(), a.user); }
            catch (Exception e) { return false; }
        }
        try {
            return pm.resolveActivity(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.cn), 0) != null;
        } catch (Exception e) {
            return false;
        }
    }

    private void closePrevious(String keepPkg) {
        if (singleApp) trimBackground(keepPkg, false, null);
    }

    private void trimBackground(final String keepPkg, final boolean gc, final Runnable onDone) {
        if (am == null) {
            if (onDone != null) onDone.run();
            return;
        }
        final ArrayList<String> targets = new ArrayList<>(pkgs);
        Thread w = new Thread(() -> {
            for (String p : targets) {
                if (!p.equals(keepPkg)) {
                    try { am.killBackgroundProcesses(p); } catch (Exception ignored) { }
                }
            }
            if (gc) System.gc();
            if (onDone != null) onDone.run();
        }, "kld-trim");
        w.setPriority(Thread.NORM_PRIORITY - 1);
        w.start();
    }

    private void launch(App a) {
        if (a == null || isBlocked(a)) return;
        try {
            if (a.user != null && la != null) {
                la.startMainActivity(a.cn, a.user, null, null);
            } else {
                startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setComponent(a.cn)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
            }
            counts.edit().putInt(a.key, ++a.launches).apply();
            if (!sortAlpha && !dock.contains(a.key)) dirty = true;
            if (showUsage || !appLimits.isEmpty()) lastUsageUptime = 0;
            closePrevious(a.cn.getPackageName());
        } catch (Exception ignored) { }
    }

    // ---- icons ----

    private void ensureIconCache() {
        int cap = Math.max(128, byKey.size() + 32);
        if (iconCache == null) iconCache = new LruCache<>(cap);
        else if (iconCache.maxSize() < cap) iconCache.resize(cap);
    }

    private Drawable icon(App a) {
        try {
            if (a.user != null && la != null) {
                LauncherActivityInfo info = la.resolveActivity(
                        new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setComponent(a.cn),
                        a.user);
                return info != null ? info.getBadgedIcon(0) : null;
            }
            return pm.getActivityIcon(a.cn);
        } catch (Exception e) {
            return null;
        }
    }

    private Drawable rasterize(Drawable d, int px) {
        if (d == null) return null;
        try {
            int iw = d.getIntrinsicWidth(), ih = d.getIntrinsicHeight();
            int w = px, h = px;
            if (iw > 0 && ih > 0 && iw != ih) {
                if (iw > ih) h = Math.max(1, px * ih / iw);
                else w = Math.max(1, px * iw / ih);
            }
            int dx = (px - w) / 2, dy = (px - h) / 2;
            Bitmap bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            d.setBounds(dx, dy, dx + w, dy + h);
            d.draw(c);
            BitmapDrawable bd = new BitmapDrawable(getResources(), bmp);
            bd.setBounds(0, 0, px, px);
            return bd;
        } catch (Throwable ignored) {
            return d;
        }
    }

    private void preloadIcons() {
        final int gen = iconGen;
        if (iconWorkingGen == gen) return;

        final ArrayList<App> dockTodo = new ArrayList<>(dock.size());
        for (String k : dock) {
            App a = byKey.get(k);
            if (a != null && dockCache.get(k) == null) dockTodo.add(a);
        }

        final LruCache<String, Drawable> lCache = iconCache;
        final ArrayList<App> listTodo = new ArrayList<>(lCache == null ? 0 : shown.size());
        if (lCache != null && !shown.isEmpty()) {
            int n = shown.size();
            int first = list.getFirstVisiblePosition();
            int last = list.getLastVisiblePosition();
            if (first < 0 || last < first) {
                first = 0;
                last = Math.min(n - 1, 20);
            } else {
                first = Math.max(0, first);
                last = Math.min(n - 1, last + 4);
            }
            for (int i = first; i <= last; i++) {
                App a = shown.get(i);
                if (lCache.get(a.key) == null) listTodo.add(a);
            }
            for (int i = 0; i < n; i++) {
                if (i >= first && i <= last) continue;
                App a = shown.get(i);
                if (lCache.get(a.key) == null) listTodo.add(a);
            }
        }

        if (dockTodo.isEmpty() && listTodo.isEmpty()) return;

        iconWorkingGen = gen;
        final int listPx = listIconPx, dockPx = dockIconPx;
        Thread w = new Thread(() -> {
            try {
                for (App a : dockTodo) {
                    if (iconGen != gen) return;
                    if (dockCache.get(a.key) != null) continue;
                    Drawable d = rasterize(icon(a), dockPx);
                    if (d != null && iconGen == gen) dockCache.put(a.key, d);
                }
                if (!dockTodo.isEmpty() && iconGen == gen) {
                    mainHandler.post(() -> {
                        if (iconGen == gen) bindDock();
                    });
                }
                if (lCache == null || listTodo.isEmpty()) return;
                boolean uiPending = false;
                long lastPost = 0;
                for (int i = 0, total = listTodo.size(); i < total; i++) {
                    if (iconGen != gen || iconCache != lCache) return;
                    App a = listTodo.get(i);
                    if (lCache.get(a.key) != null) continue;
                    Drawable d = rasterize(icon(a), listPx);
                    if (d != null && iconGen == gen && iconCache == lCache) {
                        lCache.put(a.key, d);
                        uiPending = true;
                    }
                    long now = SystemClock.uptimeMillis();
                    if (uiPending && (i == total - 1 || now - lastPost >= 24)) {
                        uiPending = false;
                        lastPost = now;
                        mainHandler.post(() -> {
                            if (iconGen == gen && iconCache == lCache) refreshVisibleListIcons();
                        });
                    }
                }
            } finally {
                if (iconWorkingGen == gen) iconWorkingGen = -1;
            }
        }, "kld-icons");
        w.setPriority(Thread.NORM_PRIORITY - 1);
        w.start();
    }

    private void refreshVisibleListIcons() {
        if (iconCache == null) return;
        for (int i = 0, c = list.getChildCount(); i < c; i++) {
            RowTag rt = (RowTag) list.getChildAt(i).getTag();
            if (rt != null && (rt.icon == iconPlaceholder || rt.icon == null)) {
                Drawable d = iconCache.get(rt.key);
                if (d != null) {
                    rt.icon = d;
                    rt.name.setCompoundDrawablesRelative(d, null, null, null);
                }
            }
        }
    }

    // ---- usage & limits ----

    private void verifyOwner(final Runnable onVerified) {
        final KeyguardManager km = getSystemService(KeyguardManager.class);
        if (km == null || !km.isDeviceSecure()) {
            onVerified.run();
            return;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                BiometricPrompt.Builder b = new BiometricPrompt.Builder(this)
                        .setTitle("App limits")
                        .setSubtitle("Verify you are the owner");
                if (Build.VERSION.SDK_INT >= 30) {
                    b.setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_WEAK
                            | BiometricManager.Authenticators.DEVICE_CREDENTIAL);
                } else {
                    b.setDeviceCredentialAllowed(true);
                }
                b.build().authenticate(new CancellationSignal(), getMainExecutor(),
                        new BiometricPrompt.AuthenticationCallback() {
                            @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                                onVerified.run();
                            }
                            @Override public void onAuthenticationError(int errorCode, CharSequence errString) {
                                if (errorCode == BiometricPrompt.BIOMETRIC_ERROR_NO_BIOMETRICS
                                        || errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_NOT_PRESENT
                                        || errorCode == BiometricPrompt.BIOMETRIC_ERROR_HW_UNAVAILABLE) {
                                    confirmDeviceCredential(km, onVerified);
                                }
                            }
                        });
                return;
            } catch (Exception ignored) { }
        }
        confirmDeviceCredential(km, onVerified);
    }

    @SuppressWarnings("deprecation")
    private void confirmDeviceCredential(KeyguardManager km, Runnable onVerified) {
        try {
            Intent intent = km.createConfirmDeviceCredentialIntent("App limits", "Verify you are the owner");
            if (intent != null) {
                pendingOwnerAction = onVerified;
                startActivityForResult(intent, REQ_OWNER);
                return;
            }
        } catch (Exception ignored) { }
        onVerified.run();
    }

    private int limitMinutes(App a) {
        Integer m = a == null || a.user != null ? null : appLimits.get(a.key);
        return m == null ? 0 : m;
    }

    private long usageMsVal(String pkg) {
        Long ms = usageMs.get(pkg);
        return ms == null ? 0L : ms;
    }

    private boolean isBlocked(App a) {
        if (a == null || a.user != null || !blockedKeys.contains(a.key)) return false;
        return lastUsageDayStart == 0 || lastUsageDayStart == dayStartMs();
    }

    private void setAppLimit(App a, int mins) {
        if (mins <= 0) {
            appLimits.remove(a.key);
            limits.edit().remove(a.key).apply();
        } else {
            appLimits.put(a.key, mins);
            limits.edit().putInt(a.key, mins).apply();
        }
        refreshLimitState();
        dirty = true;
        if (mins > 0 && lastUsageUptime == 0) syncUsage();
    }

    private String appLimitsSettingsValue() {
        int active = 0;
        for (App a : byKey.values()) {
            if (a.user == null && appLimits.containsKey(a.key)) active++;
        }
        if (active > 0 && !hasUsagePermission()) return "No access";
        return String.valueOf(active);
    }

    private String appLimitRowValue(App a) {
        int mins = limitMinutes(a);
        if (mins <= 0) return "";
        if (blockedKeys.contains(a.key)) return "Blocked (" + formatMinutes(mins) + ")";
        String r = rightLabels.get(a.key);
        return r != null ? r : formatMinutes(mins);
    }

    private String appLimitMenuValue(App a) {
        int mins = limitMinutes(a);
        if (mins <= 0) return "Off";
        if (blockedKeys.contains(a.key)) return "Blocked (" + formatMinutes(mins) + ")";
        return formatMinutes(mins);
    }

    private void refreshLimitState() {
        refreshLimitState((showUsage || !appLimits.isEmpty()) && hasUsagePermission());
    }

    private void refreshLimitState(boolean perm) {
        blockedKeys.clear();
        rightLabels.clear();
        if (!showUsage && appLimits.isEmpty()) return;
        for (App a : byKey.values()) {
            if (a.user != null) continue;
            String pkg = a.cn.getPackageName();
            int mins = limitMinutes(a);
            if (mins > 0) {
                if (perm) {
                    long used = usageMsVal(pkg);
                    if (used >= mins * 60_000L) {
                        blockedKeys.add(a.key);
                        rightLabels.put(a.key, "Blocked");
                    } else {
                        String u = formatDuration(used);
                        rightLabels.put(a.key, (u != null ? u : "0m") + " / " + formatMinutes(mins));
                    }
                } else {
                    rightLabels.put(a.key, "No access");
                }
            } else if (showUsage && perm) {
                String u = formatDuration(usageMsVal(pkg));
                if (u != null) rightLabels.put(a.key, u);
            }
        }
    }

    private void clearUsageState() {
        lastUsageUptime = 0;
        lastUsageDayStart = 0;
        hasSyncedUsage = false;
        usageMs.clear();
        rightLabels.clear();
        blockedKeys.clear();
    }

    private void notifyUsageViews() {
        sortShown();
        adapter.notifyDataSetChanged();
        bindDock();
        if (appLimitsAdapter != null) appLimitsAdapter.notifyDataSetChanged();
    }

    private static long dayStartMs() {
        Calendar cal = Calendar.getInstance();
        cal.set(Calendar.HOUR_OF_DAY, 0);
        cal.set(Calendar.MINUTE, 0);
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    private boolean hasUsagePermission() {
        if (aom == null) return false;
        try {
            int mode = Build.VERSION.SDK_INT >= 29
                    ? aom.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName())
                    : aom.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), getPackageName());
            return mode == AppOpsManager.MODE_ALLOWED || (mode == AppOpsManager.MODE_DEFAULT
                    && checkSelfPermission(android.Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED);
        } catch (Exception e) {
            return false;
        }
    }

    private void openUsageAccessSettings() {
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS,
                        Uri.fromParts("package", getPackageName(), null)));
                return;
            } catch (Exception ignored) { }
        }
        try {
            startActivity(new Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS));
        } catch (Exception ignored) { }
    }

    private void syncUsage() {
        if ((!showUsage && appLimits.isEmpty()) || !hasUsagePermission()) {
            ++usageGen;
            if (!usageMs.isEmpty() || !rightLabels.isEmpty() || !blockedKeys.isEmpty()
                    || lastUsageUptime != 0 || lastUsageDayStart != 0) {
                clearUsageState();
                refreshLimitState(false);
                notifyUsageViews();
            }
            return;
        }
        long today = dayStartMs();
        if (lastUsageDayStart != 0 && lastUsageDayStart != today) {
            clearUsageState();
            refreshLimitState(true);
            notifyUsageViews();
        }
        if (usm == null || usageWorkingGen == usageGen) return;
        if (lastUsageUptime != 0 && SystemClock.uptimeMillis() - lastUsageUptime < 2000L) return;
        final int gen = ++usageGen;
        final long queryDayStart = today;
        usageWorkingGen = gen;
        Thread w = new Thread(() -> {
            HashMap<String, Long> next = null;
            try {
                next = queryTodayUsage(queryDayStart);
            } finally {
                final HashMap<String, Long> result = next;
                mainHandler.post(() -> {
                    if (usageWorkingGen == gen) usageWorkingGen = -1;
                    if (gen != usageGen || (!showUsage && appLimits.isEmpty())) return;
                    lastUsageUptime = SystemClock.uptimeMillis();
                    lastUsageDayStart = queryDayStart;
                    if (result != null && (!hasSyncedUsage || !result.equals(usageMs))) {
                        hasSyncedUsage = true;
                        usageMs.clear();
                        usageMs.putAll(result);
                        refreshLimitState(true);
                        notifyUsageViews();
                    }
                });
            }
        }, "kld-usage");
        w.setPriority(Thread.NORM_PRIORITY - 1);
        w.start();
    }

    private HashMap<String, Long> queryTodayUsage(long dayStart) {
        HashMap<String, Long> out = new HashMap<>();
        if (usm == null) return out;
        long now = System.currentTimeMillis();
        UsageEvents events;
        try {
            events = usm.queryEvents(Math.max(0L, dayStart - 12L * 3600_000L), now);
        } catch (Exception e) {
            return out;
        }
        if (events == null) return out;

        // Per-package state: [0] = total ms today, [1] = active start ts, [2] = active activity count.
        HashMap<String, long[]> state = new HashMap<>();
        UsageEvents.Event ev = new UsageEvents.Event();
        String selfPkg = getPackageName();
        int active = 0;
        while (events.hasNextEvent()) {
            if (!events.getNextEvent(ev)) break;
            int type = ev.getEventType();
            long ts = ev.getTimeStamp();
            if (type == UsageEvents.Event.MOVE_TO_FOREGROUND) {
                String pkg = ev.getPackageName();
                if (pkg == null || pkg.equals(selfPkg)) continue;
                long[] s = state.get(pkg);
                if (s == null) {
                    s = new long[3];
                    state.put(pkg, s);
                }
                if (s[2]++ == 0) {
                    s[1] = ts;
                    active++;
                }
            } else if (type == UsageEvents.Event.MOVE_TO_BACKGROUND) {
                String pkg = ev.getPackageName();
                if (pkg == null) continue;
                long[] s = state.get(pkg);
                if (s != null && s[2] > 0 && --s[2] == 0) {
                    long start = Math.max(s[1], dayStart);
                    long end = Math.min(ts, now);
                    if (end > start) s[0] += end - start;
                    active--;
                }
            } else if (active > 0 && Build.VERSION.SDK_INT >= 29 && (type == UsageEvents.Event.SCREEN_NON_INTERACTIVE
                    || type == UsageEvents.Event.KEYGUARD_SHOWN
                    || type == UsageEvents.Event.DEVICE_SHUTDOWN)) {
                for (long[] s : state.values()) {
                    if (s[2] > 0) {
                        long start = Math.max(s[1], dayStart);
                        long end = Math.min(ts, now);
                        if (end > start) s[0] += end - start;
                        s[2] = 0;
                    }
                }
                active = 0;
            } else if (active > 0 && Build.VERSION.SDK_INT >= 29 && type == UsageEvents.Event.DEVICE_STARTUP) {
                for (long[] s : state.values()) s[2] = 0;
                active = 0;
            }
        }
        for (Map.Entry<String, long[]> e : state.entrySet()) {
            if (e.getValue()[0] > 0L) out.put(e.getKey(), e.getValue()[0]);
        }
        return out;
    }

    private static String formatDuration(long ms) {
        if (ms < 1000L) return null;
        long mins = ms / 60_000L;
        return mins == 0L ? "<1m" : formatMinutes(mins);
    }

    private static String formatMinutes(long mins) {
        long hours = mins / 60L, rem = mins % 60L;
        if (hours == 0L) return mins + "m";
        return rem == 0L ? hours + "h" : hours + "h " + rem + "m";
    }

    // ---- small view helpers ----

    private void reloadIfNeeded() {
        if (reload) {
            reload = false;
            load();
            bind();
        }
    }

    private ListView plainList() {
        ListView lv = new ListView(this);
        lv.setDivider(null);
        lv.setSelector(android.R.color.transparent);
        lv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        lv.setVerticalScrollBarEnabled(false);
        return lv;
    }

    private FrameLayout wrapWithScrollbar(final ListView lv) {
        FrameLayout box = new FrameLayout(this);
        box.addView(lv, new FrameLayout.LayoutParams(-1, -1));
        final ScrollbarView bar = new ScrollbarView(lv);
        box.addView(bar, new FrameLayout.LayoutParams(dp(28), -1, Gravity.END));
        lv.setOnScrollListener(new AbsListView.OnScrollListener() {
            public void onScrollStateChanged(AbsListView view, int scrollState) { }
            public void onScroll(AbsListView view, int firstVisibleItem, int visibleItemCount, int totalItemCount) {
                bar.syncFromList();
            }
        });
        lv.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> bar.syncFromList());
        return box;
    }

    private final class ScrollbarView extends View {
        private final ListView lv;
        private final Paint paint = new Paint();
        private final int barW = dp(4), barInset = dp(4), minThumbH = dp(32), padV = dp(8);
        private int rowHeight = dp(56), maxScroll;
        private float frac, visibleRatio, grabOffset, lastThumbTop = -1f;
        private boolean scrollable, dragging;

        ScrollbarView(ListView lv) {
            super(MainActivity.this);
            this.lv = lv;
            paint.setColor(SEC);
        }

        void syncFromList() {
            if (dragging) return;
            int count = lv.getCount();
            int viewH = lv.getHeight() - lv.getPaddingTop() - lv.getPaddingBottom();
            if (count <= 0 || viewH <= 0) {
                if (scrollable) {
                    scrollable = false;
                    invalidate();
                }
                return;
            }
            View first = lv.getChildAt(0);
            if (first != null && first.getHeight() > 0) rowHeight = first.getHeight();
            int totalH = count * rowHeight;
            maxScroll = totalH - viewH;
            if (maxScroll <= 0) {
                if (scrollable) {
                    scrollable = false;
                    invalidate();
                }
                return;
            }
            scrollable = true;
            visibleRatio = Math.min(1f, (float) viewH / totalH);
            int firstPos = lv.getFirstVisiblePosition();
            int firstTop = first != null ? first.getTop() - lv.getPaddingTop() : 0;
            float scrollY = firstPos * (float) rowHeight - firstTop;
            float nextFrac = Math.max(0f, Math.min(1f, scrollY / maxScroll));
            float trackH = Math.max(0f, getHeight() - 2f * padV);
            float thumbH = Math.max(minThumbH, Math.min(trackH, trackH * visibleRatio));
            float nextTop = padV + nextFrac * Math.max(0f, trackH - thumbH);
            if (Math.abs(nextTop - lastThumbTop) >= 1f || nextFrac != frac) {
                frac = nextFrac;
                invalidate();
            }
        }

        @Override protected void onDraw(Canvas canvas) {
            if (!scrollable) return;
            int h = getHeight();
            float trackH = h - 2f * padV;
            if (trackH <= 0f) return;
            float thumbH = Math.max(minThumbH, Math.min(trackH, trackH * visibleRatio));
            float thumbTop = padV + frac * Math.max(0f, trackH - thumbH);
            lastThumbTop = thumbTop;
            paint.setColor(dragging ? TEXT : SEC);
            boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
            float left = rtl ? barInset : getWidth() - barInset - barW;
            canvas.drawRect(left, thumbTop, left + barW, thumbTop + thumbH, paint);
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            if (!scrollable || maxScroll <= 0) return false;
            int h = getHeight();
            float trackH = h - 2f * padV;
            if (trackH <= 0f) return false;
            float thumbH = Math.max(minThumbH, Math.min(trackH, trackH * visibleRatio));
            float travel = Math.max(1f, trackH - thumbH);
            float y = ev.getY();
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    dragging = true;
                    getParent().requestDisallowInterceptTouchEvent(true);
                    float curTop = padV + frac * travel;
                    if (y >= curTop - padV && y <= curTop + thumbH + padV) {
                        grabOffset = Math.max(0f, Math.min(thumbH, y - curTop));
                    } else {
                        grabOffset = thumbH * 0.5f;
                    }
                    scrollToTouch(y, thumbH, travel);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (dragging) scrollToTouch(y, thumbH, travel);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    getParent().requestDisallowInterceptTouchEvent(false);
                    invalidate();
                    return true;
            }
            return super.onTouchEvent(ev);
        }

        private void scrollToTouch(float y, float thumbH, float travel) {
            float nextTop = Math.max(0f, Math.min(travel, y - padV - grabOffset));
            frac = nextTop / travel;
            int count = lv.getCount();
            if (count > 0 && rowHeight > 0) {
                int targetY = Math.round(frac * maxScroll);
                int idx = Math.max(0, Math.min(count - 1, targetY / rowHeight));
                int offset = -(targetY % rowHeight);
                lv.setSelectionFromTop(idx, offset);
            }
            invalidate();
        }
    }

    int dp(int v) { return (int) (v * density + 0.5f); }

    LinearLayout column() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(BG);
        c.setOnApplyWindowInsetsListener((v, w) -> {
            v.setPadding(w.getSystemWindowInsetLeft(), w.getSystemWindowInsetTop(),
                    w.getSystemWindowInsetRight(), w.getSystemWindowInsetBottom());
            return w;
        });
        return c;
    }

    private View rule() {
        View v = new View(this);
        v.setBackgroundColor(DIV);
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, dp(1)));
        return v;
    }

    LinearLayout pageItems() {
        LinearLayout items = new LinearLayout(this);
        items.setOrientation(LinearLayout.VERTICAL);
        return items;
    }

    TextView pageText(String text, int size, boolean secondary) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextSize(size);
        view.setTextColor(secondary ? SEC : TEXT);
        return view;
    }

    void addPageHeader(LinearLayout root, String title, String backLabel, Runnable back,
                       String actionLabel, int actionIcon, Runnable action) {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(56));
        if (back != null) {
            ImageView arrow = new ImageView(this);
            arrow.setImageResource(R.drawable.ic_page_back);
            arrow.setContentDescription(backLabel);
            arrow.setScaleType(ImageView.ScaleType.CENTER);
            arrow.setOnClickListener(v -> back.run());
            header.addView(arrow, new LinearLayout.LayoutParams(dp(48), dp(48)));
        }
        TextView heading = pageText(title, 18, false);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        heading.setPaddingRelative(dp(4), dp(8), dp(8), dp(8));
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        if (action != null) header.addView(pageAction(actionLabel, actionIcon, action));
        root.addView(header);
        root.addView(rule());
    }

    TextView pageAction(String label, int icon, Runnable click) {
        TextView action = pageText(label, 14, false);
        action.setMinHeight(dp(48));
        action.setMinWidth(dp(48));
        action.setGravity(Gravity.CENTER);
        action.setPaddingRelative(dp(12), dp(8), dp(16), dp(8));
        if (icon != 0) {
            action.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            action.setCompoundDrawablePadding(dp(8));
        }
        action.setOnClickListener(v -> click.run());
        return action;
    }

    void addPageSection(LinearLayout items, String title) {
        TextView heading = pageText(title, 14, true);
        heading.setPaddingRelative(dp(16), dp(16), dp(16), dp(8));
        if (Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        items.addView(heading);
    }

    void addPageDivider(LinearLayout items) { items.addView(rule()); }

    void addRow(LinearLayout parent, String label, String value, View.OnClickListener click) {
        parent.addView(row(label, value, click));
        parent.addView(rule());
    }

    void addScrolled(LinearLayout s, LinearLayout items) {
        ScrollView sv = new ScrollView(this);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        sv.setVerticalScrollBarEnabled(false);
        sv.addView(items);
        s.addView(sv, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void setRowValue(View row, String text) {
        ((TextView) ((LinearLayout) row).getChildAt(1)).setText(text);
    }

    private View row(String label, String value, View.OnClickListener click) {
        LinearLayout r = new LinearLayout(this);
        r.setMinimumHeight(dp(48));
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(dp(16), dp(12), dp(16), dp(12));
        TextView l = new TextView(this);
        l.setTextSize(18);
        l.setTextColor(TEXT);
        l.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        l.setSingleLine(true);
        l.setEllipsize(TextUtils.TruncateAt.END);
        l.setText(label);
        r.addView(l, new LinearLayout.LayoutParams(0, -2, 1));
        TextView val = new TextView(this);
        val.setTextSize(14);
        val.setTextColor(SEC);
        val.setText(value);
        if (!value.isEmpty()) val.setPaddingRelative(dp(16), 0, 0, 0);
        r.addView(val);
        if (click != null) r.setOnClickListener(click);
        return r;
    }
}
