package com.robotcamera.app;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;

/**
 * Vai trò THIẾT BỊ STREAMING: máy chủ MJPEG 8080, IP WiFi, chia sẻ link stream.
 */
public class MainActivityStreamer {

    private static final String TAG = "MainActivityStreamer";

    public static void startStreamerRole(MainActivity act) {
        if (act.remoteMjpegView != null) {
            act.remoteMjpegView.stopStream();
            act.remoteMjpegView.setVisibility(View.GONE);
        }
        if (act.controlDashboardView != null) {
            act.controlDashboardView.setVisibility(View.GONE);
        }
        if (act.controllerLocalCamBar != null) {
            act.controllerLocalCamBar.setVisibility(View.GONE);
        }
        if (act.controllerTopLeftScroll != null) {
            act.controllerTopLeftScroll.setVisibility(View.GONE);
        } else if (act.controllerTopLeftBar != null) {
            act.controllerTopLeftBar.setVisibility(View.GONE);
        }

        // Camera toàn màn hình
        if (act.previewView != null) {
            act.previewView.setLayoutParams(new RelativeLayout.LayoutParams(
                    RelativeLayout.LayoutParams.MATCH_PARENT,
                    RelativeLayout.LayoutParams.MATCH_PARENT
            ));
            act.previewView.setVisibility(View.VISIBLE);
        }
        if (act.viewfinderOverlay != null) act.viewfinderOverlay.setVisibility(View.VISIBLE);
        if (act.overlayContainer != null) act.overlayContainer.setVisibility(View.VISIBLE);
        if (act.fpvHudOverlay != null) act.fpvHudOverlay.setVisibility(View.GONE);

        if (act.tvModeControl != null) {
            act.tvModeControl.setVisibility(View.GONE);
        }
        act.switchMode(MainActivity.CameraMode.PHOTO);

        act.requestPermissions();
        startStreaming(act);
        updateIpDisplay(act);
        GimbalBleManager.autoReconnectIfSaved(act);
        Toast.makeText(act, "Đã kích hoạt Thiết Bị Streaming!!!", Toast.LENGTH_SHORT).show();
    }

    public static void updateIpDisplay(MainActivity act) {
        String ip = getWifiIpAddress(act);
        act.runOnUiThread(() -> {
            if (act.tvIpDisplayBadge != null) {
                if (ip != null) {
                    act.tvIpDisplayBadge.setText("IP: " + ip);
                    act.tvIpDisplayBadge.setTextColor(Color.parseColor("#0F172A"));
                } else {
                    act.tvIpDisplayBadge.setText("Chưa kết nối WiFi!");
                    act.tvIpDisplayBadge.setTextColor(Color.parseColor("#DC2626"));
                }
            }
        });
    }

