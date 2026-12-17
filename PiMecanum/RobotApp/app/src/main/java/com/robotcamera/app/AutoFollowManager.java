package com.robotcamera.app;

import android.os.Handler;
import android.os.Looper;

/**
 * Trình quản lý Chế độ Điều khiển MANUAL (Thủ công) / AUTO (Tự động) trên App Android:
 * - App Android CHỈ giữ quyền chuyển đổi chế độ điều khiển MANUAL hoặc AUTO (Bật/Tắt Auto, Quỹ đạo tròn, Về gốc, Dừng khẩn cấp).
 * - App Android TUYỆT ĐỐI KHÔNG tự chạy AI detect người hay tự tính vận tốc bánh xe thay cho hệ thống SSH/Pi.
 * - Khi bật AUTO (Bám tự động SSH): App gửi lệnh kích hoạt Auto xuống Pi (UDP 5001 mã 0x0D & UDP 8001 lệnh START)
 *   và nhường quyền phát vận tốc cho node Auto trên SSH/Pi.
 * - Khi chuyển về MANUAL hoặc bấm DỪNG: App gửi lệnh ngắt Auto xuống Pi (UDP 8001 lệnh STOP & UDP 5001 mã 0x01)
 *   và lấy lại quyền lái thủ công bằng Joystick / nút xoay trên App.
 */
public class AutoFollowManager {

    private static final String TAG = "AutoFollowManager";

    public enum OperatingMode {
        MANUAL,
        AUTO
    }

    public enum AutoSubMode {
        FOLLOW_50CM,   // Chế độ Auto Bám người (do SSH / Pi xử lý detect & điều khiển)
        ORBIT_360,     // Dự phòng đồng bộ UI
        CIRCLE_PATH,   // Chế độ Auto Quỹ đạo tròn (Pure Pursuit 0x04 trên Pi)
        RETURN_HOME    // Chế độ Auto Về vị trí gốc (0, 0, 0) (0x05 trên Pi)
    }

    public enum AutoState {
        IDLE,
        SEARCHING,
        LOCKED,
        TRACKING,
        ORBITING,
        SAFETY_STOP,
        LOST
    }

    public interface OnOperatingModeChangedListener {
        void onOperatingModeChanged(OperatingMode mode);
    }

    public interface OnAutoSubModeChangedListener {
        void onAutoSubModeChanged(AutoSubMode subMode);
    }

    public interface OnAutoStateChangedListener {
        void onAutoStateChanged(AutoState state, String message);
    }

    public interface OnTelemetryUpdatedListener {
        void onTelemetryUpdated(float distanceCm, float azimuthDeg, boolean isSafe);
    }

    public interface OnOrbitProgressListener {
        void onOrbitProgress(float progressDeg);
    }

    public interface OnAutoRunToggledListener {
        void onAutoRunToggled(boolean autoRunEnabled);
    }

    private OnOperatingModeChangedListener mOnOperatingModeChanged;
    private OnAutoSubModeChangedListener mOnAutoSubModeChanged;
    private OnAutoStateChangedListener mOnAutoStateChanged;
    private OnTelemetryUpdatedListener mOnTelemetryUpdated;
    private OnOrbitProgressListener mOnOrbitProgress;
    private OnAutoRunToggledListener mOnAutoRunToggled;

    public OnOperatingModeChangedListener getOnOperatingModeChanged() {
        return mOnOperatingModeChanged;
    }

    public void setOnOperatingModeChanged(OnOperatingModeChangedListener l) {
        this.mOnOperatingModeChanged = l;
    }

    public OnAutoSubModeChangedListener getOnAutoSubModeChanged() {
        return mOnAutoSubModeChanged;
    }

    public void setOnAutoSubModeChanged(OnAutoSubModeChangedListener l) {
        this.mOnAutoSubModeChanged = l;
    }

    public OnAutoStateChangedListener getOnAutoStateChanged() {
        return mOnAutoStateChanged;
    }

    public void setOnAutoStateChanged(OnAutoStateChangedListener l) {
        this.mOnAutoStateChanged = l;
    }

    public OnTelemetryUpdatedListener getOnTelemetryUpdated() {
        return mOnTelemetryUpdated;
    }

