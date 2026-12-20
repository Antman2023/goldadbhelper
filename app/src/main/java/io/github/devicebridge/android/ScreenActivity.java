package io.github.devicebridge.android;

import android.app.AlertDialog;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.content.res.TypedArray;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;

import android.graphics.SurfaceTexture;
import android.net.Uri;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import io.github.devicebridge.core.AdbSession;
import io.github.devicebridge.core.ScrcpyProtocol;
import java.io.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Separate connection settings and remote session; ordinary Android controls, no copied artwork. */
public final class ScreenActivity extends ThemedActivity implements ScreenController.Listener, TextureView.SurfaceTextureListener, Ui.DialogOwner {
    private final List<android.app.Dialog> dialogs = new ArrayList<>();
    @Override public void ownDialog(android.app.Dialog dialog) {
        dialogs.add(dialog);
        dialog.setOnDismissListener(d -> dialogs.remove(dialog));
    }
    private static final int EXPORT_PNG = 4101;
    private enum Icon { NAVIGATION, HELP, MORE, BACK, SCREENSHOT, FULLSCREEN, DRAG }

    private ScreenController controller;
    private AdbSession session;
    private final java.util.function.Consumer<AdbSession> sessionLoss = lost -> {
        if (lost == session) leaveDisconnected();
    };
    private final List<View> navigationActions = new ArrayList<>();
    private ScreenController.Options options = new ScreenController.Options();
    private SharedPreferences prefs;
    private String targetDescription = "";
    private FrameLayout root, picture;
    private TextureView texture;
    private ImageView screenshot;
    private TextView status;
    private View screenshotAction, fullscreenAction;
    private RemoteSettingsView settings;
    private final List<Runnable> chromeAppearance = new ArrayList<>();
    private boolean renderedDark, statusError;
    private Surface surface;
    private SurfaceTexture activeTexture;
    private Bitmap shownBitmap;
    private int frameWidth, frameHeight, resolutionIndex, navigationIndex = 1, orientationIndex;
    private boolean fullScreen, viewing, resumed, exporting, savingScreenshot, firstFrame;
    private byte[] exportPng;
    private final Map<Integer, int[]> pointers = new LinkedHashMap<>();
    private int[] startPoint;
    private long downAt;
    private boolean compatibleGesture, multiplePointers;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        renderedDark = Ui.dark(this);
        setTitle("远程控制");
        prefs = getSharedPreferences(RemoteSettingsView.PREFERENCES, MODE_PRIVATE);
        readSettings();
        session = BridgeRuntime.session();
        if (session != null && (session.state() == AdbSession.State.CLOSED || session.state() == AdbSession.State.FAILED)) {
            finish(); // The parent owns the single reconnect decision.
            return;
        }
        if (session == null || session.state() != AdbSession.State.CONNECTED) {
            ownDialog(new AlertDialog.Builder(this).setTitle("未连接设备").setMessage("请先在连接页选择并授权目标设备。")
                    .setPositiveButton("返回", (d, w) -> finish()).setOnCancelListener(d -> finish()).show());
            return;
        }
        targetDescription = session.target();
        controller = new ScreenController(this, session, this);
        root = new FrameLayout(this); root.setBackgroundColor(Ui.page(this));
        Compatibility.inset(root, true);
        setContentView(root);
        if (saved != null && saved.getBoolean("viewing")) showScreen();
        else {
            showSettings();
            if (saved == null && getIntent().getBooleanExtra(RemoteSettingsView.CONNECT_IMMEDIATELY, false)) connect();
        }
    }
    @Override public void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        boolean dark = Ui.dark(this);
        if (renderedDark == dark) return;
        renderedDark = dark;

        // Keep the existing view hierarchy attached to the video surface.
        Resources.Theme theme = getResources().newTheme();
        theme.applyStyle(R.style.AppTheme, true);
        getTheme().setTo(theme);
        Compatibility.systemBarColors(getWindow(), Ui.color(this, R.color.ui_status_bar),
                Ui.color(this, R.color.ui_navigation_bar), getResources().getBoolean(R.bool.ui_light_status_bar));
        if (root != null) updateChromeAppearance();
        if (settings != null) settings.applyAppearance();
    }

    @Override boolean canRecreateForAppearance() {
        return !viewing && !exporting && exportPng == null;
    }

    private void updateChromeAppearance() {
        root.setBackgroundColor(Ui.page(this));
        for (Runnable restyle : chromeAppearance) restyle.run();
        updateStatusColor();
    }

    private void updateStatusColor() {
        if (status != null) status.setTextColor(statusError ? Ui.color(this, R.color.ui_danger) : Ui.muted(this));
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private TextView label(String text, int sp) {
        TextView v = new TextView(this); v.setText(text); v.setTextSize(sp); v.setTextColor(Ui.ink(this)); v.setPadding(dp(12), dp(8), dp(12), dp(8)); return v;
    }
    private Button button(String text, Runnable action) {
        Button b = new Button(this); b.setText(text); b.setAllCaps(false); b.setOnClickListener(v -> { if (canControl()) action.run(); });
        navigationActions.add(b);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setMinHeight(dp(48));
        b.setMinimumHeight(dp(48));
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setTextSize(14);
        b.setPadding(dp(4), 0, dp(4), 0);
        chromeAppearance.add(() -> {
            b.setTextColor(Ui.ink(this));
            TypedArray style = obtainStyledAttributes(null, new int[]{android.R.attr.background},
                    android.R.attr.buttonStyle, 0);
            Drawable background;
            try { background = style.getDrawable(0); } finally { style.recycle(); }
            if (background != null) {
                int start = b.getPaddingStart(), end = b.getPaddingEnd();
                int top = b.getPaddingTop(), bottom = b.getPaddingBottom();
                b.setBackground(background);
                b.setPaddingRelative(start, top, end, bottom);
            }
        });
        return b;
    }
    private LinearLayout column() { LinearLayout l = new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private CheckBox check(String title, boolean selected) { CheckBox c = new CheckBox(this); c.setText(title); c.setChecked(selected); c.setPadding(dp(12), dp(8), dp(12), dp(8)); return c; }
    private void showSettings() {
        viewing = false;
        releasePointers(); frameWidth = frameHeight = 0;
        exporting = false;
        if (controller != null) controller.stop();
        disposeSurface(); root.removeAllViews(); applyFullscreen(false);
        chromeAppearance.clear();
        status = null;
        screenshotAction = fullscreenAction = null;
        navigationActions.clear();
        LinearLayout outer = column(); root.addView(outer, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout toolbar = toolbar("远程控制", this::settingsNavigation, true);
        addToolbarAction(toolbar, toolbarIcon(Icon.HELP, "帮助", this::help));
        View overflow = toolbarIcon(Icon.MORE, "更多选项", null);
        overflow.setOnClickListener(v -> settingsMenu(v));
        addToolbarAction(toolbar, overflow);
        outer.addView(toolbar, new LinearLayout.LayoutParams(-1, dp(56)));

        settings = new RemoteSettingsView(this, this::connect);
        settings.setId(R.id.remote_settings_scroll);
        outer.addView(settings, new LinearLayout.LayoutParams(-1, 0, 1));
        updateChromeAppearance();
        if (resumed) refreshAppearance();
    }
    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable background = new GradientDrawable(); background.setColor(color); background.setCornerRadius(dp(radius)); return background;
    }
    private void connect() {
        if (viewing) return;
        readSettings();
        options.turnScreenOff = options.turnScreenOff && !options.compatibility; saveSettings();
        if (options.turnScreenOff || options.stayAwake) {
            ownDialog(new AlertDialog.Builder(this).setTitle("确认远控设置").setMessage("目标：" + targetDescription + "\n会话中将按设置改变目标物理屏幕/保持唤醒状态。正常退出时服务端尝试恢复；断线或系统限制可能影响恢复。")
                    .setNegativeButton("取消", null).setPositiveButton("连接", (d, w) -> { if (!viewing) showScreen(); }).show());
        } else showScreen();
    }
    private void settingsNavigation() {
        ownDialog(new AlertDialog.Builder(this).setTitle("当前设备：" + targetDescription)
                .setItems(new String[]{"返回设备管理", "高级设置", "控制帮助"}, (d, which) -> {
                    if (which == 0) finish(); else if (which == 1) advanced(); else help();
                }).setNegativeButton("取消", null).show());
    }
    private void settingsMenu(View anchor) {
        PopupMenu menu = new PopupMenu(this, anchor);
        menu.getMenu().add(0, 0, 0, "高级设置"); menu.getMenu().add(0, 1, 1, "当前设备"); menu.getMenu().add(0, 2, 2, "开源组件");
        menu.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 0) advanced();
            else if (item.getItemId() == 1) ownDialog(new AlertDialog.Builder(this).setTitle("当前设备").setMessage(targetDescription).setPositiveButton("确定", null).show());
            else provenance();
            return true;
        }); menu.show();
    }
    private void provenance() { RemoteSettingsView.showProvenance(this); }
    private LinearLayout toolbar(String title, Runnable back, boolean navigation) {
        LinearLayout bar = new LinearLayout(this); bar.setGravity(Gravity.CENTER_VERTICAL);
        addToolbarAction(bar, toolbarIcon(navigation ? Icon.NAVIGATION : Icon.BACK,
                navigation ? "导航" : "退出远程控制", back));
        TextView name = new TextView(this); name.setText(title); name.setTextSize(18); name.setGravity(Gravity.CENTER_VERTICAL);
        name.setPaddingRelative(dp(navigation ? 8 : 4), 0, dp(navigation ? 4 : 2), 0);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        chromeAppearance.add(() -> {
            bar.setBackgroundColor(Ui.page(this));
            name.setTextColor(Ui.ink(this));
        });
        bar.addView(name, new LinearLayout.LayoutParams(0, dp(56), 1)); return bar;
    }
    private void addToolbarAction(LinearLayout toolbar, View action) {
        toolbar.addView(action, new LinearLayout.LayoutParams(dp(48), dp(48)));
    }
    private View toolbarIcon(Icon kind, String description, Runnable action) {
        View icon = new View(this) {
            private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF camera = new RectF(-10, -6, 10, 8);
            @Override protected void onDraw(Canvas canvas) {
                super.onDraw(canvas); canvas.save(); canvas.translate(getWidth() / 2f, getHeight() / 2f);
                float density = getResources().getDisplayMetrics().density; canvas.scale(density, density);
                paint.setColor(Ui.muted(ScreenActivity.this)); paint.setStrokeWidth(2); paint.setStrokeCap(Paint.Cap.ROUND); paint.setStyle(Paint.Style.STROKE);
                switch (kind) {
                    case NAVIGATION:
                        for (int y = -5; y <= 5; y += 5) canvas.drawLine(-8, y, 8, y, paint);
                        break;
                    case HELP:
                        canvas.drawCircle(0, 0, 9, paint); paint.setStyle(Paint.Style.FILL); paint.setTextSize(15); paint.setTextAlign(Paint.Align.CENTER);
                        canvas.drawText("?", 0, -(paint.ascent() + paint.descent()) / 2f, paint);
                        break;
                    case MORE:
                        paint.setStyle(Paint.Style.FILL);
                        for (int y = -6; y <= 6; y += 6) canvas.drawCircle(0, y, 1.8f, paint);
                        break;
                    case BACK:
                        canvas.drawLine(7, 0, -7, 0, paint); canvas.drawLine(-7, 0, -1, -6, paint); canvas.drawLine(-7, 0, -1, 6, paint);
                        break;
                    case SCREENSHOT:
                        canvas.drawRoundRect(camera, 2, 2, paint);
                        canvas.drawLine(-4, -9, 4, -9, paint);
                        canvas.drawCircle(0, 1, 3, paint);
                        break;
                    case FULLSCREEN:
                        for (int x = -1; x <= 1; x += 2) for (int y = -1; y <= 1; y += 2) {
                            int corner = fullScreen ? 3 : 8;
                            int end = fullScreen ? 8 : 3;
                            canvas.drawLine(x * corner, y * corner, x * end, y * corner, paint);
                            canvas.drawLine(x * corner, y * corner, x * corner, y * end, paint);
                        }
                        break;
                    case DRAG:
                        paint.setStyle(Paint.Style.FILL);
                        for (int x = -3; x <= 3; x += 6) for (int y = -6; y <= 6; y += 6) {
                            canvas.drawCircle(x, y, 1.5f, paint);
                        }
                        break;
                }
                canvas.restore();
            }
            @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                if (isClickable()) info.setClassName(Button.class.getName());
            }
        };
        icon.setContentDescription(description); icon.setFocusable(true);
        chromeAppearance.add(() -> {
            icon.setBackground(Compatibility.ripple(Ui.rippleColor(this), null, rounded(Ui.surface(this), 24)));
            icon.invalidate();
        });
        if (action != null) icon.setOnClickListener(v -> action.run());
        return icon;
    }
    private void showScreen() {
        viewing = true; firstFrame = false; frameWidth = frameHeight = 0; root.removeAllViews();
        chromeAppearance.clear();
        settings = null;
        statusError = false;
        LinearLayout screen = column(); root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout bar = toolbar("远控", this::confirmExit, false);
        screenshotAction = toolbarIcon(Icon.SCREENSHOT, "保存截图", this::captureExport);
        fullscreenAction = toolbarIcon(Icon.FULLSCREEN, "", this::toggleFullscreen);
        addToolbarAction(bar, screenshotAction);
        addToolbarAction(bar, fullscreenAction);
        addToolbarAction(bar, toolbarIcon(Icon.MORE, "更多选项", this::sessionMenu));
        screen.addView(bar);
        updateControlAvailability();
        status = label("正在准备显示区域…", 12);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.CENTER_VERTICAL);
        status.setOnClickListener(v -> showStatusDetails());
        status.setFocusable(true);
        chromeAppearance.add(() -> status.setBackground(
                Compatibility.ripple(Ui.rippleColor(this), rounded(Ui.surface(this), 0), null)));
        screen.addView(status);
        picture = new FrameLayout(this); picture.setBackgroundColor(Color.BLACK); screen.addView(picture, new LinearLayout.LayoutParams(-1, 0, 1));
        texture = new TextureView(this); texture.setSurfaceTextureListener(this); picture.addView(texture, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        screenshot = new ImageView(this); screenshot.setScaleType(options.stretch ? ImageView.ScaleType.FIT_XY : ImageView.ScaleType.FIT_CENTER);
        picture.addView(screenshot, new FrameLayout.LayoutParams(-1, -1));
        screenshot.setVisibility(options.compatibility ? View.VISIBLE : View.GONE); texture.setVisibility(options.compatibility ? View.GONE : View.VISIBLE);
        View touches = new View(this); touches.setContentDescription("目标屏幕触控区域"); touches.setOnTouchListener(this::touch);
        picture.addView(touches, new FrameLayout.LayoutParams(-1, -1));
        picture.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> resizeVideo());
        if (navigationIndex == 0) screen.addView(navigation(false));
        else if (navigationIndex == 1) showFloatingNavigation(picture);
        updateChromeAppearance();
        applyFullscreen(fullScreen); applyOrientation();
        if (options.compatibility) startIfReady();
    }
    private static final class FloatingPosition {
        // Store fractions of the available travel, independent of screen size and density.
        float horizontal = .5f, vertical = 1f;
        boolean moved;
        private Float handleX;

        void rememberHandle(float x) { handleX = x; }

        float left(int travelX, int handleOffset) {
            if (handleX != null) {
                if (travelX > 0) horizontal = Math.max(0, Math.min(1, (handleX - handleOffset) / travelX));
                handleX = null;
            }
            return horizontal * Math.max(0, travelX);
        }

        void drag(float x, float y, int travelX, int travelY) {
            if (travelX > 0) horizontal = Math.max(0, Math.min(1, x / travelX));
            if (travelY > 0) vertical = Math.max(0, Math.min(1, y / travelY));
            moved = true;
        }

        float top(int travelY, int margin) {
            return Math.max(0, moved ? vertical * travelY : travelY - margin);
        }

        boolean isDrag(float dx, float dy, int slop) {
            return dx * dx + dy * dy > slop * slop;
        }
    }

    private void showFloatingNavigation(FrameLayout viewport) {
        FloatingPosition position = new FloatingPosition();
        LinearLayout keys = navigation(true);
        View handle = toolbarIcon(Icon.DRAG, "轻点收起悬浮导航，拖动可移动", null);
        LinearLayout floating = new LinearLayout(this) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int desired = dp(keys.getVisibility() == GONE ? 48 : 248);
                int width = Math.min(MeasureSpec.getSize(widthSpec), desired);
                super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightSpec);
            }
            @Override protected void onLayout(boolean changed, int l, int t, int r, int b) {
                super.onLayout(changed, l, t, r, b);
                setX(position.left(viewport.getWidth() - getWidth(), handle.getLeft()));
                setY(position.top(viewport.getHeight() - getHeight(), dp(12)));
            }
        };
        floating.setGravity(Gravity.CENTER_VERTICAL);
        addToolbarAction(floating, handle);
        floating.addView(keys, new LinearLayout.LayoutParams(0, -2, 1));
        chromeAppearance.add(() -> floating.setBackground(
                rounded(Ui.color(this, R.color.ui_floating_surface), 14)));
        viewport.addView(floating, new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));
        handle.setOnClickListener(v -> {
            position.rememberHandle(floating.getX() + handle.getLeft());
            boolean collapse = keys.getVisibility() == View.VISIBLE;
            keys.setVisibility(collapse ? View.GONE : View.VISIBLE);
            handle.setContentDescription(collapse ? "轻点展开悬浮导航，拖动可移动" : "轻点收起悬浮导航，拖动可移动");
        });
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        handle.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY, left, top;
            boolean dragging, cancelled;
            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    downX = event.getRawX();
                    downY = event.getRawY();
                    left = floating.getX();
                    top = floating.getY();
                    dragging = cancelled = false;
                    view.setPressed(true);
                } else if (action == MotionEvent.ACTION_CANCEL || action == MotionEvent.ACTION_POINTER_DOWN) {
                    cancelled = true;
                    view.setPressed(false);
                } else if (!cancelled && (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    dragging |= position.isDrag(dx, dy, slop);
                    if (dragging) {
                        int travelX = Math.max(0, viewport.getWidth() - floating.getWidth());
                        int travelY = Math.max(0, viewport.getHeight() - floating.getHeight());
                        position.drag(left + dx, top + dy, travelX, travelY);
                        floating.setX(position.left(travelX, handle.getLeft()));
                        floating.setY(position.top(travelY, 0));
                    }
                    if (action == MotionEvent.ACTION_UP) {
                        view.setPressed(false);
                        if (!dragging) view.performClick();
                    }
                }
                return true;
            }
        });
    }
    private LinearLayout navigation(boolean floating) {
        LinearLayout row = new LinearLayout(this); row.setGravity(Gravity.CENTER);
        if (!floating) chromeAppearance.add(() -> row.setBackgroundColor(Ui.raised(this)));
        row.addView(button("返回", () -> controller.key(4)), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button("主页", () -> controller.key(3)), new LinearLayout.LayoutParams(0, -2, 1));
        row.addView(button("最近", () -> controller.key(187)), new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }
    private void sessionMenu() {
        String[] items = {"重新投屏", "输入文本", "本机显示方向", "旋转目标屏幕", "目标物理屏幕", "连接参数", "控制帮助"};
        ArrayAdapter<String> actions = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override public boolean areAllItemsEnabled() { return false; }
            @Override public boolean isEnabled(int i) { return i == 1 ? canControl() : (i != 3 && i != 4) || (canControl() && !options.compatibility); }
            @Override public View getView(int i, View view, ViewGroup parent) {
                View row = super.getView(i, view, parent);
                row.setEnabled(isEnabled(i));
                row.setAlpha(row.isEnabled() ? 1f : .45f);
                return row;
            }
        };
        ownDialog(new AlertDialog.Builder(this).setTitle("远程控制").setAdapter(actions, (d, which) -> {
            if (!actions.isEnabled(which)) return;
            switch (which) {
                case 0: reconnect(); break;
                case 1: inputText(); break;
                case 2: chooseOrientation(); break;
                case 3: try { controller.rotateDevice(); } catch (RuntimeException e) { onError(e.getMessage()); } break;
                case 4: choosePower(); break;
                case 5: showSettings(); break;
                case 6: help(); break;
                default: break;
            }
        }).show());
    }
    private boolean connected() {
        return session != null && session == BridgeRuntime.session() && session.state() == AdbSession.State.CONNECTED;
    }
    private boolean canControl() {
        return viewing && resumed && firstFrame && controller.running() && connected();
    }
    private void leaveDisconnected() {
        if (isFinishing() || isDestroyed()) return;
        viewing = false;
        firstFrame = false;
        pointers.clear();
        compatibleGesture = false;
        controller.stop();
        updateControlAvailability();
        finish();
    }
    private void reconnect() {
        if (!connected()) { leaveDisconnected(); return; }
        releasePointers();
        controller.stop();
        exporting = false;
        updateControlAvailability();
        startIfReady();
    }
    private void showStatusDetails() {
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("投屏状态")
                .setMessage(status.getText()).setPositiveButton("关闭", null);
        if (statusError && !controller.running()) {
            dialog.setNeutralButton("重新投屏", (d, w) -> reconnect());
            dialog.setNegativeButton("连接参数", (d, w) -> showSettings());
        }
        ownDialog(dialog.show());
    }
    private void advanced() { RemoteSettingsView.showAdvanced(this); }
    private void chooseOrientation() {
        ownDialog(new AlertDialog.Builder(this).setTitle("本机显示方向").setSingleChoiceItems(new String[]{"跟随系统", "竖屏", "横屏"}, orientationIndex, (d, w) -> {
            orientationIndex = w; saveSettings(); applyOrientation(); d.dismiss();
        }).setNegativeButton("取消", null).show());
    }
    private void applyOrientation() { setRequestedOrientation(orientationIndex == 1 ? ActivityInfo.SCREEN_ORIENTATION_PORTRAIT : orientationIndex == 2 ? ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE : ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED); }
    private void choosePower() {
        if (options.compatibility) { onError("兼容模式不支持独立熄屏控制"); return; }
        ownDialog(new AlertDialog.Builder(this).setTitle("目标物理屏幕").setMessage("只改变物理屏幕显示，继续投屏；正常退出时尝试恢复。")
                .setNegativeButton("取消", null).setNeutralButton("点亮", (d,w) -> { if (canControl()) controller.screenPower(true); }).setPositiveButton("熄灭", (d,w) -> { if (canControl()) controller.screenPower(false); }).show());
    }
    private void help() { RemoteSettingsView.showHelp(this); }
    private void inputText() {
        EditText input = new EditText(this); input.setHint(options.compatibility ? "可打印英文字符，不含 %" : "输入要发送到目标设备的文本"); input.setMinLines(2);
        LinearLayout layout = column(); layout.setPadding(dp(16),0,dp(16),0); layout.addView(input);
        CheckBox paste = check("粘贴（覆盖目标剪贴板，可发送中文）", false); paste.setEnabled(!options.compatibility); layout.addView(paste);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("输入文本").setView(layout).setNegativeButton("取消", null).setPositiveButton("发送", null).create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (!canControl()) { input.setError("请等待投屏恢复"); return; }
            try { if (paste.isChecked()) controller.pasteText(input.getText().toString()); else controller.text(input.getText().toString()); dialog.dismiss(); }
            catch (RuntimeException e) { input.setError(e.getMessage()); }
        })); dialog.show(); ownDialog(dialog);
    }
    private void captureExport() {
        if (screenshotBusy() || !canControl()) return;
        exporting = true;
        updateControlAvailability();
        controller.capture((png, error) -> {
            exporting = false;
            if (error != null) {
                updateControlAvailability();
                screenshotError("获取截图失败：" + error);
                return;
            }
            if (ScreenshotStore.hasDirectory(this)) {
                writeScreenshot(png, null);
                return;
            }
            exportPng = png;
            updateControlAvailability();
            Intent save = new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/png")
                    .putExtra(Intent.EXTRA_TITLE, "金甲虫ADB助手截图-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".png");
            try { startActivityForResult(save, EXPORT_PNG); }
            catch (RuntimeException e) {
                exportPng = null;
                updateControlAvailability();
                screenshotError("无法打开系统保存位置：" + e.getMessage());
            }
        });
    }
    private void screenshotError(String detail) {
        Toast.makeText(getApplicationContext(), detail, Toast.LENGTH_LONG).show();
    }
    private boolean screenshotBusy() { return exporting || savingScreenshot || exportPng != null; }
    private void updateControlAvailability() {
        boolean ready = canControl();
        for (View action : navigationActions) action.setEnabled(ready);
        if (screenshotAction == null) return;
        boolean busy = screenshotBusy();
        screenshotAction.setEnabled(ready && !busy);
        screenshotAction.setAlpha(ready && !busy ? 1f : 0.45f);
        screenshotAction.setContentDescription(busy ? "正在处理截图" : "保存截图");
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != EXPORT_PNG) return;
        byte[] png = exportPng;
        exportPng = null;
        if (result == RESULT_OK && data != null && data.getData() != null) {
            if (png != null) {
                writeScreenshot(png, data.getData());
                return;
            }
            screenshotError("截图已在页面重建后失效，请重新保存");
        }
        updateControlAvailability();
    }
    private void writeScreenshot(byte[] png, Uri destination) {
        savingScreenshot = true;
        updateControlAvailability();
        new Thread(() -> {
            String error = null;
            try {
                if (destination == null) ScreenshotStore.saveConfigured(this, png);
                else try (OutputStream output = getContentResolver().openOutputStream(destination, "w")) {
                    if (output == null) throw new IOException("无法写入所选文件");
                    output.write(png);
                    output.flush();
                }
            } catch (Exception e) {
                error = "保存失败：" + e.getMessage();
            }
            String failure = error;
            runOnUiThread(() -> {
                savingScreenshot = false;
                if (!isFinishing() && !isDestroyed()) updateControlAvailability();
                if (failure != null) screenshotError(failure);
                else Toast.makeText(getApplicationContext(), "截图已保存", Toast.LENGTH_SHORT).show();
            });
        }, "jinjiachong-png-export").start();
    }
    private boolean touch(View v, android.view.MotionEvent e) {
        if (!canControl() || frameWidth == 0 || frameHeight == 0) return true;
        int action = e.getActionMasked(), index = e.getActionIndex();
        if (options.compatibility) {
            if (action == android.view.MotionEvent.ACTION_DOWN) { startPoint = point(e, 0); downAt = SystemClock.uptimeMillis(); compatibleGesture = startPoint != null; multiplePointers = false; }
            else if (action == android.view.MotionEvent.ACTION_POINTER_DOWN) multiplePointers = true;
            else if (action == android.view.MotionEvent.ACTION_CANCEL) compatibleGesture = false;
            else if (action == android.view.MotionEvent.ACTION_UP && compatibleGesture) {
                int[] end = point(e, 0); compatibleGesture = false;
                if (multiplePointers || end == null) return true;
                int duration = (int) Math.min(10000, SystemClock.uptimeMillis() - downAt);
                if (Math.hypot(end[0] - startPoint[0], end[1] - startPoint[1]) < 8 && duration < 450) controller.tap(end[0], end[1]);
                else controller.swipe(startPoint[0], startPoint[1], end[0], end[1], Math.max(100, duration));
            }
            return true;
        }
        if (action == android.view.MotionEvent.ACTION_DOWN || action == android.view.MotionEvent.ACTION_POINTER_DOWN) {
            int[] p = point(e, index); if (p != null && pointers.size() < 10) { int id = e.getPointerId(index); pointers.put(id, p); sendTouch(0, id, p, e.getPressure(index)); }
        } else if (action == android.view.MotionEvent.ACTION_MOVE) {
            for (int i = 0; i < e.getPointerCount(); i++) {
                int id = e.getPointerId(i); if (!pointers.containsKey(id)) continue;
                int[] p = point(e, i); if (p == null) p = pointers.get(id);
                pointers.put(id, p); sendTouch(2, id, p, e.getPressure(i));
            }
        } else if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_POINTER_UP) {
            int id = e.getPointerId(index); int[] old = pointers.remove(id); if (old != null) { int[] p = point(e, index); sendTouch(1, id, p == null ? old : p, 0); }
        } else if (action == android.view.MotionEvent.ACTION_CANCEL) releasePointers();
        return true;
    }
    private int[] point(android.view.MotionEvent e, int index) { return ScrcpyProtocol.map(e.getX(index), e.getY(index), picture.getWidth(), picture.getHeight(), frameWidth, frameHeight, options.stretch); }
    private void sendTouch(int action, int id, int[] p, float pressure) { controller.touch(action, id, p[0], p[1], frameWidth, frameHeight, pressure); }
    private void releasePointers() {
        if (controller != null && frameWidth > 0 && frameHeight > 0) for (Map.Entry<Integer,int[]> p : pointers.entrySet()) sendTouch(1,p.getKey(),p.getValue(),0);
        pointers.clear(); compatibleGesture = false;
    }
    private void startIfReady() {
        if (!resumed || !viewing || controller == null || controller.running()) return;
        if (!connected()) { leaveDisconnected(); return; }
        if (!options.compatibility && (surface == null || !surface.isValid())) return;
        frameWidth = frameHeight = 0; firstFrame = false;
        updateControlAvailability();
        onStatus(options.compatibility ? "正在获取首张截图…" : "正在连接 H.264 投屏…");
        if (screenshot != null) screenshot.setImageDrawable(null);
        if (shownBitmap != null) { shownBitmap.recycle(); shownBitmap = null; }
        try { controller.start(options, surface); } catch (RuntimeException e) { onError(e.getMessage()); }
    }
    @Override public void onStatus(String text) {
        statusError = false;
        if (status != null) status.setText(text);
        updateStatusColor();
    }
    @Override public void onError(String error) {
        if (!connected()) { leaveDisconnected(); return; }
        String detail = error == null ? "远控失败" : error;
        if (!viewing || controller.running() || statusError) {
            Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
            return;
        }
        firstFrame = false;
        updateControlAvailability();
        statusError = true;
        if (status != null) status.setText("投屏中断，点此重试 · " + detail);
        updateStatusColor();
        Toast.makeText(this, detail, Toast.LENGTH_LONG).show();
    }
    @Override public void onFrame(Bitmap bitmap, int width, int height) {
        if (!viewing) { bitmap.recycle(); return; }
        boolean resized = updateSize(width, height);
        Bitmap old = shownBitmap; shownBitmap = bitmap; screenshot.setImageBitmap(bitmap);
        if (old != null && old != bitmap) old.recycle();
        frameDisplayed(resized);
    }
    @Override public void onVideoSize(int width, int height) {
        boolean resized = updateSize(width, height);
        resizeVideo();
        if (resized && firstFrame && !statusError) showFrameStatus();
    }
    private void frameDisplayed(boolean resized) {
        if ((!firstFrame || resized) && !statusError) showFrameStatus();
        if (!firstFrame) { firstFrame = true; updateControlAvailability(); }
    }
    private void showFrameStatus() {
        onStatus((options.compatibility ? "兼容截图" : "H.264 投屏") + " · " + frameWidth + " × " + frameHeight);
    }
    private boolean updateSize(int width, int height) {
        boolean resized = frameWidth != width || frameHeight != height;
        if (resized && frameWidth > 0 && frameHeight > 0) {
            // The server rejects old-size coordinates after rotation; release using the new size.
            for (Map.Entry<Integer,int[]> p : pointers.entrySet()) {
                int x = Math.min(width - 1, (int) ((long) p.getValue()[0] * width / frameWidth));
                int y = Math.min(height - 1, (int) ((long) p.getValue()[1] * height / frameHeight));
                controller.touch(1, p.getKey(), x, y, width, height, 0);
            }
            pointers.clear(); compatibleGesture = false;
        }
        frameWidth = width; frameHeight = height;
        return resized;
    }
    private void resizeVideo() {
        if (picture == null || texture == null || frameWidth <= 0 || frameHeight <= 0) return;
        int w = picture.getWidth(), h = picture.getHeight(); if (w <= 0 || h <= 0) return;
        if (!options.stretch) { double scale = Math.min((double)w / frameWidth, (double)h / frameHeight); w = Math.max(1, (int)(frameWidth * scale)); h = Math.max(1, (int)(frameHeight * scale)); }
        FrameLayout.LayoutParams old = (FrameLayout.LayoutParams)texture.getLayoutParams();
        if (old.width != w || old.height != h) texture.setLayoutParams(new FrameLayout.LayoutParams(w, h, Gravity.CENTER));
    }
    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) { if (surface != null) surface.release(); activeTexture = texture; surface = new Surface(texture); startIfReady(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) { if (texture == activeTexture) { if (controller != null) controller.stop(); firstFrame = false; updateControlAvailability(); disposeSurface(); } return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) {
        if (!firstFrame && texture == activeTexture && viewing && resumed
                && frameWidth > 0 && frameHeight > 0 && controller.running()) frameDisplayed(false);
    }
    private void disposeSurface() { activeTexture = null; if (surface != null) { surface.release(); surface = null; } }
    private void applyFullscreen(boolean enabled) {
        Compatibility.fullscreen(getWindow(), enabled);
        if (fullscreenAction != null) {
            fullscreenAction.setContentDescription(enabled ? "退出全屏" : "进入全屏");
            fullscreenAction.invalidate();
        }
    }
    private void toggleFullscreen() {
        fullScreen = !fullScreen;
        saveSettings();
        applyFullscreen(fullScreen);
    }
    @Override public void onWindowFocusChanged(boolean hasFocus) { super.onWindowFocusChanged(hasFocus); if (hasFocus && viewing) applyFullscreen(fullScreen); }
    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        if (controller == null) return;
        BridgeRuntime.get().observeSessionLoss(sessionLoss);
        if (!connected()) { leaveDisconnected(); return; }
        startIfReady();
    }
    @Override protected void onPause() {
        resumed = false;
        BridgeRuntime.get().stopObservingSessionLoss(sessionLoss);
        releasePointers();
        exporting = false;
        updateControlAvailability();
        if (controller != null) controller.stop();
        super.onPause();
    }
    @Override protected void onDestroy() {
        for (android.app.Dialog dialog : new ArrayList<>(dialogs)) dialog.dismiss();
        if (controller != null) controller.close();
        disposeSurface();
        if (shownBitmap != null) {
            if (screenshot != null) screenshot.setImageDrawable(null);
            shownBitmap.recycle();
            shownBitmap = null;
        }
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out) { out.putBoolean("viewing", viewing); super.onSaveInstanceState(out); }
    @Override public void onBackPressed() { if (viewing) confirmExit(); else super.onBackPressed(); }
    private void confirmExit() { ownDialog(new AlertDialog.Builder(this).setTitle("退出远程控制？").setMessage("将停止投屏并释放控制会话，ADB 连接仍可用于其他功能。")
            .setNegativeButton("取消", null).setPositiveButton("退出", (d,w) -> { viewing = false; releasePointers(); controller.stop(); finish(); }).show()); }
    private void setResolution() { options.shortSide = resolutionIndex > 1 ? new int[]{1080,720,540,360}[resolutionIndex-2] : 0; options.maxDimension = resolutionIndex == 0 ? 0 : 1920; }
    private void readSettings() {
        resolutionIndex = Math.max(0,Math.min(5,prefs.getInt("resolution",0))); setResolution(); options.bitRate = prefs.getInt("bitrate",8000000);
        options.compatibility = prefs.getBoolean("compatibility",false); options.stretch = prefs.getBoolean("stretch",false);
        options.turnScreenOff = prefs.getBoolean("screen_off",false) && !options.compatibility; options.stayAwake = prefs.getBoolean("awake",false); options.renderAllFrames = prefs.getBoolean("all_frames",false);
        options.refreshIntervalMs = Math.max(250,Math.min(10000,prefs.getInt("interval",700))); fullScreen = prefs.getBoolean("fullscreen",false);
        navigationIndex = Math.max(0,Math.min(2,prefs.getInt("navigation",1))); orientationIndex = Math.max(0,Math.min(2,prefs.getInt("orientation",0)));
    }
    private void saveSettings() { prefs.edit().putInt("resolution",resolutionIndex).putInt("bitrate",options.bitRate).putBoolean("compatibility",options.compatibility).putBoolean("stretch",options.stretch)
            .putBoolean("screen_off",options.turnScreenOff).putBoolean("awake",options.stayAwake).putBoolean("all_frames",options.renderAllFrames).putInt("interval",options.refreshIntervalMs)
            .putBoolean("fullscreen",fullScreen).putInt("navigation",navigationIndex).putInt("orientation",orientationIndex).apply(); }
}