    public static void showStreamInfoDialog(MainActivity act) {
        String ip = getWifiIpAddress(act);
        if (ip == null) ip = "Chưa kết nối WiFi";
        String urlFpv = "http://" + ip + ":" + MainActivity.STREAM_PORT + "/video";
        String urlExportStream = "http://" + ip + ":" + MainActivity.EXPORT_PORT + "/video";
        String urlExportSnapshot = "http://" + ip + ":" + MainActivity.EXPORT_PORT + "/shot.jpg";

        int fps = (act.mjpegServer != null) ? act.mjpegServer.currentFps : 0;
        int clientsFpv = (act.mjpegServer != null) ? act.mjpegServer.getClientCount() : 0;
        int clientsExport = (act.exportServer != null) ? act.exportServer.getClientCount() : 0;
        boolean isRec = (act.exportServer != null && act.exportServer.isRecordingActive);

        String msg = "1. Luồng FPV Điều Khiển (Port " + MainActivity.STREAM_PORT + "):\n" + urlFpv + "\n" +
                "   • Người xem FPV: " + clientsFpv + " | FPS: " + fps + "\n\n" +
                "2. Cổng Realtime Cho Bên Khác Lấy Video (Port " + MainActivity.EXPORT_PORT + "):\n" +
                "   • Link Video: " + urlExportStream + "\n" +
                "   • Trạng thái: " + (isRec ? "🔴 ĐANG PHÁT VIDEO REALTIME (Đang quay)" : "⚪ Ở CHẾ ĐỘ CHỜ (Chỉ phát khi bật quay video)") + "\n" +
                "   • Số kết nối bên ngoài: " + clientsExport + "\n\n" +
                "Lưu ý: Cổng 8081 chỉ truyền tải khi bạn BẬT QUAY VIDEO để giữ xe luôn mát mẻ và không delay.";

        new AlertDialog.Builder(act)
                .setTitle("Thông tin truyền video & Port Realtime")
                .setMessage(msg)
                .setPositiveButton("Sao chép link Port 8081", (d, w) -> {
                    ClipboardManager clipboard = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
                    if (clipboard != null) {
                        ClipData clip = ClipData.newPlainText("Robot Export Stream URL", urlExportStream);
                        clipboard.setPrimaryClip(clip);
                    }
                    Toast.makeText(act, "Đã sao chép link Port 8081: " + urlExportStream, Toast.LENGTH_SHORT).show();
                })
                .setNeutralButton("Sao chép link FPV (8080)", (d, w) -> copyStreamUrlToClipboard(act))
                .setNegativeButton("Đóng", null)
                .show();
    }

    public static void copyStreamUrlToClipboard(MainActivity act) {
        String ip = getWifiIpAddress(act);
        if (ip != null) {
            String url = "http://" + ip + ":" + MainActivity.STREAM_PORT + "/video.mjpeg";
            ClipboardManager clipboard = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                ClipData clip = ClipData.newPlainText("Robot Camera Stream URL", url);
                clipboard.setPrimaryClip(clip);
            }
            Toast.makeText(act, "Đã sao chép liên kết stream: " + url, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(act, "Thiết bị chưa kết nối WiFi", Toast.LENGTH_SHORT).show();
        }
    }

    public static void startStreaming(MainActivity act) {
        try {
            if (act.mjpegServer != null && act.mjpegServer.isAlive()) {
                act.isStreaming = true;
                if (act.tvMotionLiveText != null) {
                    act.tvMotionLiveText.setText("• LIVE");
                    act.tvMotionLiveText.setTextColor(Color.parseColor("#15803D"));
                }
                return;
            }

            try {
                if (act.mjpegServer != null) act.mjpegServer.stop();
            } catch (Exception ignored) {}
            act.mjpegServer = null;

            try {
                if (act.exportServer != null) act.exportServer.stop();
            } catch (Exception ignored) {}
            act.exportServer = null;

            boolean started = false;
            ModelStorageManager.init(act.getApplicationContext());
            for (int attempt = 1; attempt <= 4; attempt++) {
                try {
                    act.mjpegServer = new MjpegServer(MainActivity.STREAM_PORT, act.getCacheDir());
                    act.mjpegServer.commandListener = act;
                    act.mjpegServer.targetOutputResolution = act.targetResolution;
                    act.mjpegServer.setOnFrameBitmap(bmp -> {
                        if (act.visualDistanceDetector != null && !bmp.isRecycled()) {
                            act.visualDistanceDetector.processBitmap(bmp);
                        }
                    });

                    // Khởi động cổng Export Realtime độc lập (8081)
                    try {
                        act.exportServer = new LiveExportServer(MainActivity.EXPORT_PORT, act.getCacheDir());
                        act.exportServer.start(60000, false);
                        act.mjpegServer.exportServer = act.exportServer;
                    } catch (Exception exExp) {
                        Log.w(TAG, "Lỗi bind export server cổng " + MainActivity.EXPORT_PORT + ": " + exExp.getMessage());
                    }

                    act.mjpegServer.start(60000, false);
                    started = true;
                    break;
                } catch (Exception e) {
                    Log.w(TAG, "Lỗi bind server cổng " + MainActivity.STREAM_PORT + " lần " + attempt + ": " + e.getMessage() + ", thử lại sau 200ms...");
                    try {
                        Thread.sleep(200);
                    } catch (Exception ignored) {}
                }
            }

            if (started) {
                act.isStreaming = true;
                try {
                    act.startService(new Intent(act, CameraStreamService.class));
                } catch (Throwable e) {
                    Log.w(TAG, "Không thể khởi động CameraStreamService: " + e.getMessage());
                }
                if (act.tvMotionLiveText != null) {
                    act.tvMotionLiveText.setText("• LIVE");
                    act.tvMotionLiveText.setTextColor(Color.parseColor("#15803D"));
                }
                Log.i(TAG, "MJPEG Server đã mở thành công trên cổng " + MainActivity.STREAM_PORT);
            } else {
                Log.e(TAG, "Không thể mở MJPEG Server trên cổng " + MainActivity.STREAM_PORT + " sau 4 lần thử");
            }
        } catch (Exception e) {
            Log.e(TAG, "Lỗi mở server: " + e.getMessage());
        }
    }