    public void setOnTelemetryUpdated(OnTelemetryUpdatedListener l) {
        this.mOnTelemetryUpdated = l;
    }

    public OnOrbitProgressListener getOnOrbitProgress() {
        return mOnOrbitProgress;
    }

    public void setOnOrbitProgress(OnOrbitProgressListener l) {
        this.mOnOrbitProgress = l;
    }

    public void setOnAutoRunToggled(OnAutoRunToggledListener l) {
        this.mOnAutoRunToggled = l;
    }

    private final RobotUdpManager udpManager;

    private volatile OperatingMode currentOperatingMode = OperatingMode.MANUAL;
    private volatile AutoSubMode currentSubMode = AutoSubMode.FOLLOW_50CM;
    private volatile AutoState currentAutoState = AutoState.IDLE;
    private volatile boolean isHoldToRunActive = false;
    private volatile boolean isAutoRunEnabled = false;

    public int orbitDirection = 1;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public AutoFollowManager(RobotUdpManager udpManager) {
        this.udpManager = udpManager;
    }

    public OperatingMode getCurrentOperatingMode() {
        return currentOperatingMode;
    }

    public AutoSubMode getCurrentSubMode() {
        return currentSubMode;
    }

    public AutoState getCurrentAutoState() {
        return currentAutoState;
    }

    public boolean isHoldToRunActive() {
        return isHoldToRunActive;
    }

    public boolean isAutoRunEnabled() {
        return isAutoRunEnabled;
    }

    public boolean isDrivingPermitted() {
        return isAutoRunEnabled || isHoldToRunActive;
    }

    /**
     * Đồng bộ trạng thái AUTO / MANUAL nhận từ Raspberry Pi hoặc Tay cầm GameSir (UDP 5005)
     * mà KHÔNG gửi ngược lại lệnh UDP xuống Pi để tránh vòng lặp.
     */
    public void syncOperatingModeFromRemote(OperatingMode mode, String source) {
        // Bỏ qua nhịp tim định kỳ MANUAL:PI nếu người dùng đang xem tab Tự động (chưa bật chạy)
        // hoặc đang chạy chế độ không thuộc person_follow_p_node (Quỹ đạo tròn / Về Home)
        if (mode == OperatingMode.MANUAL && "PI".equalsIgnoreCase(source)) {
            if (currentOperatingMode == OperatingMode.AUTO) {
                boolean isPiFollowRunning = isAutoRunEnabled
                        && (currentSubMode == AutoSubMode.FOLLOW_50CM || currentSubMode == AutoSubMode.ORBIT_360);
                if (!isPiFollowRunning) {
                    return;
                }
            }
        }
        boolean changed = (currentOperatingMode != mode);
        currentOperatingMode = mode;
        isAutoRunEnabled = (mode == OperatingMode.AUTO);
        if (mode == OperatingMode.MANUAL) {
            isHoldToRunActive = false;
        }
        String srcLabel = "GAMEPAD".equalsIgnoreCase(source) ? "Tay cầm" : "Pi/SSH";
        if (changed) {
            notifyAutoRunToggled();
            if (mode == OperatingMode.AUTO) {
                updateState(AutoState.TRACKING, "Đang chạy TỰ ĐỘNG (" + srcLabel + ")");
            } else {
                updateState(AutoState.IDLE, "Đang ở chế độ THỦ CÔNG (" + srcLabel + ")");
            }
            mainHandler.post(() -> {
                if (mOnOperatingModeChanged != null) {
                    mOnOperatingModeChanged.onOperatingModeChanged(mode);
                }
            });
        }
    }

    /**
     * Chuyển giữa chế độ THỦ CÔNG (MANUAL) và TỰ ĐỘNG (AUTO).
     */
    public void setOperatingMode(OperatingMode mode) {
        if (currentOperatingMode == mode) return;
        currentOperatingMode = mode;

        if (mode == OperatingMode.MANUAL) {
            isHoldToRunActive = false;
            isAutoRunEnabled = false;
            notifyAutoRunToggled();
            // Ngắt chế độ Auto trên Pi và thu hồi quyền về Manual
            udpManager.stopRemoteAutoFollow();
            updateState(AutoState.IDLE, "Chế độ: Thủ công (Manual)");
        } else {
            // Chuyển sang tab TỰ ĐỘNG: dừng xe an toàn & CHỜ bấm nút "BẬT CHẠY AUTO" (không tự chạy ngay!)
            isHoldToRunActive = false;
            isAutoRunEnabled = false;
            notifyAutoRunToggled();
            udpManager.stopMotors();
            updateState(AutoState.IDLE, "Sẵn sàng Tự động — Bấm ▶ BẬT AUTO để chạy");
        }

        mainHandler.post(() -> {
            if (mOnOperatingModeChanged != null) {
                mOnOperatingModeChanged.onOperatingModeChanged(mode);
            }
        });
    }

