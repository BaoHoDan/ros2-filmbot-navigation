package com.robotcamera.app;

import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.WindowInsets;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import java.lang.reflect.Field;
import java.util.Locale;

/**
 * Giao diện Bảng Điều Khiển Robot Mecanum (Full-Screen Floating FPV Cockpit)
 * - Nền trong suốt phủ trên luồng video FPV toàn màn hình:
 *   + Góc dưới trái: Cụm Joystick Ảo Đa Hướng 360° (MecanumJoystickView) điều khiển mượt mà.
 *   + Chính giữa dưới: Thẻ nổi hiển thị trạng thái UDP, Telemetry (Vx, Vy, θ) và nút Chụp ảnh / Quay video.
 *   + Góc dưới phải: 2 nút vuông bo góc màu xanh dương xoay trái (↺) và xoay phải (↻).
 *   + Góc trên phải (dưới thanh Camera): Thẻ nổi điều khiển Gimbal RS 3 Mini (< ^ v > + Mode).
 */
@SuppressLint("ViewConstructor")
public class RobotControlDashboardView extends FrameLayout {

    public interface ActionCallback {
        void onAction();
    }

    private int dp(float v) {
        return (int) TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
        );
    }

    private float dpF(float v) {
        return TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
        );
    }

    private final RobotUdpManager udpManager;
    private final AutoFollowManager autoFollowManager;

    // Connection views & Status
    private TextView tvStatusBadge;
    private TextView tvLiveModeBanner;
    private TextView tvMiniTelemetry;

    // Chế độ Tự hành (Auto Follow, Orbit, Circle, Home)
    private TextView tabManual;
    private TextView tabAuto;
    private TextView btnCamSnapRef;
    private TextView btnCamRecRef;
    private TextView tvGimbalLabelRef;
    private LinearLayout layoutManualContent;
    private LinearLayout layoutAutoContent;
    private TextView btnAutoSubFollow;
    private TextView btnAutoSubOrbit;
    private TextView btnAutoSubCircle;
    private TextView btnAutoSubHome;
    private TextView tvAutoDistance;
    private TextView tvAutoStatusBadge;
    private TextView btnAutoToggleRun;
    private TextView btnHoldToRun;
    private TextView btnAutoEmergencyStop;

    // Joystick & Turn buttons
    private MecanumJoystickView joystickView;
    private FrameLayout btnTurnL;
    private FrameLayout btnTurnR;

    // === UI upgrade: tab Giám sát / Điều khiển, card telemetry, E-STOP nổi ===
    private LinearLayout bottomCenterCardRef;
    private LinearLayout miniRowRef;
    private LinearLayout turnRowRef;
    private LinearLayout screenTabBar;
    private TextView tabScreenMonitor;
    private TextView tabScreenControl;
    private LinearLayout monitorPanel;
    private NestedScrollView monitorScrollRef;
    private TextView btnEStop;
    private boolean isMonitorScreen = false;
    private boolean isCompactPhoneUi = false;
    private boolean localCamBarVisible = false;
    private int lastTotalW = 0, lastTotalH = 0;
    private boolean joyActiveFlag = false;
    private boolean turnLHeld = false;
    private boolean turnRHeld = false;
    private long lastEStopSyncMs = 0L;
    private int insetLeft, insetTop, insetRight, insetBottom;
    private TextView miniVx, miniVy, miniTheta;
    private TextView monX, monY, monTheta, monVx, monVy, monW, monW1, monW2, monW3, monW4;
    private final java.util.List<TextView> telemetryCardLabels = new java.util.ArrayList<>();
    private final java.util.List<TextView> telemetryCardValues = new java.util.ArrayList<>();
    private final java.util.List<LinearLayout> telemetryCardBoxes = new java.util.ArrayList<>();

    public void setLocalCamBarVisible(boolean visible) {
        this.localCamBarVisible = visible;
    }

    public MecanumJoystickView getJoystickView() {
        return joystickView;
    }

    public FrameLayout getBtnTurnL() {
        return btnTurnL;
    }

    public FrameLayout getBtnTurnR() {
        return btnTurnR;
    }

    public AutoFollowManager getAutoFollowManager() {
        return autoFollowManager;
    }

    // Gimbal RS3 Mini buttons & UDP 0x21/0x22 UI
    private LinearLayout gimbalCard;
    private View btnGimbalLeft;
    private View btnGimbalUp;
    private View btnGimbalDown;
    private View btnGimbalRight;
    private View btnGimbalCenter;
    private TextView btnGimbalRollLeft;
    private TextView btnGimbalRollRight;
    private TextView btnGimbalStopQuick;
    private TextView btnGimbalMode;
    private TextView tvGimbalMiniAngles;
    private GimbalBleManager.FollowMode controllerGimbalMode = GimbalBleManager.FollowMode.PTF;

    // Header tổng hợp trạng thái UDP 5001, E-Stop đỏ (0x22 bit2), Bluetooth Pi (hci0_up/scanning)
    private TextView tvEStopAlertBanner;
    private TextView tvMonUdpChip;
    private TextView tvMonPiBtChip;
    private TextView tvMonEStopChip;
    private LinearLayout monBleDevicesContainer;
    private TextView tvMonGimbalAngles;
    private TextView tvMonGimbalMeta;
    private TextView tvMonGimbalAck;
    private TextView tvMonSpeedPctLabel;
    private SeekBar sbMonGimbalSpeed;

    // Dialog mở rộng điều khiển Gimbal + danh sách BLE đầy đủ ngay trên màn Điều khiển
    private Dialog gimbalBleDetailDialog;
    private TextView dlgUdpChip;
    private TextView dlgPiBtChip;
    private TextView dlgEStopChip;
    private LinearLayout dlgBleListContainer;
    private TextView dlgGimbalAngles;
    private TextView dlgGimbalMeta;
    private TextView dlgGimbalAck;
    private TextView dlgSpeedLabel;

    // Listeners & UI liveness ticker (dọn sạch trong cleanup / onDetachedFromWindow)
    private final Handler uiTickerHandler = new Handler(Looper.getMainLooper());
    private boolean tickerStarted = false;
    private Boolean lastUdpAliveVisual = null;
    private long lastAckTimeMs = 0L;
    private String lastAckText = "ACK: Chưa có lệnh";
    private boolean lastAckOk = true;
    private ButtonSyncManager.OnButtonEventListener dashboardSyncListener;
    private final RobotUdpManager.OnGimbalTelemetryListener gimbalTelemetryListener = tel -> post(this::refreshGimbalAndBleUi);
    private final RobotUdpManager.OnBleStatusListener bleStatusListener = status -> post(this::refreshGimbalAndBleUi);
    private final RobotUdpManager.OnGimbalAckListener gimbalAckListener = (cmd, seq, acked, retriesUsed, msg) -> post(() -> {
        lastAckTimeMs = System.currentTimeMillis();
        lastAckOk = acked;
        lastAckText = (acked ? "✓ " : "✗ ") + msg;
        refreshGimbalAndBleUi();
    });
    private final Runnable uiLivenessRunnable = new Runnable() {
        @Override
        public void run() {
            refreshLinkLivenessAndStaleness();
            uiTickerHandler.postDelayed(this, 300L);
        }
    };

    // Camera action callbacks
    public ActionCallback onTakePhotoRequested = null;
    public ActionCallback onStartRecordRequested = null;
    public ActionCallback onStopRecordRequested = null;
    public ActionCallback onSwitchCameraRequested = null;
    public ActionCallback onSwitchRoleRequested = null;

    public void setOnTakePhotoRequested(ActionCallback cb) { this.onTakePhotoRequested = cb; }
    public void setOnStartRecordRequested(ActionCallback cb) { this.onStartRecordRequested = cb; }
    public void setOnStopRecordRequested(ActionCallback cb) { this.onStopRecordRequested = cb; }
    public void setOnSwitchCameraRequested(ActionCallback cb) { this.onSwitchCameraRequested = cb; }
    public void setOnSwitchRoleRequested(ActionCallback cb) { this.onSwitchRoleRequested = cb; }

    // Cache Telemetry mới nhất
    private RobotUdpManager.RobotTelemetry latestTelemetry = null;

    // Tham chiếu views trong Dialog thông số
    private Dialog paramsDialog = null;
    private TextView dialogTvX = null;
    private TextView dialogTvY = null;
    private TextView dialogTvTheta = null;
    private TextView dialogTvVx = null;
    private TextView dialogTvVy = null;
    private TextView dialogTvW = null;
    private TextView dialogTvW1 = null;
    private TextView dialogTvW2 = null;
    private TextView dialogTvW3 = null;
    private TextView dialogTvW4 = null;

    // Lưu trữ tạm giá trị cài đặt
    private String savedW1 = "0";
    private String savedW2 = "0";
    private String savedW3 = "0";
    private String savedW4 = "0";

    private String savedVx = "0";
    private String savedVy = "0";
    private String savedWSet = "0";
    private String savedXSet = "0";
    private String savedYSet = "0";
    private String savedThetaSet = "0";

    private EditText dialogEtW1 = null;
    private EditText dialogEtW2 = null;
    private EditText dialogEtW3 = null;
    private EditText dialogEtW4 = null;

    private EditText dialogEtVx = null;
    private EditText dialogEtVy = null;
    private EditText dialogEtWSet = null;
    private EditText dialogEtXSet = null;
    private EditText dialogEtYSet = null;
    private EditText dialogEtThetaSet = null;

    // Đồng bộ nút hướng cho PC / thiết bị khác khi kéo Joystick
    private String syncedDirection = null;

    public RobotControlDashboardView(@NonNull Context context, @NonNull RobotUdpManager udpManager) {
        this(context, udpManager, null);
    }

    public RobotControlDashboardView(
            @NonNull Context context,
            @NonNull RobotUdpManager udpManager,
            @Nullable AutoFollowManager autoFollowManager
    ) {
        super(context);
        this.udpManager = udpManager;
        this.autoFollowManager = autoFollowManager;

        setBackgroundColor(Color.TRANSPARENT);
        setClipChildren(false);
        setClipToPadding(false);
        setMotionEventSplittingEnabled(true);
        setupView();
        setupListeners();

        // System insets (status/nav bar, notch): đệm toàn bộ cockpit để không bị che
        setOnApplyWindowInsetsListener((v, insets) -> {
            int l = insets.getSystemWindowInsetLeft();
            int t = insets.getSystemWindowInsetTop();
            int r = insets.getSystemWindowInsetRight();
            int b = insets.getSystemWindowInsetBottom();
            if (android.os.Build.VERSION.SDK_INT >= 28 && insets.getDisplayCutout() != null) {
                l = Math.max(l, insets.getDisplayCutout().getSafeInsetLeft());
                t = Math.max(t, insets.getDisplayCutout().getSafeInsetTop());
                r = Math.max(r, insets.getDisplayCutout().getSafeInsetRight());
                b = Math.max(b, insets.getDisplayCutout().getSafeInsetBottom());
            }
            // Bàn phím mở: không đẩy cụm điều khiển (chỉ dùng inset hệ thống nhỏ)
            if (b > dp(120f)) b = 0;
            insetLeft = l; insetTop = t; insetRight = r; insetBottom = b;
            setPadding(l, t, r, b);
            if (getWidth() > 0 && getHeight() > 0) {
                post(() -> applyControlSizes(getWidth(), getHeight()));
            }
            return insets;
        });
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0 && (w != lastTotalW || h != lastTotalH)) {
            post(() -> applyControlSizes(w, h));
        }
    }

    private void setupView() {
        // =========================================================================
        // 1. GÓC TRÊN PHẢI (HÀNG 2): THẺ NỔI ĐIỀU KHIỂN GIMBAL RS 3 MINI
        // =========================================================================
        // 1. GÓC TRÊN PHẢI (HÀNG 2): THẺ NỔI ĐIỀU KHIỂN GIMBAL RS 3 MINI (UDP 5001: 0x20/0x21)
        // =========================================================================
        gimbalCard = new LinearLayout(getContext());
        gimbalCard.setOrientation(LinearLayout.VERTICAL);
        gimbalCard.setGravity(Gravity.END);

        GradientDrawable gimbalBg = new GradientDrawable();
        gimbalBg.setShape(GradientDrawable.RECTANGLE);
        gimbalBg.setCornerRadius(dpF(20f));
        gimbalBg.setColor(Color.parseColor("#F5FFFFFF"));
        gimbalBg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        gimbalCard.setBackground(gimbalBg);
        gimbalCard.setElevation(dpF(6f));
        gimbalCard.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));

        LayoutParams gimbalLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        gimbalLp.gravity = Gravity.TOP | Gravity.END;
        gimbalLp.topMargin = dp(98f);
        gimbalLp.rightMargin = dp(14f);
        gimbalCard.setLayoutParams(gimbalLp);

        LinearLayout gimbalBtnRow = new LinearLayout(getContext());
        gimbalBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        gimbalBtnRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvGimbalLabel = new TextView(getContext());
        tvGimbalLabel.setText("Gimbal");
        tvGimbalLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvGimbalLabel.setIncludeFontPadding(false);
        tvGimbalLabel.setSingleLine(true);
        tvGimbalLabel.setTypeface(Typeface.DEFAULT_BOLD);
        tvGimbalLabel.setTextColor(Color.parseColor("#1D5CE5"));
        tvGimbalLabel.setPadding(0, 0, dp(6f), 0);
        tvGimbalLabel.setOnClickListener(v -> showGimbalBleDetailDialog());
        tvGimbalLabelRef = tvGimbalLabel;
        gimbalBtnRow.addView(tvGimbalLabel);

        btnGimbalLeft = createGimbalCircleChevronButton(ChevronDir.LEFT, pressed -> {
            if (pressed) udpManager.setGimbalVelocity(-1f, 0f, 0f);
            else udpManager.stopGimbalMotion();
            ButtonSyncManager.sendButtonEvent("GIMBAL_LEFT", pressed ? "DOWN" : "UP");
        });
        gimbalBtnRow.addView(btnGimbalLeft);

        btnGimbalUp = createGimbalCircleChevronButton(ChevronDir.UP, pressed -> {
            if (pressed) udpManager.setGimbalVelocity(0f, 1f, 0f);
            else udpManager.stopGimbalMotion();
            ButtonSyncManager.sendButtonEvent("GIMBAL_UP", pressed ? "DOWN" : "UP");
        });
        gimbalBtnRow.addView(btnGimbalUp);

        btnGimbalDown = createGimbalCircleChevronButton(ChevronDir.DOWN, pressed -> {
            if (pressed) udpManager.setGimbalVelocity(0f, -1f, 0f);
            else udpManager.stopGimbalMotion();
            ButtonSyncManager.sendButtonEvent("GIMBAL_DOWN", pressed ? "DOWN" : "UP");
        });
        gimbalBtnRow.addView(btnGimbalDown);

        btnGimbalRight = createGimbalCircleChevronButton(ChevronDir.RIGHT, pressed -> {
            if (pressed) udpManager.setGimbalVelocity(1f, 0f, 0f);
            else udpManager.stopGimbalMotion();
            ButtonSyncManager.sendButtonEvent("GIMBAL_RIGHT", pressed ? "DOWN" : "UP");
        });
        gimbalBtnRow.addView(btnGimbalRight);

        btnGimbalRollLeft = createGimbalMiniHoldButton("↶", pressed -> {
            if (pressed) udpManager.setGimbalVelocity(0f, 0f, -1f);
            else udpManager.stopGimbalMotion();
        });
        gimbalBtnRow.addView(btnGimbalRollLeft);

        btnGimbalRollRight = createGimbalMiniHoldButton("↷", pressed -> {
            if (pressed) udpManager.setGimbalVelocity(0f, 0f, 1f);
            else udpManager.stopGimbalMotion();
        });
        gimbalBtnRow.addView(btnGimbalRollRight);

        btnGimbalStopQuick = createGimbalMiniClickButton("■", "#DC2626", "#FEE2E2", () -> {
            udpManager.stopGimbalMotion();
        });
        gimbalBtnRow.addView(btnGimbalStopQuick);

        btnGimbalCenter = createGimbalCircleChevronButton(ChevronDir.CENTER, pressed -> {
            if (pressed) {
                udpManager.gimbalRecenter();
                ButtonSyncManager.sendButtonEvent("GIMBAL_RECENTER", "CLICK");
            }
        });
        gimbalBtnRow.addView(btnGimbalCenter);

        btnGimbalMode = new TextView(getContext());
        btnGimbalMode.setText("BLE/Chi tiết");
        btnGimbalMode.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        btnGimbalMode.setIncludeFontPadding(false);
        btnGimbalMode.setSingleLine(true);
        btnGimbalMode.setTypeface(Typeface.DEFAULT_BOLD);
        btnGimbalMode.setTextColor(Color.parseColor("#1D5CE5"));
        btnGimbalMode.setGravity(Gravity.CENTER);

        GradientDrawable modeBg = new GradientDrawable();
        modeBg.setShape(GradientDrawable.RECTANGLE);
        modeBg.setCornerRadius(dpF(14f));
        modeBg.setColor(Color.parseColor("#EEF4FF"));
        modeBg.setStroke(dp(1f), Color.parseColor("#BFDBFE"));
        btnGimbalMode.setBackground(modeBg);
        btnGimbalMode.setPadding(dp(7f), dp(4f), dp(7f), dp(4f));

        LinearLayout.LayoutParams modeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(28f)
        );
        modeLp.leftMargin = dp(4f);
        btnGimbalMode.setLayoutParams(modeLp);
        btnGimbalMode.setOnClickListener(v -> showGimbalBleDetailDialog());
        gimbalBtnRow.addView(btnGimbalMode);

        gimbalCard.addView(gimbalBtnRow);

        tvGimbalMiniAngles = new TextView(getContext());
        tvGimbalMiniAngles.setText("P:--  T:--  R:--  | Pin:--  | BLE:--");
        tvGimbalMiniAngles.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        tvGimbalMiniAngles.setIncludeFontPadding(false);
        tvGimbalMiniAngles.setSingleLine(true);
        tvGimbalMiniAngles.setTypeface(Typeface.MONOSPACE);
        tvGimbalMiniAngles.setTextColor(Color.parseColor("#334155"));
        tvGimbalMiniAngles.setPadding(dp(2f), dp(3f), dp(2f), 0);
        tvGimbalMiniAngles.setOnClickListener(v -> showGimbalBleDetailDialog());
        gimbalCard.addView(tvGimbalMiniAngles);

        addView(gimbalCard);

        // Banner cảnh báo E-STOP đỏ nổi bật khi 0x22 ADAPTER_FLAGS bit2 = 1
        tvEStopAlertBanner = new TextView(getContext());
        tvEStopAlertBanner.setText("⚠ E-STOP KÍCH HOẠT TỪ TAY CẦM!");
        tvEStopAlertBanner.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        tvEStopAlertBanner.setIncludeFontPadding(false);
        tvEStopAlertBanner.setSingleLine(true);
        tvEStopAlertBanner.setTypeface(Typeface.DEFAULT_BOLD);
        tvEStopAlertBanner.setTextColor(Color.WHITE);
        tvEStopAlertBanner.setGravity(Gravity.CENTER);
        tvEStopAlertBanner.setElevation(dpF(12f));
        GradientDrawable estopAlertBg = new GradientDrawable();
        estopAlertBg.setShape(GradientDrawable.RECTANGLE);
        estopAlertBg.setCornerRadius(dpF(16f));
        estopAlertBg.setColor(Color.parseColor("#DC2626"));
        estopAlertBg.setStroke(dp(2f), Color.parseColor("#FECACA"));
        tvEStopAlertBanner.setBackground(estopAlertBg);
        tvEStopAlertBanner.setPadding(dp(14f), dp(6f), dp(14f), dp(6f));
        LayoutParams estopAlertLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        estopAlertLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        estopAlertLp.topMargin = dp(52f);
        tvEStopAlertBanner.setLayoutParams(estopAlertLp);
        tvEStopAlertBanner.setVisibility(View.GONE);
        addView(tvEStopAlertBanner);

        // =========================================================================
        // 1b. NHÃN TRẠNG THÁI CHẾ ĐỘ NỔI (HIỆN RÕ AUTO HAY MANUAL - ĐỒNG BỘ TỪ TAY CẦM & PI)
        // =========================================================================
        tvLiveModeBanner = new TextView(getContext());
        tvLiveModeBanner.setText("🎮 CHẾ ĐỘ: THỦ CÔNG");
        tvLiveModeBanner.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tvLiveModeBanner.setIncludeFontPadding(false);
        tvLiveModeBanner.setSingleLine(true);
        tvLiveModeBanner.setTypeface(Typeface.DEFAULT_BOLD);
        tvLiveModeBanner.setTextColor(Color.WHITE);
        tvLiveModeBanner.setGravity(Gravity.CENTER);
        tvLiveModeBanner.setElevation(dpF(8f));
        tvLiveModeBanner.setPadding(dp(14f), dp(7f), dp(14f), dp(7f));
        LayoutParams liveModeLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        liveModeLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        liveModeLp.topMargin = dp(10f);
        tvLiveModeBanner.setLayoutParams(liveModeLp);
        tvLiveModeBanner.setOnClickListener(v -> {
            boolean nextAuto = (autoFollowManager == null
                    || autoFollowManager.getCurrentOperatingMode() != AutoFollowManager.OperatingMode.AUTO);
            AutoFollowManager.OperatingMode nextMode = nextAuto
                    ? AutoFollowManager.OperatingMode.AUTO
                    : AutoFollowManager.OperatingMode.MANUAL;
            if (autoFollowManager != null) {
                autoFollowManager.setOperatingMode(nextMode);
            }
            ButtonSyncManager.sendButtonEvent("AUTO_MODE", nextAuto ? "AUTO" : "MANUAL");
            updateOperatingModeUi(nextMode);
        });
        addView(tvLiveModeBanner);

        // =========================================================================
        // 2. GÓC DƯỚI TRÁI: CỤM JOYSTICK ẢO ĐA HƯỚNG MECANUM 360°
        // =========================================================================
        int joySize = dp(200f);
        joystickView = new MecanumJoystickView(getContext());
        LayoutParams joyLp = new LayoutParams(joySize, joySize);
        joyLp.gravity = Gravity.BOTTOM | Gravity.START;
        joyLp.leftMargin = dp(22f);
        joyLp.bottomMargin = dp(28f);
        joystickView.setLayoutParams(joyLp);
        joystickView.setElevation(dpF(6f));
        joystickView.setOnJoystickMoved((nx, ny, active) -> handleJoystickInput(nx, ny, active));
        addView(joystickView);

        // =========================================================================
        // 3. CHÍNH GIỮA DƯỚI: THẺ NỔI TELEMETRY & CHỤP ẢNH / QUAY VIDEO
        // =========================================================================
        LinearLayout bottomCenterCard = new LinearLayout(getContext());
        bottomCenterCard.setOrientation(LinearLayout.VERTICAL);
        bottomCenterCard.setGravity(Gravity.CENTER_HORIZONTAL);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius(dpF(24f));
        cardBg.setColor(Color.parseColor("#F5FFFFFF"));
        cardBg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        bottomCenterCard.setBackground(cardBg);
        bottomCenterCard.setElevation(dpF(6f));
        bottomCenterCard.setPadding(dp(28f), dp(12f), dp(28f), dp(12f));
        bottomCenterCard.setMinimumWidth(dp(340f));

        LayoutParams bottomCenterLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        bottomCenterLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        bottomCenterLp.bottomMargin = dp(18f);
        bottomCenterCard.setLayoutParams(bottomCenterLp);

        tvStatusBadge = new TextView(getContext());
        tvStatusBadge.setText(udpManager.isConnected ? "Đã kết nối UDP tới 192.168.2.93:5001" : "Chưa kết nối UDP");
        tvStatusBadge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tvStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatusBadge.setTextColor(udpManager.isConnected ? Color.parseColor("#15803D") : Color.parseColor("#0284C7"));
        tvStatusBadge.setGravity(Gravity.CENTER);
        tvStatusBadge.setPadding(0, 0, 0, dp(6f));
        bottomCenterCard.addView(tvStatusBadge);
        styleStatusPill(udpManager.isConnected);

        // --- CỤM CHỌN CHẾ ĐỘ: MANUAL (THỦ CÔNG) | AUTO (TỰ ĐỘNG) ---
        LinearLayout modeSwitchRow = new LinearLayout(getContext());
        modeSwitchRow.setOrientation(LinearLayout.HORIZONTAL);
        modeSwitchRow.setGravity(Gravity.CENTER);

        GradientDrawable modeSwitchBg = new GradientDrawable();
        modeSwitchBg.setShape(GradientDrawable.RECTANGLE);
        modeSwitchBg.setCornerRadius(dpF(18f));
        modeSwitchBg.setColor(Color.parseColor("#E2E8F0"));
        modeSwitchBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        modeSwitchRow.setBackground(modeSwitchBg);
        modeSwitchRow.setPadding(dp(4f), dp(4f), dp(4f), dp(4f));

        LinearLayout.LayoutParams modeSwitchLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        modeSwitchLp.bottomMargin = dp(10f);
        modeSwitchRow.setLayoutParams(modeSwitchLp);

        tabManual = new TextView(getContext());
        tabManual.setText("🎮 THỦ CÔNG");
        tabManual.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tabManual.setIncludeFontPadding(false);
        tabManual.setTypeface(Typeface.DEFAULT_BOLD);
        tabManual.setGravity(Gravity.CENTER);
        tabManual.setSingleLine(true);
        tabManual.setPadding(dp(18f), dp(8f), dp(18f), dp(8f));
        tabManual.setOnClickListener(v -> {
            if (autoFollowManager != null) {
                autoFollowManager.setOperatingMode(AutoFollowManager.OperatingMode.MANUAL);
            }
            ButtonSyncManager.sendButtonEvent("AUTO_MODE", "MANUAL");
            updateOperatingModeUi(AutoFollowManager.OperatingMode.MANUAL);
        });
        modeSwitchRow.addView(tabManual);

        tabAuto = new TextView(getContext());
        tabAuto.setText("🤖 TỰ ĐỘNG");
        tabAuto.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tabAuto.setIncludeFontPadding(false);
        tabAuto.setTypeface(Typeface.DEFAULT_BOLD);
        tabAuto.setGravity(Gravity.CENTER);
        tabAuto.setSingleLine(true);
        tabAuto.setPadding(dp(18f), dp(8f), dp(18f), dp(8f));
        tabAuto.setOnClickListener(v -> {
            if (autoFollowManager != null) {
                autoFollowManager.setOperatingMode(AutoFollowManager.OperatingMode.AUTO);
            }
            ButtonSyncManager.sendButtonEvent("AUTO_MODE", "AUTO");
            updateOperatingModeUi(AutoFollowManager.OperatingMode.AUTO);
        });
        modeSwitchRow.addView(tabAuto);
        bottomCenterCard.addView(modeSwitchRow);

        // --- NỘI DUNG CHẾ ĐỘ THỦ CÔNG (MANUAL CONTENT) ---
        layoutManualContent = new LinearLayout(getContext());
        layoutManualContent.setOrientation(LinearLayout.VERTICAL);
        layoutManualContent.setGravity(Gravity.CENTER_HORIZONTAL);
        layoutManualContent.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        tvMiniTelemetry = new TextView(getContext());
        tvMiniTelemetry.setText("Vx: 0.000 m/s  ·  Vy: 0.000 m/s  ·  θ: 0.00°");
        tvMiniTelemetry.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tvMiniTelemetry.setTypeface(Typeface.MONOSPACE);
        tvMiniTelemetry.setTextColor(Color.parseColor("#334155"));
        tvMiniTelemetry.setGravity(Gravity.CENTER);
        tvMiniTelemetry.setPadding(0, dp(1f), 0, dp(6f));
        layoutManualContent.addView(tvMiniTelemetry);
        // Telemetry dạng card chia đều theo bề rộng thẻ (không fix 104dp kiểu tablet)
        tvMiniTelemetry.setVisibility(View.GONE);
        LinearLayout miniRow = new LinearLayout(getContext());
        miniRow.setOrientation(LinearLayout.HORIZONTAL);
        miniRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams miniRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        miniRowLp.bottomMargin = dp(6f);
        miniRow.setLayoutParams(miniRowLp);
        miniVx = addTelemetryCard(miniRow, "Vx (m/s)", "0.000", 0);
        miniVy = addTelemetryCard(miniRow, "Vy (m/s)", "0.000", 0);
        miniTheta = addTelemetryCard(miniRow, "θ (độ)", "0.00", 0);
        miniRowRef = miniRow;
        layoutManualContent.addView(miniRow);

        LinearLayout quickCamRow = new LinearLayout(getContext());
        quickCamRow.setOrientation(LinearLayout.HORIZONTAL);
        quickCamRow.setGravity(Gravity.CENTER);
        quickCamRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        TextView btnCamSnap = createSmallCamPillButton("📸 Chụp ảnh", () -> {
            if (onTakePhotoRequested != null) onTakePhotoRequested.onAction();
            ButtonSyncManager.sendButtonEvent("TAKE_PHOTO", "CLICK");
            Toast.makeText(getContext(), "Đã gửi lệnh chụp ảnh", Toast.LENGTH_SHORT).show();
        });
        btnCamSnap.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btnCamSnap.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnCamSnapRef = btnCamSnap;
        quickCamRow.addView(btnCamSnap);

        quickCamRow.addView(createHorizontalSpacer(dp(6f)));

        TextView btnCamRec = createSmallCamPillButton("🎥 Quay video", () -> {
            if (onStartRecordRequested != null) onStartRecordRequested.onAction();
            ButtonSyncManager.sendButtonEvent("START_RECORD", "CLICK");
            Toast.makeText(getContext(), "Đã gửi lệnh quay video", Toast.LENGTH_SHORT).show();
        });
        btnCamRec.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btnCamRec.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        btnCamRecRef = btnCamRec;
        quickCamRow.addView(btnCamRec);
        layoutManualContent.addView(quickCamRow);
        bottomCenterCard.addView(layoutManualContent);

        // --- NỘI DUNG CHẾ ĐỘ TỰ ĐỘNG (AUTO CONTENT) ---
        layoutAutoContent = new LinearLayout(getContext());
        layoutAutoContent.setOrientation(LinearLayout.VERTICAL);
        layoutAutoContent.setGravity(Gravity.CENTER_HORIZONTAL);
        layoutAutoContent.setVisibility(View.GONE);
        layoutAutoContent.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        // 1. Hàng chọn chế độ tự hành trên Pi: chia đều weight=1f để vừa mọi điện thoại nhỏ
        LinearLayout subModeRow = new LinearLayout(getContext());
        subModeRow.setOrientation(LinearLayout.HORIZONTAL);
        subModeRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subModeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        subModeLp.bottomMargin = dp(6f);
        subModeRow.setLayoutParams(subModeLp);

        btnAutoSubFollow = createAutoSubModePill("🤖 Auto SSH", AutoFollowManager.AutoSubMode.FOLLOW_50CM, "FOLLOW_50CM");
        btnAutoSubFollow.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        subModeRow.addView(btnAutoSubFollow);
        subModeRow.addView(createHorizontalSpacer(dp(4f)));

        btnAutoSubCircle = createAutoSubModePill("⭕ Quỹ đạo", AutoFollowManager.AutoSubMode.CIRCLE_PATH, "CIRCLE_LINE");
        btnAutoSubCircle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        subModeRow.addView(btnAutoSubCircle);
        subModeRow.addView(createHorizontalSpacer(dp(4f)));

        btnAutoSubHome = createAutoSubModePill("🏠 Về gốc", AutoFollowManager.AutoSubMode.RETURN_HOME, "RETURN_HOME");
        btnAutoSubHome.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        subModeRow.addView(btnAutoSubHome);

        layoutAutoContent.addView(subModeRow);

        // 2. Nguồn điều khiển & Trạng thái Auto trên SSH/Pi (App không tự detect)
        LinearLayout distanceRow = new LinearLayout(getContext());
        distanceRow.setOrientation(LinearLayout.HORIZONTAL);
        distanceRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams distLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        distLp.bottomMargin = dp(6f);
        distanceRow.setLayoutParams(distLp);

        tvAutoDistance = new TextView(getContext());
        tvAutoDistance.setText("Quyền: AUTO (SSH/Pi)");
        tvAutoDistance.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tvAutoDistance.setSingleLine(true);
        tvAutoDistance.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvAutoDistance.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tvAutoDistance.setTextColor(Color.parseColor("#1D5CE5"));
        tvAutoDistance.setPadding(0, 0, dp(6f), 0);
        distanceRow.addView(tvAutoDistance);

        tvAutoStatusBadge = new TextView(getContext());
        tvAutoStatusBadge.setText("Sẵn sàng");
        tvAutoStatusBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvAutoStatusBadge.setSingleLine(true);
        tvAutoStatusBadge.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tvAutoStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvAutoStatusBadge.setTextColor(Color.parseColor("#0F172A"));

        GradientDrawable statusBadgeBg = new GradientDrawable();
        statusBadgeBg.setShape(GradientDrawable.RECTANGLE);
        statusBadgeBg.setCornerRadius(dpF(14f));
        statusBadgeBg.setColor(Color.parseColor("#F1F5F9"));
        statusBadgeBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        tvAutoStatusBadge.setBackground(statusBadgeBg);
        tvAutoStatusBadge.setPadding(dp(8f), dp(4f), dp(8f), dp(4f));
        distanceRow.addView(tvAutoStatusBadge);
        layoutAutoContent.addView(distanceRow);

        // 3. Hàng nút hành động: chia đều weight để không tràn thẻ trên điện thoại nhỏ
        LinearLayout autoActionRow = new LinearLayout(getContext());
        autoActionRow.setOrientation(LinearLayout.HORIZONTAL);
        autoActionRow.setGravity(Gravity.CENTER);
        autoActionRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        btnAutoToggleRun = new TextView(getContext());
        btnAutoToggleRun.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        btnAutoToggleRun.setTypeface(Typeface.DEFAULT_BOLD);
        btnAutoToggleRun.setTextColor(Color.WHITE);
        btnAutoToggleRun.setGravity(Gravity.CENTER);
        btnAutoToggleRun.setSingleLine(true);
        btnAutoToggleRun.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btnAutoToggleRun.setElevation(dpF(4f));
        btnAutoToggleRun.setPadding(dp(8f), dp(9f), dp(8f), dp(9f));
        btnAutoToggleRun.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f));
        btnAutoToggleRun.setOnClickListener(v -> {
            if (!checkDrivingPermission(true)) return;
            if (autoFollowManager != null) {
                boolean running = autoFollowManager.toggleAutoRun();
                updateAutoToggleRunUi(running);
                ButtonSyncManager.sendButtonEvent("AUTO_HOLD", running ? "DOWN" : "UP");
                Toast.makeText(
                        getContext(),
                        running ? "Đã BẬT chạy tự động trên SSH/Pi!" : "Đã TẠM DỪNG chế độ tự động",
                        Toast.LENGTH_SHORT
                ).show();
            }
        });
        updateAutoToggleRunUi(autoFollowManager != null && autoFollowManager.isAutoRunEnabled());
        autoActionRow.addView(btnAutoToggleRun);

        autoActionRow.addView(createHorizontalSpacer(dp(5f)));

        GradientDrawable normalHoldBg = new GradientDrawable();
        normalHoldBg.setShape(GradientDrawable.RECTANGLE);
        normalHoldBg.setCornerRadius(dpF(18f));
        normalHoldBg.setColor(Color.parseColor("#0F766E"));

        GradientDrawable pressedHoldBg = new GradientDrawable();
        pressedHoldBg.setShape(GradientDrawable.RECTANGLE);
        pressedHoldBg.setCornerRadius(dpF(18f));
        pressedHoldBg.setColor(Color.parseColor("#14B8A6"));

        btnHoldToRun = new TextView(getContext());
        btnHoldToRun.setText("🛡 GIỮ");
        btnHoldToRun.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        btnHoldToRun.setTypeface(Typeface.DEFAULT_BOLD);
        btnHoldToRun.setTextColor(Color.WHITE);
        btnHoldToRun.setGravity(Gravity.CENTER);
        btnHoldToRun.setSingleLine(true);
        btnHoldToRun.setEllipsize(android.text.TextUtils.TruncateAt.END);
        btnHoldToRun.setBackground(normalHoldBg);
        btnHoldToRun.setElevation(dpF(4f));
        btnHoldToRun.setPadding(dp(8f), dp(9f), dp(8f), dp(9f));
        btnHoldToRun.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f));
        btnHoldToRun.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (!checkDrivingPermission(true)) return false;
                    v.setBackground(pressedHoldBg);
                    v.animate().scaleX(0.97f).scaleY(0.97f).setDuration(80).start();
                    if (autoFollowManager != null) {
                        autoFollowManager.setHoldToRun(true);
                    }
                    ButtonSyncManager.sendButtonEvent("AUTO_HOLD", "DOWN");
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackground(normalHoldBg);
                    v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(80).start();
                    if (autoFollowManager != null) {
                        autoFollowManager.setHoldToRun(false);
                    }
                    ButtonSyncManager.sendButtonEvent("AUTO_HOLD", "UP");
                    return true;
                default:
                    return false;
            }
        });
        autoActionRow.addView(btnHoldToRun);

        autoActionRow.addView(createHorizontalSpacer(dp(5f)));

        btnAutoEmergencyStop = new TextView(getContext());
        btnAutoEmergencyStop.setText("🛑 DỪNG");
        btnAutoEmergencyStop.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        btnAutoEmergencyStop.setTypeface(Typeface.DEFAULT_BOLD);
        btnAutoEmergencyStop.setTextColor(Color.WHITE);
        btnAutoEmergencyStop.setGravity(Gravity.CENTER);
        btnAutoEmergencyStop.setSingleLine(true);
        btnAutoEmergencyStop.setEllipsize(android.text.TextUtils.TruncateAt.END);

        GradientDrawable emergBg = new GradientDrawable();
        emergBg.setShape(GradientDrawable.RECTANGLE);
        emergBg.setCornerRadius(dpF(18f));
        emergBg.setColor(Color.parseColor("#DC2626"));
        btnAutoEmergencyStop.setBackground(emergBg);
        btnAutoEmergencyStop.setElevation(dpF(4f));
        btnAutoEmergencyStop.setPadding(dp(8f), dp(9f), dp(8f), dp(9f));
        btnAutoEmergencyStop.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.95f));
        btnAutoEmergencyStop.setOnClickListener(v -> {
            if (autoFollowManager != null) {
                autoFollowManager.emergencyStop();
            }
            updateAutoToggleRunUi(false);
            ButtonSyncManager.sendButtonEvent("EMERGENCY", "CLICK");
            Toast.makeText(getContext(), "DỪNG KHẨN CẤP!", Toast.LENGTH_SHORT).show();
        });
        autoActionRow.addView(btnAutoEmergencyStop);
        layoutAutoContent.addView(autoActionRow);

        bottomCenterCard.addView(layoutAutoContent);
        addView(bottomCenterCard);
        bottomCenterCardRef = bottomCenterCard;

        updateOperatingModeUi(AutoFollowManager.OperatingMode.MANUAL);
        updateAutoSubModeUi(AutoFollowManager.AutoSubMode.FOLLOW_50CM);

        // =========================================================================
        // 4. GÓC DƯỚI PHẢI: 2 NÚT VUÔNG BO GÓC MÀU XANH XOAY TRÁI (↺) & XOAY PHẢI (↻)
        // =========================================================================
        LinearLayout turnRow = new LinearLayout(getContext());
        turnRow.setOrientation(LinearLayout.HORIZONTAL);
        turnRow.setGravity(Gravity.CENTER_VERTICAL);
        turnRow.setMotionEventSplittingEnabled(true);

        LayoutParams turnLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        turnLp.gravity = Gravity.BOTTOM | Gravity.END;
        turnLp.rightMargin = dp(22f);
        turnLp.bottomMargin = dp(28f);
        turnRow.setLayoutParams(turnLp);

        btnTurnL = createBlueRoundedSquareTurnButton(true, pressed -> {
            turnLHeld = pressed;
            if (!pressed) {
                udpManager.turnLeft(false);
                ButtonSyncManager.sendButtonEvent("TURN_LEFT", "UP");
                return;
            }
            if (!isManualModeActive(true)) return;
            if (checkDrivingPermission(true)) {
                udpManager.turnLeft(true);
                ButtonSyncManager.sendButtonEvent("TURN_LEFT", "DOWN");
            }
        });
        turnRow.addView(btnTurnL);

        turnRow.addView(createHorizontalSpacer(dp(12f)));

        btnTurnR = createBlueRoundedSquareTurnButton(false, pressed -> {
            turnRHeld = pressed;
            if (!pressed) {
                udpManager.turnRight(false);
                ButtonSyncManager.sendButtonEvent("TURN_RIGHT", "UP");
                return;
            }
            if (!isManualModeActive(true)) return;
            if (checkDrivingPermission(true)) {
                udpManager.turnRight(true);
                ButtonSyncManager.sendButtonEvent("TURN_RIGHT", "DOWN");
            }
        });
        turnRow.addView(btnTurnR);

        addView(turnRow);
        turnRowRef = turnRow;

        buildMonitorPanel();
        buildScreenTabs();
        buildFloatingEStop();
        setScreenMode(false, true);
    }

    private void cycleGimbalMode() {
        GimbalBleManager.FollowMode next = controllerGimbalMode.next();
        updateGimbalModeUi(next);
        GimbalBleManager.sendRemoteGimbalCommand(
                getContext(), "GIMBAL_MODE", "CLICK", next.getLabel(),
                "gimbal/mode?m=" + next.getLabel()
        );
        Toast.makeText(getContext(), "Gimbal Mode: " + next.getDesc(), Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (!hasWindowFocus) {
            joyActiveFlag = false;
            turnLHeld = false;
            turnRHeld = false;
            if (udpManager != null) {
                if (udpManager.isActivelyDriving()) {
                    udpManager.stopMotors();
                }
                if (udpManager.isGimbalVelocityActive()) {
                    udpManager.stopGimbalMotion();
                }
            }
            if (syncedDirection != null) {
                ButtonSyncManager.sendButtonEvent(syncedDirection, "UP");
                syncedDirection = null;
            }
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        cleanup();
    }

    public void cleanup() {
        tickerStarted = false;
        uiTickerHandler.removeCallbacks(uiLivenessRunnable);
        if (udpManager != null) {
            if (udpManager.isGimbalVelocityActive()) {
                udpManager.stopGimbalMotion();
            }
            udpManager.removeOnGimbalTelemetryListener(gimbalTelemetryListener);
            udpManager.removeOnBleStatusListener(bleStatusListener);
            udpManager.removeOnGimbalAckListener(gimbalAckListener);
        }
        if (dashboardSyncListener != null) {
            ButtonSyncManager.removeListener(dashboardSyncListener);
            dashboardSyncListener = null;
        }
        if (gimbalBleDetailDialog != null && gimbalBleDetailDialog.isShowing()) {
            try { gimbalBleDetailDialog.dismiss(); } catch (Exception ignored) {}
        }
        gimbalBleDetailDialog = null;
    }

    private void handleJoystickInput(float nx, float ny, boolean active) {
        boolean wasActive = joyActiveFlag;
        joyActiveFlag = active;
        // LUÔN dừng động cơ ngay khi nhả tay khỏi Joystick (kể cả khi mode/permission vừa thay đổi!)
        if (!active) {
            udpManager.driveJoystick(0f, 0f);
            if (syncedDirection != null) {
                ButtonSyncManager.sendButtonEvent(syncedDirection, "UP");
                syncedDirection = null;
            }
            return;
        }
        if (!isManualModeActive(!wasActive)) {
            udpManager.driveJoystick(0f, 0f);
            return;
        }

        if (!checkDrivingPermission(true)) {
            udpManager.stopMotors();
            return;
        }

        udpManager.driveJoystick(nx, ny);

        float mag = (float) Math.hypot(nx, ny);
        String dominantDir;
        if (mag < 0.22f) {
            dominantDir = null;
        } else if (Math.abs(ny) >= Math.abs(nx)) {
            dominantDir = ny > 0 ? "UP" : "DOWN";
        } else {
            dominantDir = nx > 0 ? "RIGHT" : "LEFT";
        }

        if (dominantDir != null && !dominantDir.equals(syncedDirection)) {
            if (syncedDirection != null) {
                ButtonSyncManager.sendButtonEvent(syncedDirection, "UP");
            }
            ButtonSyncManager.sendButtonEvent(dominantDir, "DOWN");
            syncedDirection = dominantDir;
        } else if (dominantDir == null && syncedDirection != null) {
            ButtonSyncManager.sendButtonEvent(syncedDirection, "UP");
            syncedDirection = null;
        }
    }

    private void applyDipText(TextView tv, float dpSize) {
        if (tv == null) return;
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, dpSize);
        tv.setIncludeFontPadding(false);
    }

    public void applyControlSizes(int totalW, int totalH) {
        if (totalW <= 0 || totalH <= 0) return;
        lastTotalW = totalW;
        lastTotalH = totalH;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = (dm != null && dm.density > 0f) ? dm.density : 2.5f;
        int availW = Math.max(dp(280f), totalW - insetLeft - insetRight);
        int availH = Math.max(dp(260f), totalH - insetTop - insetBottom);
        float wDp = availW / density;
        float hDp = availH / density;

        boolean isPortrait = availH > availW;
        float minSideDp = Math.min(wDp, hDp);
        boolean isPhone = (minSideDp < 580f);
        boolean isCompact = isPhone || wDp < 760f;
        boolean isShort = hDp < 460f;
        boolean isWideLandscape = (!isPortrait && wDp >= 980f);
        isCompactPhoneUi = isPhone || wDp < 840f;

        // Hệ số co giãn mượt liên tục theo kích thước thật của từng thiết bị (điện thoại nhỏ -> điện thoại lớn -> tablet)
        float uiScale = isPortrait
                ? Math.max(0.68f, Math.min(1.06f, wDp / 430f))
                : Math.max(0.64f, Math.min(1.06f, Math.min(wDp / 900f, hDp / 460f)));

        int side = dp(isPhone ? 8f : Math.round(12f * uiScale));
        int bottom = dp(isPhone ? (isShort ? 6f : 10f) : Math.round(14f * uiScale));
        int topY = dp(isPhone ? 6f : 8f);
        int rowGap = dp(isPhone ? 6f : 8f);
        int bar1H = dp(isPhone ? 36f : Math.round(42f * uiScale));

        // =====================================================================
        // VÙNG 1 (ĐỈNH): Khớp chính xác chiều cao thanh UDP & thanh Camera IP
        //   - Ngang: 1 hàng (topY + bar1H)
        //   - Dọc:   2 hàng (topY + bar1H*2 + rowGap)
        // =====================================================================
        int zone1Bottom = isPortrait ? (topY + bar1H * 2 + rowGap) : (topY + bar1H);

        // =====================================================================
        // VÙNG 2 (THANH TAB GIÁM SÁT / ĐIỀU KHIỂN & NHÃN CHẾ ĐỘ AUTO/MANUAL)
        //   Luôn nằm dưới Vùng 1, KHÔNG BAO GIỜ đè lên thanh UDP hay Camera IP!
        // =====================================================================
        int tabRowTop = zone1Bottom + rowGap;
        int tabBtnH = dp(isPhone ? 28f : Math.round(34f * uiScale));
        int row2H = tabBtnH + dp(isPhone ? 6f : 8f);
        if (screenTabBar != null && screenTabBar.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) screenTabBar.getLayoutParams();
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.leftMargin = side;
            lp.topMargin = tabRowTop;
            int padBar = dp(isPhone ? 2.5f : 3.5f);
            screenTabBar.setPadding(padBar, padBar, padBar, padBar);
            screenTabBar.setLayoutParams(lp);
        }
        float tabTextDp = isPhone ? Math.max(9.5f, 10.5f * uiScale) : Math.max(11f, 12.5f * uiScale);
        int tabMinW = dp(isPhone ? Math.max(58f, 68f * uiScale) : Math.round(88f * uiScale));
        for (TextView st : new TextView[]{tabScreenMonitor, tabScreenControl}) {
            if (st != null) {
                applyDipText(st, tabTextDp);
                st.setMinHeight(tabBtnH);
                st.setMinWidth(tabMinW);
                st.setPadding(dp(isPhone ? 8f : 14f), dp(isPhone ? 4f : 6f), dp(isPhone ? 8f : 14f), dp(isPhone ? 4f : 6f));
            }
        }

        // Nhãn nổi chế độ AUTO / MANUAL:
        //   - Tablet ngang rộng (>= 980dp): chính giữa Hàng 2 (giữa Tab trái và Gimbal phải, không bao giờ vào Hàng 1)
        //   - Điện thoại / tablet hẹp / dọc: góc phải Hàng 2 (cùng hàng với Tab trái -> không bao giờ chạm Gimbal ở Hàng 3)
        if (tvLiveModeBanner != null && tvLiveModeBanner.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) tvLiveModeBanner.getLayoutParams();
            if (isWideLandscape) {
                lp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
                lp.topMargin = tabRowTop + dp(2f);
                lp.rightMargin = 0;
            } else {
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.topMargin = tabRowTop + dp(2f);
                lp.rightMargin = side;
            }
            tvLiveModeBanner.setLayoutParams(lp);
            tvLiveModeBanner.setMaxWidth(Math.max(dp(110f), (int) (availW * (isWideLandscape ? 0.34f : 0.46f))));
            tvLiveModeBanner.setEllipsize(android.text.TextUtils.TruncateAt.END);
            applyDipText(tvLiveModeBanner, isPhone ? Math.max(9.2f, 10.2f * uiScale) : Math.max(10.5f, 12f * uiScale));
            tvLiveModeBanner.setPadding(
                    dp(isPhone ? 8f : 12f),
                    dp(isPhone ? 4f : 6f),
                    dp(isPhone ? 8f : 12f),
                    dp(isPhone ? 4f : 6f)
            );
        }

        // =====================================================================
        // VÙNG 3 (THẺ GIMBAL RS 3 MINI + BANNER CẢNH BÁO E-STOP)
        //   - Tablet ngang rộng (>= 980dp): Hàng 2 góc phải
        //   - Điện thoại / dọc / màn hẹp (< 980dp): Hàng 3 góc phải (ngay dưới Hàng 2)
        //   - Màn hẹp/điện thoại: ẩn 2 nút Roll khỏi thanh nổi gọn (đủ Roll/Sleep/Wake/Calib trong nút BLE & tab Giám sát)
        // =====================================================================
        boolean showRollInMiniBar = isWideLandscape;
        int gimBtnSize = dp(isPhone ? (isShort ? 22f : 25f) : Math.max(26f, Math.min(33f, 30f * uiScale)));
        int gimMargin = dp(isPhone ? 1.2f : 2.0f);
        for (View gv : new View[]{btnGimbalLeft, btnGimbalUp, btnGimbalDown, btnGimbalRight, btnGimbalRollLeft, btnGimbalRollRight, btnGimbalStopQuick, btnGimbalCenter}) {
            if (gv != null && gv.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams glp = (LinearLayout.LayoutParams) gv.getLayoutParams();
                glp.width = gimBtnSize;
                glp.height = gimBtnSize;
                glp.leftMargin = gimMargin;
                glp.rightMargin = gimMargin;
                gv.setLayoutParams(glp);
            }
        }
        if (btnGimbalRollLeft != null) btnGimbalRollLeft.setVisibility(showRollInMiniBar ? View.VISIBLE : View.GONE);
        if (btnGimbalRollRight != null) btnGimbalRollRight.setVisibility(showRollInMiniBar ? View.VISIBLE : View.GONE);
        if (tvGimbalLabelRef != null) {
            applyDipText(tvGimbalLabelRef, Math.max(9.5f, 11f * uiScale));
            tvGimbalLabelRef.setVisibility(wDp >= 1060f ? View.VISIBLE : View.GONE);
        }
        boolean showMiniAngles = (hDp >= 360f);
        if (tvGimbalMiniAngles != null) {
            tvGimbalMiniAngles.setVisibility(showMiniAngles ? View.VISIBLE : View.GONE);
            applyDipText(tvGimbalMiniAngles, isPhone ? 8.2f : Math.max(8.8f, 9.5f * uiScale));
            tvGimbalMiniAngles.setMaxWidth(Math.max(dp(180f), availW - side * 2 - dp(16f)));
            tvGimbalMiniAngles.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
        if (btnGimbalMode != null && btnGimbalMode.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            btnGimbalMode.setText(isPhone ? "BLE" : "BLE/Chi tiết");
            applyDipText(btnGimbalMode, isPhone ? 8.5f : 9.8f);
            btnGimbalMode.getLayoutParams().height = gimBtnSize;
            btnGimbalMode.setPadding(dp(isPhone ? 5f : 7f), dp(2f), dp(isPhone ? 5f : 7f), dp(2f));
            btnGimbalMode.requestLayout();
        }
        int gimbalTop = isWideLandscape ? tabRowTop : (tabRowTop + row2H + rowGap);
        int estGimbalH = gimBtnSize + dp(showMiniAngles ? 24f : 10f);
        if (gimbalCard != null && gimbalCard.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) gimbalCard.getLayoutParams();
            lp.gravity = Gravity.TOP | Gravity.END;
            lp.topMargin = gimbalTop;
            lp.rightMargin = side;
            gimbalCard.setPadding(dp(isPhone ? 6f : 10f), dp(4f), dp(isPhone ? 6f : 9f), dp(4f));
            gimbalCard.setLayoutParams(lp);
        }
        int gimbalBottom = gimbalTop + estGimbalH;

        if (tvEStopAlertBanner != null && tvEStopAlertBanner.getLayoutParams() instanceof LayoutParams) {
            LayoutParams elp = (LayoutParams) tvEStopAlertBanner.getLayoutParams();
            elp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
            elp.topMargin = isWideLandscape ? (tabRowTop + row2H + rowGap) : (gimbalBottom + dp(4f));
            tvEStopAlertBanner.setLayoutParams(elp);
            tvEStopAlertBanner.setMaxWidth(Math.max(dp(180f), availW - side * 2));
            tvEStopAlertBanner.setEllipsize(android.text.TextUtils.TruncateAt.END);
            applyDipText(tvEStopAlertBanner, isPhone ? 10f : 11.5f);
        }

        // =====================================================================
        // VÙNG 4 (ĐÁY): Joystick + 2 Nút Xoay + E-STOP (khóa không chạm Gimbal phía trên!)
        // =====================================================================
        int freeVerticalBelowGimbal = Math.max(dp(110f), availH - gimbalBottom - bottom - dp(8f));
        int turnGap = dp(isPhone ? 6f : 10f);
        int turnW = isPortrait
                ? dp(Math.max(48f, Math.min(76f, 62f * uiScale)))
                : dp(Math.max(44f, Math.min(80f, Math.min(wDp * 0.082f, 74f * uiScale))));
        int turnH = isPortrait
                ? dp(Math.max(44f, Math.min(68f, 56f * uiScale)))
                : dp(Math.max(40f, Math.min(68f, Math.min(hDp * 0.14f, 64f * uiScale))));
        int estopH = dp(isPhone ? (isShort ? 34f : 40f) : Math.max(40f, Math.min(52f, 48f * uiScale)));
        int estopGap = dp(isPhone ? 6f : 9f);

        // Nếu màn ngang quá thấp, co cụm phải lại để E-STOP tuyệt đối không chạm Gimbal Card
        int rightClusterH = turnH + estopGap + estopH;
        if (!isPortrait && rightClusterH > freeVerticalBelowGimbal) {
            float shrink = Math.max(0.68f, (float) freeVerticalBelowGimbal / (float) rightClusterH);
            turnH = Math.max(dp(34f), (int) (turnH * shrink));
            estopH = Math.max(dp(30f), (int) (estopH * shrink));
            estopGap = Math.max(dp(4f), (int) (estopGap * shrink));
            rightClusterH = turnH + estopGap + estopH;
        }

        int joyDim = isPortrait
                ? dp(Math.max(108f, Math.min(176f, Math.min(wDp * 0.34f, hDp * 0.22f))))
                : dp(Math.max(100f, Math.min(180f, Math.min(wDp * 0.20f, hDp * 0.35f))));
        if (!isPortrait && joyDim > freeVerticalBelowGimbal + dp(20f)) {
            joyDim = Math.max(dp(96f), freeVerticalBelowGimbal + dp(12f));
        }

        if (joystickView != null && joystickView.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) joystickView.getLayoutParams();
            lp.width = joyDim;
            lp.height = joyDim;
            lp.leftMargin = side;
            lp.bottomMargin = bottom;
            joystickView.setLayoutParams(lp);
        }

        for (FrameLayout b : new FrameLayout[]{btnTurnL, btnTurnR}) {
            if (b != null && b.getLayoutParams() != null) {
                b.getLayoutParams().width = turnW;
                b.getLayoutParams().height = turnH;
                b.requestLayout();
            }
        }
        int turnRowW = turnW * 2 + turnGap;
        if (turnRowRef != null && turnRowRef.getLayoutParams() instanceof LayoutParams) {
            if (turnRowRef.getChildCount() >= 3 && turnRowRef.getChildAt(1).getLayoutParams() != null) {
                turnRowRef.getChildAt(1).getLayoutParams().width = turnGap;
            }
            LayoutParams lp = (LayoutParams) turnRowRef.getLayoutParams();
            lp.rightMargin = side;
            lp.bottomMargin = bottom;
            turnRowRef.setLayoutParams(lp);
        }

        int estopW = isPhone ? turnRowW : dp(Math.max(90f, Math.min(116f, 108f * uiScale)));
        if (btnEStop != null && btnEStop.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) btnEStop.getLayoutParams();
            lp.width = estopW;
            lp.height = estopH;
            lp.rightMargin = side;
            lp.bottomMargin = bottom + turnH + estopGap;
            btnEStop.setLayoutParams(lp);
            applyDipText(btnEStop, isPhone ? Math.max(10.5f, 12f * uiScale) : Math.max(12f, 14f * uiScale));
        }
        int bottomControlsH = Math.max(joyDim, rightClusterH);

        // =====================================================================
        // VÙNG 5 (THẺ TRUNG TÂM): Co giãn chữ & padding tỷ lệ theo bề rộng khả dụng
        // =====================================================================
        int centerCardW;
        if (isPortrait && isCompact) {
            centerCardW = availW - side * 2;
        } else {
            int leftEdge = side + joyDim + dp(8f);
            int rightEdge = side + Math.max(turnRowW, estopW) + dp(8f);
            int middleAvail = Math.max(dp(170f), availW - leftEdge - rightEdge);
            centerCardW = Math.min(dp(isPhone ? 320f : Math.round(370f * uiScale)), middleAvail);
        }
        float cardScale = Math.max(0.68f, Math.min(uiScale, (centerCardW / density) / 330f));

        int tabPadH = dp(Math.max(8f, 16f * cardScale));
        int tabPadV = dp(Math.max(4f, 7f * cardScale));
        for (TextView tab : new TextView[]{tabManual, tabAuto}) {
            if (tab != null) {
                applyDipText(tab, Math.max(9.8f, 12.8f * cardScale));
                tab.setPadding(tabPadH, tabPadV, tabPadH, tabPadV);
            }
        }
        boolean ultraCompactCard = (centerCardW / density) < 260f;
        if (btnAutoSubFollow != null) btnAutoSubFollow.setText(ultraCompactCard ? "Auto" : (isPhone ? "🤖 Auto" : "🤖 Auto SSH"));
        if (btnAutoSubCircle != null) btnAutoSubCircle.setText(ultraCompactCard ? "Quỹ đạo" : (isPhone ? "⭕ Quỹ đạo" : "⭕ Quỹ đạo"));
        if (btnAutoSubHome != null) btnAutoSubHome.setText(ultraCompactCard ? "Về gốc" : (isPhone ? "🏠 Về gốc" : "🏠 Về gốc"));
        if (btnHoldToRun != null) btnHoldToRun.setText(ultraCompactCard ? "GIỮ" : (isPhone ? "🛡 GIỮ" : "🛡 GIỮ CHẠY"));
        if (btnAutoEmergencyStop != null) btnAutoEmergencyStop.setText(ultraCompactCard ? "DỪNG" : "🛑 DỪNG");

        int subPadH = dp(Math.max(4f, 10f * cardScale));
        int subPadV = dp(Math.max(4f, 6.5f * cardScale));
        for (TextView pill : new TextView[]{btnAutoSubFollow, btnAutoSubCircle, btnAutoSubHome, btnCamSnapRef, btnCamRecRef}) {
            if (pill != null) {
                applyDipText(pill, Math.max(9.0f, 11.8f * cardScale));
                pill.setPadding(subPadH, subPadV, subPadH, subPadV);
            }
        }
        int actPadH = dp(Math.max(5f, 12f * cardScale));
        int actPadV = dp(Math.max(5f, 8.5f * cardScale));
        for (TextView actBtn : new TextView[]{btnAutoToggleRun, btnHoldToRun, btnAutoEmergencyStop}) {
            if (actBtn != null) {
                applyDipText(actBtn, Math.max(9.2f, 12f * cardScale));
                actBtn.setPadding(actPadH, actPadV, actPadH, actPadV);
            }
        }
        applyDipText(tvStatusBadge, Math.max(9.0f, 11.5f * cardScale));
        applyDipText(tvAutoDistance, Math.max(9.0f, 11.5f * cardScale));
        applyDipText(tvAutoStatusBadge, Math.max(8.8f, 11f * cardScale));

        float cardLblDp = Math.max(8.5f, 10.8f * cardScale);
        float cardValDp = Math.max(11.0f, 14.5f * cardScale);
        int cardPad = dp(Math.max(3f, 5.5f * cardScale));
        for (TextView tv : telemetryCardLabels) applyDipText(tv, cardLblDp);
        for (TextView tv : telemetryCardValues) applyDipText(tv, cardValDp);
        for (LinearLayout box : telemetryCardBoxes) box.setPadding(cardPad, cardPad, cardPad, cardPad);

        if (autoFollowManager != null) {
            updateAutoToggleRunUi(autoFollowManager.isAutoRunEnabled());
            refreshLiveModeBannerText(autoFollowManager.getCurrentOperatingMode() == AutoFollowManager.OperatingMode.AUTO);
        } else {
            refreshLiveModeBannerText(false);
        }

        if (bottomCenterCardRef != null && bottomCenterCardRef.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) bottomCenterCardRef.getLayoutParams();
            if (isPortrait && isCompact) {
                lp.width = LayoutParams.MATCH_PARENT;
                lp.leftMargin = side;
                lp.rightMargin = side;
                lp.bottomMargin = bottom + bottomControlsH + dp(8f);
                lp.gravity = Gravity.BOTTOM | Gravity.START;
                bottomCenterCardRef.setMinimumWidth(0);
                bottomCenterCardRef.setPadding(dp(8f), dp(6f), dp(8f), dp(6f));
            } else {
                lp.width = centerCardW;
                lp.leftMargin = 0;
                lp.rightMargin = 0;
                lp.bottomMargin = bottom;
                lp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
                bottomCenterCardRef.setMinimumWidth(0);
                int cPadH = dp(Math.max(7f, 16f * cardScale));
                int cPadV = dp(Math.max(5f, (isShort ? 6f : 10f) * cardScale));
                bottomCenterCardRef.setPadding(cPadH, cPadV, cPadH, cPadV);
            }
            bottomCenterCardRef.setLayoutParams(lp);
        }

        // =====================================================================
        // VÙNG 6 (PANEL GIÁM SÁT): LUÔN giới hạn chiều cao trong NestedScrollView
        //   -> TUYỆT ĐỐI không bao giờ tràn lên đè thanh Tab / UDP / Camera!
        // =====================================================================
        if (monitorPanel != null && monitorPanel.getLayoutParams() instanceof LayoutParams) {
            LayoutParams lp = (LayoutParams) monitorPanel.getLayoutParams();
            int topReserved = tabRowTop + row2H + rowGap;
            if (isPortrait && isCompact) {
                lp.width = LayoutParams.MATCH_PARENT;
                lp.leftMargin = side;
                lp.rightMargin = side;
                lp.bottomMargin = bottom + rightClusterH + dp(8f);
                lp.gravity = Gravity.BOTTOM | Gravity.START;
            } else {
                int maxW = dp(560f);
                int availMonW = Math.max(dp(220f), availW - side * 2 - Math.max(turnRowW, estopW) - dp(10f));
                lp.width = Math.min(maxW, availMonW);
                lp.leftMargin = side;
                lp.rightMargin = 0;
                lp.bottomMargin = bottom;
                lp.gravity = Gravity.BOTTOM | Gravity.START;
            }
            int maxMonH = Math.max(dp(140f), availH - topReserved - lp.bottomMargin - dp(6f));
            lp.height = maxMonH;
            monitorPanel.setPadding(dp(isPhone ? 8f : 12f), dp(isPhone ? 6f : 9f), dp(isPhone ? 8f : 12f), dp(isPhone ? 6f : 8f));
            monitorPanel.setLayoutParams(lp);
            if (monitorScrollRef != null && monitorScrollRef.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams slp = (LinearLayout.LayoutParams) monitorScrollRef.getLayoutParams();
                slp.height = 0;
                slp.weight = 1f;
                monitorScrollRef.setLayoutParams(slp);
            }
        }

        // Luôn đưa Joystick, cụm nút xoay & E-STOP lên lớp trên cùng để KHÔNG view nào che cảm ứng lái xe
        if (joystickView != null) joystickView.bringToFront();
        if (turnRowRef != null) turnRowRef.bringToFront();
        if (btnEStop != null) btnEStop.bringToFront();
    }

    private void refreshLiveModeBannerText(boolean isAuto) {
        if (tvLiveModeBanner == null) return;
        if (isAuto) {
            tvLiveModeBanner.setText(isCompactPhoneUi ? "🤖 TỰ ĐỘNG" : "🤖 ĐANG CHẠY: TỰ ĐỘNG (AUTO)");
        } else {
            tvLiveModeBanner.setText(isCompactPhoneUi ? "🎮 THỦ CÔNG" : "🎮 ĐANG CHẠY: THỦ CÔNG (MANUAL)");
        }
    }

    // =========================================================================
    // UI UPGRADE: TAB GIÁM SÁT / ĐIỀU KHIỂN, CARD TELEMETRY, E-STOP NỔI
    // =========================================================================

    private void styleStatusPill(boolean connected) {
        if (tvStatusBadge == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(14f));
        bg.setColor(connected ? Color.parseColor("#DCFCE7") : Color.parseColor("#F1F5F9"));
        bg.setStroke(dp(1f), connected ? Color.parseColor("#86EFAC") : Color.parseColor("#CBD5E1"));
        tvStatusBadge.setBackground(bg);
        tvStatusBadge.setPadding(dp(12f), dp(4f), dp(12f), dp(4f));
        tvStatusBadge.setSingleLine(true);
        tvStatusBadge.setEllipsize(android.text.TextUtils.TruncateAt.END);
        if (tvStatusBadge.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) tvStatusBadge.getLayoutParams()).bottomMargin = dp(8f);
        }
    }

    /** Tạo 1 card telemetry (nhãn nhỏ + giá trị lớn monospace). width=0 => chia đều. */
    private TextView addTelemetryCard(LinearLayout row, String label, String value, int width) {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(12f));
        bg.setColor(Color.parseColor("#F8FAFC"));
        bg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        card.setBackground(bg);
        card.setPadding(dp(6f), dp(6f), dp(6f), dp(6f));
        LinearLayout.LayoutParams lp = width > 0
                ? new LinearLayout.LayoutParams(width, LinearLayout.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.leftMargin = dp(3f);
        lp.rightMargin = dp(3f);
        card.setLayoutParams(lp);

        TextView tvLabel = new TextView(getContext());
        tvLabel.setText(label);
        tvLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvLabel.setIncludeFontPadding(false);
        tvLabel.setTypeface(Typeface.DEFAULT_BOLD);
        tvLabel.setTextColor(Color.parseColor("#334155"));
        tvLabel.setSingleLine(true);
        tvLabel.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(tvLabel);

        TextView tvValue = new TextView(getContext());
        tvValue.setText(value);
        tvValue.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f);
        tvValue.setIncludeFontPadding(false);
        tvValue.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tvValue.setTextColor(Color.parseColor("#0F172A"));
        tvValue.setSingleLine(true);
        tvValue.setEllipsize(android.text.TextUtils.TruncateAt.END);
        card.addView(tvValue);

        telemetryCardBoxes.add(card);
        telemetryCardLabels.add(tvLabel);
        telemetryCardValues.add(tvValue);

        row.addView(card);
        return tvValue;
    }

    private LinearLayout newCardRow() {
        LinearLayout row = new LinearLayout(getContext());
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6f);
        row.setLayoutParams(lp);
        return row;
    }

    private void buildMonitorPanel() {
        monitorPanel = new LinearLayout(getContext());
        monitorPanel.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(20f));
        bg.setColor(Color.parseColor("#F5FFFFFF"));
        bg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        monitorPanel.setBackground(bg);
        monitorPanel.setElevation(dpF(6f));
        monitorPanel.setPadding(dp(12f), dp(10f), dp(12f), dp(8f));
        LayoutParams lp = new LayoutParams(dp(420f), LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.BOTTOM | Gravity.START;
        lp.leftMargin = dp(16f);
        lp.bottomMargin = dp(20f);
        monitorPanel.setLayoutParams(lp);

        TextView title = new TextView(getContext());
        title.setText("TELEMETRY THỜI GIAN THỰC");
        title.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        title.setIncludeFontPadding(false);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#1D5CE5"));
        title.setPadding(dp(3f), 0, 0, dp(5f));
        monitorPanel.addView(title);

        monitorScrollRef = new NestedScrollView(getContext());
        monitorScrollRef.setFillViewport(true);
        monitorScrollRef.setVerticalScrollBarEnabled(false);
        monitorScrollRef.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout monBody = new LinearLayout(getContext());
        monBody.setOrientation(LinearLayout.VERTICAL);
        monBody.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout r1 = newCardRow();
        monX = addTelemetryCard(r1, "X (m)", "0.000", 0);
        monY = addTelemetryCard(r1, "Y (m)", "0.000", 0);
        monTheta = addTelemetryCard(r1, "θ (độ)", "0.00", 0);
        monBody.addView(r1);

        LinearLayout r2 = newCardRow();
        monVx = addTelemetryCard(r2, "Vx (m/s)", "0.000", 0);
        monVy = addTelemetryCard(r2, "Vy (m/s)", "0.000", 0);
        monW = addTelemetryCard(r2, "ω (rad/s)", "0.000", 0);
        monBody.addView(r2);

        TextView wheelTitle = new TextView(getContext());
        wheelTitle.setText("BÁNH XE (rad/s)");
        wheelTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        wheelTitle.setIncludeFontPadding(false);
        wheelTitle.setTypeface(Typeface.DEFAULT_BOLD);
        wheelTitle.setTextColor(Color.parseColor("#64748B"));
        wheelTitle.setPadding(dp(3f), dp(2f), 0, dp(4f));
        monBody.addView(wheelTitle);

        LinearLayout r3 = newCardRow();
        monW2 = addTelemetryCard(r3, "Trước trái (FL)", "0.000", 0);
        monW4 = addTelemetryCard(r3, "Trước phải (FR)", "0.000", 0);
        monBody.addView(r3);
        LinearLayout r4 = newCardRow();
        monW1 = addTelemetryCard(r4, "Sau trái (RL)", "0.000", 0);
        monW3 = addTelemetryCard(r4, "Sau phải (RR)", "0.000", 0);
        monBody.addView(r4);

        // === KHỐI TRẠNG THÁI UDP / BLUETOOTH PI / E-STOP & THIẾT BỊ BLE (0x22) ===
        TextView bleHeader = new TextView(getContext());
        bleHeader.setText("TRẠNG THÁI UDP 5001 & BLUETOOTH PI (0x22)");
        bleHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        bleHeader.setIncludeFontPadding(false);
        bleHeader.setTypeface(Typeface.DEFAULT_BOLD);
        bleHeader.setTextColor(Color.parseColor("#1D5CE5"));
        bleHeader.setPadding(dp(3f), dp(6f), 0, dp(4f));
        monBody.addView(bleHeader);

        LinearLayout chipRow = new LinearLayout(getContext());
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams chipRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipRowLp.bottomMargin = dp(5f);
        chipRow.setLayoutParams(chipRowLp);

        tvMonUdpChip = createStatusChip("● UDP: Mất tín hiệu");
        tvMonPiBtChip = createStatusChip("BT Pi: Chưa rõ");
        tvMonEStopChip = createStatusChip("E-STOP: Bình thường");
        chipRow.addView(tvMonUdpChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chipRow.addView(createHorizontalSpacer(dp(4f)));
        chipRow.addView(tvMonPiBtChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chipRow.addView(createHorizontalSpacer(dp(4f)));
        chipRow.addView(tvMonEStopChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        monBody.addView(chipRow);

        monBleDevicesContainer = new LinearLayout(getContext());
        monBleDevicesContainer.setOrientation(LinearLayout.VERTICAL);
        monBleDevicesContainer.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        monBody.addView(monBleDevicesContainer);

        // === KHỐI GIMBAL DJI RS 3 MINI (UDP 0x20 / 0x21) ===
        TextView gimbalHeader = new TextView(getContext());
        gimbalHeader.setText("ĐIỀU KHIỂN & TELEMETRY GIMBAL (0x20 / 0x21)");
        gimbalHeader.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        gimbalHeader.setIncludeFontPadding(false);
        gimbalHeader.setTypeface(Typeface.DEFAULT_BOLD);
        gimbalHeader.setTextColor(Color.parseColor("#1D5CE5"));
        gimbalHeader.setPadding(dp(3f), dp(8f), 0, dp(4f));
        monBody.addView(gimbalHeader);

        tvMonGimbalAngles = new TextView(getContext());
        tvMonGimbalAngles.setText("Pan: --  |  Tilt: --  |  Roll: --");
        tvMonGimbalAngles.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tvMonGimbalAngles.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tvMonGimbalAngles.setTextColor(Color.parseColor("#0F172A"));
        tvMonGimbalAngles.setPadding(dp(4f), dp(2f), dp(4f), dp(2f));
        monBody.addView(tvMonGimbalAngles);

        tvMonGimbalMeta = new TextView(getContext());
        tvMonGimbalMeta.setText("Pin: --  |  Trạng thái: --  |  Chuyển động: --  |  Calib: --");
        tvMonGimbalMeta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        tvMonGimbalMeta.setTextColor(Color.parseColor("#475569"));
        tvMonGimbalMeta.setPadding(dp(4f), 0, dp(4f), dp(2f));
        monBody.addView(tvMonGimbalMeta);

        tvMonGimbalAck = new TextView(getContext());
        tvMonGimbalAck.setText(lastAckText);
        tvMonGimbalAck.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        tvMonGimbalAck.setTypeface(Typeface.MONOSPACE);
        tvMonGimbalAck.setTextColor(Color.parseColor("#0369A1"));
        tvMonGimbalAck.setPadding(dp(4f), 0, dp(4f), dp(5f));
        monBody.addView(tvMonGimbalAck);

        monBody.addView(buildGimbalControlsBlock(true));

        monitorScrollRef.addView(monBody);
        monitorPanel.addView(monitorScrollRef);

        monitorPanel.setVisibility(View.GONE);
        addView(monitorPanel);
    }

    private void updateTelemetryCards(RobotUdpManager.RobotTelemetry t) {
        if (t == null) return;
        if (miniVx != null) miniVx.setText(String.format(Locale.US, "%.3f", t.vx));
        if (miniVy != null) miniVy.setText(String.format(Locale.US, "%.3f", t.vy));
        if (miniTheta != null) miniTheta.setText(String.format(Locale.US, "%.2f", t.thetaDeg));
        if (monitorPanel == null || !isMonitorScreen) return;
        monX.setText(String.format(Locale.US, "%.3f", t.x));
        monY.setText(String.format(Locale.US, "%.3f", t.y));
        monTheta.setText(String.format(Locale.US, "%.2f", t.thetaDeg));
        monVx.setText(String.format(Locale.US, "%.3f", t.vx));
        monVy.setText(String.format(Locale.US, "%.3f", t.vy));
        monW.setText(String.format(Locale.US, "%.3f", t.w));
        monW1.setText(String.format(Locale.US, "%.3f", t.w1));
        monW2.setText(String.format(Locale.US, "%.3f", t.w2));
        monW3.setText(String.format(Locale.US, "%.3f", t.w3));
        monW4.setText(String.format(Locale.US, "%.3f", t.w4));
    }

    private void buildScreenTabs() {
        screenTabBar = new LinearLayout(getContext());
        screenTabBar.setOrientation(LinearLayout.HORIZONTAL);
        screenTabBar.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(22f));
        bg.setColor(Color.parseColor("#F5FFFFFF"));
        bg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        screenTabBar.setBackground(bg);
        screenTabBar.setElevation(dpF(6f));
        screenTabBar.setPadding(dp(4f), dp(4f), dp(4f), dp(4f));
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.topMargin = dp(56f);
        lp.leftMargin = dp(14f);
        screenTabBar.setLayoutParams(lp);

        tabScreenMonitor = createScreenTab("Giám sát");
        tabScreenMonitor.setOnClickListener(v -> setScreenMode(true, false));
        screenTabBar.addView(tabScreenMonitor);

        tabScreenControl = createScreenTab("Điều khiển");
        tabScreenControl.setOnClickListener(v -> setScreenMode(false, false));
        screenTabBar.addView(tabScreenControl);

        addView(screenTabBar);
    }

    private TextView createScreenTab(String text) {
        TextView tab = new TextView(getContext());
        tab.setText(text);
        tab.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13.5f);
        tab.setTypeface(Typeface.DEFAULT_BOLD);
        tab.setGravity(Gravity.CENTER);
        tab.setSingleLine(true);
        tab.setMinHeight(dp(42f));
        tab.setMinWidth(dp(106f));
        tab.setPadding(dp(18f), dp(9f), dp(18f), dp(9f));
        tab.setFocusable(true);
        tab.setClickable(true);
        return tab;
    }

    private void styleScreenTab(TextView tab, boolean active) {
        if (tab == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(18f));
        bg.setColor(active ? Color.parseColor("#1D5CE5") : Color.TRANSPARENT);
        tab.setBackground(bg);
        tab.setTextColor(active ? Color.WHITE : Color.parseColor("#475569"));
        tab.setSelected(active);
        tab.setContentDescription(tab.getText() + (active ? " (đang chọn)" : ""));
    }

    /**
     * Chuyển màn Giám sát <-> Điều khiển (fade/slide 180-220 ms).
     * An toàn: nếu đang giữ joystick/nút xoay thì nhả bằng chính luồng ACTION_CANCEL
     * hiện có TRƯỚC khi ẩn — robot không bị kẹt lệnh chạy. E-STOP không bị ẩn.
     */
    private void setScreenMode(boolean monitor, boolean instant) {
        if (!instant && monitor == isMonitorScreen) return;
        isMonitorScreen = monitor;

        if (monitor) {
            long now = SystemClock.uptimeMillis();
            if (joyActiveFlag && joystickView != null) {
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
                joystickView.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (turnLHeld && btnTurnL != null) {
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
                btnTurnL.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (turnRHeld && btnTurnR != null) {
                MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0);
                btnTurnR.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
            if (udpManager != null && udpManager.isGimbalVelocityActive()) {
                udpManager.stopGimbalMotion();
            }
            if (latestTelemetry != null) updateTelemetryCards(latestTelemetry);
            refreshGimbalAndBleUi();
        } else {
            if (udpManager != null && udpManager.isGimbalVelocityActive()) {
                udpManager.stopGimbalMotion();
            }
        }

        styleScreenTab(tabScreenMonitor, monitor);
        styleScreenTab(tabScreenControl, !monitor);

        View[] controlViews = {joystickView, turnRowRef, bottomCenterCardRef, gimbalCard};
        View[] monitorViews = {monitorPanel};
        if (instant) {
            for (View v : controlViews) if (v != null) v.setVisibility(monitor ? View.GONE : View.VISIBLE);
            for (View v : monitorViews) if (v != null) v.setVisibility(monitor ? View.VISIBLE : View.GONE);
        } else if (monitor) {
            MainActivityUiHelpers.animateGroupSwitch(controlViews, monitorViews, false);
        } else {
            MainActivityUiHelpers.animateGroupSwitch(monitorViews, controlViews, true);
        }
        if (btnEStop != null) btnEStop.bringToFront();
    }

    @SuppressLint("ClickableViewAccessibility")
    private void buildFloatingEStop() {
        btnEStop = new TextView(getContext());
        btnEStop.setText("E-STOP");
        btnEStop.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f);
        btnEStop.setTypeface(Typeface.DEFAULT_BOLD);
        btnEStop.setTextColor(Color.WHITE);
        btnEStop.setGravity(Gravity.CENTER);
        btnEStop.setLetterSpacing(0.06f);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(18f));
        bg.setColor(Color.parseColor("#DC2626"));
        bg.setStroke(dp(3f), Color.parseColor("#FECACA"));
        btnEStop.setBackground(bg);
        btnEStop.setElevation(dpF(10f));
        btnEStop.setContentDescription("Dừng khẩn cấp robot");
        btnEStop.setFocusable(true);
        LayoutParams lp = new LayoutParams(dp(112f), dp(56f));
        lp.gravity = Gravity.BOTTOM | Gravity.END;
        lp.rightMargin = dp(22f);
        lp.bottomMargin = dp(220f);
        btnEStop.setLayoutParams(lp);

        // Lệnh dừng gửi NGAY ở ACTION_DOWN; animation chạy sau, không trì hoãn
        MainActivityUiHelpers.applyEStopTouchEffect(btnEStop, this::triggerEmergencyStop);
        // Bàn phím / TalkBack (performClick) cũng kích hoạt dừng
        btnEStop.setOnClickListener(v -> triggerEmergencyStop());
        addView(btnEStop);
    }

    /** Dừng khẩn cấp: chỉ dùng các API dừng sẵn có, không đổi giao thức. */
    private void triggerEmergencyStop() {
        udpManager.stopMotors();
        udpManager.emergencyStop();
        if (autoFollowManager != null) {
            autoFollowManager.emergencyStop();
        }
        long now = SystemClock.uptimeMillis();
        if (now - lastEStopSyncMs > 400) {
            lastEStopSyncMs = now;
            if (syncedDirection != null) {
                ButtonSyncManager.sendButtonEvent(syncedDirection, "UP");
                syncedDirection = null;
            }
            ButtonSyncManager.sendButtonEvent("EMERGENCY", "CLICK");
            Toast.makeText(getContext(), "DỪNG KHẨN CẤP!", Toast.LENGTH_SHORT).show();
        }
    }

    private enum ChevronDir { LEFT, UP, DOWN, RIGHT, CENTER }

    public interface HoldListener {
        void onHold(boolean isHeld);
    }

    @SuppressLint("ClickableViewAccessibility")
    private View createGimbalCircleChevronButton(ChevronDir dir, HoldListener onHold) {
        int size = dp(34f);
        View view = new View(getContext()) {
            public boolean isHeldState = false;

            private final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
            private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            {
                bgPaint.setStyle(Paint.Style.FILL);
                strokePaint.setStyle(Paint.Style.STROKE);
                strokePaint.setStrokeWidth(dpF(1.2f));
                iconPaint.setStyle(Paint.Style.STROKE);
                iconPaint.setStrokeWidth(dpF(2f));
                iconPaint.setStrokeCap(Paint.Cap.ROUND);
                iconPaint.setStrokeJoin(Paint.Join.ROUND);
            }

            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                float r = (Math.min(getWidth(), getHeight()) / 2f) - dpF(1.5f);

                if (isHeldState) {
                    bgPaint.setColor(Color.parseColor("#1D5CE5"));
                    strokePaint.setColor(Color.parseColor("#1D5CE5"));
                    iconPaint.setColor(Color.WHITE);
                } else {
                    bgPaint.setColor(Color.WHITE);
                    strokePaint.setColor(Color.parseColor("#CBD5E1"));
                    iconPaint.setColor(Color.parseColor("#1D5CE5"));
                }

                canvas.drawCircle(cx, cy, r, bgPaint);
                canvas.drawCircle(cx, cy, r, strokePaint);

                iconPaint.setStrokeWidth(Math.max(dpF(1.5f), r * 0.14f));
                float s = r * 0.27f;
                Path path = new Path();
                switch (dir) {
                    case LEFT:
                        path.moveTo(cx + s * 0.5f, cy - s);
                        path.lineTo(cx - s * 0.6f, cy);
                        path.lineTo(cx + s * 0.5f, cy + s);
                        break;
                    case RIGHT:
                        path.moveTo(cx - s * 0.5f, cy - s);
                        path.lineTo(cx + s * 0.6f, cy);
                        path.lineTo(cx - s * 0.5f, cy + s);
                        break;
                    case UP:
                        path.moveTo(cx - s, cy + s * 0.5f);
                        path.lineTo(cx, cy - s * 0.6f);
                        path.lineTo(cx + s, cy + s * 0.5f);
                        break;
                    case DOWN:
                        path.moveTo(cx - s, cy - s * 0.5f);
                        path.lineTo(cx, cy + s * 0.6f);
                        path.lineTo(cx + s, cy - s * 0.5f);
                        break;
                    case CENTER:
                        canvas.drawCircle(cx, cy, r * 0.22f, iconPaint);
                        float cr1 = r * 0.34f;
                        float cr2 = r * 0.54f;
                        canvas.drawLine(cx - cr2, cy, cx - cr1, cy, iconPaint);
                        canvas.drawLine(cx + cr1, cy, cx + cr2, cy, iconPaint);
                        canvas.drawLine(cx, cy - cr2, cx, cy - cr1, iconPaint);
                        canvas.drawLine(cx, cy + cr1, cx, cy + cr2, iconPaint);
                        break;
                }
                if (dir != ChevronDir.CENTER) {
                    canvas.drawPath(path, iconPaint);
                }
            }
        };

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = dp(3f);
        lp.rightMargin = dp(3f);
        view.setLayoutParams(lp);

        view.setOnTouchListener((v, event) -> {
            switch (event.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    setGimbalHoldVisual(v, true);
                    onHold.onHold(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    setGimbalHoldVisual(v, false);
                    onHold.onHold(false);
                    return true;
                default:
                    return false;
            }
        });

        return view;
    }

    private void setGimbalHoldVisual(View btn, boolean held) {
        try {
            Field field = btn.getClass().getDeclaredField("isHeldState");
            field.setAccessible(true);
            field.setBoolean(btn, held);
            btn.invalidate();
        } catch (Exception ignored) {
            btn.setAlpha(held ? 0.7f : 1.0f);
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private FrameLayout createBlueRoundedSquareTurnButton(boolean isLeft, HoldListener onHoldStateChanged) {
        int w = dp(82f);
        int h = dp(72f);
        FrameLayout container = new FrameLayout(getContext());
        container.setLayoutParams(new LinearLayout.LayoutParams(w, h));
        container.setElevation(dpF(5f));

        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setShape(GradientDrawable.RECTANGLE);
        normalBg.setCornerRadius(dpF(20f));
        normalBg.setColor(Color.parseColor("#1D5CE5"));

        GradientDrawable pressedBg = new GradientDrawable();
        pressedBg.setShape(GradientDrawable.RECTANGLE);
        pressedBg.setCornerRadius(dpF(20f));
        pressedBg.setColor(Color.parseColor("#1342A8"));

        container.setBackground(normalBg);

        View iconView = new View(getContext()) {
            private final Paint arcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

            {
                arcPaint.setColor(Color.WHITE);
                arcPaint.setStyle(Paint.Style.STROKE);
                arcPaint.setStrokeWidth(dpF(2.6f));
                arcPaint.setStrokeCap(Paint.Cap.ROUND);
                arcPaint.setStrokeJoin(Paint.Join.ROUND);
            }

            @Override
            protected void onDraw(Canvas canvas) {
                super.onDraw(canvas);
                float cx = getWidth() / 2f;
                float cy = getHeight() / 2f;
                float minDim = Math.min(getWidth(), getHeight());
                float r = Math.max(dpF(8f), minDim * 0.20f);
                float head = r * 0.44f;
                arcPaint.setStrokeWidth(Math.max(dpF(2f), minDim * 0.042f));
                RectF rect = new RectF(cx - r, cy - r, cx + r, cy + r);

                if (isLeft) {
                    canvas.drawArc(rect, -40f, 285f, false, arcPaint);
                    double endAngleRad = Math.toRadians(-40.0);
                    float ax = (float) (cx + r * Math.cos(endAngleRad));
                    float ay = (float) (cy + r * Math.sin(endAngleRad));
                    Path arrowPath = new Path();
                    arrowPath.moveTo(ax - head, ay - head * 0.18f);
                    arrowPath.lineTo(ax, ay);
                    arrowPath.lineTo(ax - head * 0.18f, ay + head);
                    canvas.drawPath(arrowPath, arcPaint);
                } else {
                    canvas.drawArc(rect, 220f, -285f, false, arcPaint);
                    double endAngleRad = Math.toRadians(220.0);
                    float ax = (float) (cx + r * Math.cos(endAngleRad));
                    float ay = (float) (cy + r * Math.sin(endAngleRad));
                    Path arrowPath = new Path();
                    arrowPath.moveTo(ax + head, ay - head * 0.18f);
                    arrowPath.lineTo(ax, ay);
                    arrowPath.lineTo(ax + head * 0.18f, ay + head);
                    canvas.drawPath(arrowPath, arcPaint);
                }
            }
        };
        iconView.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        container.addView(iconView);

        container.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    v.setBackground(pressedBg);
                    v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(70).start();
                    onHoldStateChanged.onHold(true);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    v.setBackground(normalBg);
                    v.animate().scaleX(1.0f).scaleY(1.0f).setDuration(70).start();
                    onHoldStateChanged.onHold(false);
                    return true;
                default:
                    return false;
            }
        });

        return container;
    }

    private TextView createSmallCamPillButton(String text, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#0F172A"));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(18f));
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(1.4f), Color.parseColor("#CBD5E1"));
        tv.setBackground(bg);
        tv.setPadding(dp(20f), dp(8f), dp(20f), dp(8f));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    // =========================================================================
    // 5. DIALOG BẢNG THÔNG SỐ & CÀI ĐẶT ROBOT TẬP TRUNG (2 CỘT CHUẨN MOCKUP)
    // =========================================================================
    public void showParametersBottomSheet() {
        Dialog dialog = new Dialog(getContext());
        paramsDialog = dialog;
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setDimAmount(0.55f);
        }

        DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = (dm != null && dm.density > 0f) ? dm.density : 2.5f;
        float screenWDp = (dm != null ? dm.widthPixels : 1080) / density;
        boolean stackSingleCol = screenWDp < 640f;

        LinearLayout rootCard = new LinearLayout(getContext());
        rootCard.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setShape(GradientDrawable.RECTANGLE);
        rootBg.setCornerRadius(dpF(stackSingleCol ? 20f : 26f));
        rootBg.setColor(Color.WHITE);
        rootCard.setBackground(rootBg);
        rootCard.setElevation(dpF(10f));
        int cardPad = dp(stackSingleCol ? 14f : 22f);
        rootCard.setPadding(cardPad, dp(stackSingleCol ? 14f : 18f), cardPad, dp(stackSingleCol ? 14f : 18f));

        // Tiêu đề & Nút Phân quyền + Đóng (tự xếp 2 hàng gọn trên màn điện thoại hẹp)
        LinearLayout titleWrap = new LinearLayout(getContext());
        titleWrap.setOrientation(stackSingleCol ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        titleWrap.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        );
        titleLp.bottomMargin = dp(stackSingleCol ? 10f : 14f);
        titleWrap.setLayoutParams(titleLp);

        TextView tvTitle = new TextView(getContext());
        tvTitle.setText("BẢNG THÔNG SỐ & CÀI ĐẶT XE");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, stackSingleCol ? 14f : 15.5f);
        tvTitle.setIncludeFontPadding(false);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(Color.parseColor("#1D5CE5"));
        if (stackSingleCol) {
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            );
            tlp.bottomMargin = dp(8f);
            tvTitle.setLayoutParams(tlp);
        } else {
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        }
        titleWrap.addView(tvTitle);

        LinearLayout headerBtns = new LinearLayout(getContext());
        headerBtns.setOrientation(LinearLayout.HORIZONTAL);
        headerBtns.setGravity(stackSingleCol ? Gravity.END : Gravity.CENTER_VERTICAL);
        headerBtns.setLayoutParams(new LinearLayout.LayoutParams(
                stackSingleCol ? LinearLayout.LayoutParams.MATCH_PARENT : LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        TextView btnPerm = new TextView(getContext());
        btnPerm.setText(getPermissionLabel(udpManager.permissionMode));
        btnPerm.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        btnPerm.setIncludeFontPadding(false);
        btnPerm.setSingleLine(true);
        btnPerm.setTypeface(Typeface.DEFAULT_BOLD);
        btnPerm.setTextColor(Color.WHITE);
        btnPerm.setGravity(Gravity.CENTER);

        GradientDrawable permBg = new GradientDrawable();
        permBg.setShape(GradientDrawable.RECTANGLE);
        permBg.setCornerRadius(dpF(18f));
        permBg.setColor(Color.parseColor("#1D5CE5"));
        btnPerm.setBackground(permBg);
        btnPerm.setPadding(dp(14f), dp(7f), dp(14f), dp(7f));
        btnPerm.setOnClickListener(v -> {
            RobotUdpManager.ControlPermission next = udpManager.cyclePermissionMode();
            btnPerm.setText(getPermissionLabel(next));
        });
        headerBtns.addView(btnPerm);
        headerBtns.addView(createHorizontalSpacer(dp(8f)));

        TextView btnClose = new TextView(getContext());
        btnClose.setText("Đóng");
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        btnClose.setIncludeFontPadding(false);
        btnClose.setSingleLine(true);
        btnClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnClose.setTextColor(Color.parseColor("#0F172A"));
        btnClose.setGravity(Gravity.CENTER);

        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.RECTANGLE);
        closeBg.setCornerRadius(dpF(18f));
        closeBg.setColor(Color.WHITE);
        closeBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        btnClose.setBackground(closeBg);
        btnClose.setPadding(dp(14f), dp(7f), dp(14f), dp(7f));
        btnClose.setOnClickListener(v -> dialog.dismiss());
        headerBtns.addView(btnClose);

        titleWrap.addView(headerBtns);
        rootCard.addView(titleWrap);

        NestedScrollView bodyScroll = new NestedScrollView(getContext());
        bodyScroll.setFillViewport(true);
        bodyScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
        ));

        // Responsive: 1 cột dọc trên điện thoại nhỏ (< 640dp), 2 cột ngang trên màn rộng/tablet
        LinearLayout twoColLayout = new LinearLayout(getContext());
        twoColLayout.setOrientation(stackSingleCol ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        if (!stackSingleCol) {
            twoColLayout.setWeightSum(1f);
        }
        twoColLayout.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        // Cột Trái (hoặc khối trên): Thông số xe thời gian thực
        LinearLayout leftCol = new LinearLayout(getContext());
        leftCol.setOrientation(LinearLayout.VERTICAL);
        leftCol.setLayoutParams(stackSingleCol
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.45f));
        leftCol.addView(createDialogTelemetryCard());
        twoColLayout.addView(leftCol);

        twoColLayout.addView(stackSingleCol ? createVerticalSpacer(dp(10f)) : createHorizontalSpacer(dp(14f)));

        // Cột Phải (hoặc khối dưới): Cài đặt tốc độ bánh + Robot Setpoint
        LinearLayout rightCol = new LinearLayout(getContext());
        rightCol.setOrientation(LinearLayout.VERTICAL);
        rightCol.setLayoutParams(stackSingleCol
                ? new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                : new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.55f));
        rightCol.addView(createDialogWheelVelocityCard());
        rightCol.addView(createVerticalSpacer(dp(10f)));
        rightCol.addView(createDialogRobotSetpointCard());
        twoColLayout.addView(rightCol);

        bodyScroll.addView(twoColLayout);
        rootCard.addView(bodyScroll);

        dialog.setContentView(rootCard);

        if (dialog.getWindow() != null && dm != null) {
            int dlgW = Math.min((int) (dm.widthPixels * 0.94f), dp(820f));
            int dlgMaxH = (int) (dm.heightPixels * 0.86f);
            dialog.getWindow().setLayout(dlgW, stackSingleCol ? dlgMaxH : LinearLayout.LayoutParams.WRAP_CONTENT);
            rootCard.post(() -> {
                if (rootCard.getHeight() > dlgMaxH && dialog.getWindow() != null) {
                    dialog.getWindow().setLayout(dlgW, dlgMaxH);
                }
            });
        }

        dialog.setOnDismissListener(d -> {
            if (dialogEtW1 != null) savedW1 = dialogEtW1.getText().toString();
            if (dialogEtW2 != null) savedW2 = dialogEtW2.getText().toString();
            if (dialogEtW3 != null) savedW3 = dialogEtW3.getText().toString();
            if (dialogEtW4 != null) savedW4 = dialogEtW4.getText().toString();

            if (dialogEtVx != null) savedVx = dialogEtVx.getText().toString();
            if (dialogEtVy != null) savedVy = dialogEtVy.getText().toString();
            if (dialogEtWSet != null) savedWSet = dialogEtWSet.getText().toString();
            if (dialogEtXSet != null) savedXSet = dialogEtXSet.getText().toString();
            if (dialogEtYSet != null) savedYSet = dialogEtYSet.getText().toString();
            if (dialogEtThetaSet != null) savedThetaSet = dialogEtThetaSet.getText().toString();

            dialogTvX = null;
            dialogTvY = null;
            dialogTvTheta = null;
            dialogTvVx = null;
            dialogTvVy = null;
            dialogTvW = null;
            dialogTvW1 = null;
            dialogTvW2 = null;
            dialogTvW3 = null;
            dialogTvW4 = null;

            dialogEtW1 = null;
            dialogEtW2 = null;
            dialogEtW3 = null;
            dialogEtW4 = null;

            dialogEtVx = null;
            dialogEtVy = null;
            dialogEtWSet = null;
            dialogEtXSet = null;
            dialogEtYSet = null;
            dialogEtThetaSet = null;

            paramsDialog = null;
        });

        if (latestTelemetry != null) {
            updateDialogTelemetry(latestTelemetry);
        }

        dialog.show();
    }

    private String getPermissionLabel(RobotUdpManager.ControlPermission m) {
        if (m == null) return "Quyền: Tự động";
        switch (m) {
            case MASTER:
                return "Quyền: Độc quyền";
            case VIEWER:
                return "Quyền: Chỉ xem";
            case AUTO:
            default:
                return "Quyền: Tự động";
        }
    }

    private View createDialogTelemetryCard() {
        LinearLayout card = createCardContainer();
        card.addView(createSectionHeader("THÔNG SỐ XE THỜI GIAN THỰC (MONITOR)"));

        LinearLayout row1 = new LinearLayout(getContext());
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setWeightSum(3f);
        row1.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogTvX = createTelemetryPill(row1, "X (m)", "0.000");
        dialogTvY = createTelemetryPill(row1, "Y (m)", "0.000");
        dialogTvTheta = createTelemetryPill(row1, "θ (độ)", "0.00°");
        card.addView(row1);

        card.addView(createVerticalSpacer(dp(8f)));

        LinearLayout row2 = new LinearLayout(getContext());
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setWeightSum(3f);
        row2.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogTvVx = createTelemetryPill(row2, "Vx (m/s)", "0.000");
        dialogTvVy = createTelemetryPill(row2, "Vy (m/s)", "0.000");
        dialogTvW = createTelemetryPill(row2, "W (rad/s)", "0.000");
        card.addView(row2);

        card.addView(createVerticalSpacer(dp(8f)));

        LinearLayout row3 = new LinearLayout(getContext());
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setWeightSum(2f);
        row3.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogTvW1 = createTelemetryPill(row3, "W_RL", "0.000");
        dialogTvW2 = createTelemetryPill(row3, "W_FL", "0.000");
        card.addView(row3);

        card.addView(createVerticalSpacer(dp(8f)));

        LinearLayout row4 = new LinearLayout(getContext());
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.setWeightSum(2f);
        row4.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogTvW3 = createTelemetryPill(row4, "W_RR", "0.000");
        dialogTvW4 = createTelemetryPill(row4, "W_FR", "0.000");
        card.addView(row4);

        return card;
    }

    private void updateDialogTelemetry(RobotUdpManager.RobotTelemetry t) {
        if (dialogTvX != null) dialogTvX.setText(String.format(Locale.US, "%.3f", t.x));
        if (dialogTvY != null) dialogTvY.setText(String.format(Locale.US, "%.3f", t.y));
        if (dialogTvTheta != null) dialogTvTheta.setText(String.format(Locale.US, "%.2f°", t.thetaDeg));

        if (dialogTvVx != null) dialogTvVx.setText(String.format(Locale.US, "%.3f", t.vx));
        if (dialogTvVy != null) dialogTvVy.setText(String.format(Locale.US, "%.3f", t.vy));
        if (dialogTvW != null) dialogTvW.setText(String.format(Locale.US, "%.3f", t.w));

        if (dialogTvW1 != null) dialogTvW1.setText(String.format(Locale.US, "%.3f", t.w1));
        if (dialogTvW2 != null) dialogTvW2.setText(String.format(Locale.US, "%.3f", t.w2));
        if (dialogTvW3 != null) dialogTvW3.setText(String.format(Locale.US, "%.3f", t.w3));
        if (dialogTvW4 != null) dialogTvW4.setText(String.format(Locale.US, "%.3f", t.w4));
    }

    private View createDialogWheelVelocityCard() {
        LinearLayout card = createCardContainer();
        card.addView(createSectionHeader("CÀI ĐẶT TỐC ĐỘ BÁNH XE (RAD/S)"));

        LinearLayout grid = new LinearLayout(getContext());
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout r1 = new LinearLayout(getContext());
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setWeightSum(2f);
        r1.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogEtW1 = createLabeledInput(r1, "W Rear Left:", savedW1);
        dialogEtW2 = createLabeledInput(r1, "W Front Left:", savedW2);
        grid.addView(r1);

        grid.addView(createVerticalSpacer(dp(6f)));

        LinearLayout r2 = new LinearLayout(getContext());
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setWeightSum(2f);
        r2.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogEtW3 = createLabeledInput(r2, "W Rear Right:", savedW3);
        dialogEtW4 = createLabeledInput(r2, "W Front Right:", savedW4);
        grid.addView(r2);

        card.addView(grid);
        card.addView(createVerticalSpacer(dp(10f)));

        LinearLayout btnRow = new LinearLayout(getContext());
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView btnReset = createOutlineActionButton("Reset", () -> {
            if (!checkDrivingPermission(true)) return;
            savedW1 = "0"; savedW2 = "0"; savedW3 = "0"; savedW4 = "0";
            if (dialogEtW1 != null) dialogEtW1.setText("0");
            if (dialogEtW2 != null) dialogEtW2.setText("0");
            if (dialogEtW3 != null) dialogEtW3.setText("0");
            if (dialogEtW4 != null) dialogEtW4.setText("0");
            udpManager.resetWheelVelocities();
            ButtonSyncManager.sendButtonEvent("RESET_WHEELS", "CLICK");
            Toast.makeText(getContext(), "Đã reset tốc độ bánh về 0", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnReset);

        btnRow.addView(createHorizontalSpacer(dp(8f)));

        TextView btnSet = createSmallActionButton("Set Vận Tốc", Color.parseColor("#1D5CE5"), () -> {
            if (!checkDrivingPermission(true)) return;
            float w1 = 0f, w2 = 0f, w3 = 0f, w4 = 0f;
            try {
                if (dialogEtW1 != null) w1 = Float.parseFloat(dialogEtW1.getText().toString());
                if (dialogEtW2 != null) w2 = Float.parseFloat(dialogEtW2.getText().toString());
                if (dialogEtW3 != null) w3 = Float.parseFloat(dialogEtW3.getText().toString());
                if (dialogEtW4 != null) w4 = Float.parseFloat(dialogEtW4.getText().toString());
            } catch (Exception ignored) {}
            savedW1 = String.valueOf(w1);
            savedW2 = String.valueOf(w2);
            savedW3 = String.valueOf(w3);
            savedW4 = String.valueOf(w4);
            udpManager.setWheelVelocities(w1, w2, w3, w4);
            ButtonSyncManager.sendButtonEvent("SET_WHEELS", "CLICK", w1 + "," + w2 + "," + w3 + "," + w4);
            Toast.makeText(getContext(), "Đã set tốc độ: RL=" + w1 + ", FL=" + w2 + ", RR=" + w3 + ", FR=" + w4, Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnSet);

        card.addView(btnRow);
        return card;
    }

    private View createDialogRobotSetpointCard() {
        LinearLayout card = createCardContainer();
        card.addView(createSectionHeader("CÀI ĐẶT VỊ TRÍ & VẬN TỐC MỤC TIÊU (ROBOT SETPOINT)"));

        LinearLayout setGrid = new LinearLayout(getContext());
        setGrid.setOrientation(LinearLayout.VERTICAL);
        setGrid.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout r1 = new LinearLayout(getContext());
        r1.setOrientation(LinearLayout.HORIZONTAL);
        r1.setWeightSum(3f);
        r1.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogEtVx = createLabeledInput(r1, "Vx (m/s):", savedVx);
        dialogEtVy = createLabeledInput(r1, "Vy (m/s):", savedVy);
        dialogEtWSet = createLabeledInput(r1, "W (rad/s):", savedWSet);
        setGrid.addView(r1);

        setGrid.addView(createVerticalSpacer(dp(6f)));

        LinearLayout r2 = new LinearLayout(getContext());
        r2.setOrientation(LinearLayout.HORIZONTAL);
        r2.setWeightSum(3f);
        r2.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dialogEtXSet = createLabeledInput(r2, "X (m):", savedXSet);
        dialogEtYSet = createLabeledInput(r2, "Y (m):", savedYSet);
        dialogEtThetaSet = createLabeledInput(r2, "θ (độ):", savedThetaSet);
        setGrid.addView(r2);

        card.addView(setGrid);
        card.addView(createVerticalSpacer(dp(10f)));

        LinearLayout btnRow = new LinearLayout(getContext());
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.END);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView btnResetSetpoints = createOutlineActionButton("Reset", () -> {
            if (!checkDrivingPermission(true)) return;
            savedVx = "0"; savedVy = "0"; savedWSet = "0";
            savedXSet = "0"; savedYSet = "0"; savedThetaSet = "0";
            if (dialogEtVx != null) dialogEtVx.setText("0");
            if (dialogEtVy != null) dialogEtVy.setText("0");
            if (dialogEtWSet != null) dialogEtWSet.setText("0");
            if (dialogEtXSet != null) dialogEtXSet.setText("0");
            if (dialogEtYSet != null) dialogEtYSet.setText("0");
            if (dialogEtThetaSet != null) dialogEtThetaSet.setText("0");
            udpManager.resetRobotValues();
            ButtonSyncManager.sendButtonEvent("RESET_ROBOT", "CLICK");
            Toast.makeText(getContext(), "Đã reset thông số về 0", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnResetSetpoints);

        btnRow.addView(createHorizontalSpacer(dp(8f)));

        TextView btnSetRobot = createSmallActionButton("Set Mục Tiêu", Color.parseColor("#1D5CE5"), () -> {
            if (!checkDrivingPermission(true)) return;
            float vx = 0f, vy = 0f, w = 0f, x = 0f, y = 0f, th = 0f;
            try {
                if (dialogEtVx != null) vx = Float.parseFloat(dialogEtVx.getText().toString());
                if (dialogEtVy != null) vy = Float.parseFloat(dialogEtVy.getText().toString());
                if (dialogEtWSet != null) w = Float.parseFloat(dialogEtWSet.getText().toString());
                if (dialogEtXSet != null) x = Float.parseFloat(dialogEtXSet.getText().toString());
                if (dialogEtYSet != null) y = Float.parseFloat(dialogEtYSet.getText().toString());
                if (dialogEtThetaSet != null) th = Float.parseFloat(dialogEtThetaSet.getText().toString());
            } catch (Exception ignored) {}
            savedVx = String.valueOf(vx);
            savedVy = String.valueOf(vy);
            savedWSet = String.valueOf(w);
            savedXSet = String.valueOf(x);
            savedYSet = String.valueOf(y);
            savedThetaSet = String.valueOf(th);
            udpManager.setRobotValues(vx, vy, w, x, y, th);
            ButtonSyncManager.sendButtonEvent("SET_ROBOT", "CLICK", vx + "," + vy + "," + w + "," + x + "," + y + "," + th);
            Toast.makeText(getContext(), "Đã gửi thông số Setpoint:\nVx=" + vx + ", Vy=" + vy + ", W=" + w + ", X=" + x + ", Y=" + y + ", θ=" + th + "°", Toast.LENGTH_SHORT).show();
        });
        btnRow.addView(btnSetRobot);

        card.addView(btnRow);
        return card;
    }

    private boolean checkDrivingPermission(boolean pressed) {
        if (udpManager.permissionMode == RobotUdpManager.ControlPermission.VIEWER) {
            if (pressed) {
                Toast.makeText(
                        getContext(),
                        "Đang ở chế độ CHỈ XEM! Mở [Cài đặt] để đổi quyền điều khiển.",
                        Toast.LENGTH_SHORT
                ).show();
            }
            return false;
        }
        return true;
    }

    private boolean isManualModeActive(boolean notifyIfBlocked) {
        if (autoFollowManager != null && autoFollowManager.getCurrentOperatingMode() == AutoFollowManager.OperatingMode.AUTO) {
            if (notifyIfBlocked) {
                Toast.makeText(
                        getContext(),
                        "Đang ở chế độ TỰ ĐỘNG! Bấm sang [🎮 THỦ CÔNG] để lái bằng tay.",
                        Toast.LENGTH_SHORT
                ).show();
            }
            return false;
        }
        return true;
    }

    public void updatePermissionStatusText(String statusMsg) {
        post(() -> {
            if (tvStatusBadge != null) {
                tvStatusBadge.setText(statusMsg);
                tvStatusBadge.setTextColor(Color.parseColor("#0284C7"));
            }
        });
    }

    public void updateUdpBannerState(boolean connected, String statusText) {
        post(() -> {
            if (tvStatusBadge != null) {
                tvStatusBadge.setText(statusText);
                tvStatusBadge.setTextColor(
                        connected ? Color.parseColor("#15803D") : Color.parseColor("#64748B")
                );
                styleStatusPill(connected);
                // Phản hồi đổi trạng thái kết nối (pulse 240 ms, không chặn lệnh)
                if (!MainActivityUiHelpers.isReducedMotion(getContext())) {
                    MainActivityUiHelpers.pulseView(tvStatusBadge);
                }
            }
        });
    }

    private void setupListeners() {
        udpManager.addOnGimbalTelemetryListener(gimbalTelemetryListener);
        udpManager.addOnBleStatusListener(bleStatusListener);
        udpManager.addOnGimbalAckListener(gimbalAckListener);

        if (!tickerStarted) {
            tickerStarted = true;
            uiTickerHandler.postDelayed(uiLivenessRunnable, 300L);
        }
        refreshGimbalAndBleUi();

        udpManager.setOnTelemetryReceived(t -> {
            latestTelemetry = t;
            if (tvMiniTelemetry != null && tvMiniTelemetry.getVisibility() == View.VISIBLE) {
                tvMiniTelemetry.setText(String.format(
                        Locale.US,
                        "Vx: %.3f m/s  ·  Vy: %.3f m/s  ·  θ: %.2f°",
                        t.vx, t.vy, t.thetaDeg
                ));
            }
            updateTelemetryCards(t);
            if (dialogTvX != null) {
                updateDialogTelemetry(t);
            }
            refreshLinkLivenessAndStaleness();
        });

        dashboardSyncListener = (btnId, action, extra) -> {
            post(() -> {
                if (btnId == null) return;
                switch (btnId) {
                    case "PERMISSION":
                        if ("MASTER".equals(action)) {
                            udpManager.setPermission(
                                    RobotUdpManager.ControlPermission.VIEWER,
                                    "Chỉ xem (Máy khác đang giữ Độc quyền)"
                            );
                            Toast.makeText(getContext(), "Thiết bị khác đã bật Độc quyền lái -> Chuyển sang Chỉ xem", Toast.LENGTH_SHORT).show();
                        } else if ("RELEASE".equals(action)) {
                            if (udpManager.permissionMode == RobotUdpManager.ControlPermission.VIEWER) {
                                udpManager.setPermission(
                                        RobotUdpManager.ControlPermission.AUTO,
                                        "Tự động (Đã mở khóa quyền lái)"
                                    );
                                Toast.makeText(getContext(), "Đã mở khóa quyền điều khiển -> Chế độ Tự động", Toast.LENGTH_SHORT).show();
                            }
                        }
                        break;
                    case "CLAIM_CONTROL":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                            if (tvStatusBadge != null) {
                                if ("DOWN".equals(action)) {
                                    tvStatusBadge.setText("Thiết bị khác đang điều khiển...");
                                    tvStatusBadge.setTextColor(Color.parseColor("#F59E0B"));
                                } else {
                                    tvStatusBadge.setText("Đã kết nối UDP");
                                    tvStatusBadge.setTextColor(Color.parseColor("#15803D"));
                                }
                            }
                        }
                        break;
                    case "UP":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (joystickView != null) {
                            joystickView.setExternalKnob(0f, "DOWN".equals(action) ? 1f : 0f);
                        }
                        break;
                    case "DOWN":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (joystickView != null) {
                            joystickView.setExternalKnob(0f, "DOWN".equals(action) ? -1f : 0f);
                        }
                        break;
                    case "LEFT":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (joystickView != null) {
                            joystickView.setExternalKnob("DOWN".equals(action) ? -1f : 0f, 0f);
                        }
                        break;
                    case "RIGHT":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (joystickView != null) {
                            joystickView.setExternalKnob("DOWN".equals(action) ? 1f : 0f, 0f);
                        }
                        break;
                    case "TURN_LEFT":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (btnTurnL != null) setTurnButtonHeld(btnTurnL, "DOWN".equals(action));
                        break;
                    case "TURN_RIGHT":
                        if (udpManager.permissionMode != RobotUdpManager.ControlPermission.MASTER) {
                            udpManager.yieldControlToRemote();
                        }
                        if (btnTurnR != null) setTurnButtonHeld(btnTurnR, "DOWN".equals(action));
                        break;
                    case "CIRCLE_LINE":
                    case "RETURN_HOME":
                    case "EMERGENCY":
                        udpManager.yieldControlToRemote();
                        break;
                    case "RESET_WHEELS":
                        savedW1 = "0"; savedW2 = "0"; savedW3 = "0"; savedW4 = "0";
                        if (dialogEtW1 != null) dialogEtW1.setText("0");
                        if (dialogEtW2 != null) dialogEtW2.setText("0");
                        if (dialogEtW3 != null) dialogEtW3.setText("0");
                        if (dialogEtW4 != null) dialogEtW4.setText("0");
                        udpManager.yieldControlToRemote();
                        break;
                    case "SET_WHEELS":
                        if (extra != null && !extra.isEmpty()) {
                            String[] nums = extra.split(",");
                            if (nums.length >= 4) {
                                savedW1 = nums[0]; savedW2 = nums[1]; savedW3 = nums[2]; savedW4 = nums[3];
                                if (dialogEtW1 != null) dialogEtW1.setText(nums[0]);
                                if (dialogEtW2 != null) dialogEtW2.setText(nums[1]);
                                if (dialogEtW3 != null) dialogEtW3.setText(nums[2]);
                                if (dialogEtW4 != null) dialogEtW4.setText(nums[3]);
                                udpManager.yieldControlToRemote();
                            }
                        }
                        break;
                    case "RESET_ROBOT":
                        savedVx = "0"; savedVy = "0"; savedWSet = "0";
                        savedXSet = "0"; savedYSet = "0"; savedThetaSet = "0";
                        if (dialogEtVx != null) dialogEtVx.setText("0");
                        if (dialogEtVy != null) dialogEtVy.setText("0");
                        if (dialogEtWSet != null) dialogEtWSet.setText("0");
                        if (dialogEtXSet != null) dialogEtXSet.setText("0");
                        if (dialogEtYSet != null) dialogEtYSet.setText("0");
                        if (dialogEtThetaSet != null) dialogEtThetaSet.setText("0");
                        udpManager.yieldControlToRemote();
                        break;
                    case "SET_ROBOT":
                        if (extra != null && !extra.isEmpty()) {
                            String[] nums = extra.split(",");
                            if (nums.length >= 6) {
                                savedVx = nums[0]; savedVy = nums[1]; savedWSet = nums[2];
                                savedXSet = nums[3]; savedYSet = nums[4]; savedThetaSet = nums[5];
                                if (dialogEtVx != null) dialogEtVx.setText(nums[0]);
                                if (dialogEtVy != null) dialogEtVy.setText(nums[1]);
                                if (dialogEtWSet != null) dialogEtWSet.setText(nums[2]);
                                if (dialogEtXSet != null) dialogEtXSet.setText(nums[3]);
                                if (dialogEtYSet != null) dialogEtYSet.setText(nums[4]);
                                if (dialogEtThetaSet != null) dialogEtThetaSet.setText(nums[5]);
                                udpManager.yieldControlToRemote();
                            }
                        }
                        break;
                    case "GIMBAL_LEFT":
                        if (btnGimbalLeft != null) setGimbalHoldVisual(btnGimbalLeft, "DOWN".equals(action));
                        break;
                    case "GIMBAL_UP":
                        if (btnGimbalUp != null) setGimbalHoldVisual(btnGimbalUp, "DOWN".equals(action));
                        break;
                    case "GIMBAL_DOWN":
                        if (btnGimbalDown != null) setGimbalHoldVisual(btnGimbalDown, "DOWN".equals(action));
                        break;
                    case "GIMBAL_RIGHT":
                        if (btnGimbalRight != null) setGimbalHoldVisual(btnGimbalRight, "DOWN".equals(action));
                        break;
                    case "GIMBAL_RECENTER":
                        if (btnGimbalCenter != null) setGimbalHoldVisual(btnGimbalCenter, "DOWN".equals(action) || "CLICK".equals(action));
                        break;
                    case "GIMBAL_MODE":
                        if (extra != null && !extra.trim().isEmpty()) {
                            GimbalBleManager.FollowMode m = GimbalBleManager.FollowMode.fromLabel(extra);
                            updateGimbalModeUi(m);
                        }
                        break;
                    case "AUTO_MODE": {
                        AutoFollowManager.OperatingMode targetMode = "MANUAL".equals(action)
                                ? AutoFollowManager.OperatingMode.MANUAL
                                : AutoFollowManager.OperatingMode.AUTO;
                        boolean isFromPiOrGamepad = "PI".equalsIgnoreCase(extra) || "GAMEPAD".equalsIgnoreCase(extra);
                        AutoFollowManager.OperatingMode prevMode = (autoFollowManager != null)
                                ? autoFollowManager.getCurrentOperatingMode()
                                : null;
                        if (autoFollowManager != null) {
                            if (isFromPiOrGamepad) {
                                autoFollowManager.syncOperatingModeFromRemote(targetMode, extra);
                            } else {
                                autoFollowManager.setOperatingMode(targetMode);
                            }
                            AutoFollowManager.OperatingMode afterMode = autoFollowManager.getCurrentOperatingMode();
                            // Chỉ cập nhật UI khi trạng thái thực sự đổi (không đá tab bởi heartbeat MANUAL:PI)
                            if (prevMode != afterMode) {
                                updateOperatingModeUi(afterMode);
                            }
                        } else if (prevMode != targetMode) {
                            updateOperatingModeUi(targetMode);
                        }
                        break;
                    }
                    case "AUTO_HOLD":
                        if (autoFollowManager != null) {
                            autoFollowManager.setHoldToRun("DOWN".equals(action));
                        }
                        break;
                }
            });
        };
        ButtonSyncManager.addListener(dashboardSyncListener);

        if (autoFollowManager != null) {
            autoFollowManager.setOnOperatingModeChanged(mode -> post(() -> updateOperatingModeUi(mode)));
            autoFollowManager.setOnAutoSubModeChanged(subMode -> post(() -> updateAutoSubModeUi(subMode)));
            autoFollowManager.setOnAutoStateChanged((state, msg) -> post(() -> updateAutoStateUi(state, msg)));
            autoFollowManager.setOnAutoRunToggled(enabled -> post(() -> updateAutoToggleRunUi(enabled)));
            autoFollowManager.setOnTelemetryUpdated((distanceCm, azimuthDeg, isSafe) -> post(() -> {
                if (tvAutoDistance != null) {
                    tvAutoDistance.setText(String.format(Locale.US, "Cự ly: %.0f cm", distanceCm));
                    if (isSafe) {
                        tvAutoDistance.setTextColor(Color.parseColor("#15803D"));
                    } else if (distanceCm < 50f) {
                        tvAutoDistance.setTextColor(Color.parseColor("#DC2626"));
                    } else {
                        tvAutoDistance.setTextColor(Color.parseColor("#D97706"));
                    }
                }
            }));
            autoFollowManager.setOnOrbitProgress(progressDeg -> post(() -> {
                if (tvAutoStatusBadge != null) {
                    tvAutoStatusBadge.setText(String.format(Locale.US, "Quỹ đạo: %.0f° / 360°", progressDeg));
                    tvAutoStatusBadge.setTextColor(Color.parseColor("#1D4ED8"));
                }
            }));
        }
    }

    private TextView createAutoSubModePill(String label, AutoFollowManager.AutoSubMode subMode, String syncEvent) {
        TextView btn = new TextView(getContext());
        btn.setText(label);
        btn.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f);
        btn.setTypeface(Typeface.DEFAULT_BOLD);
        btn.setGravity(Gravity.CENTER);
        btn.setSingleLine(true);
        btn.setPadding(dp(14f), dp(8f), dp(14f), dp(8f));
        btn.setOnClickListener(v -> {
            if (!checkDrivingPermission(true)) return;
            if (autoFollowManager != null) {
                autoFollowManager.setAutoSubMode(subMode);
                updateAutoToggleRunUi(autoFollowManager.isAutoRunEnabled());
            }
            updateAutoSubModeUi(subMode);
            ButtonSyncManager.sendButtonEvent("AUTO_MODE", syncEvent);
        });
        return btn;
    }

    private void updateAutoToggleRunUi(boolean running) {
        if (btnAutoToggleRun == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(20f));
        if (running) {
            bg.setColor(Color.parseColor("#059669"));
            btnAutoToggleRun.setText(isCompactPhoneUi ? "⏸ AUTO" : "⏸️ ĐANG CHẠY AUTO");
        } else {
            bg.setColor(Color.parseColor("#1D5CE5"));
            btnAutoToggleRun.setText(isCompactPhoneUi ? "▶ AUTO" : "▶️ BẬT CHẠY AUTO");
        }
        btnAutoToggleRun.setBackground(bg);
    }

    public void updateOperatingModeUi(AutoFollowManager.OperatingMode mode) {
        if (tabManual == null || tabAuto == null) return;
        boolean isAuto = (mode == AutoFollowManager.OperatingMode.AUTO);

        GradientDrawable manBg = new GradientDrawable();
        manBg.setShape(GradientDrawable.RECTANGLE);
        manBg.setCornerRadius(dpF(14f));
        manBg.setColor(!isAuto ? Color.parseColor("#1D5CE5") : Color.TRANSPARENT);
        tabManual.setBackground(manBg);
        tabManual.setTextColor(!isAuto ? Color.WHITE : Color.parseColor("#0F172A"));

        GradientDrawable autoBg = new GradientDrawable();
        autoBg.setShape(GradientDrawable.RECTANGLE);
        autoBg.setCornerRadius(dpF(14f));
        autoBg.setColor(isAuto ? Color.parseColor("#059669") : Color.TRANSPARENT);
        tabAuto.setBackground(autoBg);
        tabAuto.setTextColor(isAuto ? Color.WHITE : Color.parseColor("#0F172A"));

        if (tvLiveModeBanner != null) {
            GradientDrawable liveBg = new GradientDrawable();
            liveBg.setShape(GradientDrawable.RECTANGLE);
            liveBg.setCornerRadius(dpF(18f));
            if (isAuto) {
                liveBg.setColor(Color.parseColor("#059669"));
                liveBg.setStroke(dp(1.5f), Color.parseColor("#A7F3D0"));
            } else {
                liveBg.setColor(Color.parseColor("#1D5CE5"));
                liveBg.setStroke(dp(1.5f), Color.parseColor("#BFDBFE"));
            }
            tvLiveModeBanner.setBackground(liveBg);
            refreshLiveModeBannerText(isAuto);
        }

        if (isAuto && autoFollowManager != null) {
            updateAutoToggleRunUi(autoFollowManager.isAutoRunEnabled());
            updateAutoSubModeUi(autoFollowManager.getCurrentSubMode());
        }

        // Khóa hiển thị Joystick & Nút xoay khi ở chế độ AUTO (chỉ cho phép khi ở MANUAL)
        if (joystickView != null) {
            joystickView.setAlpha(isAuto ? 0.30f : 1.0f);
            joystickView.setEnabled(!isAuto);
        }
        if (turnRowRef != null) {
            turnRowRef.setAlpha(isAuto ? 0.30f : 1.0f);
        }

        // === Animated content switch (fade+slide 180-220ms, E-STOP safe) ===
        if (!isAuto) {
            MainActivityUiHelpers.animateTabSwitch(layoutAutoContent, layoutManualContent, false);
        } else {
            MainActivityUiHelpers.animateTabSwitch(layoutManualContent, layoutAutoContent, true);
        }
    }

    public void updateAutoSubModeUi(AutoFollowManager.AutoSubMode subMode) {
        styleSubModePill(btnAutoSubFollow, subMode == AutoFollowManager.AutoSubMode.FOLLOW_50CM);
        styleSubModePill(btnAutoSubOrbit, subMode == AutoFollowManager.AutoSubMode.ORBIT_360);
        styleSubModePill(btnAutoSubCircle, subMode == AutoFollowManager.AutoSubMode.CIRCLE_PATH);
        styleSubModePill(btnAutoSubHome, subMode == AutoFollowManager.AutoSubMode.RETURN_HOME);
    }

    private void styleSubModePill(TextView pill, boolean active) {
        if (pill == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(16f));
        if (active) {
            bg.setColor(Color.parseColor("#1D5CE5"));
            bg.setStroke(dp(1.2f), Color.parseColor("#1D4ED8"));
            pill.setTextColor(Color.WHITE);
        } else {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(1.2f), Color.parseColor("#94A3B8"));
            pill.setTextColor(Color.parseColor("#0F172A"));
        }
        pill.setBackground(bg);
    }

    public void updateAutoStateUi(AutoFollowManager.AutoState state, String msg) {
        if (tvAutoStatusBadge == null) return;
        tvAutoStatusBadge.setText(msg);

        int bgCol, textCol;
        if (state == AutoFollowManager.AutoState.TRACKING || state == AutoFollowManager.AutoState.ORBITING) {
            bgCol = Color.parseColor("#DCFCE7");
            textCol = Color.parseColor("#15803D");
        } else if (state == AutoFollowManager.AutoState.LOCKED) {
            bgCol = Color.parseColor("#DBEAFE");
            textCol = Color.parseColor("#1D4ED8");
        } else if (state == AutoFollowManager.AutoState.SAFETY_STOP) {
            bgCol = Color.parseColor("#FEE2E2");
            textCol = Color.parseColor("#DC2626");
        } else if (state == AutoFollowManager.AutoState.LOST) {
            bgCol = Color.parseColor("#FEF3C7");
            textCol = Color.parseColor("#D97706");
        } else {
            bgCol = Color.parseColor("#F1F5F9");
            textCol = Color.parseColor("#475569");
        }

        GradientDrawable stBg = new GradientDrawable();
        stBg.setShape(GradientDrawable.RECTANGLE);
        stBg.setCornerRadius(dpF(12f));
        stBg.setColor(bgCol);
        tvAutoStatusBadge.setBackground(stBg);
        tvAutoStatusBadge.setTextColor(textCol);
    }

    private void updateGimbalModeUi(GimbalBleManager.FollowMode mode) {
        controllerGimbalMode = mode;
    }

    private void setTurnButtonHeld(View button, boolean isHeld) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(20f));
        bg.setColor(isHeld ? Color.parseColor("#1342A8") : Color.parseColor("#1D5CE5"));
        button.setBackground(bg);
        button.setScaleX(isHeld ? 0.94f : 1.0f);
        button.setScaleY(isHeld ? 0.94f : 1.0f);
    }

    private LinearLayout createCardContainer() {
        LinearLayout card = new LinearLayout(getContext());
        card.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(16f));
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        card.setBackground(bg);
        card.setPadding(dp(14f), dp(12f), dp(14f), dp(12f));
        card.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        return card;
    }

    private TextView createSectionHeader(String title) {
        TextView tv = new TextView(getContext());
        tv.setText(title);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#1D5CE5"));
        tv.setLetterSpacing(0.03f);
        tv.setPadding(0, 0, 0, dp(8f));
        return tv;
    }

    private EditText createStyledEditText(String defaultText) {
        EditText et = new EditText(getContext());
        et.setText(defaultText);
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        et.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        et.setTextColor(Color.parseColor("#0F172A"));
        et.setHintTextColor(Color.parseColor("#94A3B8"));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(10f));
        bg.setColor(Color.parseColor("#EEF3FB"));
        bg.setStroke(dp(1f), Color.parseColor("#CBD5E1"));
        et.setBackground(bg);
        et.setPadding(dp(10f), dp(4f), dp(10f), dp(4f));
        et.setGravity(Gravity.CENTER_VERTICAL);
        return et;
    }

    private TextView createTelemetryPill(LinearLayout parent, String label, String value) {
        LinearLayout pill = new LinearLayout(getContext());
        pill.setOrientation(LinearLayout.VERTICAL);
        pill.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(12f));
        bg.setColor(Color.parseColor("#EEF3FB"));
        pill.setBackground(bg);
        pill.setPadding(dp(4f), dp(8f), dp(4f), dp(8f));

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3f), 0, dp(3f), 0);
        pill.setLayoutParams(lp);

        TextView tvLbl = new TextView(getContext());
        tvLbl.setText(label);
        tvLbl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        tvLbl.setTypeface(Typeface.DEFAULT_BOLD);
        tvLbl.setTextColor(Color.parseColor("#475569"));
        tvLbl.setGravity(Gravity.CENTER);
        pill.addView(tvLbl);

        TextView tvVal = new TextView(getContext());
        tvVal.setText(value);
        tvVal.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f);
        tvVal.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        tvVal.setTextColor(Color.parseColor("#1D5CE5"));
        tvVal.setGravity(Gravity.CENTER);
        tvVal.setPadding(0, dp(2f), 0, 0);
        pill.addView(tvVal);

        parent.addView(pill);
        return tvVal;
    }

    private EditText createLabeledInput(LinearLayout parent, String label, String defaultVal) {
        LinearLayout container = new LinearLayout(getContext());
        container.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(3f), 0, dp(3f), 0);
        container.setLayoutParams(lp);

        TextView lbl = new TextView(getContext());
        lbl.setText(label);
        lbl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        lbl.setTypeface(Typeface.DEFAULT_BOLD);
        lbl.setTextColor(Color.parseColor("#475569"));
        lbl.setPadding(0, 0, 0, dp(3f));
        container.addView(lbl);

        EditText et = createStyledEditText(defaultVal);
        et.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        et.setLayoutParams(new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(34f)));
        container.addView(et);

        parent.addView(container);
        return et;
    }

    private TextView createOutlineActionButton(String text, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#0F172A"));
        tv.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(16f));
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        tv.setBackground(bg);
        tv.setPadding(dp(16f), dp(6f), dp(16f), dp(6f));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView createSmallActionButton(String text, int color, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.WHITE);
        tv.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(16f));
        bg.setColor(color);
        tv.setBackground(bg);
        tv.setPadding(dp(16f), dp(6f), dp(16f), dp(6f));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private View createHorizontalSpacer(int w) {
        View v = new View(getContext());
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }

    private View createVerticalSpacer(int h) {
        View v = new View(getContext());
        v.setLayoutParams(new LinearLayout.LayoutParams(1, h));
        return v;
    }

    // =========================================================================
    // 6. CỤM GIMBAL UDP 0x20/0x21 & DANH SÁCH THIẾT BỊ BLE 0x22 + LIVENESS 1.8S
    // =========================================================================

    @SuppressLint("ClickableViewAccessibility")
    private TextView createGimbalMiniHoldButton(String label, HoldListener onHold) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Color.parseColor("#1D5CE5"));

        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setShape(GradientDrawable.OVAL);
        normalBg.setColor(Color.WHITE);
        normalBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));

        GradientDrawable heldBg = new GradientDrawable();
        heldBg.setShape(GradientDrawable.OVAL);
        heldBg.setColor(Color.parseColor("#1D5CE5"));
        heldBg.setStroke(dp(1.2f), Color.parseColor("#1D5CE5"));

        tv.setBackground(normalBg);
        int size = dp(30f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = dp(2f);
        lp.rightMargin = dp(2f);
        tv.setLayoutParams(lp);

        tv.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    tv.setBackground(heldBg);
                    tv.setTextColor(Color.WHITE);
                    onHold.onHold(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    tv.setBackground(normalBg);
                    tv.setTextColor(Color.parseColor("#1D5CE5"));
                    onHold.onHold(false);
                    return true;
                default:
                    return false;
            }
        });
        return tv;
    }

    private TextView createGimbalMiniClickButton(String label, String textHex, String bgHex, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(label);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setTextColor(Color.parseColor(textHex));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        bg.setColor(Color.parseColor(bgHex));
        bg.setStroke(dp(1.2f), Color.parseColor(textHex));
        tv.setBackground(bg);

        int size = dp(30f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(size, size);
        lp.leftMargin = dp(2f);
        lp.rightMargin = dp(2f);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView createStatusChip(String text) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.8f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setPadding(dp(7f), dp(5f), dp(7f), dp(5f));
        styleStatusChip(tv, "#F1F5F9", "#CBD5E1", "#475569");
        return tv;
    }

    private void styleStatusChip(TextView tv, String bgHex, String borderHex, String textHex) {
        if (tv == null) return;
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(10f));
        bg.setColor(Color.parseColor(bgHex));
        bg.setStroke(dp(1f), Color.parseColor(borderHex));
        tv.setBackground(bg);
        tv.setTextColor(Color.parseColor(textHex));
    }

    @SuppressLint("ClickableViewAccessibility")
    private TextView createGimbalActionHoldPill(String text, HoldListener onHold) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setTextColor(Color.parseColor("#1D5CE5"));
        tv.setPadding(dp(6f), dp(8f), dp(6f), dp(8f));

        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setShape(GradientDrawable.RECTANGLE);
        normalBg.setCornerRadius(dpF(10f));
        normalBg.setColor(Color.parseColor("#EFF6FF"));
        normalBg.setStroke(dp(1f), Color.parseColor("#BFDBFE"));

        GradientDrawable heldBg = new GradientDrawable();
        heldBg.setShape(GradientDrawable.RECTANGLE);
        heldBg.setCornerRadius(dpF(10f));
        heldBg.setColor(Color.parseColor("#1D5CE5"));
        heldBg.setStroke(dp(1f), Color.parseColor("#1E40AF"));

        tv.setBackground(normalBg);
        tv.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (v.getParent() != null) v.getParent().requestDisallowInterceptTouchEvent(true);
                    tv.setBackground(heldBg);
                    tv.setTextColor(Color.WHITE);
                    onHold.onHold(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    tv.setBackground(normalBg);
                    tv.setTextColor(Color.parseColor("#1D5CE5"));
                    onHold.onHold(false);
                    return true;
                default:
                    return false;
            }
        });
        return tv;
    }

    private TextView createGimbalCommandPill(String text, String bgHex, String textHex, String borderHex, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.2f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tv.setTextColor(Color.parseColor(textHex));
        tv.setPadding(dp(6f), dp(7f), dp(6f), dp(7f));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dpF(10f));
        bg.setColor(Color.parseColor(bgHex));
        bg.setStroke(dp(1f), Color.parseColor(borderHex));
        tv.setBackground(bg);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private LinearLayout buildGimbalControlsBlock(boolean isMonitorPanel) {
        LinearLayout wrap = new LinearLayout(getContext());
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 1. Thanh tốc độ SPEED_PCT (0 = mặc định 75%, hoặc 10..100%)
        LinearLayout speedRow = new LinearLayout(getContext());
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        speedRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srLp.bottomMargin = dp(5f);
        speedRow.setLayoutParams(srLp);

        int curSpd = udpManager.getGimbalSpeedPct();
        TextView lblSpd = new TextView(getContext());
        lblSpd.setText(curSpd == 0 ? "Tốc độ: Mặc định (75%)" : ("Tốc độ: " + curSpd + "%"));
        lblSpd.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        lblSpd.setTypeface(Typeface.DEFAULT_BOLD);
        lblSpd.setTextColor(Color.parseColor("#334155"));
        if (isMonitorPanel) tvMonSpeedPctLabel = lblSpd;
        else dlgSpeedLabel = lblSpd;
        speedRow.addView(lblSpd);

        SeekBar sb = new SeekBar(getContext());
        // Progress 0 -> speedPct=0 (mặc định 75%); Progress 1..91 -> speedPct=10..100
        sb.setMax(91);
        sb.setProgress(curSpd == 0 ? 0 : Math.max(1, Math.min(91, curSpd - 9)));
        LinearLayout.LayoutParams sbLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        sbLp.leftMargin = dp(6f);
        sb.setLayoutParams(sbLp);
        sb.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                if (!fromUser) return;
                int pct = (progress == 0) ? 0 : (progress + 9);
                udpManager.setGimbalSpeedPct(pct);
                String txt = (pct == 0) ? "Tốc độ: Mặc định (75%)" : ("Tốc độ: " + pct + "%");
                if (tvMonSpeedPctLabel != null) tvMonSpeedPctLabel.setText(txt);
                if (dlgSpeedLabel != null) dlgSpeedLabel.setText(txt);
                if (!isMonitorPanel && sbMonGimbalSpeed != null) sbMonGimbalSpeed.setProgress(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });
        if (isMonitorPanel) sbMonGimbalSpeed = sb;
        speedRow.addView(sb);
        wrap.addView(speedRow);

        // 2. Hàng nút giữ Pan / Tilt / Roll (gửi MOVE_VEL 0x01 ở ~15 Hz, nhả gửi STOP 0x00)
        LinearLayout rowAxis1 = newCardRow();
        rowAxis1.addView(createGimbalActionHoldPill("◀ Pan-", p -> { if (p) udpManager.setGimbalVelocity(-1f, 0f, 0f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis1.addView(createHorizontalSpacer(dp(4f)));
        rowAxis1.addView(createGimbalActionHoldPill("▲ Tilt+", p -> { if (p) udpManager.setGimbalVelocity(0f, 1f, 0f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis1.addView(createHorizontalSpacer(dp(4f)));
        rowAxis1.addView(createGimbalActionHoldPill("▼ Tilt-", p -> { if (p) udpManager.setGimbalVelocity(0f, -1f, 0f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis1.addView(createHorizontalSpacer(dp(4f)));
        rowAxis1.addView(createGimbalActionHoldPill("Pan+ ▶", p -> { if (p) udpManager.setGimbalVelocity(1f, 0f, 0f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(rowAxis1);

        LinearLayout rowAxis2 = newCardRow();
        rowAxis2.addView(createGimbalActionHoldPill("↶ Roll-", p -> { if (p) udpManager.setGimbalVelocity(0f, 0f, -1f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis2.addView(createHorizontalSpacer(dp(4f)));
        rowAxis2.addView(createGimbalActionHoldPill("↷ Roll+", p -> { if (p) udpManager.setGimbalVelocity(0f, 0f, 1f); else udpManager.stopGimbalMotion(); }),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis2.addView(createHorizontalSpacer(dp(4f)));
        rowAxis2.addView(createGimbalCommandPill("■ STOP", "#FEE2E2", "#DC2626", "#FCA5A5", udpManager::stopGimbalMotion),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowAxis2.addView(createHorizontalSpacer(dp(4f)));
        rowAxis2.addView(createGimbalCommandPill("◎ Recenter", "#DBEAFE", "#1D4ED8", "#93C5FD", udpManager::gimbalRecenter),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(rowAxis2);

        // 3. Hàng lệnh Sleep / Wake / Toggle Motor
        LinearLayout rowPower = newCardRow();
        rowPower.addView(createGimbalCommandPill("🌙 Sleep", "#F1F5F9", "#334155", "#CBD5E1", udpManager::gimbalSleep),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowPower.addView(createHorizontalSpacer(dp(4f)));
        rowPower.addView(createGimbalCommandPill("☀ Wake", "#DCFCE7", "#15803D", "#86EFAC", udpManager::gimbalWake),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowPower.addView(createHorizontalSpacer(dp(4f)));
        rowPower.addView(createGimbalCommandPill("⚡ Toggle", "#FEF3C7", "#B45309", "#FCD34D", udpManager::gimbalToggleMotor),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(rowPower);

        // 4. Hàng lệnh Calibrate mốc 0 / Xóa mốc 0 / Làm mới telemetry
        LinearLayout rowCal = newCardRow();
        rowCal.addView(createGimbalCommandPill("🎯 Calib 0", "#EEF2FF", "#4338CA", "#C7D2FE", udpManager::gimbalCalibrateZero),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowCal.addView(createHorizontalSpacer(dp(4f)));
        rowCal.addView(createGimbalCommandPill("✕ Xóa mốc 0", "#FFF1F2", "#BE123C", "#FECDD3", udpManager::gimbalClearCalibrateZero),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        rowCal.addView(createHorizontalSpacer(dp(4f)));
        rowCal.addView(createGimbalCommandPill("↻ Làm mới", "#F0FDF4", "#166534", "#BBF7D0", udpManager::gimbalRefreshTelemetry),
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        wrap.addView(rowCal);

        return wrap;
    }

    public void showGimbalBleDetailDialog() {
        if (gimbalBleDetailDialog != null && gimbalBleDetailDialog.isShowing()) {
            refreshGimbalAndBleUi();
            return;
        }
        Dialog dialog = new Dialog(getContext());
        gimbalBleDetailDialog = dialog;
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setDimAmount(0.55f);
        }

        LinearLayout rootCard = new LinearLayout(getContext());
        rootCard.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setShape(GradientDrawable.RECTANGLE);
        rootBg.setCornerRadius(dpF(22f));
        rootBg.setColor(Color.WHITE);
        rootCard.setBackground(rootBg);
        rootCard.setPadding(dp(16f), dp(14f), dp(16f), dp(14f));

        LinearLayout head = new LinearLayout(getContext());
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.bottomMargin = dp(8f);
        head.setLayoutParams(hLp);

        TextView tvTitle = new TextView(getContext());
        tvTitle.setText("GIMBAL DJI RS 3 MINI & THIẾT BỊ BLE (UDP 5001)");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(Color.parseColor("#1D5CE5"));
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvTitle);

        TextView btnClose = createOutlineActionButton("Đóng", dialog::dismiss);
        head.addView(btnClose);
        rootCard.addView(head);

        NestedScrollView scroll = new NestedScrollView(getContext());
        scroll.setFillViewport(true);
        LinearLayout body = new LinearLayout(getContext());
        body.setOrientation(LinearLayout.VERTICAL);

        // Chips trạng thái UDP / BT Pi / E-Stop
        LinearLayout chips = newCardRow();
        dlgUdpChip = createStatusChip("● UDP: --");
        dlgPiBtChip = createStatusChip("BT Pi: --");
        dlgEStopChip = createStatusChip("E-STOP: --");
        chips.addView(dlgUdpChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chips.addView(createHorizontalSpacer(dp(4f)));
        chips.addView(dlgPiBtChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        chips.addView(createHorizontalSpacer(dp(4f)));
        chips.addView(dlgEStopChip, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        body.addView(chips);

        body.addView(createSectionHeader("DANH SÁCH THIẾT BỊ BLE TRÊN PI (FRAME 0x22)"));
        dlgBleListContainer = new LinearLayout(getContext());
        dlgBleListContainer.setOrientation(LinearLayout.VERTICAL);
        dlgBleListContainer.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        body.addView(dlgBleListContainer);

        body.addView(createVerticalSpacer(dp(8f)));
        body.addView(createSectionHeader("ĐIỀU KHIỂN & TELEMETRY GIMBAL (FRAME 0x20 / 0x21)"));

        dlgGimbalAngles = new TextView(getContext());
        dlgGimbalAngles.setText("Pan: --  |  Tilt: --  |  Roll: --");
        dlgGimbalAngles.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        dlgGimbalAngles.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        dlgGimbalAngles.setTextColor(Color.parseColor("#0F172A"));
        body.addView(dlgGimbalAngles);

        dlgGimbalMeta = new TextView(getContext());
        dlgGimbalMeta.setText("Pin: --  |  Trạng thái: --  |  Chuyển động: --  |  Calib: --");
        dlgGimbalMeta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        dlgGimbalMeta.setTextColor(Color.parseColor("#475569"));
        dlgGimbalMeta.setPadding(0, dp(2f), 0, dp(2f));
        body.addView(dlgGimbalMeta);

        dlgGimbalAck = new TextView(getContext());
        dlgGimbalAck.setText(lastAckText);
        dlgGimbalAck.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        dlgGimbalAck.setTypeface(Typeface.MONOSPACE);
        dlgGimbalAck.setTextColor(Color.parseColor("#0369A1"));
        dlgGimbalAck.setPadding(0, 0, 0, dp(6f));
        body.addView(dlgGimbalAck);

        body.addView(buildGimbalControlsBlock(false));

        scroll.addView(body);
        rootCard.addView(scroll);
        dialog.setContentView(rootCard);

        DisplayMetrics dm = getResources().getDisplayMetrics();
        if (dialog.getWindow() != null && dm != null) {
            int dlgW = Math.min((int) (dm.widthPixels * 0.94f), dp(680f));
            int dlgMaxH = (int) (dm.heightPixels * 0.88f);
            dialog.getWindow().setLayout(dlgW, LinearLayout.LayoutParams.WRAP_CONTENT);
            rootCard.post(() -> {
                if (rootCard.getHeight() > dlgMaxH && dialog.getWindow() != null) {
                    dialog.getWindow().setLayout(dlgW, dlgMaxH);
                }
            });
        }

        dialog.setOnDismissListener(d -> {
            if (udpManager != null && udpManager.isGimbalVelocityActive()) {
                udpManager.stopGimbalMotion();
            }
            dlgUdpChip = null;
            dlgPiBtChip = null;
            dlgEStopChip = null;
            dlgBleListContainer = null;
            dlgGimbalAngles = null;
            dlgGimbalMeta = null;
            dlgGimbalAck = null;
            dlgSpeedLabel = null;
            gimbalBleDetailDialog = null;
        });

        refreshGimbalAndBleUi();
        dialog.show();
    }

    private void refreshLinkLivenessAndStaleness() {
        long now = System.currentTimeMillis();
        boolean udpAlive = udpManager != null && udpManager.isUdpLinkAlive(now);
        if (lastUdpAliveVisual == null || udpAlive != lastUdpAliveVisual) {
            lastUdpAliveVisual = udpAlive;
            if (tvStatusBadge != null) {
                if (udpAlive) {
                    tvStatusBadge.setText("● UDP 5001: Online (" + udpManager.getTargetIp() + ":" + udpManager.getTargetPort() + ")");
                    tvStatusBadge.setTextColor(Color.parseColor("#15803D"));
                    styleStatusPill(true);
                } else {
                    tvStatusBadge.setText("● UDP 5001: Mất tín hiệu (>1.8s)");
                    tvStatusBadge.setTextColor(Color.parseColor("#DC2626"));
                    GradientDrawable redBg = new GradientDrawable();
                    redBg.setShape(GradientDrawable.RECTANGLE);
                    redBg.setCornerRadius(dpF(14f));
                    redBg.setColor(Color.parseColor("#FEE2E2"));
                    redBg.setStroke(dp(1f), Color.parseColor("#FCA5A5"));
                    tvStatusBadge.setBackground(redBg);
                    tvStatusBadge.setPadding(dp(12f), dp(4f), dp(12f), dp(4f));
                }
            }
        }
        refreshGimbalAndBleUi();
    }

    private void refreshGimbalAndBleUi() {
        if (udpManager == null) return;
        long now = System.currentTimeMillis();
        boolean udpAlive = udpManager.isUdpLinkAlive(now);
        RobotUdpManager.BleStatus ble = udpManager.getLatestBleStatus();
        RobotUdpManager.GimbalTelemetry gim = udpManager.getLatestGimbalTelemetry();

        boolean bleFresh = (ble != null) && ((now - ble.receivedAtMs) <= 3500L);
        boolean gimFresh = (gim != null) && ((now - gim.receivedAtMs) <= 5000L);

        // 1. UDP chip (xanh / đỏ theo timeout 1.8s từ 86B hoặc 0x22 hợp lệ)
        String udpTxt = udpAlive ? "● UDP: Online" : "● UDP: Mất tín hiệu";
        String udpBg = udpAlive ? "#DCFCE7" : "#FEE2E2";
        String udpBd = udpAlive ? "#86EFAC" : "#FCA5A5";
        String udpFg = udpAlive ? "#15803D" : "#DC2626";
        for (TextView tv : new TextView[]{tvMonUdpChip, dlgUdpChip}) {
            if (tv != null) {
                tv.setText(udpTxt);
                styleStatusChip(tv, udpBg, udpBd, udpFg);
            }
        }

        // 2. Pi Bluetooth chip (hci0_up & scanning, hoặc đã cũ / chưa xác định)
        String btTxt, btBg, btBd, btFg;
        if (ble == null) {
            btTxt = "BT Pi: Chưa xác định";
            btBg = "#F1F5F9"; btBd = "#CBD5E1"; btFg = "#475569";
        } else if (!bleFresh) {
            btTxt = "BT Pi: Dữ liệu cũ";
            btBg = "#FEF3C7"; btBd = "#FCD34D"; btFg = "#B45309";
        } else if (!ble.hci0Up) {
            btTxt = "BT Pi: hci0 TẮT";
            btBg = "#FEE2E2"; btBd = "#FCA5A5"; btFg = "#DC2626";
        } else if (ble.scanning) {
            btTxt = "BT Pi: ON • Đang quét";
            btBg = "#DBEAFE"; btBd = "#93C5FD"; btFg = "#1D4ED8";
        } else {
            btTxt = "BT Pi: ON • Sẵn sàng";
            btBg = "#DCFCE7"; btBd = "#86EFAC"; btFg = "#15803D";
        }
        for (TextView tv : new TextView[]{tvMonPiBtChip, dlgPiBtChip}) {
            if (tv != null) {
                tv.setText(btTxt);
                styleStatusChip(tv, btBg, btBd, btFg);
            }
        }

        // 3. E-Stop đỏ theo 0x22 ADAPTER_FLAGS bit 2
        boolean eStopActive = (ble != null && bleFresh && ble.emergencyStop);
        if (tvEStopAlertBanner != null) {
            tvEStopAlertBanner.setVisibility(eStopActive ? View.VISIBLE : View.GONE);
            if (eStopActive) tvEStopAlertBanner.bringToFront();
        }
        String esTxt = eStopActive ? "⚠ E-STOP: ĐANG KÍCH HOẠT" : (bleFresh ? "E-STOP: Bình thường" : "E-STOP: Chưa rõ");
        String esBg = eStopActive ? "#DC2626" : (bleFresh ? "#F1F5F9" : "#FEF3C7");
        String esBd = eStopActive ? "#991B1B" : (bleFresh ? "#CBD5E1" : "#FCD34D");
        String esFg = eStopActive ? "#FFFFFF" : (bleFresh ? "#334155" : "#B45309");
        for (TextView tv : new TextView[]{tvMonEStopChip, dlgEStopChip}) {
            if (tv != null) {
                tv.setText(esTxt);
                styleStatusChip(tv, esBg, esBd, esFg);
            }
        }

        // 4. Danh sách BLE động theo DEVICE_COUNT
        renderBleDeviceRows(monBleDevicesContainer, ble, bleFresh);
        renderBleDeviceRows(dlgBleListContainer, ble, bleFresh);

        // 5. Gimbal Telemetry (0x21): hiện "--" khi telemetry_valid=0, quá hạn, hoặc gimbal mất kết nối
        RobotUdpManager.BleDeviceInfo djiDev = (ble != null && bleFresh) ? ble.findDevice(RobotUdpManager.BLE_DEV_DJI_RS3_MINI) : null;
        boolean gimbalBleConnected = (djiDev != null && djiDev.state == RobotUdpManager.BLE_STATE_CONNECTED);
        boolean anglesValid = (gim != null && gimFresh && gim.telemetryValid && (djiDev == null || gimbalBleConnected));

        String panStr = anglesValid ? String.format(Locale.US, "%+.1f°", gim.panDeg) : "--";
        String tiltStr = anglesValid ? String.format(Locale.US, "%+.1f°", gim.tiltDeg) : "--";
        String rollStr = anglesValid ? String.format(Locale.US, "%+.1f°", gim.rollDeg) : "--";
        String batStr = (gim != null && gimFresh && gim.batteryPct != 255) ? (gim.batteryPct + "%")
                : ((djiDev != null && djiDev.batteryPct != 255) ? (djiDev.batteryPct + "%") : "--");
        String powerStr = (gim != null && gimFresh) ? (gim.motorAwake ? "AWAKE" : "ASLEEP") : "--";
        String movingStr = (gim != null && gimFresh) ? (gim.moving ? "Đang xoay" : "Đứng yên") : "--";
        String calStr = (gim != null && gimFresh) ? (gim.refZeroSet ? "Calibrated" : "Chưa calib") : "--";

        String anglesLine = "Pan: " + panStr + "  |  Tilt: " + tiltStr + "  |  Roll: " + rollStr;
        String metaLine = "Pin: " + batStr + "  |  " + powerStr + "  |  " + movingStr + "  |  " + calStr;
        for (TextView tv : new TextView[]{tvMonGimbalAngles, dlgGimbalAngles}) {
            if (tv != null) tv.setText(anglesLine);
        }
        for (TextView tv : new TextView[]{tvMonGimbalMeta, dlgGimbalMeta}) {
            if (tv != null) tv.setText(metaLine);
        }
        for (TextView tv : new TextView[]{tvMonGimbalAck, dlgGimbalAck}) {
            if (tv != null) {
                tv.setText(lastAckText);
                tv.setTextColor(lastAckOk ? Color.parseColor("#15803D") : Color.parseColor("#DC2626"));
            }
        }
        if (tvGimbalMiniAngles != null) {
            String bleTag = (ble == null) ? "BLE:--" : (!bleFresh ? "BLE:CŨ" : ("BLE:" + ble.devices.size()));
            tvGimbalMiniAngles.setText("P:" + panStr + " T:" + tiltStr + " R:" + rollStr + " | " + powerStr + " | " + bleTag);
        }
    }

    private void renderBleDeviceRows(LinearLayout container, RobotUdpManager.BleStatus ble, boolean bleFresh) {
        if (container == null) return;
        container.removeAllViews();

        if (ble == null) {
            TextView empty = new TextView(getContext());
            empty.setText("Chưa nhận frame 0x22 (trạng thái BLE chưa xác định)");
            empty.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
            empty.setTextColor(Color.parseColor("#64748B"));
            empty.setPadding(dp(4f), dp(3f), dp(4f), dp(3f));
            container.addView(empty);
            return;
        }
        if (!bleFresh) {
            TextView stale = new TextView(getContext());
            stale.setText("⚠ Dữ liệu BLE đã cũ (>3.5s) — đang chờ gói 0x22 mới từ Pi");
            stale.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.8f);
            stale.setTypeface(Typeface.DEFAULT_BOLD);
            stale.setTextColor(Color.parseColor("#B45309"));
            stale.setPadding(dp(4f), dp(2f), dp(4f), dp(4f));
            container.addView(stale);
        }
        if (ble.devices.isEmpty()) {
            TextView none = new TextView(getContext());
            none.setText("DEVICE_COUNT = 0 (Pi chưa báo thiết bị BLE nào)");
            none.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
            none.setTextColor(Color.parseColor("#64748B"));
            none.setPadding(dp(4f), dp(2f), dp(4f), dp(2f));
            container.addView(none);
            return;
        }

        for (RobotUdpManager.BleDeviceInfo dev : ble.devices) {
            LinearLayout row = new LinearLayout(getContext());
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable rowBg = new GradientDrawable();
            rowBg.setShape(GradientDrawable.RECTANGLE);
            rowBg.setCornerRadius(dpF(10f));
            rowBg.setColor(bleFresh ? Color.parseColor("#F8FAFC") : Color.parseColor("#FEFCE8"));
            rowBg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
            row.setBackground(rowBg);
            row.setPadding(dp(8f), dp(5f), dp(8f), dp(5f));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(4f);
            row.setLayoutParams(rlp);

            // Dot + Name + state
            String stateBg, stateBd, stateFg, stateTxt;
            switch (dev.state) {
                case RobotUdpManager.BLE_STATE_CONNECTED:
                    stateBg = "#DCFCE7"; stateBd = "#86EFAC"; stateFg = "#15803D"; stateTxt = "Connected";
                    break;
                case RobotUdpManager.BLE_STATE_CONNECTING:
                    stateBg = "#FEF3C7"; stateBd = "#FCD34D"; stateFg = "#B45309"; stateTxt = "Connecting";
                    break;
                case RobotUdpManager.BLE_STATE_ERROR:
                    stateBg = "#FEE2E2"; stateBd = "#FCA5A5"; stateFg = "#DC2626"; stateTxt = "Error (" + dev.errCode + ")";
                    break;
                case RobotUdpManager.BLE_STATE_DISCONNECTED:
                default:
                    stateBg = "#F1F5F9"; stateBd = "#CBD5E1"; stateFg = "#64748B"; stateTxt = "Disconnected";
                    break;
            }

            TextView tvName = new TextView(getContext());
            StringBuilder detail = new StringBuilder(dev.getDisplayName());
            if (dev.ready || dev.active) {
                detail.append(" [");
                if (dev.ready) detail.append("ready");
                if (dev.ready && dev.active) detail.append("/");
                if (dev.active) detail.append("active");
                detail.append("]");
            }
            tvName.setText(detail.toString());
            tvName.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
            tvName.setTypeface(Typeface.DEFAULT_BOLD);
            tvName.setTextColor(Color.parseColor("#0F172A"));
            tvName.setSingleLine(true);
            tvName.setEllipsize(android.text.TextUtils.TruncateAt.END);
            row.addView(tvName, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.3f));

            TextView tvMeta = new TextView(getContext());
            String rssiLbl = (dev.rssiDbm == 0) ? "--" : (dev.rssiDbm + " dBm");
            String batLbl = (dev.batteryPct == 255) ? "--" : (dev.batteryPct + "%");
            tvMeta.setText("RSSI:" + rssiLbl + "  Pin:" + batLbl);
            tvMeta.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 9.5f);
            tvMeta.setTypeface(Typeface.MONOSPACE);
            tvMeta.setTextColor(Color.parseColor("#475569"));
            tvMeta.setPadding(dp(4f), 0, dp(6f), 0);
            row.addView(tvMeta);

            TextView tvState = createStatusChip(stateTxt);
            styleStatusChip(tvState, stateBg, stateBd, stateFg);
            tvState.setPadding(dp(6f), dp(3f), dp(6f), dp(3f));
            row.addView(tvState);

            container.addView(row);
        }
    }

    // =========================================================================
    // MECANUM ANALOG JOYSTICK VIEW (360° OMNIDIRECTIONAL VIRTUAL JOYSTICK)
    // =========================================================================
    @SuppressLint("ClickableViewAccessibility")
    public static class MecanumJoystickView extends View {

        public interface OnJoystickMovedListener {
            void onJoystickMoved(float nx, float ny, boolean active);
        }

        private float dpF(float v) {
            return TypedValue.applyDimension(
                    TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()
            );
        }

        private OnJoystickMovedListener onJoystickMoved = null;

        public void setOnJoystickMoved(OnJoystickMovedListener listener) {
            this.onJoystickMoved = listener;
        }

        private float knobOffsetX = 0f;
        private float knobOffsetY = 0f;
        private boolean isDragging = false;
        private int activePointerId = MotionEvent.INVALID_POINTER_ID;
        private ValueAnimator returnAnimator = null;

        private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint baseBorderPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint chevronPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobShadowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint knobPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

        public MecanumJoystickView(Context context) {
            super(context);
            basePaint.setColor(Color.parseColor("#F5FFFFFF"));
            basePaint.setStyle(Paint.Style.FILL);

            baseBorderPaint.setColor(Color.parseColor("#D8E6FA"));
            baseBorderPaint.setStyle(Paint.Style.STROKE);
            baseBorderPaint.setStrokeWidth(dpF(1.5f));

            chevronPaint.setColor(Color.parseColor("#1D5CE5"));
            chevronPaint.setStyle(Paint.Style.STROKE);
            chevronPaint.setStrokeWidth(dpF(2.5f));
            chevronPaint.setStrokeCap(Paint.Cap.ROUND);
            chevronPaint.setStrokeJoin(Paint.Join.ROUND);

            knobShadowPaint.setColor(Color.parseColor("#331D5CE5"));
            knobShadowPaint.setStyle(Paint.Style.FILL);

            knobPaint.setColor(Color.parseColor("#1D5CE5"));
            knobPaint.setStyle(Paint.Style.FILL);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float outerRadius = (Math.min(getWidth(), getHeight()) / 2f) - dpF(3f);
            if (outerRadius <= 0f) return;

            // 1. Vẽ đĩa tròn nền trắng
            canvas.drawCircle(cx, cy, outerRadius, basePaint);
            canvas.drawCircle(cx, cy, outerRadius, baseBorderPaint);

            // 2. Vẽ 4 mũi tên Chevron (^, v, <, >) ở 4 hướng
            float chevronDist = outerRadius * 0.74f;
            float chevSize = dpF(5.5f);

            // Top (^)
            Path upPath = new Path();
            float uy = cy - chevronDist;
            upPath.moveTo(cx - chevSize, uy + chevSize * 0.45f);
            upPath.lineTo(cx, uy - chevSize * 0.45f);
            upPath.lineTo(cx + chevSize, uy + chevSize * 0.45f);
            chevronPaint.setAlpha(knobOffsetY < -outerRadius * 0.15f ? 255 : 210);
            canvas.drawPath(upPath, chevronPaint);

            // Bottom (v)
            Path downPath = new Path();
            float dy = cy + chevronDist;
            downPath.moveTo(cx - chevSize, dy - chevSize * 0.45f);
            downPath.lineTo(cx, dy + chevSize * 0.45f);
            downPath.lineTo(cx + chevSize, dy - chevSize * 0.45f);
            chevronPaint.setAlpha(knobOffsetY > outerRadius * 0.15f ? 255 : 210);
            canvas.drawPath(downPath, chevronPaint);

            // Left (<)
            Path leftPath = new Path();
            float lx = cx - chevronDist;
            leftPath.moveTo(lx + chevSize * 0.45f, cy - chevSize);
            leftPath.lineTo(lx - chevSize * 0.45f, cy);
            leftPath.lineTo(lx + chevSize * 0.45f, cy + chevSize);
            chevronPaint.setAlpha(knobOffsetX < -outerRadius * 0.15f ? 255 : 210);
            canvas.drawPath(leftPath, chevronPaint);

            // Right (>)
            Path rightPath = new Path();
            float rx = cx + chevronDist;
            rightPath.moveTo(rx - chevSize * 0.45f, cy - chevSize);
            rightPath.lineTo(rx + chevSize * 0.45f, cy);
            rightPath.lineTo(rx - chevSize * 0.45f, cy + chevSize);
            chevronPaint.setAlpha(knobOffsetX > outerRadius * 0.15f ? 255 : 210);
            canvas.drawPath(rightPath, chevronPaint);

            // 3. Vẽ núm điều khiển tròn màu xanh ở tâm (hoặc lệch theo ngón tay)
            float knobRadius = outerRadius * 0.39f;
            float kx = cx + knobOffsetX;
            float ky = cy + knobOffsetY;
            canvas.drawCircle(kx, ky + dpF(2f), knobRadius + dpF(1.5f), knobShadowPaint);
            canvas.drawCircle(kx, ky, knobRadius, knobPaint);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            float cx = getWidth() / 2f;
            float cy = getHeight() / 2f;
            float outerRadius = (Math.min(getWidth(), getHeight()) / 2f) - dpF(3f);
            float maxTravel = Math.max(1f, outerRadius * 0.46f);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    if (returnAnimator != null) returnAnimator.cancel();
                    isDragging = true;
                    activePointerId = event.getPointerId(0);
                    updateKnobFromTouch(event.getX(), event.getY(), cx, cy, maxTravel);
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!isDragging) return false;
                    int pointerIndex = event.findPointerIndex(activePointerId);
                    int idx = pointerIndex >= 0 ? pointerIndex : 0;
                    updateKnobFromTouch(event.getX(idx), event.getY(idx), cx, cy, maxTravel);
                    return true;
                case MotionEvent.ACTION_POINTER_UP:
                    int upPointerIndex = event.getActionIndex();
                    int upPointerId = event.getPointerId(upPointerIndex);
                    if (upPointerId == activePointerId) {
                        int newPointerIndex = (upPointerIndex == 0) ? 1 : 0;
                        if (newPointerIndex < event.getPointerCount()) {
                            activePointerId = event.getPointerId(newPointerIndex);
                            updateKnobFromTouch(
                                    event.getX(newPointerIndex),
                                    event.getY(newPointerIndex),
                                    cx, cy, maxTravel
                            );
                        } else {
                            releaseJoystick();
                        }
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    releaseJoystick();
                    return true;
            }
            return super.onTouchEvent(event);
        }

        private void updateKnobFromTouch(float tx, float ty, float cx, float cy, float maxTravel) {
            float dx = tx - cx;
            float dy = ty - cy;
            float dist = (float) Math.hypot(dx, dy);

            if (dist > maxTravel) {
                double angle = Math.atan2(dy, dx);
                knobOffsetX = (float) (Math.cos(angle) * maxTravel);
                knobOffsetY = (float) (Math.sin(angle) * maxTravel);
            } else {
                knobOffsetX = dx;
                knobOffsetY = dy;
            }
            invalidate();

            float nx = Math.max(-1f, Math.min(1f, knobOffsetX / maxTravel));
            float ny = Math.max(-1f, Math.min(1f, -knobOffsetY / maxTravel));
            dispatchJoystickMove(nx, ny, true);
        }

        private void releaseJoystick() {
            isDragging = false;
            activePointerId = MotionEvent.INVALID_POINTER_ID;
            dispatchJoystickMove(0f, 0f, false);
            animateReturnToCenter();
        }

        private void dispatchJoystickMove(float nx, float ny, boolean active) {
            if (onJoystickMoved != null) {
                onJoystickMoved.onJoystickMoved(nx, ny, active);
            }
        }

        public void setExternalKnob(float nx, float ny) {
            if (isDragging) return;
            float outerRadius = (Math.min(getWidth(), getHeight()) / 2f) - dpF(3f);
            float maxTravel = Math.max(1f, outerRadius * 0.46f);
            knobOffsetX = Math.max(-1f, Math.min(1f, nx)) * maxTravel;
            knobOffsetY = -Math.max(-1f, Math.min(1f, ny)) * maxTravel;
            invalidate();
        }

        private void animateReturnToCenter() {
            final float startX = knobOffsetX;
            final float startY = knobOffsetY;
            if (returnAnimator != null) returnAnimator.cancel();
            returnAnimator = ValueAnimator.ofFloat(1f, 0f);
            returnAnimator.setDuration(140);
            returnAnimator.setInterpolator(new OvershootInterpolator(1.4f));
            returnAnimator.addUpdateListener(anim -> {
                float f = (Float) anim.getAnimatedValue();
                knobOffsetX = startX * f;
                knobOffsetY = startY * f;
                invalidate();
            });
            returnAnimator.start();
        }
    }
}