    public static void stopStreaming(MainActivity act) {
        try {
            if (act.mjpegServer != null) {
                act.mjpegServer.stop();
                act.mjpegServer = null;
            }
            if (act.exportServer != null) {
                act.exportServer.stop();
                act.exportServer = null;
            }
            act.isStreaming = false;
            try {
                act.stopService(new Intent(act, CameraStreamService.class));
            } catch (Throwable e) {
                Log.w(TAG, "Không thể dừng CameraStreamService: " + e.getMessage());
            }

            if (act.tvMotionLiveText != null) {
                act.tvMotionLiveText.setTextColor(Color.parseColor("#F5C518"));
            }
        } catch (Exception e) {
            Log.e(TAG, "Lỗi tắt server: " + e.getMessage());
        }
    }

    public static String getWifiIpAddress(Context ctx) {
        try {
            WifiManager wifiManager = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wifiManager != null) {
                WifiInfo wifiInfo = wifiManager.getConnectionInfo();
                int ipInt = wifiInfo != null ? wifiInfo.getIpAddress() : 0;
                if (ipInt != 0) {
                    String ip = String.format(
                            Locale.US,
                            "%d.%d.%d.%d",
                            ipInt & 0xFF,
                            (ipInt >> 8) & 0xFF,
                            (ipInt >> 16) & 0xFF,
                            (ipInt >> 24) & 0xFF
                    );
                    if (!"0.0.0.0".equals(ip)) return ip;
                }
            }

            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface networkInterface = interfaces.nextElement();
                if (!networkInterface.isUp() || networkInterface.isLoopback()) continue;
                Enumeration<InetAddress> addresses = networkInterface.getInetAddresses();
                while (addresses.hasMoreElements()) {
                    InetAddress address = addresses.nextElement();
                    if (address instanceof Inet4Address && !address.isLoopbackAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {}
        return null;
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void showGimbalBleDialog(MainActivity act) {
        Dialog dialog = new Dialog(act);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
            dialog.getWindow().setDimAmount(0.55f);
        }

        NestedScrollView rootScroll = new NestedScrollView(act);
        GradientDrawable scrollBg = new GradientDrawable();
        scrollBg.setShape(GradientDrawable.RECTANGLE);
        scrollBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 26f));
        scrollBg.setColor(Color.WHITE);
        rootScroll.setBackground(scrollBg);
        rootScroll.setElevation((float) MainActivityUiHelpers.dp(act, 10f));
        rootScroll.setFillViewport(true);

        LinearLayout content = new LinearLayout(act);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(
                MainActivityUiHelpers.dp(act, 24f),
                MainActivityUiHelpers.dp(act, 18f),
                MainActivityUiHelpers.dp(act, 24f),
                MainActivityUiHelpers.dp(act, 20f)
        );

        // 1. Header
        LinearLayout headerRow = new LinearLayout(act);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(act);
        tvTitle.setText("KẾT NỐI PI HUB (GIMBAL & TAY CẦM)");
        tvTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 15f);
        tvTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tvTitle.setTextColor(Color.parseColor("#1D5CE5"));
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headerRow.addView(tvTitle);

