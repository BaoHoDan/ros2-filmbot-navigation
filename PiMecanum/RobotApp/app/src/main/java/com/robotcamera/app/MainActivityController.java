package com.robotcamera.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Vai trò THIẾT BỊ ĐIỀU KHIỂN:
 * - Bố cục Full-Screen FPV Cockpit (Video toàn màn hình + lớp phủ Joystick & các thanh Pill trắng nổi).
 */
public class MainActivityController {

    private static final String TAG = "MainActivityController";

    public static void startControllerRole(MainActivity act) {
        act.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);

        if (act.viewfinderOverlay != null) act.viewfinderOverlay.setVisibility(View.GONE);
        if (act.overlayContainer != null) act.overlayContainer.setVisibility(View.GONE);
        if (act.fpvHudOverlay != null) act.fpvHudOverlay.setVisibility(View.GONE);

        if (act.controlDashboardView != null) act.controlDashboardView.setVisibility(View.VISIBLE);
        if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.setVisibility(View.VISIBLE);
        }
        if (act.controllerTopLeftScroll != null) {
            act.controllerTopLeftScroll.setVisibility(View.VISIBLE);
            act.controllerTopLeftScroll.bringToFront();
        } else if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.bringToFront();
        }

        // Tự động kết nối UDP tới Robot nếu chưa kết nối
        SharedPreferences prefs = act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE);
        String savedUdp = prefs.getString("pref_udp_ip_port", "192.168.2.93:5001");
        if (savedUdp == null) savedUdp = "192.168.2.93:5001";

        if (!act.udpManager.isConnected) {
            String[] parts = savedUdp.split(":");
            String ip = parts[0].trim();
            int port = 5001;
            if (parts.length > 1) {
                try {
                    port = Integer.parseInt(parts[1].trim());
                } catch (Exception ignored) {}
            }
            act.udpManager.connect(ip, port);
        } else {
            updateUdpUiState(act, true, "Đã kết nối UDP tới " + savedUdp);
        }
        if (act.etUdpAddress != null && act.etUdpAddress.getText().toString().isEmpty()) {
            act.etUdpAddress.setText(savedUdp);
        }

        // Mặc định vào chế độ nhận luồng FPV từ xa (REMOTE)
        String savedSource = prefs.getString("pref_controller_cam_source", "REMOTE");
        if ("LOCAL".equals(savedSource)) {
            switchToLocalCamMode(act);
        } else {
            switchToRemoteFpvMode(act, null);
        }
    }

    public static void switchToLocalCamMode(MainActivity act) {
        act.controllerCamSource = "LOCAL";
        act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE)
                .edit().putString("pref_controller_cam_source", "LOCAL").apply();

        if (act.remoteMjpegView != null) {
            act.remoteMjpegView.stopStream();
            act.remoteMjpegView.setVisibility(View.GONE);
        }

        if (act.previewView != null) act.previewView.setVisibility(View.VISIBLE);
        if (act.controllerLocalCamBar != null) {
            act.controllerLocalCamBar.setVisibility(View.VISIBLE);
            act.controllerLocalCamBar.bringToFront();
        }
        if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.setVisibility(View.VISIBLE);
        }
        if (act.controllerTopLeftScroll != null) {
            act.controllerTopLeftScroll.setVisibility(View.VISIBLE);
            act.controllerTopLeftScroll.bringToFront();
        } else if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.bringToFront();
        }

        updateControllerLayoutDimensions(act);

        if (act.allPermissionsGranted()) {
            act.startCamera();
        } else {
            act.requestPermissions();
        }
        if (!act.isStreaming || act.mjpegServer == null || !act.mjpegServer.isAlive()) {
            act.startStreaming();
        }
        updateControllerLocalIpDisplay(act);
        Toast.makeText(act, "Đang dùng Camera máy & phát stream cổng 8080", Toast.LENGTH_SHORT).show();
    }

    public static void switchToRemoteFpvMode(MainActivity act, String targetIp) {
        act.controllerCamSource = "REMOTE";
        act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE)
                .edit().putString("pref_controller_cam_source", "REMOTE").apply();

        try {
            if (act.cameraProvider != null) act.cameraProvider.unbindAll();
            act.camera = null;
        } catch (Exception ignored) {}

        if (act.previewView != null) act.previewView.setVisibility(View.GONE);
        if (act.controllerLocalCamBar != null) {
            act.controllerLocalCamBar.setVisibility(View.GONE);
        }
        if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.setVisibility(View.VISIBLE);
        }
        if (act.controllerTopLeftScroll != null) {
            act.controllerTopLeftScroll.setVisibility(View.VISIBLE);
            act.controllerTopLeftScroll.bringToFront();
        } else if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.bringToFront();
        }

        if (!act.isStreaming || act.mjpegServer == null || !act.mjpegServer.isAlive()) {
            act.startStreaming();
        }

        if (act.remoteMjpegView != null) {
            act.remoteMjpegView.setVisibility(View.VISIBLE);
            updateControllerLayoutDimensions(act);
            act.remoteMjpegView.startStream(targetIp);
        }
    }

    public static LinearLayout createControllerLocalCamBar(MainActivity act) {
        LinearLayout bar = new LinearLayout(act);
        bar.setId(View.generateViewId());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
        );
        lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        lp.addRule(RelativeLayout.ALIGN_PARENT_END);
        lp.setMargins(0, MainActivityUiHelpers.dp(act, 10f), MainActivityUiHelpers.dp(act, 14f), 0);
        bar.setLayoutParams(lp);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 26f));
        bg.setColor(Color.parseColor("#F5FFFFFF"));
        bg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#E2E8F0"));
        bar.setBackground(bg);
        bar.setElevation((float) MainActivityUiHelpers.dp(act, 6f));
        bar.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 5f),
                MainActivityUiHelpers.dp(act, 10f),
                MainActivityUiHelpers.dp(act, 5f)
        );
        bar.setVisibility(View.GONE);

        act.tvControllerLocalIp = new TextView(act);
        act.tvControllerLocalIp.setText("Camera IP: Đang lấy...");
        act.tvControllerLocalIp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        act.tvControllerLocalIp.setIncludeFontPadding(false);
        act.tvControllerLocalIp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        act.tvControllerLocalIp.setTextColor(Color.parseColor("#0F172A"));
        act.tvControllerLocalIp.setPadding(0, 0, MainActivityUiHelpers.dp(act, 8f), 0);
        bar.addView(act.tvControllerLocalIp);

        TextView btnSwitchToFpv = new TextView(act);
        btnSwitchToFpv.setText("FPV từ xa");
        btnSwitchToFpv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        btnSwitchToFpv.setIncludeFontPadding(false);
        btnSwitchToFpv.setTypeface(Typeface.DEFAULT_BOLD);
        btnSwitchToFpv.setTextColor(Color.WHITE);
        btnSwitchToFpv.setGravity(Gravity.CENTER);

        GradientDrawable fpvBg = new GradientDrawable();
        fpvBg.setShape(GradientDrawable.RECTANGLE);
        fpvBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 16f));
        fpvBg.setColor(Color.parseColor("#1D5CE5"));
        btnSwitchToFpv.setBackground(fpvBg);
        btnSwitchToFpv.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 5f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 5f)
        );
        btnSwitchToFpv.setOnClickListener(v -> switchToRemoteFpvMode(act, null));
        bar.addView(btnSwitchToFpv);

        View spacer = new View(act);
        spacer.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 6f), 1));
        bar.addView(spacer);

        TextView btnFlipCam = new TextView(act);
        btnFlipCam.setText("Đổi camera");
        btnFlipCam.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        btnFlipCam.setIncludeFontPadding(false);
        btnFlipCam.setTypeface(Typeface.DEFAULT_BOLD);
        btnFlipCam.setTextColor(Color.parseColor("#0F172A"));
        btnFlipCam.setGravity(Gravity.CENTER);

        GradientDrawable flipBg = new GradientDrawable();
        flipBg.setShape(GradientDrawable.RECTANGLE);
        flipBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 16f));
        flipBg.setColor(Color.WHITE);
        flipBg.setStroke(MainActivityUiHelpers.dp(act, 1.2f), Color.parseColor("#CBD5E1"));
        btnFlipCam.setBackground(flipBg);
        btnFlipCam.setPadding(
                MainActivityUiHelpers.dp(act, 10f),
                MainActivityUiHelpers.dp(act, 5f),
                MainActivityUiHelpers.dp(act, 10f),
                MainActivityUiHelpers.dp(act, 5f)
        );
        btnFlipCam.setOnClickListener(v -> act.switchCamera());
        bar.addView(btnFlipCam);

        return bar;
    }

    public static HorizontalScrollView createControllerTopLeftBar(MainActivity act) {
        HorizontalScrollView scroll = new HorizontalScrollView(act);
        scroll.setId(View.generateViewId());
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setFillViewport(false);

        RelativeLayout.LayoutParams lp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.WRAP_CONTENT,
                RelativeLayout.LayoutParams.WRAP_CONTENT
        );
        lp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
        lp.addRule(RelativeLayout.ALIGN_PARENT_START);
        lp.setMargins(MainActivityUiHelpers.dp(act, 10f), MainActivityUiHelpers.dp(act, 8f), 0, 0);
        scroll.setLayoutParams(lp);

        LinearLayout bar = new LinearLayout(act);
        bar.setId(View.generateViewId());
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
        ));

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 26f));
        bg.setColor(Color.parseColor("#F5FFFFFF"));
        bg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#E2E8F0"));
        bar.setBackground(bg);
        bar.setElevation((float) MainActivityUiHelpers.dp(act, 6f));
        bar.setPadding(
                MainActivityUiHelpers.dp(act, 10f),
                MainActivityUiHelpers.dp(act, 5f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 5f)
        );
        scroll.addView(bar);
        scroll.setVisibility(View.GONE);
        act.controllerTopLeftBar = bar;
        act.controllerTopLeftScroll = scroll;

        // 1. Nút Cài đặt
        TextView btnSettings = new TextView(act);
        btnSettings.setTag("ctrl_btn_settings");
        btnSettings.setText("⚙️ Cài đặt");
        btnSettings.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        btnSettings.setIncludeFontPadding(false);
        btnSettings.setTypeface(Typeface.DEFAULT_BOLD);
        btnSettings.setTextColor(Color.parseColor("#0F172A"));
        btnSettings.setGravity(Gravity.CENTER);
        btnSettings.setSingleLine(true);

        GradientDrawable setBg = new GradientDrawable();
        setBg.setShape(GradientDrawable.RECTANGLE);
        setBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        setBg.setColor(Color.WHITE);
        setBg.setStroke(MainActivityUiHelpers.dp(act, 1.3f), Color.parseColor("#CBD5E1"));
        btnSettings.setBackground(setBg);
        btnSettings.setPadding(
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f),
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f)
        );
        btnSettings.setOnClickListener(v -> {
            if (act.controlDashboardView != null) {
                act.controlDashboardView.showParametersBottomSheet();
            }
        });
        bar.addView(btnSettings);

        View sp1 = new View(act);
        sp1.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 6f), 1));
        bar.addView(sp1);

        // 2. Nút Chọn vai trò thiết bị
        TextView btnRole = new TextView(act);
        btnRole.setTag("ctrl_btn_role");
        btnRole.setText("🔄 Vai trò");
        btnRole.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        btnRole.setIncludeFontPadding(false);
        btnRole.setTypeface(Typeface.DEFAULT_BOLD);
        btnRole.setTextColor(Color.parseColor("#0F172A"));
        btnRole.setGravity(Gravity.CENTER);
        btnRole.setSingleLine(true);

        GradientDrawable roleBg = new GradientDrawable();
        roleBg.setShape(GradientDrawable.RECTANGLE);
        roleBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        roleBg.setColor(Color.WHITE);
        roleBg.setStroke(MainActivityUiHelpers.dp(act, 1.3f), Color.parseColor("#CBD5E1"));
        btnRole.setBackground(roleBg);
        btnRole.setPadding(
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f),
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f)
        );
        btnRole.setOnClickListener(v -> act.showRoleSelection());
        bar.addView(btnRole);

        View sp2 = new View(act);
        sp2.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 10f), 1));
        bar.addView(sp2);

        // 3. Cụm điều khiển IP UDP của Robot
        TextView tvUdpLabel = new TextView(act);
        tvUdpLabel.setText("UDP");
        tvUdpLabel.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tvUdpLabel.setTextColor(Color.parseColor("#475569"));
        tvUdpLabel.setSingleLine(true);
        tvUdpLabel.setPadding(0, 0, MainActivityUiHelpers.dp(act, 6f), 0);
        // (Nhãn UDP gộp vào chip kết nối)

        SharedPreferences prefs = act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE);
        String savedUdp = prefs.getString("pref_udp_ip_port", "192.168.2.93:5001");
        if (savedUdp == null) savedUdp = "192.168.2.93:5001";

        act.etUdpAddress = new EditText(act);
        act.etUdpAddress.setText(savedUdp);
        act.etUdpAddress.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        act.etUdpAddress.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        act.etUdpAddress.setTextColor(Color.parseColor("#0F172A"));

        GradientDrawable ipEtBg = new GradientDrawable();
        ipEtBg.setShape(GradientDrawable.RECTANGLE);
        ipEtBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 16f));
        ipEtBg.setColor(Color.parseColor("#F1F5F9"));
        ipEtBg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#CBD5E1"));
        act.etUdpAddress.setBackground(ipEtBg);
        act.etUdpAddress.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 2f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 2f)
        );
        act.etUdpAddress.setLayoutParams(new LinearLayout.LayoutParams(
                MainActivityUiHelpers.dp(act, 136f),
                MainActivityUiHelpers.dp(act, 30f)
        ));
        act.etUdpAddress.setSingleLine(true);
        act.etUdpAddress.setGravity(Gravity.CENTER_VERTICAL);
        act.etUdpAddress.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        act.etUdpAddress.setImeOptions(EditorInfo.IME_ACTION_DONE);
        // IP:Port chỉnh trong panel riêng (showConnectionPanel); EditText giữ làm model

        View sp3 = new View(act);
        sp3.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 6f), 1));
        bar.addView(sp3);

        act.btnConnectUdp = new TextView(act);
        act.btnConnectUdp.setText("Nối");
        act.btnConnectUdp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        act.btnConnectUdp.setIncludeFontPadding(false);
        act.btnConnectUdp.setTypeface(Typeface.DEFAULT_BOLD);
        act.btnConnectUdp.setTextColor(Color.WHITE);
        act.btnConnectUdp.setGravity(Gravity.CENTER);
        act.btnConnectUdp.setSingleLine(true);

        GradientDrawable connBg = new GradientDrawable();
        connBg.setShape(GradientDrawable.RECTANGLE);
        connBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        connBg.setColor(Color.parseColor("#1D5CE5"));
        act.btnConnectUdp.setBackground(connBg);
        act.btnConnectUdp.setPadding(
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f),
                MainActivityUiHelpers.dp(act, 13f),
                MainActivityUiHelpers.dp(act, 7f)
        );
        act.btnConnectUdp.setOnClickListener(v -> toggleUdpConnection(act));
        bar.addView(act.btnConnectUdp);

        View sp4 = new View(act);
        sp4.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 8f), 1));
        bar.addView(sp4);

        act.tvUdpStatusBadge = new TextView(act);
        act.tvUdpStatusBadge.setText("Chưa nối");
        act.tvUdpStatusBadge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f);
        act.tvUdpStatusBadge.setIncludeFontPadding(false);
        act.tvUdpStatusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        act.tvUdpStatusBadge.setTextColor(Color.parseColor("#0F172A"));
        act.tvUdpStatusBadge.setSingleLine(true);
        act.tvUdpStatusBadge.setPadding(MainActivityUiHelpers.dp(act, 4f), 0, MainActivityUiHelpers.dp(act, 4f), 0);
        act.tvUdpStatusBadge.setOnClickListener(v -> showConnectionPanel(act));
        act.tvUdpStatusBadge.setFocusable(true);
        act.tvUdpStatusBadge.setMinHeight(MainActivityUiHelpers.dp(act, 32f));
        act.tvUdpStatusBadge.setGravity(Gravity.CENTER_VERTICAL);
        act.tvUdpStatusBadge.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        act.tvUdpStatusBadge.setMaxWidth(MainActivityUiHelpers.dp(act, 170f));
        act.tvUdpStatusBadge.setContentDescription("Kết nối UDP, chạm để mở cài đặt IP và Port");
        styleConnectionChip(act, act.udpManager.isConnected);
        // Chip đặt trước nút Nối/Ngắt để trạng thái luôn thấy ngay
        bar.addView(act.tvUdpStatusBadge, bar.indexOfChild(act.btnConnectUdp));
        View spChip = new View(act);
        spChip.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(act, 6f), 1));
        bar.addView(spChip, bar.indexOfChild(act.btnConnectUdp));

        act.udpManager.setOnPermissionChanged((mode, reason) -> {
            if (reason != null && !reason.isEmpty() && act.controlDashboardView != null) {
                act.controlDashboardView.updatePermissionStatusText(reason);
            }
        });

        return scroll;
    }

    public static void toggleUdpConnection(MainActivity act) {
        if (act.udpManager.isConnected) {
            act.udpManager.disconnect();
            updateUdpUiState(act, false, "Đã ngắt kết nối UDP");
            Toast.makeText(act, "Đã ngắt kết nối UDP", Toast.LENGTH_SHORT).show();
        } else {
            String raw = act.etUdpAddress != null ? act.etUdpAddress.getText().toString().trim() : "";
            if (raw.isEmpty()) return;
            String[] parts = raw.split(":");
            String ip = parts[0].trim();
            int port = 5001;
            if (parts.length > 1) {
                try {
                    port = Integer.parseInt(parts[1].trim());
                } catch (Exception ignored) {}
            }

            act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE)
                    .edit().putString("pref_udp_ip_port", ip + ":" + port).apply();

            act.udpManager.connect(ip, port);
            updateUdpUiState(act, true, "Đã kết nối UDP tới " + ip + ":" + port);
            Toast.makeText(act, "Đang kết nối UDP tới " + ip + ":" + port, Toast.LENGTH_SHORT).show();
        }
    }

    public static void updateUdpUiState(MainActivity act, boolean connected, String statusText) {
        act.runOnUiThread(() -> {
            if (act.btnConnectUdp != null) {
                act.btnConnectUdp.setText(connected ? "Ngắt" : "Nối");
                if (act.btnConnectUdp.getBackground() instanceof GradientDrawable) {
                    ((GradientDrawable) act.btnConnectUdp.getBackground()).setColor(
                            connected ? Color.parseColor("#DC2626") : Color.parseColor("#1D5CE5")
                    );
                }
            }
            if (act.tvUdpStatusBadge != null) {
                styleConnectionChip(act, connected);
                if (!MainActivityUiHelpers.isReducedMotion(act)) {
                    MainActivityUiHelpers.pulseView(act.tvUdpStatusBadge);
                }
            }
            if (act.controlDashboardView != null) {
                act.controlDashboardView.updateUdpBannerState(connected, statusText);
            }
        });
    }

    /** Chip kết nối: chấm trạng thái + địa chỉ, luôn hiển thị ở thanh trên. */
    static void styleConnectionChip(MainActivity act, boolean connected) {
        if (act.tvUdpStatusBadge == null) return;
        String addr = act.etUdpAddress != null ? act.etUdpAddress.getText().toString().trim() : "";
        if (addr.isEmpty()) addr = "Chưa cấu hình";
        act.tvUdpStatusBadge.setText((connected ? "● Robot: " : "○ Robot: ") + addr);
        act.tvUdpStatusBadge.setTextColor(connected ? Color.parseColor("#15803D") : Color.parseColor("#475569"));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 16f));
        bg.setColor(connected ? Color.parseColor("#DCFCE7") : Color.parseColor("#F1F5F9"));
        bg.setStroke(MainActivityUiHelpers.dp(act, 1f), connected ? Color.parseColor("#86EFAC") : Color.parseColor("#CBD5E1"));
        act.tvUdpStatusBadge.setBackground(bg);
        act.tvUdpStatusBadge.setPadding(
                MainActivityUiHelpers.dp(act, 12f), MainActivityUiHelpers.dp(act, 6f),
                MainActivityUiHelpers.dp(act, 12f), MainActivityUiHelpers.dp(act, 6f));
    }

    /** Panel riêng cài đặt IP/Port + quyền điều khiển (hỗ trợ bàn phím, cuộn). */
    public static void showConnectionPanel(MainActivity act) {
        android.app.Dialog dialog = new android.app.Dialog(act);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setSoftInputMode(
                    android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                            | android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
        int p = MainActivityUiHelpers.dp(act, 20f);
        android.widget.ScrollView scroll = new android.widget.ScrollView(act);
        LinearLayout card = new LinearLayout(act);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(p, p, p, p);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 22f));
        bg.setColor(Color.WHITE);
        card.setBackground(bg);
        scroll.addView(card);

        TextView title = new TextView(act);
        title.setText("Kết nối Robot (UDP)");
        title.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15.5f);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(Color.parseColor("#0F172A"));
        card.addView(title);

        TextView state = new TextView(act);
        boolean connected = act.udpManager.isConnected;
        state.setText(connected ? "● Đang kết nối" : "○ Chưa kết nối");
        state.setTextColor(connected ? Color.parseColor("#15803D") : Color.parseColor("#64748B"));
        state.setPadding(0, MainActivityUiHelpers.dp(act, 4f), 0, MainActivityUiHelpers.dp(act, 12f));
        card.addView(state);

        String raw = act.etUdpAddress != null ? act.etUdpAddress.getText().toString().trim() : "";
        String[] parts = raw.split(":");
        EditText etIp = panelField(act, card, "Địa chỉ IP", parts.length > 0 ? parts[0] : "",
                InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etIp.setImeOptions(EditorInfo.IME_ACTION_NEXT);

        // Hàng nút gõ nhanh cho IP (bọc HorizontalScrollView để không tràn trên điện thoại nhỏ)
        HorizontalScrollView ipQuickScroll = new HorizontalScrollView(act);
        ipQuickScroll.setHorizontalScrollBarEnabled(false);
        ipQuickScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout ipQuickRow = new LinearLayout(act);
        ipQuickRow.setOrientation(LinearLayout.HORIZONTAL);
        ipQuickRow.setPadding(0, MainActivityUiHelpers.dp(act, 6f), 0, MainActivityUiHelpers.dp(act, 8f));

        TextView btnQuickDot = createQuickChip(act, "  .  ", () -> {
            int start = Math.max(etIp.getSelectionStart(), 0);
            int end = Math.max(etIp.getSelectionEnd(), 0);
            etIp.getText().replace(Math.min(start, end), Math.max(start, end), ".", 0, 1);
        });
        TextView btnQuickPrefix = createQuickChip(act, "192.168.2.", () -> {
            etIp.setText("192.168.2.");
            etIp.setSelection(etIp.getText().length());
        });
        TextView btnQuickPi = createQuickChip(act, "192.168.2.93", () -> {
            etIp.setText("192.168.2.93");
            etIp.setSelection(etIp.getText().length());
        });
        TextView btnQuickCam = createQuickChip(act, "192.168.2.80", () -> {
            etIp.setText("192.168.2.80");
            etIp.setSelection(etIp.getText().length());
        });
        TextView btnQuickClear = createQuickChip(act, "Xóa", () -> {
            etIp.setText("");
        });

        ipQuickRow.addView(btnQuickDot);
        ipQuickRow.addView(createHorizontalSpacer(act, 6f));
        ipQuickRow.addView(btnQuickPrefix);
        ipQuickRow.addView(createHorizontalSpacer(act, 6f));
        ipQuickRow.addView(btnQuickPi);
        ipQuickRow.addView(createHorizontalSpacer(act, 6f));
        ipQuickRow.addView(btnQuickCam);
        ipQuickRow.addView(createHorizontalSpacer(act, 6f));
        ipQuickRow.addView(btnQuickClear);
        ipQuickScroll.addView(ipQuickRow);
        card.addView(ipQuickScroll);

        EditText etPort = panelField(act, card, "Port", parts.length > 1 ? parts[1] : "5001",
                InputType.TYPE_CLASS_NUMBER);
        etPort.setImeOptions(EditorInfo.IME_ACTION_DONE);

        TextView perm = panelButton(act, "Quyền điều khiển: đổi chế độ", false);
        perm.setOnClickListener(v -> {
            RobotUdpManager.ControlPermission nextMode = act.udpManager.cyclePermissionMode();
            String msg;
            switch (nextMode) {
                case MASTER: msg = "Quyền Độc quyền (Master)"; break;
                case VIEWER: msg = "Quyền Chỉ xem (Viewer)"; break;
                case AUTO:
                default: msg = "Quyền Tự động"; break;
            }
            perm.setText("Quyền: " + msg);
        });
        card.addView(perm);

        LinearLayout row = new LinearLayout(act);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, MainActivityUiHelpers.dp(act, 12f), 0, 0);
        TextView close = panelButton(act, "Đóng", false);
        close.setOnClickListener(v -> dialog.dismiss());
        TextView action = panelButton(act, connected ? "Kết nối lại" : "Kết nối", true);
        action.setOnClickListener(v -> {
            String ip = etIp.getText().toString().trim();
            String port = etPort.getText().toString().trim();
            if (ip.isEmpty()) { etIp.setError("Nhập IP"); return; }
            int portNum;
            try { portNum = Integer.parseInt(port); } catch (Exception e) { portNum = -1; }
            if (portNum <= 0 || portNum > 65535) { etPort.setError("Port 1-65535"); return; }
            if (act.etUdpAddress != null) act.etUdpAddress.setText(ip + ":" + portNum);
            act.getSharedPreferences("robot_app_prefs", Context.MODE_PRIVATE)
                    .edit().putString("pref_udp_ip_port", ip + ":" + portNum).apply();
            act.udpManager.connect(ip, portNum);
            updateUdpUiState(act, true, "Đã kết nối UDP tới " + ip + ":" + portNum);
            Toast.makeText(act, "Đang kết nối UDP tới " + ip + ":" + portNum, Toast.LENGTH_SHORT).show();
            dialog.dismiss();
        });
        LinearLayout.LayoutParams half = new LinearLayout.LayoutParams(0, MainActivityUiHelpers.dp(act, 48f), 1f);
        half.rightMargin = MainActivityUiHelpers.dp(act, 8f);
        row.addView(close, half);
        row.addView(action, new LinearLayout.LayoutParams(0, MainActivityUiHelpers.dp(act, 48f), 1f));
        card.addView(row);

        dialog.setContentView(scroll);
        if (dialog.getWindow() != null) {
            int w = Math.min(act.getResources().getDisplayMetrics().widthPixels - MainActivityUiHelpers.dp(act, 32f),
                    MainActivityUiHelpers.dp(act, 420f));
            dialog.getWindow().setLayout(w, android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
        dialog.show();
    }

    private static EditText panelField(MainActivity act, LinearLayout parent, String label, String value, int inputType) {
        TextView tv = new TextView(act);
        tv.setText(label);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12f);
        tv.setTextColor(Color.parseColor("#64748B"));
        tv.setPadding(0, MainActivityUiHelpers.dp(act, 6f), 0, MainActivityUiHelpers.dp(act, 4f));
        parent.addView(tv);
        EditText et = new EditText(act);
        et.setText(value);
        et.setSingleLine(true);
        et.setInputType(inputType);
        et.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 14.5f);
        et.setTypeface(Typeface.MONOSPACE);
        et.setTextColor(Color.parseColor("#0F172A"));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 12f));
        bg.setColor(Color.parseColor("#F1F5F9"));
        bg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#CBD5E1"));
        et.setBackground(bg);
        int ph = MainActivityUiHelpers.dp(act, 12f);
        et.setPadding(ph, 0, ph, 0);
        parent.addView(et, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, MainActivityUiHelpers.dp(act, 48f)));
        return et;
    }

    private static TextView panelButton(MainActivity act, String text, boolean primary) {
        TextView b = new TextView(act);
        b.setText(text);
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 13f);
        b.setIncludeFontPadding(false);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setGravity(Gravity.CENTER);
        b.setFocusable(true);
        b.setClickable(true);
        b.setMinHeight(MainActivityUiHelpers.dp(act, 48f));
        b.setTextColor(primary ? Color.WHITE : Color.parseColor("#0F172A"));
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 14f));
        bg.setColor(primary ? Color.parseColor("#1D5CE5") : Color.WHITE);
        if (!primary) bg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#CBD5E1"));
        b.setBackground(bg);
        return b;
    }

    private static TextView createQuickChip(Context ctx, String text, Runnable onClick) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        tv.setIncludeFontPadding(false);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(Color.parseColor("#1E40AF"));
        tv.setGravity(Gravity.CENTER);

        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(ctx, 12f));
        bg.setColor(Color.parseColor("#EFF6FF"));
        bg.setStroke(MainActivityUiHelpers.dp(ctx, 1f), Color.parseColor("#BFDBFE"));
        tv.setBackground(bg);

        tv.setPadding(
                MainActivityUiHelpers.dp(ctx, 8f),
                MainActivityUiHelpers.dp(ctx, 4f),
                MainActivityUiHelpers.dp(ctx, 8f),
                MainActivityUiHelpers.dp(ctx, 4f)
        );
        tv.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        return tv;
    }

    private static View createHorizontalSpacer(Context ctx, float dp) {
        View v = new View(ctx);
        v.setLayoutParams(new LinearLayout.LayoutParams(MainActivityUiHelpers.dp(ctx, dp), 1));
        return v;
    }

    public static void updateControllerLocalIpDisplay(MainActivity act) {
        String ip = MainActivityStreamer.getWifiIpAddress(act);
        act.runOnUiThread(() -> {
            if (act.tvControllerLocalIp != null) {
                if (ip != null) {
                    act.tvControllerLocalIp.setText("Camera: " + ip + ":8080");
                    act.tvControllerLocalIp.setTextColor(Color.parseColor("#0F172A"));
                } else {
                    act.tvControllerLocalIp.setText("Chưa có WiFi");
                    act.tvControllerLocalIp.setTextColor(Color.parseColor("#DC2626"));
                }
            }
        });
    }

    public static void updateControllerLayoutDimensions(MainActivity act) {
        if (act.currentRole != MainActivity.AppRole.CONTROLLER) return;
        DisplayMetrics dm = act.getResources().getDisplayMetrics();
        int w = dm.widthPixels;
        int h = dm.heightPixels;
        float density = dm.density > 0f ? dm.density : 2.5f;
        float wDp = w / density;
        float hDp = h / density;
        boolean isLandscape = w > h;
        boolean isCompactPhone = wDp < 720f || hDp < 460f;
        boolean isVeryNarrow = wDp < 420f;

        RelativeLayout.LayoutParams fullScreenLp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
        );

        boolean isLocalCam = "LOCAL".equals(act.controllerCamSource);
        if (isLocalCam) {
            if (act.previewView != null) {
                act.previewView.setLayoutParams(fullScreenLp);
                act.previewView.setVisibility(View.VISIBLE);
            }
            if (act.remoteMjpegView != null) {
                act.remoteMjpegView.setVisibility(View.GONE);
            }
            if (act.controllerLocalCamBar != null) {
                act.controllerLocalCamBar.setVisibility(View.VISIBLE);
                act.controllerLocalCamBar.bringToFront();
            }
        } else {
            if (act.remoteMjpegView != null) {
                act.remoteMjpegView.setLayoutParams(fullScreenLp);
                act.remoteMjpegView.setVisibility(View.VISIBLE);
            }
            if (act.previewView != null) {
                act.previewView.setVisibility(View.GONE);
            }
            if (act.controllerLocalCamBar != null) {
                act.controllerLocalCamBar.setVisibility(View.GONE);
            }
        }

        if (act.remoteMjpegView != null) {
            act.remoteMjpegView.updateOrientation(isLandscape);
        }

        // Thu gọn & căn chỉnh thanh TopLeftBar chia đúng 50% bề rộng -> KHÔNG BAO GIỜ đụng thanh Camera bên phải
        float minSideDp = Math.min(wDp, hDp);
        boolean isPhoneDevice = (minSideDp < 580f);
        float uiScale = isLandscape
                ? Math.max(0.68f, Math.min(1.06f, Math.min(wDp / 900f, hDp / 460f)))
                : Math.max(0.72f, Math.min(1.06f, wDp / 430f));
        int barSide = MainActivityUiHelpers.dp(act, isPhoneDevice ? 8f : Math.round(12f * uiScale));
        int barTop = MainActivityUiHelpers.dp(act, isPhoneDevice ? 6f : 8f);
        int rowGap = MainActivityUiHelpers.dp(act, isPhoneDevice ? 6f : 8f);
        int bar1H = MainActivityUiHelpers.dp(act, isPhoneDevice ? 36f : Math.round(42f * uiScale));

        View containerBar = act.controllerTopLeftScroll != null ? act.controllerTopLeftScroll : act.controllerTopLeftBar;
        if (containerBar != null) {
            RelativeLayout.LayoutParams tlp = (RelativeLayout.LayoutParams) containerBar.getLayoutParams();
            if (tlp != null) {
                if (isLandscape) {
                    tlp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                    tlp.addRule(RelativeLayout.ALIGN_PARENT_START);
                    tlp.setMargins(barSide, barTop, 0, 0);
                    tlp.width = Math.max(MainActivityUiHelpers.dp(act, 150f), (w - barSide * 2 - rowGap) / 2);
                } else {
                    tlp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                    tlp.addRule(RelativeLayout.ALIGN_PARENT_START);
                    tlp.setMargins(barSide, barTop, barSide, 0);
                    tlp.width = RelativeLayout.LayoutParams.MATCH_PARENT;
                }
                containerBar.setLayoutParams(tlp);
            }
            if (act.controllerTopLeftBar != null) {
                int bpH = MainActivityUiHelpers.dp(act, isPhoneDevice ? 6f : Math.round(10f * uiScale));
                int bpV = MainActivityUiHelpers.dp(act, 3f);
                act.controllerTopLeftBar.setPadding(bpH, bpV, bpH, bpV);
                act.controllerTopLeftBar.setMinimumHeight(bar1H);
            }

            float txtDp = isVeryNarrow ? 9.5f : (isPhoneDevice ? Math.max(9.5f, 10.5f * uiScale) : Math.max(10.5f, 11.5f * uiScale));
            int btnPadH = MainActivityUiHelpers.dp(act, isVeryNarrow ? 6f : (isPhoneDevice ? 8f : Math.round(11f * uiScale)));
            int btnPadV = MainActivityUiHelpers.dp(act, isPhoneDevice ? 4f : Math.round(5.5f * uiScale));

            View vSettings = act.controllerTopLeftBar != null ? act.controllerTopLeftBar.findViewWithTag("ctrl_btn_settings") : null;
            if (vSettings instanceof TextView) {
                TextView tv = (TextView) vSettings;
                tv.setText(isVeryNarrow ? "⚙ Cài đặt" : "⚙️ Cài đặt");
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, txtDp);
                tv.setIncludeFontPadding(false);
                tv.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            }
            View vRole = act.controllerTopLeftBar != null ? act.controllerTopLeftBar.findViewWithTag("ctrl_btn_role") : null;
            if (vRole instanceof TextView) {
                TextView tv = (TextView) vRole;
                tv.setText("🔄 Vai trò");
                tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, txtDp);
                tv.setIncludeFontPadding(false);
                tv.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            }
            if (act.btnConnectUdp != null) {
                act.btnConnectUdp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, txtDp);
                act.btnConnectUdp.setIncludeFontPadding(false);
                act.btnConnectUdp.setPadding(btnPadH, btnPadV, btnPadH, btnPadV);
            }
            if (act.tvUdpStatusBadge != null) {
                act.tvUdpStatusBadge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, Math.max(9.0f, txtDp - 0.5f));
                act.tvUdpStatusBadge.setIncludeFontPadding(false);
                act.tvUdpStatusBadge.setMinHeight(MainActivityUiHelpers.dp(act, isPhoneDevice ? 26f : 29f));
                int maxChipW = isVeryNarrow
                        ? MainActivityUiHelpers.dp(act, 88f)
                        : (isPhoneDevice ? MainActivityUiHelpers.dp(act, 118f) : MainActivityUiHelpers.dp(act, 165f));
                act.tvUdpStatusBadge.setMaxWidth(maxChipW);
                int chipPadH = MainActivityUiHelpers.dp(act, isVeryNarrow ? 5f : (isPhoneDevice ? 7f : 10f));
                int chipPadV = MainActivityUiHelpers.dp(act, isPhoneDevice ? 3f : 4f);
                act.tvUdpStatusBadge.setPadding(chipPadH, chipPadV, chipPadH, chipPadV);
            }
        }

        RelativeLayout.LayoutParams dashLp = new RelativeLayout.LayoutParams(
                RelativeLayout.LayoutParams.MATCH_PARENT,
                RelativeLayout.LayoutParams.MATCH_PARENT
        );
        if (act.controlDashboardView != null) {
            act.controlDashboardView.setLayoutParams(dashLp);
            act.controlDashboardView.setLocalCamBarVisible(isLocalCam);
            act.controlDashboardView.applyControlSizes(w, h);
            act.controlDashboardView.setVisibility(View.VISIBLE);
            act.controlDashboardView.bringToFront();
        }

        if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.setVisibility(View.VISIBLE);
        }
        if (act.controllerTopLeftScroll != null) {
            act.controllerTopLeftScroll.setVisibility(View.VISIBLE);
            act.controllerTopLeftScroll.bringToFront();
        } else if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.bringToFront();
        }
        if (isLocalCam && act.controllerLocalCamBar != null) {
            RelativeLayout.LayoutParams camLp = (RelativeLayout.LayoutParams) act.controllerLocalCamBar.getLayoutParams();
            if (camLp != null) {
                if (isLandscape) {
                    camLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                    camLp.addRule(RelativeLayout.ALIGN_PARENT_END);
                    camLp.topMargin = barTop;
                    camLp.rightMargin = barSide;
                    camLp.leftMargin = 0;
                    camLp.width = Math.max(MainActivityUiHelpers.dp(act, 150f), (w - barSide * 2 - rowGap) / 2);
                } else {
                    camLp.addRule(RelativeLayout.ALIGN_PARENT_TOP);
                    camLp.addRule(RelativeLayout.ALIGN_PARENT_START);
                    camLp.topMargin = barTop + bar1H + rowGap;
                    camLp.leftMargin = barSide;
                    camLp.rightMargin = barSide;
                    camLp.width = RelativeLayout.LayoutParams.MATCH_PARENT;
                }
                act.controllerLocalCamBar.setLayoutParams(camLp);
            }
            act.controllerLocalCamBar.setMinimumHeight(bar1H);
            act.controllerLocalCamBar.setVisibility(View.VISIBLE);
            act.controllerLocalCamBar.bringToFront();
        }
    }

    public static void sendHttpCommandToStreamer(MainActivity act, String endpoint) {
        SharedPreferences prefs = act.getSharedPreferences("robot_remote_cam_prefs", Context.MODE_PRIVATE);
        String camIp = prefs.getString("remote_cam_ip", "192.168.2.80:8080");
        if (camIp == null) camIp = "192.168.2.80:8080";

        String host = (camIp.startsWith("http://") || camIp.startsWith("https://")) ? camIp : "http://" + camIp;
        if (host.endsWith("/video.mjpeg")) host = host.substring(0, host.length() - 12);
        if (host.endsWith("/video")) host = host.substring(0, host.length() - 6);
        while (host.endsWith("/")) host = host.substring(0, host.length() - 1);
        final String cleanHost = host;

        new Thread(() -> {
            try {
                URL url = new URL(cleanHost + endpoint);
                HttpURLConnection conn = (HttpURLConnection) url.openConnection();
                conn.setConnectTimeout(1500);
                conn.setReadTimeout(1500);
                conn.getResponseCode();
                conn.disconnect();
            } catch (Exception e) {
                Log.w(TAG, "sendHttpCommandToStreamer error: " + e.getMessage());
            }
        }).start();
    }
}
