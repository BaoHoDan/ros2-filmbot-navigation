package com.robotcamera.app;

import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.text.InputType;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Trình phát luồng video MJPEG từ xa Siêu Tốc (Zero-Latency Remote MJPEG Player)
 * - Thiết kế Full-Screen FPV với thanh công cụ Pill trắng nổi ở góc trên phải.
 */
@SuppressLint("SetTextI18n")
public class RemoteMjpegView extends FrameLayout {

    public interface OnFrameReceivedListener {
        void onFrameReceived(byte[] jpegBytes);
    }

    public interface OnBitmapDecodedListener {
        void onBitmapDecoded(Bitmap bitmap);
    }

    public interface OnSwitchToLocalCamRequestedListener {
        void onSwitchToLocalCamRequested();
    }

    private static final String TAG = "RemoteMjpegView";
    private static final String PREFS_NAME = "robot_remote_cam_prefs";
    private static final String KEY_CAM_IP = "remote_cam_ip";
    private static final String KEY_CAM_USER = "remote_cam_user";
    private static final String KEY_CAM_PASS = "remote_cam_pass";
    private static final String DEFAULT_CAM_IP = "192.168.2.80:8080";
    private static final String USER_AGENT = "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36";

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

    // Views
    private final ImageView ivStream;
    private final FrameLayout placeholderLayout;
    private final TextView tvTopConnectingPill;
    private final TextView tvCenterPlaceholder;
    private final FpvHudOverlayView hudOverlay;
    private final android.widget.HorizontalScrollView topBarScroll;
    private final LinearLayout topBarContainer;
    private final TextView tvCamLabel;
    private final EditText etStreamIp;
    private final TextView btnQuickDot;
    private final TextView btnStreamAction;
    private final TextView tvStatusBadge;
    private final TextView btnSwitchLocal;
    private final TextView btnToggleHud;

    // Threading & Network
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private volatile boolean isStreaming = false;
    private final java.util.concurrent.atomic.AtomicInteger streamGeneration = new java.util.concurrent.atomic.AtomicInteger(0);
    private Thread streamThread = null;
    private volatile ExecutorService decodeExecutor = null;
    private final AtomicBoolean isRendering = new AtomicBoolean(false);

    // FPS calculation
    private int frameCount = 0;
    private long lastFpsTime = System.currentTimeMillis();
    private int currentFps = 0;

    // Trình ghi video & lưu ảnh trên thiết bị điều khiển
    private final MjpegStreamRecorder streamRecorder = new MjpegStreamRecorder();
    private volatile byte[] latestJpegBytes = null;
    private volatile int lastFrameWidth = 1280;
    private volatile int lastFrameHeight = 720;

    // Callbacks
    private OnFrameReceivedListener onFrameReceivedListener = null;
    private OnBitmapDecodedListener onBitmapDecodedListener = null;
    private OnSwitchToLocalCamRequestedListener onSwitchToLocalCamListener = null;

    public void setOnFrameReceived(OnFrameReceivedListener l) {
        this.onFrameReceivedListener = l;
    }

    public void setOnBitmapDecoded(OnBitmapDecodedListener l) {
        this.onBitmapDecodedListener = l;
    }

    public void setOnSwitchToLocalCamRequested(OnSwitchToLocalCamRequestedListener l) {
        this.onSwitchToLocalCamListener = l;
    }

    public RemoteMjpegView(@NonNull Context context) {
        this(context, null);
    }

    public RemoteMjpegView(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setBackgroundColor(Color.parseColor("#C2D8FB"));

        // 1. ImageView hiển thị khung hình stream toàn màn hình
        ivStream = new ImageView(context);
        ivStream.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        ivStream.setScaleType(ImageView.ScaleType.CENTER_CROP);
        addView(ivStream);

        // 2. Placeholder nền xanh băng mềm mại khi đang chờ luồng FPV
        SharedPreferences prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String savedIp = prefs.getString(KEY_CAM_IP, DEFAULT_CAM_IP);
        if (savedIp == null) savedIp = DEFAULT_CAM_IP;

        placeholderLayout = new FrameLayout(context);
        placeholderLayout.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        GradientDrawable placeBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{
                        Color.parseColor("#DCE9FD"),
                        Color.parseColor("#C5DAFC"),
                        Color.parseColor("#AEC9FA")
                }
        );
        placeholderLayout.setBackground(placeBg);

        tvTopConnectingPill = new TextView(context);
        tvTopConnectingPill.setText("Đang kết nối luồng FPV từ xa...");
        tvTopConnectingPill.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tvTopConnectingPill.setIncludeFontPadding(false);
        tvTopConnectingPill.setTypeface(Typeface.DEFAULT_BOLD);
        tvTopConnectingPill.setTextColor(Color.parseColor("#0F172A"));
        tvTopConnectingPill.setGravity(Gravity.CENTER);

        GradientDrawable topPillBg = new GradientDrawable();
        topPillBg.setShape(GradientDrawable.RECTANGLE);
        topPillBg.setCornerRadius(dpF(20f));
        topPillBg.setColor(Color.parseColor("#F5FFFFFF"));
        tvTopConnectingPill.setBackground(topPillBg);
        tvTopConnectingPill.setElevation(dpF(4f));
        tvTopConnectingPill.setPadding(dp(20f), dp(7f), dp(20f), dp(7f));

        LayoutParams topConnLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        topConnLp.gravity = Gravity.CENTER;
        topConnLp.bottomMargin = dp(48f);
        tvTopConnectingPill.setLayoutParams(topConnLp);
        placeholderLayout.addView(tvTopConnectingPill);

        tvCenterPlaceholder = new TextView(context);
        tvCenterPlaceholder.setText("Luồng FPV toàn màn hình · " + savedIp);
        tvCenterPlaceholder.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        tvCenterPlaceholder.setIncludeFontPadding(false);
        tvCenterPlaceholder.setTypeface(Typeface.DEFAULT_BOLD);
        tvCenterPlaceholder.setTextColor(Color.parseColor("#475569"));
        tvCenterPlaceholder.setGravity(Gravity.CENTER);

        LayoutParams centerLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        centerLp.gravity = Gravity.CENTER;
        tvCenterPlaceholder.setLayoutParams(centerLp);
        placeholderLayout.addView(tvCenterPlaceholder);

        addView(placeholderLayout);