        TextView btnClose = new TextView(act);
        btnClose.setText("Đóng");
        btnClose.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        btnClose.setTypeface(Typeface.DEFAULT_BOLD);
        btnClose.setTextColor(Color.parseColor("#0F172A"));
        btnClose.setGravity(Gravity.CENTER);

        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.RECTANGLE);
        closeBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        closeBg.setColor(Color.WHITE);
        closeBg.setStroke(MainActivityUiHelpers.dp(act, 1.2f), Color.parseColor("#CBD5E1"));
        btnClose.setBackground(closeBg);
        btnClose.setPadding(
                MainActivityUiHelpers.dp(act, 16f),
                MainActivityUiHelpers.dp(act, 6f),
                MainActivityUiHelpers.dp(act, 16f),
                MainActivityUiHelpers.dp(act, 6f)
        );
        btnClose.setOnClickListener(v -> dialog.dismiss());
        headerRow.addView(btnClose);
        content.addView(headerRow);

        // 2. Nhập IP Raspberry Pi + Nút Kết nối Pi
        LinearLayout piInputRow = new LinearLayout(act);
        piInputRow.setOrientation(LinearLayout.HORIZONTAL);
        piInputRow.setGravity(Gravity.CENTER_VERTICAL);
        piInputRow.setPadding(0, MainActivityUiHelpers.dp(act, 12f), 0, MainActivityUiHelpers.dp(act, 8f));

        EditText etPiIp = new EditText(act);
        etPiIp.setText(GimbalBleManager.resolvePiIp(act));
        etPiIp.setHint("IP Raspberry Pi (vd: 192.168.2.93)");
        etPiIp.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 12.5f);
        etPiIp.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        etPiIp.setTextColor(Color.parseColor("#0F172A"));
        etPiIp.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etPiIp.setSingleLine(true);

        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setShape(GradientDrawable.RECTANGLE);
        inputBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 14f));
        inputBg.setColor(Color.parseColor("#F8FAFC"));
        inputBg.setStroke(MainActivityUiHelpers.dp(act, 1.2f), Color.parseColor("#CBD5E1"));
        etPiIp.setBackground(inputBg);
        etPiIp.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 8f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 8f)
        );
        LinearLayout.LayoutParams etLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        etPiIp.setLayoutParams(etLp);
        piInputRow.addView(etPiIp);

        piInputRow.addView(MainActivityUiHelpers.createHorizontalSpacer(act, MainActivityUiHelpers.dp(act, 8f)));

        TextView btnConnectPi = new TextView(act);
        btnConnectPi.setText("Kết nối Pi");
        btnConnectPi.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        btnConnectPi.setTypeface(Typeface.DEFAULT_BOLD);
        btnConnectPi.setTextColor(Color.WHITE);
        btnConnectPi.setGravity(Gravity.CENTER);

        GradientDrawable connBtnBg = new GradientDrawable();
        connBtnBg.setShape(GradientDrawable.RECTANGLE);
        connBtnBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        connBtnBg.setColor(Color.parseColor("#1D5CE5"));
        btnConnectPi.setBackground(connBtnBg);
        btnConnectPi.setPadding(
                MainActivityUiHelpers.dp(act, 16f),
                MainActivityUiHelpers.dp(act, 9f),
                MainActivityUiHelpers.dp(act, 16f),
                MainActivityUiHelpers.dp(act, 9f)
        );
        btnConnectPi.setOnClickListener(v -> {
            String ip = etPiIp.getText().toString().trim();
            GimbalBleManager.setPiIp(act, ip);
            GimbalBleManager.checkPiStatus(act);
            Toast.makeText(act, "Đang kiểm tra Pi qua UDP: " + GimbalBleManager.piHostIp + ":5001", Toast.LENGTH_SHORT).show();
        });
        piInputRow.addView(btnConnectPi);
        content.addView(piInputRow);

        // 3. Thẻ trạng thái luồng kết nối qua Pi
        LinearLayout statusCard = new LinearLayout(act);
        statusCard.setOrientation(LinearLayout.VERTICAL);

        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setShape(GradientDrawable.RECTANGLE);
        cardBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 16f));
        cardBg.setColor(Color.parseColor("#F4F7FB"));
        cardBg.setStroke(MainActivityUiHelpers.dp(act, 1f), Color.parseColor("#E2E8F0"));
        statusCard.setBackground(cardBg);
        statusCard.setPadding(
                MainActivityUiHelpers.dp(act, 14f),
                MainActivityUiHelpers.dp(act, 10f),
                MainActivityUiHelpers.dp(act, 14f),
                MainActivityUiHelpers.dp(act, 10f)
        );

        TextView tvFlow = new TextView(act);
        tvFlow.setText("Luồng: App Android (Wi-Fi) → Pi (UDP 5001: 0x20/0x21/0x22) → BLE → Gimbal & Tay cầm");
        tvFlow.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tvFlow.setTextColor(Color.parseColor("#475569"));
        tvFlow.setPadding(0, 0, 0, MainActivityUiHelpers.dp(act, 6f));
        statusCard.addView(tvFlow);

        TextView tvStatus = new TextView(act);
        tvStatus.setText("Trạng thái: " + GimbalBleManager.statusMessage);
        tvStatus.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        tvStatus.setTypeface(Typeface.DEFAULT_BOLD);
        tvStatus.setTextColor(GimbalBleManager.isConnected ? Color.parseColor("#15803D") : Color.parseColor("#0F172A"));
        tvStatus.setPadding(0, 0, 0, MainActivityUiHelpers.dp(act, 8f));
        statusCard.addView(tvStatus);

        LinearLayout badgesRow = new LinearLayout(act);
        badgesRow.setOrientation(LinearLayout.HORIZONTAL);
        badgesRow.setGravity(Gravity.CENTER_VERTICAL);

        TextView badgePi = new TextView(act);
        TextView badgeGimbal = new TextView(act);
        TextView badgeGamepad = new TextView(act);

        Runnable refreshBadges = () -> {
            styleBadge(act, badgePi, GimbalBleManager.piHubOnline ? "Pi Hub: ONLINE" : "Pi Hub: OFFLINE", GimbalBleManager.piHubOnline);
            styleBadge(act, badgeGimbal, GimbalBleManager.piGimbalConnected ? "Gimbal BLE: OK" : "Gimbal BLE: Chờ", GimbalBleManager.piGimbalConnected);
            styleBadge(act, badgeGamepad, GimbalBleManager.piGameSirConnected ? "Tay cầm BLE: OK" : "Tay cầm BLE: Chờ", GimbalBleManager.piGameSirConnected);
        };
        refreshBadges.run();

        badgesRow.addView(badgePi);
        badgesRow.addView(MainActivityUiHelpers.createHorizontalSpacer(act, MainActivityUiHelpers.dp(act, 6f)));
        badgesRow.addView(badgeGimbal);
        badgesRow.addView(MainActivityUiHelpers.createHorizontalSpacer(act, MainActivityUiHelpers.dp(act, 6f)));
        badgesRow.addView(badgeGamepad);
        statusCard.addView(badgesRow);
        content.addView(statusCard);

        // 4. Cụm nút Điều khiển thử Gimbal qua Pi
        TextView testHeader = new TextView(act);
        testHeader.setText("Điều khiển thử Gimbal qua Pi:");
        testHeader.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11.5f);
        testHeader.setTypeface(Typeface.DEFAULT_BOLD);
        testHeader.setTextColor(Color.parseColor("#0F172A"));
        testHeader.setPadding(0, MainActivityUiHelpers.dp(act, 12f), 0, MainActivityUiHelpers.dp(act, 8f));
        content.addView(testHeader);

        LinearLayout controlsBar = new LinearLayout(act);
        controlsBar.setOrientation(LinearLayout.HORIZONTAL);
        controlsBar.setGravity(Gravity.CENTER_VERTICAL);
        controlsBar.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));

        LinearLayout btnLeft = makeHoldPillBtn(act, "‹", "Trái", pressed -> GimbalBleManager.setPanDirection(pressed ? -1 : 0));
        LinearLayout btnUp = makeHoldPillBtn(act, "⌃", "Lên", pressed -> GimbalBleManager.setTiltDirection(pressed ? 1 : 0));
        LinearLayout btnDown = makeHoldPillBtn(act, "⌄", "Xuống", pressed -> GimbalBleManager.setTiltDirection(pressed ? -1 : 0));
        LinearLayout btnRight = makeHoldPillBtn(act, "›", "Phải", pressed -> GimbalBleManager.setPanDirection(pressed ? 1 : 0));

        controlsBar.addView(btnLeft);
        controlsBar.addView(btnUp);
        controlsBar.addView(btnDown);
        controlsBar.addView(btnRight);

        controlsBar.addView(MainActivityUiHelpers.createHorizontalSpacer(act, 6));

        TextView btnCenter = new TextView(act);
        btnCenter.setText("Căn giữa");
        btnCenter.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        btnCenter.setTypeface(Typeface.DEFAULT_BOLD);
        btnCenter.setTextColor(Color.parseColor("#0F172A"));
        btnCenter.setGravity(Gravity.CENTER);
        GradientDrawable centerBg = new GradientDrawable();
        centerBg.setShape(GradientDrawable.RECTANGLE);
        centerBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        centerBg.setColor(Color.WHITE);
        centerBg.setStroke(MainActivityUiHelpers.dp(act, 1.2f), Color.parseColor("#CBD5E1"));
        btnCenter.setBackground(centerBg);
        btnCenter.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 7f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 7f)
        );
        LinearLayout.LayoutParams centerLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        centerLp.rightMargin = MainActivityUiHelpers.dp(act, 6f);
        btnCenter.setLayoutParams(centerLp);
        btnCenter.setOnClickListener(v -> GimbalBleManager.recenter());
        controlsBar.addView(btnCenter);

        TextView btnMode = new TextView(act);
        btnMode.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        btnMode.setTypeface(Typeface.DEFAULT_BOLD);
        btnMode.setTextColor(Color.WHITE);
        btnMode.setGravity(Gravity.CENTER);

        GradientDrawable modePillBg = new GradientDrawable();
        modePillBg.setShape(GradientDrawable.RECTANGLE);
        modePillBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
        modePillBg.setColor(Color.parseColor("#1D5CE5"));
        btnMode.setBackground(modePillBg);
        btnMode.setPadding(
                MainActivityUiHelpers.dp(act, 14f),
                MainActivityUiHelpers.dp(act, 7f),
                MainActivityUiHelpers.dp(act, 14f),
                MainActivityUiHelpers.dp(act, 7f)
        );

        TextView btnInvert = new TextView(act);
        btnInvert.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 9.5f);
        btnInvert.setTypeface(Typeface.DEFAULT_BOLD);
        btnInvert.setGravity(Gravity.CENTER);
        btnInvert.setPadding(
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 4f),
                MainActivityUiHelpers.dp(act, 12f),
                MainActivityUiHelpers.dp(act, 4f)
        );
        LinearLayout.LayoutParams invLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        invLp.leftMargin = MainActivityUiHelpers.dp(act, 6f);
        btnInvert.setLayoutParams(invLp);

        Runnable updateInvertBtn = () -> {
            boolean inv = GimbalBleManager.invertPan;
            btnInvert.setText(inv ? "Đảo chiều:\nBẬT" : "Đảo chiều:\nTẮT");
            btnInvert.setTextColor(inv ? Color.parseColor("#DC2626") : Color.parseColor("#0F172A"));

            GradientDrawable invBg = new GradientDrawable();
            invBg.setShape(GradientDrawable.RECTANGLE);
            invBg.setCornerRadius((float) MainActivityUiHelpers.dp(act, 18f));
            invBg.setColor(inv ? Color.parseColor("#FEE2E2") : Color.WHITE);
            invBg.setStroke(MainActivityUiHelpers.dp(act, 1.2f), inv ? Color.parseColor("#FCA5A5") : Color.parseColor("#CBD5E1"));
            btnInvert.setBackground(invBg);
        };

        btnInvert.setOnClickListener(v -> {
            GimbalBleManager.invertPan = !GimbalBleManager.invertPan;
            GimbalBleManager.invertTilt = !GimbalBleManager.invertTilt;
            updateInvertBtn.run();
            Toast.makeText(act, GimbalBleManager.invertPan ? "Đã bật đảo chiều điều khiển" : "Đã tắt đảo chiều", Toast.LENGTH_SHORT).show();
        });
        updateInvertBtn.run();

        GimbalBleManager.FollowModeListener updateModeView = mode -> {
            btnMode.setText("Mode: " + mode.getLabel());
            boolean isFpv = (mode == GimbalBleManager.FollowMode.FPV);
            btnLeft.setVisibility(isFpv ? View.GONE : View.VISIBLE);
            btnRight.setVisibility(isFpv ? View.GONE : View.VISIBLE);
        };

        btnMode.setOnClickListener(v -> {
            GimbalBleManager.FollowMode next = GimbalBleManager.currentFollowMode.next();
            GimbalBleManager.setFollowMode(next);
            updateModeView.onFollowModeChanged(next);
        });
        updateModeView.onFollowModeChanged(GimbalBleManager.currentFollowMode);

        GimbalBleManager.followModeListener = m -> act.runOnUiThread(() -> updateModeView.onFollowModeChanged(m));

        controlsBar.addView(btnMode);
        controlsBar.addView(btnInvert);
        android.widget.HorizontalScrollView controlsScroll = new android.widget.HorizontalScrollView(act);
        controlsScroll.setHorizontalScrollBarEnabled(false);
        controlsScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        ));
        controlsScroll.addView(controlsBar);
        content.addView(controlsScroll);

        GimbalBleManager.StateListener stateListener = (connected, msg) -> {
            tvStatus.setText("Trạng thái: " + msg);
            tvStatus.setTextColor(connected ? Color.parseColor("#15803D") : Color.parseColor("#0F172A"));
            refreshBadges.run();
        };

        GimbalBleManager.addStateListener(stateListener);

        dialog.setOnDismissListener(d -> {
            GimbalBleManager.removeStateListener(stateListener);
            if (act.udpManager != null && act.udpManager.isGimbalVelocityActive()) {
                act.udpManager.stopGimbalMotion();
            }
        });

        rootScroll.addView(content);
        dialog.setContentView(rootScroll);

        DisplayMetrics dm = act.getResources().getDisplayMetrics();
        int modalW = Math.min(
                dm.widthPixels - MainActivityUiHelpers.dp(act, 24f),
                MainActivityUiHelpers.dp(act, 500f)
        );
        int maxH = (int) (dm.heightPixels * 0.86f);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(modalW, LinearLayout.LayoutParams.WRAP_CONTENT);
        }
        rootScroll.post(() -> {
            if (rootScroll.getHeight() > maxH && dialog.getWindow() != null) {
                dialog.getWindow().setLayout(modalW, maxH);
            }
        });

        dialog.show();
        GimbalBleManager.checkPiStatus(act);
    }

    private static void styleBadge(Context ctx, TextView tv, String text, boolean ok) {
        tv.setText(text);
        tv.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10f);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextColor(ok ? Color.parseColor("#15803D") : Color.parseColor("#475569"));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius((float) MainActivityUiHelpers.dp(ctx, 12f));
        bg.setColor(ok ? Color.parseColor("#DCFCE7") : Color.parseColor("#E2E8F0"));
        tv.setBackground(bg);
        tv.setPadding(
                MainActivityUiHelpers.dp(ctx, 10f),
                MainActivityUiHelpers.dp(ctx, 4f),
                MainActivityUiHelpers.dp(ctx, 10f),
                MainActivityUiHelpers.dp(ctx, 4f)
        );
    }

    @SuppressLint("ClickableViewAccessibility")
    private static LinearLayout makeHoldPillBtn(Context ctx, String chevron, String label, HoldListener onHold) {
        LinearLayout pill = new LinearLayout(ctx);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);

        GradientDrawable normalBg = new GradientDrawable();
        normalBg.setShape(GradientDrawable.RECTANGLE);
        normalBg.setCornerRadius((float) MainActivityUiHelpers.dp(ctx, 18f));
        normalBg.setColor(Color.WHITE);
        normalBg.setStroke(MainActivityUiHelpers.dp(ctx, 1.2f), Color.parseColor("#CBD5E1"));
        pill.setBackground(normalBg);
        pill.setPadding(
                MainActivityUiHelpers.dp(ctx, 12f),
                MainActivityUiHelpers.dp(ctx, 6f),
                MainActivityUiHelpers.dp(ctx, 12f),
                MainActivityUiHelpers.dp(ctx, 6f)
        );

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        lp.rightMargin = MainActivityUiHelpers.dp(ctx, 6f);
        pill.setLayoutParams(lp);

        TextView tvChev = new TextView(ctx);
        tvChev.setText(chevron);
        tvChev.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 11f);
        tvChev.setTypeface(Typeface.DEFAULT_BOLD);
        tvChev.setTextColor(Color.parseColor("#1D5CE5"));
        tvChev.setPadding(0, 0, MainActivityUiHelpers.dp(ctx, 5f), 0);
        pill.addView(tvChev);

        TextView tvLbl = new TextView(ctx);
        tvLbl.setText(label);
        tvLbl.setTextSize(android.util.TypedValue.COMPLEX_UNIT_DIP, 10.5f);
        tvLbl.setTypeface(Typeface.DEFAULT_BOLD);
        tvLbl.setTextColor(Color.parseColor("#0F172A"));
        pill.addView(tvLbl);

        GradientDrawable pressedBg = new GradientDrawable();
        pressedBg.setShape(GradientDrawable.RECTANGLE);
        pressedBg.setCornerRadius((float) MainActivityUiHelpers.dp(ctx, 18f));
        pressedBg.setColor(Color.parseColor("#1D5CE5"));

        pill.setOnTouchListener((v, ev) -> {
            switch (ev.getAction()) {
                case MotionEvent.ACTION_DOWN:
                    pill.setBackground(pressedBg);
                    tvChev.setTextColor(Color.WHITE);
                    tvLbl.setTextColor(Color.WHITE);
                    onHold.onHold(true);
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    pill.setBackground(normalBg);
                    tvChev.setTextColor(Color.parseColor("#1D5CE5"));
                    tvLbl.setTextColor(Color.parseColor("#0F172A"));
                    onHold.onHold(false);
                    return true;
                default:
                    return false;
            }
        });
        return pill;
    }

    public interface HoldListener {
        void onHold(boolean isHeld);
    }
}