    public void setAutoSubMode(AutoSubMode subMode) {
        currentSubMode = subMode;
        mainHandler.post(() -> {
            if (mOnAutoSubModeChanged != null) {
                mOnAutoSubModeChanged.onAutoSubModeChanged(subMode);
            }
        });
        if (currentOperatingMode == OperatingMode.AUTO) {
            sendActiveAutoCommandToPi();
        }
    }

    /**
     * Gửi lệnh kích hoạt hoặc dừng chế độ tự động tương ứng xuống Pi (SSH).
     * App Android KHÔNG tự detect mà chỉ cấp quyền chạy Auto cho Pi.
     */
    private void sendActiveAutoCommandToPi() {
        if (!isDrivingPermitted()) {
            udpManager.stopRemoteAutoFollow();
            updateState(AutoState.IDLE, "Đã tạm dừng Auto (Pi đang chờ lệnh)");
            return;
        }

        switch (currentSubMode) {
            case FOLLOW_50CM:
            case ORBIT_360:
                udpManager.startRemoteAutoFollow();
                updateState(AutoState.TRACKING, "Đang bật Auto trên SSH/Pi (Nhận lệnh từ hệ thống Detect)");
                break;

            case CIRCLE_PATH:
                udpManager.circleLine();
                updateState(AutoState.ORBITING, "Đang chạy Quỹ đạo tròn tự động trên Pi (0x04)");
                break;

            case RETURN_HOME:
                udpManager.returnHome();
                updateState(AutoState.TRACKING, "Đang tự động quay về gốc Home (0, 0, 0) trên Pi (0x05)");
                break;
        }
    }

    public void setAutoRunEnabled(boolean enabled) {
        this.isAutoRunEnabled = enabled;
        notifyAutoRunToggled();
        if (currentOperatingMode == OperatingMode.AUTO) {
            sendActiveAutoCommandToPi();
        } else if (!enabled) {
            udpManager.stopRemoteAutoFollow();
        }
    }

    public boolean toggleAutoRun() {
        setAutoRunEnabled(!isAutoRunEnabled);
        return isAutoRunEnabled;
    }

    private void notifyAutoRunToggled() {
        final boolean enabled = isAutoRunEnabled;
        mainHandler.post(() -> {
            if (mOnAutoRunToggled != null) {
                mOnAutoRunToggled.onAutoRunToggled(enabled);
            }
        });
    }

    public void setHoldToRun(boolean pressed) {
        isHoldToRunActive = pressed;
        if (currentOperatingMode == OperatingMode.AUTO) {
            if (pressed) {
                sendActiveAutoCommandToPi();
            } else if (!isAutoRunEnabled) {
                udpManager.stopRemoteAutoFollow();
                updateState(AutoState.IDLE, "Đã nhả nút Giữ chạy (Dừng Auto)");
            }
        }
    }

    public void onTargetDetected(VisualDistanceDetector.TargetResult result) {
        // Không xử lý detect trên App Android
    }

    public void onTargetLost() {
        // Không xử lý detect trên App Android
    }

    public void emergencyStop() {
        isHoldToRunActive = false;
        isAutoRunEnabled = false;
        notifyAutoRunToggled();
        udpManager.stopRemoteAutoFollow();
        udpManager.emergencyStop();
        updateState(AutoState.SAFETY_STOP, "ĐÃ DỪNG KHẨN CẤP (NGẮT AUTO)");
    }

    private void updateState(AutoState state, String message) {
        currentAutoState = state;
        mainHandler.post(() -> {
            if (mOnAutoStateChanged != null) {
                mOnAutoStateChanged.onAutoStateChanged(state, message);
            }
        });
    }
}