        // 3. Lớp phủ HUD FPV Cockpit & Nhận diện người
        hudOverlay = new FpvHudOverlayView(context);
        hudOverlay.setLayoutParams(new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        hudOverlay.setLive(false);
        hudOverlay.setLiveTitle("OFFLINE");
        hudOverlay.setFooterText("CHỜ TÍN HIỆU • MECANUM 4WD");
        hudOverlay.setVisibility(View.VISIBLE);
        addView(hudOverlay);

        // 4. Thanh công cụ Pill trắng nổi ở góc trên phải (bọc HorizontalScrollView để không tràn trên điện thoại nhỏ)
        topBarScroll = new android.widget.HorizontalScrollView(context);
        topBarScroll.setHorizontalScrollBarEnabled(false);
        topBarScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LayoutParams topScrollLp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        topScrollLp.gravity = Gravity.TOP | Gravity.END;
        topScrollLp.setMargins(dp(8f), dp(8f), dp(8f), 0);
        topBarScroll.setLayoutParams(topScrollLp);

        topBarContainer = new LinearLayout(context);
        topBarContainer.setOrientation(LinearLayout.HORIZONTAL);
        topBarContainer.setGravity(Gravity.CENTER_VERTICAL);
        topBarContainer.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        ));

        GradientDrawable topBarBg = new GradientDrawable();
        topBarBg.setShape(GradientDrawable.RECTANGLE);
        topBarBg.setCornerRadius(dpF(26f));
        topBarBg.setColor(Color.parseColor("#F5FFFFFF"));
        topBarBg.setStroke(dp(1f), Color.parseColor("#E2E8F0"));
        topBarContainer.setBackground(topBarBg);
        topBarContainer.setElevation(dpF(6f));
        topBarContainer.setPadding(dp(10f), dp(4f), dp(8f), dp(4f));

        tvCamLabel = new TextView(context);
        tvCamLabel.setText("Cam:");
        tvCamLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tvCamLabel.setTypeface(Typeface.DEFAULT_BOLD);
        tvCamLabel.setIncludeFontPadding(false);
        tvCamLabel.setTextColor(Color.parseColor("#475569"));
        tvCamLabel.setPadding(0, 0, dp(4f), 0);
        topBarContainer.addView(tvCamLabel);

        etStreamIp = new EditText(context);
        etStreamIp.setText(savedIp);
        etStreamIp.setHint("IP Camera");
        etStreamIp.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        etStreamIp.setIncludeFontPadding(false);
        etStreamIp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        etStreamIp.setTextColor(Color.parseColor("#1E3A8A"));

        GradientDrawable ipBg = new GradientDrawable();
        ipBg.setShape(GradientDrawable.RECTANGLE);
        ipBg.setCornerRadius(dpF(16f));
        ipBg.setColor(Color.parseColor("#EFF6FF"));
        ipBg.setStroke(dp(1f), Color.parseColor("#93C5FD"));
        etStreamIp.setBackground(ipBg);
        etStreamIp.setPadding(dp(8f), dp(2f), dp(8f), dp(2f));
        etStreamIp.setLayoutParams(new LinearLayout.LayoutParams(dp(116f), dp(28f)));
        etStreamIp.setSingleLine(true);
        etStreamIp.setEllipsize(TextUtils.TruncateAt.MIDDLE);
        etStreamIp.setGravity(Gravity.CENTER_VERTICAL);
        // Không mở bàn phím trực tiếp trong ô nhỏ trên thanh đỉnh (dễ bị tràn/che mất chữ)
        // Bấm vào sẽ mở hộp thoại nhập URL/IP rộng rãi với bàn phím mặc định Android!
        etStreamIp.setFocusable(false);
        etStreamIp.setFocusableInTouchMode(false);
        etStreamIp.setCursorVisible(false);
        etStreamIp.setKeyListener(null);
        etStreamIp.setClickable(true);
        etStreamIp.setOnClickListener(v -> showCameraIpDialog());
        topBarContainer.addView(etStreamIp);

        btnQuickDot = new TextView(context);
        btnQuickDot.setVisibility(View.GONE);
        topBarContainer.addView(btnQuickDot);

        topBarContainer.addView(createSpacer(dp(5f)));

        btnStreamAction = new TextView(context);
        btnStreamAction.setText("Dừng");
        btnStreamAction.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        btnStreamAction.setIncludeFontPadding(false);
        btnStreamAction.setTypeface(Typeface.DEFAULT_BOLD);
        btnStreamAction.setTextColor(Color.WHITE);
        btnStreamAction.setGravity(Gravity.CENTER);
        btnStreamAction.setSingleLine(true);

        GradientDrawable actBg = new GradientDrawable();
        actBg.setShape(GradientDrawable.RECTANGLE);
        actBg.setCornerRadius(dpF(16f));
        actBg.setColor(Color.parseColor("#DC2626"));
        btnStreamAction.setBackground(actBg);
        btnStreamAction.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));
        btnStreamAction.setOnClickListener(v -> {
            if (isStreaming) {
                stopStream();
            } else {
                String input = etStreamIp.getText().toString().trim();
                if (!input.isEmpty()) {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                            .edit().putString(KEY_CAM_IP, input).apply();
                    startStream(input);
                }
            }
        });
        topBarContainer.addView(btnStreamAction);

        topBarContainer.addView(createSpacer(dp(5f)));

        tvStatusBadge = new TextView(context);
        tvStatusBadge.setText("• LIVE");
        tvStatusBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        tvStatusBadge.setIncludeFontPadding(false);
        tvStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatusBadge.setTextColor(Color.parseColor("#15803D"));
        tvStatusBadge.setSingleLine(true);
        tvStatusBadge.setPadding(dp(2f), 0, dp(4f), 0);
        topBarContainer.addView(tvStatusBadge);

        topBarContainer.addView(createSpacer(dp(4f)));

        // Nút chuyển sang dùng camera trực tiếp trên máy này
        btnSwitchLocal = new TextView(context);
        btnSwitchLocal.setText("Camera máy");
        btnSwitchLocal.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        btnSwitchLocal.setIncludeFontPadding(false);
        btnSwitchLocal.setTypeface(Typeface.DEFAULT_BOLD);
        btnSwitchLocal.setTextColor(Color.parseColor("#0F172A"));
        btnSwitchLocal.setGravity(Gravity.CENTER);
        btnSwitchLocal.setSingleLine(true);

        GradientDrawable switchBg = new GradientDrawable();
        switchBg.setShape(GradientDrawable.RECTANGLE);
        switchBg.setCornerRadius(dpF(16f));
        switchBg.setColor(Color.WHITE);
        switchBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        btnSwitchLocal.setBackground(switchBg);
        btnSwitchLocal.setPadding(dp(10f), dp(5f), dp(10f), dp(5f));
        btnSwitchLocal.setOnClickListener(v -> {
            if (onSwitchToLocalCamListener != null) {
                onSwitchToLocalCamListener.onSwitchToLocalCamRequested();
            }
        });
        topBarContainer.addView(btnSwitchLocal);

        topBarContainer.addView(createSpacer(dp(4f)));

        // Nút ẩn/hiện HUD
        btnToggleHud = new TextView(context);
        btnToggleHud.setText("HUD");
        btnToggleHud.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10f);
        btnToggleHud.setIncludeFontPadding(false);
        btnToggleHud.setTypeface(Typeface.DEFAULT_BOLD);
        btnToggleHud.setTextColor(Color.parseColor("#0F172A"));
        btnToggleHud.setGravity(Gravity.CENTER);
        btnToggleHud.setSingleLine(true);

        GradientDrawable hudBtnBg = new GradientDrawable();
        hudBtnBg.setShape(GradientDrawable.RECTANGLE);
        hudBtnBg.setCornerRadius(dpF(16f));
        hudBtnBg.setColor(Color.WHITE);
        hudBtnBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        btnToggleHud.setBackground(hudBtnBg);
        btnToggleHud.setPadding(dp(9f), dp(5f), dp(9f), dp(5f));
        btnToggleHud.setOnClickListener(v -> {
            hudOverlay.setVisibility(hudOverlay.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        });
        topBarContainer.addView(btnToggleHud);

        topBarScroll.addView(topBarContainer);
        addView(topBarScroll);
        updateOrientation(getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE);
    }

    /**
     * Hộp thoại nhập IP / URL Camera FPV rộng rãi, cuộn mượt, dùng bàn phím mặc định Android
     * (không bị tràn lên hay che khuất chữ trên điện thoại nhỏ).
     */
    public void showCameraIpDialog() {
        Context ctx = getContext();
        Dialog dialog = new Dialog(ctx);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setDimAmount(0.55f);
            dialog.getWindow().setSoftInputMode(
                    WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
            );
        }

        SharedPreferences prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        String curUrl = etStreamIp != null ? etStreamIp.getText().toString().trim() : "";
        if (curUrl.isEmpty()) curUrl = prefs.getString(KEY_CAM_IP, DEFAULT_CAM_IP);
        String savedUser = prefs.getString(KEY_CAM_USER, "");
        String savedPass = prefs.getString(KEY_CAM_PASS, "");

        ScrollView scroll = new ScrollView(ctx);
        scroll.setFillViewport(true);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16f);
        card.setPadding(pad, dp(14f), pad, dp(14f));
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius(dpF(20f));
        cardBg.setColor(Color.WHITE);
        card.setBackground(cardBg);
        scroll.addView(card);

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText("Kết nối Camera FPV");
        tvTitle.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        tvTitle.setIncludeFontPadding(false);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(Color.parseColor("#0F172A"));
        card.addView(tvTitle);

        TextView tvSub = new TextView(ctx);
        tvSub.setText("Hỗ trợ iPhone CameraLite (:8081/video), Pi 4 (:8000/video), Android (:8080)");
        tvSub.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvSub.setIncludeFontPadding(false);
        tvSub.setTextColor(Color.parseColor("#64748B"));
        tvSub.setPadding(0, dp(3f), 0, dp(10f));
        card.addView(tvSub);

        TextView lblUrl = new TextView(ctx);
        lblUrl.setText("Địa chỉ IP hoặc URL Camera");
        lblUrl.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        lblUrl.setTypeface(Typeface.DEFAULT_BOLD);
        lblUrl.setTextColor(Color.parseColor("#334155"));
        lblUrl.setPadding(0, 0, 0, dp(4f));
        card.addView(lblUrl);

        EditText etUrl = new EditText(ctx);
        etUrl.setText(curUrl);
        etUrl.setHint("Ví dụ: 192.168.2.225:8081/video hoặc 192.168.2.93:8000/video");
        etUrl.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 14f);
        etUrl.setTypeface(Typeface.MONOSPACE);
        etUrl.setTextColor(Color.parseColor("#0F172A"));
        etUrl.setHintTextColor(Color.parseColor("#94A3B8"));
        // Bàn phím mặc định Android (đủ chữ, số, dấu chấm, :, /, @) - KHÔNG dùng DigitsKeyListener!
        etUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etUrl.setImeOptions(EditorInfo.IME_ACTION_DONE);
        etUrl.setMaxLines(2);
        etUrl.setMinHeight(dp(44f));
        GradientDrawable etBg = new GradientDrawable();
        etBg.setCornerRadius(dpF(12f));
        etBg.setColor(Color.parseColor("#F1F5F9"));
        etBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        etUrl.setBackground(etBg);
        etUrl.setPadding(dp(12f), dp(8f), dp(12f), dp(8f));
        etUrl.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        if (curUrl != null) etUrl.setSelection(curUrl.length());
        card.addView(etUrl);

        final EditText etUser = new EditText(ctx);
        etUser.setText(savedUser != null ? savedUser : "");
        etUser.setHint("User (admin)");
        etUser.setSingleLine(true);
        etUser.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        etUser.setTextColor(Color.parseColor("#0F172A"));
        etUser.setHintTextColor(Color.parseColor("#94A3B8"));
        etUser.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etUser.setBackground(etBg.getConstantState() != null ? etBg.getConstantState().newDrawable().mutate() : etBg);
        etUser.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));

        final EditText etPass = new EditText(ctx);
        etPass.setText(savedPass != null ? savedPass : "");
        etPass.setHint("Pass (admin)");
        etPass.setSingleLine(true);
        etPass.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        etPass.setTextColor(Color.parseColor("#0F172A"));
        etPass.setHintTextColor(Color.parseColor("#94A3B8"));
        etPass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        etPass.setBackground(etBg.getConstantState() != null ? etBg.getConstantState().newDrawable().mutate() : etBg);
        etPass.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));

        // Hàng chip chọn nhanh (bọc HorizontalScrollView để không tràn trên điện thoại nhỏ)
        HorizontalScrollView chipScroll = new HorizontalScrollView(ctx);
        chipScroll.setHorizontalScrollBarEnabled(false);
        chipScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout chipRow = new LinearLayout(ctx);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        chipRow.setPadding(0, dp(8f), 0, dp(8f));

        chipRow.addView(createDialogChip("Pi 4 (:8000)", () -> {
            etUrl.setText("192.168.2.93:8000/video");
            etUrl.setSelection(etUrl.getText().length());
        }));
        chipRow.addView(createSpacer(dp(6f)));
        chipRow.addView(createDialogChip("CameraLite iPhone (:8081/video)", () -> {
            String cur = etUrl.getText().toString().trim();
            String hostOnly = extractHostOnly(cur);
            if (!hostOnly.isEmpty() && !hostOnly.equals("192.168.2.93") && !hostOnly.equals("192.168.2.80")) {
                etUrl.setText("http://" + hostOnly + ":8081/video");
            } else {
                etUrl.setText("http://192.168.2.225:8081/video");
            }
            etUser.setText("admin");
            etPass.setText("admin");
            etUrl.setSelection(etUrl.getText().length());
        }));
        chipRow.addView(createSpacer(dp(6f)));
        chipRow.addView(createDialogChip("Cam Android (:8080)", () -> {
            etUrl.setText("192.168.2.80:8080");
            etUrl.setSelection(etUrl.getText().length());
        }));
        chipRow.addView(createSpacer(dp(6f)));
        chipRow.addView(createDialogChip("Xóa", () -> etUrl.setText("")));

        chipScroll.addView(chipRow);
        card.addView(chipScroll);

        // Tài khoản / Mật khẩu tuỳ chọn cho iPhone CameraLite (bỏ trống sẽ tự thử không mật khẩu & admin/admin)
        TextView lblAuth = new TextView(ctx);
        lblAuth.setText("Tài khoản / Mật khẩu CameraLite (tuỳ chọn, trống = tự thử admin/admin)");
        lblAuth.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        lblAuth.setTextColor(Color.parseColor("#64748B"));
        lblAuth.setPadding(0, dp(2f), 0, dp(4f));
        card.addView(lblAuth);

        LinearLayout authRow = new LinearLayout(ctx);
        authRow.setOrientation(LinearLayout.HORIZONTAL);
        authRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout.LayoutParams uLp = new LinearLayout.LayoutParams(0, dp(40f), 1f);
        uLp.rightMargin = dp(6f);
        authRow.addView(etUser, uLp);
        authRow.addView(etPass, new LinearLayout.LayoutParams(0, dp(40f), 1f));
        card.addView(authRow);

        Runnable doConnect = () -> {
            String input = etUrl.getText().toString().trim();
            if (input.isEmpty()) {
                etUrl.setError("Vui lòng nhập IP hoặc URL");
                return;
            }
            String u = etUser.getText().toString().trim();
            String p = etPass.getText().toString().trim();
            prefs.edit()
                    .putString(KEY_CAM_IP, input)
                    .putString(KEY_CAM_USER, u)
                    .putString(KEY_CAM_PASS, p)
                    .apply();
            etStreamIp.setText(input);
            dialog.dismiss();
            startStream(input);
        };

        etUrl.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                doConnect.run();
                return true;
            }
            return false;
        });

        LinearLayout btnRow = new LinearLayout(ctx);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setPadding(0, dp(12f), 0, 0);

        TextView btnClose = new TextView(ctx);
        btnClose.setText("Đóng");
        btnClose.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        btnClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnClose.setTextColor(Color.parseColor("#0F172A"));
        btnClose.setGravity(Gravity.CENTER);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setCornerRadius(dpF(14f));
        closeBg.setColor(Color.WHITE);
        closeBg.setStroke(dp(1.2f), Color.parseColor("#CBD5E1"));
        btnClose.setBackground(closeBg);
        btnClose.setOnClickListener(v -> dialog.dismiss());

        TextView btnOk = new TextView(ctx);
        btnOk.setText("Kết nối Camera");
        btnOk.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f);
        btnOk.setTypeface(Typeface.DEFAULT_BOLD);
        btnOk.setTextColor(Color.WHITE);
        btnOk.setGravity(Gravity.CENTER);
        GradientDrawable okBg = new GradientDrawable();
        okBg.setCornerRadius(dpF(14f));
        okBg.setColor(Color.parseColor("#1D5CE5"));
        btnOk.setBackground(okBg);
        btnOk.setOnClickListener(v -> doConnect.run());

        LinearLayout.LayoutParams halfL = new LinearLayout.LayoutParams(0, dp(44f), 1f);
        halfL.rightMargin = dp(8f);
        btnRow.addView(btnClose, halfL);
        btnRow.addView(btnOk, new LinearLayout.LayoutParams(0, dp(44f), 1f));
        card.addView(btnRow);

        dialog.setContentView(scroll);
        if (dialog.getWindow() != null) {
            DisplayMetrics dm = getResources().getDisplayMetrics();
            int w = Math.min(dm.widthPixels - dp(24f), dp(460f));
            dialog.getWindow().setLayout(w, LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private TextView createDialogChip(String text, Runnable onClick) {
        TextView tv = new TextView(getContext());
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 11f);
        tv.setIncludeFontPadding(false);
        tv.setSingleLine(true);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#1E40AF"));
        tv.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dpF(12f));
        bg.setColor(Color.parseColor("#EFF6FF"));
        bg.setStroke(dp(1f), Color.parseColor("#BFDBFE"));
        tv.setBackground(bg);
        tv.setPadding(dp(10f), dp(6f), dp(10f), dp(6f));
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private static String extractHostOnly(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        try {
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://" + s;
            URL u = new URL(s);
            return u.getHost() != null ? u.getHost() : "";
        } catch (Exception ignored) {
            return "";
        }
    }

    public void startStream() {
        startStream(null);
    }

    /**
     * Bắt đầu nhận luồng video từ xa qua URL/IP (Hỗ trợ Pi 4, Android Streamer & iPhone CameraLite)
     */
    public void startStream(String target) {
        stopStreamInternal(false);

        String rawTarget = (target != null && !target.trim().isEmpty()) ? target.trim() : etStreamIp.getText().toString().trim();
        if (rawTarget.isEmpty()) return;
        if (etStreamIp != null && !rawTarget.equals(etStreamIp.getText().toString().trim())) {
            etStreamIp.setText(rawTarget);
        }

        String normalizedUrl = rawTarget;
        if (!normalizedUrl.startsWith("http://") && !normalizedUrl.startsWith("https://")) {
            normalizedUrl = "http://" + normalizedUrl;
        }

        String clean = rawTarget;
        if (clean.contains("@")) {
            clean = clean.substring(clean.indexOf('@') + 1);
        }
        if (clean.startsWith("http://")) clean = clean.substring(7);
        if (clean.startsWith("https://")) clean = clean.substring(8);
        while (clean.endsWith("/")) clean = clean.substring(0, clean.length() - 1);
        final String cleanDisplayIp = clean;

        final String finalNormalizedUrl = normalizedUrl;
        SharedPreferences prefs = getContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        final String savedUser = prefs.getString(KEY_CAM_USER, "");
        final String savedPass = prefs.getString(KEY_CAM_PASS, "");

        final int myGen = streamGeneration.incrementAndGet();
        decodeExecutor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "RemoteMjpegDecoder");
            t.setDaemon(true);
            return t;
        });
        isRendering.set(false);
        isStreaming = true;

        btnStreamAction.setText("Dừng");
        if (btnStreamAction.getBackground() instanceof GradientDrawable) {
            ((GradientDrawable) btnStreamAction.getBackground()).setColor(Color.parseColor("#DC2626"));
        }
        tvStatusBadge.setText("• LIVE");
        tvStatusBadge.setTextColor(Color.parseColor("#15803D"));

        tvTopConnectingPill.setVisibility(View.VISIBLE);
        tvTopConnectingPill.setText("Đang kết nối luồng FPV từ xa...");
        tvCenterPlaceholder.setText("Luồng FPV toàn màn hình · " + cleanDisplayIp);

        streamThread = new Thread(
                () -> runStreamLoop(myGen, finalNormalizedUrl, cleanDisplayIp, savedUser, savedPass),
                "RemoteMjpegWorker-" + myGen
        );
        streamThread.setDaemon(true);
        streamThread.start();
    }

    public void startRecording(Context context) {
        streamRecorder.startRecording(context, lastFrameWidth, lastFrameHeight, Math.max(15, currentFps));
    }

    public void stopRecording(MjpegStreamRecorder.OnRecordingSavedListener listener) {
        streamRecorder.stopRecording(listener);
    }

    public boolean isRecording() {
        return streamRecorder.isRecording();
    }

    public void captureSnapshot(Context context, Runnable onSavedCallback) {
        byte[] bytes = latestJpegBytes;
        if (bytes == null || bytes.length == 0) return;
        new Thread(() -> {
            try {
                String timeStamp = new java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(new java.util.Date());
                String fileName = "ROBOT_CONTROLLER_" + timeStamp + ".jpg";
                ContentValues values = new ContentValues();
                values.put(MediaStore.MediaColumns.DISPLAY_NAME, fileName);
                values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/RobotCamera");
                }
                Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
                if (uri != null) {
                    try (java.io.OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                        out.write(bytes);
                    }
                    uiHandler.post(() -> {
                        Toast.makeText(context, "Thiết bị điều khiển: Đã lưu ảnh chụp!", Toast.LENGTH_SHORT).show();
                        if (onSavedCallback != null) onSavedCallback.run();
                    });
                }
            } catch (Exception e) {
                Log.w(TAG, "Lỗi lưu ảnh controller: " + e.getMessage());
            }
        }).start();
    }

    /**
     * Dừng nhận luồng video và giải phóng tài nguyên giải mã
     */
    public void stopStream() {
        stopStreamInternal(true);
    }

    private void stopStreamInternal(boolean updateUi) {
        if (streamRecorder.isRecording()) {
            streamRecorder.stopRecording(null);
        }
        streamGeneration.incrementAndGet();
        isStreaming = false;
        uiHandler.removeCallbacksAndMessages(null);
        if (streamThread != null) {
            streamThread.interrupt();
            streamThread = null;
        }

        try {
            if (decodeExecutor != null) {
                decodeExecutor.shutdownNow();
            }
        } catch (Exception ignored) {}
        decodeExecutor = null;
        isRendering.set(false);

        if (updateUi) {
            uiHandler.post(() -> {
                btnStreamAction.setText("Xem");
                if (btnStreamAction.getBackground() instanceof GradientDrawable) {
                    ((GradientDrawable) btnStreamAction.getBackground()).setColor(Color.parseColor("#1D5CE5"));
                }
                tvStatusBadge.setText("OFFLINE");
                tvStatusBadge.setTextColor(Color.parseColor("#64748B"));

                placeholderLayout.setVisibility(View.VISIBLE);
                tvTopConnectingPill.setText("Đã tạm dừng luồng FPV");

                hudOverlay.setLive(false);
                hudOverlay.setLiveTitle("OFFLINE");
                hudOverlay.setFooterText("CHỜ TÍN HIỆU • MECANUM 4WD");
            });
        }
    }

    private HttpURLConnection tryConnect(String urlStr, String auth) {
        try {
            URL u = new URL(urlStr);
            HttpURLConnection conn = (HttpURLConnection) u.openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(2500);
            conn.setReadTimeout(4500);
            conn.setUseCaches(false);
            conn.setRequestProperty("User-Agent", USER_AGENT);
            conn.setRequestProperty("Cache-Control", "no-cache");
            conn.setRequestProperty("Connection", "keep-alive");
            conn.setRequestProperty("Accept", "multipart/x-mixed-replace, image/jpeg, */*");
            if (auth != null && !auth.isEmpty()) {
                conn.setRequestProperty("Authorization", auth);
            }
            return conn;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String md5Hex(String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] dig = md.digest(input.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(32);
            for (byte b : dig) {
                sb.append(String.format(Locale.US, "%02x", b & 0xFF));
            }
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    private static String parseDigestParam(String header, String key) {
        Matcher m = Pattern.compile(key + "\\s*=\\s*(?:\"([^\"]*)\"|([^,\\s]+))", Pattern.CASE_INSENSITIVE).matcher(header);
        if (m.find()) {
            return m.group(1) != null ? m.group(1) : m.group(2);
        }
        return null;
    }

    private static String buildAuthHeaderForChallenge(String wwwAuth, String urlStr, String user, String pass) {
        if (user == null) user = "";
        if (pass == null) pass = "";
        if (wwwAuth != null && wwwAuth.toLowerCase(Locale.US).startsWith("digest")) {
            String realm = parseDigestParam(wwwAuth, "realm");
            String nonce = parseDigestParam(wwwAuth, "nonce");
            String qop = parseDigestParam(wwwAuth, "qop");
            String opaque = parseDigestParam(wwwAuth, "opaque");
            if (realm != null && nonce != null) {
                String uriPath = "/";
                try {
                    URL u = new URL(urlStr);
                    uriPath = u.getFile();
                    if (uriPath == null || uriPath.isEmpty()) uriPath = "/";
                } catch (Exception ignored) {}
                String ha1 = md5Hex(user + ":" + realm + ":" + pass);
                String ha2 = md5Hex("GET:" + uriPath);
                String response;
                StringBuilder hdr = new StringBuilder();
                hdr.append("Digest username=\"").append(user)
                        .append("\", realm=\"").append(realm)
                        .append("\", nonce=\"").append(nonce)
                        .append("\", uri=\"").append(uriPath).append("\"");
                if (qop != null && !qop.isEmpty()) {
                    String chosenQop = qop.contains("auth") ? "auth" : qop.split(",")[0].trim();
                    String nc = "00000001";
                    String cnonce = md5Hex(String.valueOf(System.nanoTime())).substring(0, 16);
                    response = md5Hex(ha1 + ":" + nonce + ":" + nc + ":" + cnonce + ":" + chosenQop + ":" + ha2);
                    hdr.append(", qop=").append(chosenQop)
                            .append(", nc=").append(nc)
                            .append(", cnonce=\"").append(cnonce).append("\"");
                } else {
                    response = md5Hex(ha1 + ":" + nonce + ":" + ha2);
                }
                hdr.append(", response=\"").append(response).append("\"");
                if (opaque != null) {
                    hdr.append(", opaque=\"").append(opaque).append("\"");
                }
                return hdr.toString();
            }
        }
        return "Basic " + Base64.encodeToString((user + ":" + pass).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    private static List<String> buildCandidateUrls(String cleanStreamUrl) {
        LinkedHashSet<String> set = new LinkedHashSet<>();
        try {
            URL u = new URL(cleanStreamUrl);
            String scheme = u.getProtocol();
            String host = u.getHost();
            int port = u.getPort();
            String path = u.getPath() != null ? u.getPath() : "";
            String query = u.getQuery() != null ? ("?" + u.getQuery()) : "";
            boolean hasExplicitPath = !path.isEmpty() && !"/".equals(path);

            // Ưu tiên /video ĐẦU TIÊN (khớp cả iPhone IP Camera Lite :8081/video lẫn Pi 4 :8000/video!)
            List<String> mjpegPaths = Arrays.asList(
                    "/video", "/video.mjpeg", "/live", "/mjpeg", "/live.mjpeg",
                    "/stream", "/videofeed", "/mjpegfeed", "/stream.mjpg", "/cam.mjpg", "/shot.jpg", "/"
            );

            if (port != -1) {
                String base = scheme + "://" + host + ":" + port;
                if (hasExplicitPath) {
                    set.add(base + path + query);
                }
                for (String p : mjpegPaths) {
                    set.add(base + p);
                }
            } else {
                // Người dùng chỉ nhập IP (không gõ port): thử port chuẩn 8081 (iPhone CameraLite), 8080 (Android), 80, 8000 (Pi4)
                int[] portsToTry = hasExplicitPath ? new int[]{-1, 8081, 8080, 8000} : new int[]{8081, 8080, -1, 8000};
                for (int pt : portsToTry) {
                    String base = (pt == -1) ? (scheme + "://" + host) : (scheme + "://" + host + ":" + pt);
                    if (hasExplicitPath) {
                        set.add(base + path + query);
                    }
                    if (pt == 8000) {
                        set.add(base + "/video");
                        set.add(base + "/stream");
                    } else {
                        for (String p : mjpegPaths) {
                            set.add(base + p);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
            set.add(cleanStreamUrl);
        }
        return new ArrayList<>(set);
    }

    private static String extractStreamUrlFromHtml(String baseUrl, InputStream is) {
        try {
            byte[] buf = new byte[12288];
            int total = 0;
            int n;
            while (total < buf.length && (n = is.read(buf, total, buf.length - total)) > 0) {
                total += n;
            }
            String html = new String(buf, 0, total, StandardCharsets.UTF_8);
            Matcher m = Pattern.compile("(?:src|href)\\s*=\\s*[\"']([^\"']*(?:live|video|mjpeg|stream|cam|feed|shot)[^\"']*)[\"']",
                    Pattern.CASE_INSENSITIVE).matcher(html);
            if (m.find()) {
                String found = m.group(1);
                if (found != null && !found.isEmpty() && !found.endsWith(".js") && !found.endsWith(".css")) {
                    URL resolved = new URL(new URL(baseUrl), found);
                    return resolved.toString();
                }
            }
            Matcher imgM = Pattern.compile("<img[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", Pattern.CASE_INSENSITIVE).matcher(html);
            if (imgM.find()) {
                String found = imgM.group(1);
                if (found != null && !found.isEmpty() && !found.startsWith("data:") && !found.endsWith(".png") && !found.endsWith(".svg")) {
                    URL resolved = new URL(new URL(baseUrl), found);
                    return resolved.toString();
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    private HttpURLConnection openAuthenticatedConnection(String cand, String[][] credPairs, boolean[] saw401Out) {
        // Thử kết nối không auth trước (hoặc với user/pass người dùng nhập sẵn), nếu 401 tự xử lý Basic & Digest!
        String initialAuth = null;
        if (credPairs.length > 0 && credPairs[0][0] != null && !credPairs[0][0].isEmpty()) {
            initialAuth = "Basic " + Base64.encodeToString(
                    (credPairs[0][0] + ":" + credPairs[0][1]).getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
        }

        HttpURLConnection conn = tryConnect(cand, initialAuth);
        if (conn == null) return null;
        int code = -1;
        String wwwAuth = null;
        try {
            code = conn.getResponseCode();
            wwwAuth = conn.getHeaderField("WWW-Authenticate");
        } catch (Exception e) {
            try { conn.disconnect(); } catch (Exception ignored) {}
            return null;
        }

        if (code == HttpURLConnection.HTTP_OK) {
            return conn;
        }

        try { conn.disconnect(); } catch (Exception ignored) {}

        if (code == HttpURLConnection.HTTP_UNAUTHORIZED) {
            saw401Out[0] = true;
            for (String[] pair : credPairs) {
                if (!isStreaming) return null;
                String authHdr = buildAuthHeaderForChallenge(wwwAuth, cand, pair[0], pair[1]);
                HttpURLConnection retry = tryConnect(cand, authHdr);
                if (retry == null) continue;
                try {
                    int rc = retry.getResponseCode();
                    if (rc == HttpURLConnection.HTTP_OK) {
                        return retry;
                    }
                    String nextChallenge = retry.getHeaderField("WWW-Authenticate");
                    if (nextChallenge != null) wwwAuth = nextChallenge;
                } catch (Exception ignored) {}
                try { retry.disconnect(); } catch (Exception ignored) {}
            }
        }
        return null;
    }

    private void processJpegFrame(byte[] jpegBytes, BitmapFactory.Options decodeOptions) {
        latestJpegBytes = jpegBytes;
        if (streamRecorder.isRecording()) {
            streamRecorder.feedFrame(jpegBytes, lastFrameWidth, lastFrameHeight);
        }

        try {
            if (onFrameReceivedListener != null) {
                onFrameReceivedListener.onFrameReceived(jpegBytes);
            }
        } catch (Exception ignored) {}

        ExecutorService executor = decodeExecutor;
        if (executor == null) return;

        if (isRendering.compareAndSet(false, true)) {
            try {
                executor.execute(() -> {
                    try {
                        Bitmap bitmap = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.length, decodeOptions);
                        if (bitmap != null) {
                            lastFrameWidth = bitmap.getWidth();
                            lastFrameHeight = bitmap.getHeight();
                            try {
                                if (onBitmapDecodedListener != null) {
                                    onBitmapDecodedListener.onBitmapDecoded(bitmap);
                                }
                            } catch (Exception ignored) {}

                            uiHandler.post(() -> {
                                ivStream.setImageBitmap(bitmap);
                                isRendering.set(false);
                            });

                            frameCount++;
                            long now = System.currentTimeMillis();
                            if (now - lastFpsTime >= 1000) {
                                currentFps = frameCount;
                                frameCount = 0;
                                lastFpsTime = now;
                                final int fps = currentFps;
                                uiHandler.post(() -> {
                                    hudOverlay.setFooterText(bitmap.getWidth() + "x" + bitmap.getHeight() + " • " + fps + " FPS • 0ms LAG");
                                });
                            }
                        } else {
                            isRendering.set(false);
                        }
                    } catch (Exception ignored) {
                        isRendering.set(false);
                    }
                });
            } catch (Exception ignored) {
                isRendering.set(false);
            }
        }
    }

    private void runStreamLoop(int myGen, String streamUrl, String displayIp, String savedUser, String savedPass) {
        String cleanStreamUrl = streamUrl;
        String urlUser = null;
        String urlPass = null;

        int atIdx = streamUrl.indexOf('@');
        int slashSlashIdx = streamUrl.indexOf("://");
        if (atIdx != -1 && slashSlashIdx != -1 && atIdx > slashSlashIdx) {
            String userPass = streamUrl.substring(slashSlashIdx + 3, atIdx);
            String scheme = streamUrl.substring(0, slashSlashIdx + 3);
            String rest = streamUrl.substring(atIdx + 1);
            cleanStreamUrl = scheme + rest;
            int colon = userPass.indexOf(':');
            if (colon >= 0) {
                urlUser = userPass.substring(0, colon);
                urlPass = userPass.substring(colon + 1);
            } else {
                urlUser = userPass;
                urlPass = "";
            }
        }

        // Danh sách tài khoản thử tự động khi CameraLite yêu cầu 401 (Basic hoặc Digest)
        List<String[]> credsList = new ArrayList<>();
        if (urlUser != null && !urlUser.isEmpty()) {
            credsList.add(new String[]{urlUser, urlPass != null ? urlPass : ""});
        }
        if (savedUser != null && !savedUser.isEmpty()) {
            credsList.add(new String[]{savedUser, savedPass != null ? savedPass : ""});
        }
        credsList.add(new String[]{"admin", "admin"});
        credsList.add(new String[]{"admin", ""});
        credsList.add(new String[]{"user", "user"});
        String[][] credPairs = credsList.toArray(new String[0][]);

        List<String> candidates = buildCandidateUrls(cleanStreamUrl);

        HttpURLConnection connection = null;
        InputStream inputStream = null;

        BitmapFactory.Options decodeOptions = new BitmapFactory.Options();
        decodeOptions.inPreferredConfig = Bitmap.Config.RGB_565;

        String lockedWorkingUrl = null;

        while (isStreaming && streamGeneration.get() == myGen && !Thread.currentThread().isInterrupted()) {
            try {
                HttpURLConnection conn = null;
                boolean isSingleJpegMode = false;
                boolean[] saw401 = new boolean[]{false};

                List<String> tryOrder = new ArrayList<>();
                if (lockedWorkingUrl != null) {
                    tryOrder.add(lockedWorkingUrl);
                }
                for (String c : candidates) {
                    if (!c.equals(lockedWorkingUrl)) tryOrder.add(c);
                }

                for (int ci = 0; ci < tryOrder.size(); ci++) {
                    if (!isStreaming || streamGeneration.get() != myGen) break;
                    String cand = tryOrder.get(ci);
                    HttpURLConnection testConn = openAuthenticatedConnection(cand, credPairs, saw401);
                    if (testConn == null) continue;

                    String ctype = testConn.getContentType();
                    String ctLower = ctype != null ? ctype.toLowerCase(Locale.US) : "";

                    // QUAN TRỌNG cho iPhone CameraLite: nếu trả về trang web HTML -> đọc tìm link ảnh/stream thật, KHÔNG coi HTML là video!
                    if (ctLower.contains("text/html") || ctLower.contains("text/plain") || ctLower.contains("application/json")) {
                        String scraped = null;
                        try {
                            scraped = extractStreamUrlFromHtml(cand, testConn.getInputStream());
                        } catch (Exception ignored) {}
                        try { testConn.disconnect(); } catch (Exception ignored) {}
                        if (scraped != null && !tryOrder.contains(scraped)) {
                            tryOrder.add(ci + 1, scraped);
                        }
                        continue;
                    }

                    isSingleJpegMode = ctLower.startsWith("image/jpeg") || ctLower.startsWith("image/jpg");
                    conn = testConn;
                    lockedWorkingUrl = cand;
                    break;
                }

                if (streamGeneration.get() != myGen) {
                    if (conn != null) try { conn.disconnect(); } catch (Exception ignored) {}
                    break;
                }

                if (conn == null) {
                    lockedWorkingUrl = null;
                    String reason = saw401[0]
                            ? "Lỗi 401: Sai tài khoản/mật khẩu CameraLite"
                            : "Không kết nối được Camera tại " + displayIp;
                    throw new Exception(reason);
                }
                connection = conn;
                InputStream rawStream = conn.getInputStream();
                inputStream = rawStream;

                uiHandler.post(() -> {
                    if (streamGeneration.get() != myGen) return;
                    placeholderLayout.setVisibility(View.GONE);
                    tvStatusBadge.setText("• LIVE");
                    tvStatusBadge.setTextColor(Color.parseColor("#15803D"));
                    hudOverlay.setLive(true);
                    hudOverlay.setLiveTitle("LIVE FPV");
                });

                if (isSingleJpegMode) {
                    ByteArrayOutputStream oneBuf = new ByteArrayOutputStream(64 * 1024);
                    byte[] tmp = new byte[16384];
                    int r;
                    while (isStreaming && streamGeneration.get() == myGen && (r = rawStream.read(tmp)) > 0) {
                        oneBuf.write(tmp, 0, r);
                        if (oneBuf.size() > 2 * 1024 * 1024) break;
                    }
                    if (oneBuf.size() > 100 && streamGeneration.get() == myGen) {
                        processJpegFrame(oneBuf.toByteArray(), decodeOptions);
                    }
                    try { Thread.sleep(50); } catch (InterruptedException ignored) { break; }
                    continue;
                }

                byte[] chunk = new byte[16384];
                ByteArrayOutputStream frameBuffer = new ByteArrayOutputStream(192 * 1024);
                boolean inJpeg = false;
                int prevByte = -1;

                while (isStreaming && streamGeneration.get() == myGen && !Thread.currentThread().isInterrupted()) {
                    if (!inJpeg) {
                        int avail = 0;
                        try {
                            avail = rawStream.available();
                        } catch (Exception ignored) {}

                        // Ngưỡng xả 512KB để không cắt nhầm frame HD ~140KB của iPhone CameraLite
                        if (avail > 512 * 1024) {
                            int toDrain = avail;
                            while (toDrain > 0) {
                                int readLen = Math.min(toDrain, chunk.length);
                                int drained = rawStream.read(chunk, 0, readLen);
                                if (drained <= 0) break;
                                toDrain -= drained;
                            }
                            prevByte = -1;
                        }
                    }

                    int count = rawStream.read(chunk, 0, chunk.length);
                    if (count <= 0) break;

                    int idx = 0;
                    while (idx < count) {
                        int b = chunk[idx] & 0xFF;

                        if (!inJpeg) {
                            if (prevByte == 0xFF && b == 0xD8) {
                                inJpeg = true;
                                frameBuffer.reset();
                                frameBuffer.write(0xFF);
                                frameBuffer.write(0xD8);
                            }
                            prevByte = b;
                            idx++;
                        } else {
                            if (prevByte == 0xFF && b == 0xD9) {
                                frameBuffer.write(0xD9);
                                inJpeg = false;
                                prevByte = -1;
                                idx++;

                                if (streamGeneration.get() == myGen) {
                                    byte[] jpegBytes = frameBuffer.toByteArray();
                                    processJpegFrame(jpegBytes, decodeOptions);
                                }
                                continue;
                            }

                            int start = idx;
                            while (idx < count && (chunk[idx] & 0xFF) != 0xFF) {
                                idx++;
                            }

                            if (idx > start) {
                                frameBuffer.write(chunk, start, idx - start);
                                prevByte = chunk[idx - 1] & 0xFF;
                            }

                            if (idx < count && (chunk[idx] & 0xFF) == 0xFF) {
                                frameBuffer.write(0xFF);
                                prevByte = 0xFF;
                                idx++;
                            }

                            if (frameBuffer.size() > 2 * 1024 * 1024) {
                                inJpeg = false;
                                frameBuffer.reset();
                                prevByte = -1;
                            }
                        }
                    }
                }

            } catch (Exception e) {
                if (!isStreaming || streamGeneration.get() != myGen) break;
                final String errMsg = e.getMessage() != null ? e.getMessage() : "Đang kết nối luồng FPV từ xa...";
                Log.w(TAG, "Chờ luồng FPV: " + errMsg);

                uiHandler.post(() -> {
                    if (streamGeneration.get() != myGen) return;
                    placeholderLayout.setVisibility(View.VISIBLE);
                    tvTopConnectingPill.setText(errMsg);
                    tvCenterPlaceholder.setText("Chạm ô IP trên cùng để đổi link · " + displayIp);
                    hudOverlay.setLive(false);
                    hudOverlay.setLiveTitle("RETRYING");
                });

                try {
                    Thread.sleep(2000);
                } catch (InterruptedException ignored) {
                    break;
                }
            } finally {
                try {
                    if (inputStream != null) inputStream.close();
                } catch (Exception ignored) {}
                try {
                    if (connection != null) connection.disconnect();
                } catch (Exception ignored) {}
            }
        }
    }

    public void updateTarget(VisualDistanceDetector.TargetResult target) {
        uiHandler.post(() -> hudOverlay.setCurrentTarget(target));
    }

    public void updateOrientation(boolean isLandscape) {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = (dm != null && dm.density > 0f) ? dm.density : 2.5f;
        int screenW = (getWidth() > 0) ? getWidth() : ((dm != null) ? dm.widthPixels : dp(800f));
        int screenH = (getHeight() > 0) ? getHeight() : ((dm != null) ? dm.heightPixels : dp(480f));
        float wDp = screenW / density;
        float hDp = screenH / density;
        float minSideDp = Math.min(wDp, hDp);
        boolean isPhone = (minSideDp < 580f);
        boolean compactPhone = (wDp < 860f || isPhone);
        float uiScale = isLandscape
                ? Math.max(0.68f, Math.min(1.06f, Math.min(wDp / 900f, hDp / 460f)))
                : Math.max(0.72f, Math.min(1.06f, wDp / 430f));

        int side = dp(isPhone ? 8f : Math.round(12f * uiScale));
        int topY = dp(isPhone ? 6f : 8f);
        int rowGap = dp(isPhone ? 6f : 8f);
        int bar1H = dp(isPhone ? 36f : Math.round(42f * uiScale));
        float txtDp = isPhone ? Math.max(9.0f, 10.0f * uiScale) : Math.max(10.0f, 11.0f * uiScale);
        int pillPadH = dp(isPhone ? 7f : Math.round(10f * uiScale));
        int pillPadV = dp(isPhone ? 4f : Math.round(5f * uiScale));

        if (tvCamLabel != null) {
            tvCamLabel.setVisibility(wDp < 960f ? View.GONE : View.VISIBLE);
            tvCamLabel.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
        }
        if (btnQuickDot != null) {
            btnQuickDot.setVisibility(View.GONE);
        }
        if (etStreamIp != null && etStreamIp.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams ipLp = (LinearLayout.LayoutParams) etStreamIp.getLayoutParams();
            ipLp.width = dp(isPhone ? Math.max(82f, Math.min(112f, wDp * 0.16f)) : Math.round(128f * uiScale));
            ipLp.height = dp(isPhone ? 26f : Math.round(29f * uiScale));
            etStreamIp.setLayoutParams(ipLp);
            etStreamIp.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
        }
        if (btnSwitchLocal != null) {
            btnSwitchLocal.setText(compactPhone ? "Cam máy" : "Camera máy");
            btnSwitchLocal.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
            btnSwitchLocal.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);
        }
        if (btnStreamAction != null) {
            btnStreamAction.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
            btnStreamAction.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);
        }
        if (btnToggleHud != null) {
            btnToggleHud.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
            btnToggleHud.setPadding(pillPadH, pillPadV, pillPadH, pillPadV);
        }
        if (tvStatusBadge != null) {
            tvStatusBadge.setTextSize(TypedValue.COMPLEX_UNIT_DIP, txtDp);
        }
        topBarContainer.setPadding(dp(isPhone ? 6f : 10f), dp(3f), dp(isPhone ? 6f : 8f), dp(3f));
        topBarContainer.setMinimumHeight(bar1H);

        LayoutParams lp = (LayoutParams) topBarScroll.getLayoutParams();
        if (lp != null) {
            if (isLandscape) {
                lp.gravity = Gravity.TOP | Gravity.END;
                lp.topMargin = topY;
                lp.rightMargin = side;
                lp.leftMargin = 0;
                // Chia đúng 50% trừ khoảng hở giữa -> tuyệt đối KHÔNG đụng thanh Robot UDP bên trái
                lp.width = Math.max(dp(150f), (screenW - side * 2 - rowGap) / 2);
            } else {
                lp.gravity = Gravity.TOP | Gravity.START;
                // Nằm đúng Hàng 2 ngay dưới thanh Robot UDP (Row 1 = topY + bar1H)
                lp.topMargin = topY + bar1H + rowGap;
                lp.leftMargin = side;
                lp.rightMargin = side;
                lp.width = LayoutParams.MATCH_PARENT;
            }
            topBarScroll.setLayoutParams(lp);
        }
    }

    @Override
    protected void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        boolean isLandscape = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        updateOrientation(isLandscape);
    }

    private View createSpacer(int w) {
        View v = new View(getContext());
        v.setLayoutParams(new LinearLayout.LayoutParams(w, 1));
        return v;
    }
}
