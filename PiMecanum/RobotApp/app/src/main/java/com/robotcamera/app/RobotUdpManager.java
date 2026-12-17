package com.robotcamera.app;

import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * Quản lý giao tiếp mạng UDP cổng 5001 với Robot Mecanum, Gimbal DJI RS 3 Mini & Thiết bị BLE.
 * - Xe Mecanum: TX 47B (40Hz), RX 86B (50Hz), NACK 5B (0xFF), Auto Follow (0x0D/0x0E)
 * - Gimbal: TX 0x20 (21B), RX 0x21 (24B, 4Hz + ACK tức thì)
 * - BLE Status: RX 0x22 (9 + 6*N B, 1Hz + tức thì khi đổi trạng thái)
 */
public class RobotUdpManager {

    private static final String TAG = "RobotUdpManager";
    public static final String DEFAULT_IP = "192.168.2.93";
    public static final int DEFAULT_PORT = 5001;
    public static final long SEND_INTERVAL_MS = 25L; // Chu kỳ gửi 25ms (40Hz) chuẩn backend
    public static final long GIMBAL_VEL_INTERVAL_MS = 65L; // ~15.4Hz (trong khoảng 10-20Hz theo spec)
    public static final long GIMBAL_RETRY_INTERVAL_MS = 90L; // 80-100ms giữa các lần retry one-shot
    public static final int GIMBAL_MAX_RETRIES = 3; // Tối đa 3 lần retry (tổng 4 gói cùng SEQ)
    public static final long UDP_LINK_TIMEOUT_MS = 1800L; // 1.5 - 2.0s mất gói 86B/0x22 -> Mất kết nối
    public static final long GIMBAL_TELEMETRY_STALE_MS = 5000L; // < 5s theo spec
    public static final long BLE_STATUS_STALE_MS = 3500L;

    public static final int STX = 0xAA;
    public static final int ETX = 0x55;
    public static final int FRAME_TYPE_GIMBAL_CMD = 0x20;
    public static final int FRAME_TYPE_GIMBAL_TELEMETRY = 0x21;
    public static final int FRAME_TYPE_BLE_STATUS = 0x22;

    // Mã GIMBAL_CMD (Byte [4] trong frame 0x20) - phân biệt rõ với state_run của xe 47B!
    public static final int GIMBAL_CMD_STOP = 0x00;
    public static final int GIMBAL_CMD_MOVE_VEL = 0x01;
    public static final int GIMBAL_CMD_RECENTER = 0x02;
    public static final int GIMBAL_CMD_SLEEP = 0x03;
    public static final int GIMBAL_CMD_WAKE = 0x04;
    public static final int GIMBAL_CMD_MOTOR_TOGGLE = 0x05;
    public static final int GIMBAL_CMD_CALIBRATE_ZERO = 0x06;
    public static final int GIMBAL_CMD_CALIBRATE_CLEAR = 0x07;
    public static final int GIMBAL_CMD_TELEMETRY_REFRESH = 0x08;
    public static final int GIMBAL_CMD_HW_CALIBRATE = 0x09; // Dự phòng tương lai

    public static final int BLE_DEV_GAMESIR_T1D = 0x01;
    public static final int BLE_DEV_DJI_RS3_MINI = 0x02;

    public static final int BLE_STATE_DISCONNECTED = 0;
    public static final int BLE_STATE_CONNECTING = 1;
    public static final int BLE_STATE_CONNECTED = 2;
    public static final int BLE_STATE_ERROR = 3;

    public static String getGimbalCmdName(int cmd) {
        switch (cmd & 0xFF) {
            case GIMBAL_CMD_STOP: return "STOP";
            case GIMBAL_CMD_MOVE_VEL: return "MOVE_VEL";
            case GIMBAL_CMD_RECENTER: return "RECENTER";
            case GIMBAL_CMD_SLEEP: return "SLEEP";
            case GIMBAL_CMD_WAKE: return "WAKE";
            case GIMBAL_CMD_MOTOR_TOGGLE: return "MOTOR_TOGGLE";
            case GIMBAL_CMD_CALIBRATE_ZERO: return "CALIBRATE_ZERO";
            case GIMBAL_CMD_CALIBRATE_CLEAR: return "CALIBRATE_CLEAR";
            case GIMBAL_CMD_TELEMETRY_REFRESH: return "TELEMETRY_REFRESH";
            case GIMBAL_CMD_HW_CALIBRATE: return "HW_CALIBRATE";
            default: return String.format("CMD_0x%02X", cmd & 0xFF);
        }
    }

    public static class GimbalTelemetry {
        public final int seq;
        public final int flags;
        public final boolean motorAwake;
        public final boolean moving;
        public final boolean refZeroSet;
        public final boolean telemetryValid;
        public final int batteryPct; // 0..100 or 255 (N/A)
        public final float panDeg;
        public final float tiltDeg;
        public final float rollDeg;
        public final int lastCmd;
        public final int lastCmdSeq;
        public final long receivedAtMs;

        public GimbalTelemetry(int seq, int flags, int batteryPct,
                               float panDeg, float tiltDeg, float rollDeg,
                               int lastCmd, int lastCmdSeq, long receivedAtMs) {
            this.seq = seq & 0xFFFF;
            this.flags = flags & 0xFF;
            this.motorAwake = (this.flags & 0x01) != 0;
            this.moving = (this.flags & 0x02) != 0;
            this.refZeroSet = (this.flags & 0x04) != 0;
            this.telemetryValid = (this.flags & 0x08) != 0;
            this.batteryPct = batteryPct & 0xFF;
            this.panDeg = panDeg;
            this.tiltDeg = tiltDeg;
            this.rollDeg = rollDeg;
            this.lastCmd = lastCmd & 0xFF;
            this.lastCmdSeq = lastCmdSeq & 0xFFFF;
            this.receivedAtMs = receivedAtMs;
        }
    }

    public static class BleDeviceInfo {
        public final int devId;
        public final int state;
        public final int devFlags;
        public final boolean ready;
        public final boolean active;
        public final int rssiDbm; // signed int8 (-128..127), 0 = N/A
        public final int batteryPct; // 0..100 or 255 = N/A
        public final int errCode;

        public BleDeviceInfo(int devId, int state, int devFlags, int rssiDbm, int batteryPct, int errCode) {
            this.devId = devId & 0xFF;
            this.state = state & 0xFF;
            this.devFlags = devFlags & 0xFF;
            this.ready = (this.devFlags & 0x01) != 0;
            this.active = (this.devFlags & 0x02) != 0;
            this.rssiDbm = (byte) rssiDbm; // ensure signed int8
            this.batteryPct = batteryPct & 0xFF;
            this.errCode = errCode & 0xFF;
        }

        public String getDisplayName() {
            if (devId == BLE_DEV_GAMESIR_T1D) return "GameSir T1d";
            if (devId == BLE_DEV_DJI_RS3_MINI) return "DJI RS 3 Mini";
            return String.format("BLE 0x%02X", devId);
        }

        public String getStateLabel() {
            switch (state) {
                case BLE_STATE_CONNECTED: return "Đã kết nối";
                case BLE_STATE_CONNECTING: return "Đang kết nối";
                case BLE_STATE_ERROR: return "Lỗi (" + errCode + ")";
                case BLE_STATE_DISCONNECTED:
                default: return "Ngắt kết nối";
            }
        }
    }

    public static class BleStatus {
        public final int seq;
        public final int adapterFlags;
        public final boolean hci0Up;
        public final boolean scanning;
        public final boolean emergencyStop;
        public final List<BleDeviceInfo> devices;
        public final long receivedAtMs;

        public BleStatus(int seq, int adapterFlags, List<BleDeviceInfo> devices, long receivedAtMs) {
            this.seq = seq & 0xFFFF;
            this.adapterFlags = adapterFlags & 0xFF;
            this.hci0Up = (this.adapterFlags & 0x01) != 0;
            this.scanning = (this.adapterFlags & 0x02) != 0;
            this.emergencyStop = (this.adapterFlags & 0x04) != 0;
            this.devices = devices != null ? Collections.unmodifiableList(devices) : Collections.emptyList();
            this.receivedAtMs = receivedAtMs;
        }

        public BleDeviceInfo findDevice(int devId) {
            for (BleDeviceInfo d : devices) {
                if (d.devId == (devId & 0xFF)) return d;
            }
            return null;
        }
    }

    public static class RobotTelemetry {
        public final int seq;
        public final double timeSec;
        public final float xd, x;
        public final float yd, y;
        public final float thetad, theta; // đơn vị radian
        public final float vxd, vx;
        public final float vyd, vy;
        public final float wd, w;
        public final float w1d, w1; // RL (Rear Left)
        public final float w2d, w2; // FL (Front Left)
        public final float w3d, w3; // RR (Rear Right)
        public final float w4d, w4; // FR (Front Right)
        public final float thetaDeg;
        public final float thetadDeg;

        public RobotTelemetry(int seq, double timeSec,
                              float xd, float x,
                              float yd, float y,
                              float thetad, float theta,
                              float vxd, float vx,
                              float vyd, float vy,
                              float wd, float w,
                              float w1d, float w1,
                              float w2d, float w2,
                              float w3d, float w3,
                              float w4d, float w4) {
            this.seq = seq;
            this.timeSec = timeSec;
            this.xd = xd; this.x = x;
            this.yd = yd; this.y = y;
            this.thetad = thetad; this.theta = theta;
            this.vxd = vxd; this.vx = vx;
            this.vyd = vyd; this.vy = vy;
            this.wd = wd; this.w = w;
            this.w1d = w1d; this.w1 = w1;
            this.w2d = w2d; this.w2 = w2;
            this.w3d = w3d; this.w3 = w3;
            this.w4d = w4d; this.w4 = w4;
            this.thetaDeg = (float) (theta * 180.0 / Math.PI);
            this.thetadDeg = (float) (thetad * 180.0 / Math.PI);
        }

        public float getThetaDeg() {
            return (float) (theta * 180.0 / Math.PI);
        }

        public float getThetadDeg() {
            return (float) (thetad * 180.0 / Math.PI);
        }
    }

    public enum ControlPermission {
        AUTO,   // Tự động: Ai nhấn nút người đó lái, nhả nút tự ngắt gửi 0 để nhường máy khác
        MASTER, // Độc quyền: Giữ quyền lái chính, khóa các thiết bị khác sang Chỉ xem
        VIEWER  // Chỉ xem: Chỉ nhận Telemetry hiển thị, khóa chiều gửi lệnh điều khiển
    }

    public interface OnTelemetryReceivedListener {
        void onTelemetryReceived(RobotTelemetry telemetry);
    }

    public interface OnConnectionStateChangedListener {
        void onConnectionStateChanged(boolean isConnected, String status);
    }

    public interface OnPermissionChangedListener {
        void onPermissionChanged(ControlPermission permission, String reason);
    }

    public interface OnGimbalTelemetryListener {
        void onGimbalTelemetry(GimbalTelemetry telemetry);
    }

    public interface OnBleStatusListener {
        void onBleStatus(BleStatus status);
    }

    public interface OnGimbalAckListener {
        void onGimbalCommandResult(int cmd, int seq, boolean acked, int retriesUsed, String message);
    }

    private OnTelemetryReceivedListener onTelemetryReceived;
    private OnConnectionStateChangedListener onConnectionStateChanged;
    private OnPermissionChangedListener onPermissionChanged;
    private final CopyOnWriteArrayList<OnGimbalTelemetryListener> gimbalTelemetryListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnBleStatusListener> bleStatusListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<OnGimbalAckListener> gimbalAckListeners = new CopyOnWriteArrayList<>();

    public void addOnGimbalTelemetryListener(OnGimbalTelemetryListener l) {
        if (l != null && !gimbalTelemetryListeners.contains(l)) gimbalTelemetryListeners.add(l);
    }

    public void removeOnGimbalTelemetryListener(OnGimbalTelemetryListener l) {
        if (l != null) gimbalTelemetryListeners.remove(l);
    }

    public void addOnBleStatusListener(OnBleStatusListener l) {
        if (l != null && !bleStatusListeners.contains(l)) bleStatusListeners.add(l);
    }

    public void removeOnBleStatusListener(OnBleStatusListener l) {
        if (l != null) bleStatusListeners.remove(l);
    }

    public void addOnGimbalAckListener(OnGimbalAckListener l) {
        if (l != null && !gimbalAckListeners.contains(l)) gimbalAckListeners.add(l);
    }

    public void removeOnGimbalAckListener(OnGimbalAckListener l) {
        if (l != null) gimbalAckListeners.remove(l);
    }

    public void setOnTelemetryReceived(OnTelemetryReceivedListener listener) {
        this.onTelemetryReceived = listener;
    }

    public OnTelemetryReceivedListener getOnTelemetryReceived() {
        return onTelemetryReceived;
    }

    public void setOnConnectionStateChanged(OnConnectionStateChangedListener listener) {
        this.onConnectionStateChanged = listener;
    }

    public OnConnectionStateChangedListener getOnConnectionStateChanged() {
        return onConnectionStateChanged;
    }

    public void setOnPermissionChanged(OnPermissionChangedListener listener) {
        this.onPermissionChanged = listener;
    }

    public OnPermissionChangedListener getOnPermissionChanged() {
        return onPermissionChanged;
    }

    public volatile ControlPermission permissionMode = ControlPermission.AUTO;

    public ControlPermission getPermissionMode() {
        return permissionMode;
    }

    private volatile boolean isActivelyDriving = false;

    public boolean isActivelyDriving() {
        return isActivelyDriving;
    }

    private volatile int burstPacketsRemaining = 0;

    private DatagramSocket socket;
    private InetAddress targetAddress;
    private volatile String lastTargetIp = DEFAULT_IP;
    private int targetPort = DEFAULT_PORT;

    public volatile boolean isConnected = false;

    public boolean isConnected() {
        return isConnected;
    }

    private ScheduledExecutorService sendExecutor;
    private ScheduledExecutorService gimbalExecutor;
    private Thread receiveThread;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    private int txSeqCount = 0;
    private int expectedSeq = 0;
    private boolean isFirstPacket = true;
    private long startTimeMillis = 0L;
    private volatile long lastTelemetryUiDispatchMs = 0L;
    private static final long TELEMETRY_UI_INTERVAL_MS = 100L; // Giới hạn 10Hz để không lag UI/cảm ứng Joystick

    // Theo dõi trạng thái kết nối UDP 5001 (timeout 1.5-2s tính từ gói 86B hoặc 0x22 hợp lệ)
    private volatile long lastValidLinkPacketMs = 0L;
    private volatile long lastValidGimbalTelemetryMs = 0L;
    private volatile long lastValidBleStatusMs = 0L;
    private volatile GimbalTelemetry latestGimbalTelemetry = null;
    private volatile BleStatus latestBleStatus = null;

    // Trạng thái điều khiển Gimbal (UDP 0x20) được đồng bộ chặt chẽ chống race giữa MOVE_VEL và STOP
    private final Object gimbalLock = new Object();
    private int gimbalSeq = 0; // uint16 wrap: nextSeq = (gimbalSeq + 1) & 0xFFFF
    private volatile int gimbalSpeedPct = 75; // 10..100 hoặc 0 (= mặc định 75%)
    private boolean gimbalVelActive = false;
    private float gimbalPan = 0f;
    private float gimbalTilt = 0f;
    private float gimbalRoll = 0f;
    private ScheduledFuture<?> gimbalVelFuture = null;

    private static final class PendingOneShot {
        final int cmd;
        final int seq;
        int retriesSent = 0;
        ScheduledFuture<?> retryFuture;

        PendingOneShot(int cmd, int seq) {
            this.cmd = cmd;
            this.seq = seq;
        }
    }

    private PendingOneShot pendingOneShot = null;

    public long getLastValidLinkPacketMs() { return lastValidLinkPacketMs; }
    public long getLastValidGimbalTelemetryMs() { return lastValidGimbalTelemetryMs; }
    public long getLastValidBleStatusMs() { return lastValidBleStatusMs; }
    public GimbalTelemetry getLatestGimbalTelemetry() { return latestGimbalTelemetry; }
    public BleStatus getLatestBleStatus() { return latestBleStatus; }
    public int getGimbalSpeedPct() { return gimbalSpeedPct; }

    public boolean isUdpLinkAlive(long nowMs) {
        long last = lastValidLinkPacketMs;
        return isConnected && last > 0L && (nowMs - last) <= UDP_LINK_TIMEOUT_MS;
    }

    public boolean isGimbalVelocityActive() {
        synchronized (gimbalLock) {
            return gimbalVelActive;
        }
    }

    public String getTargetIp() {
        return lastTargetIp;
    }

    public int getTargetPort() {
        return targetPort;
    }

    public volatile byte stateRun = 0x01; // Mặc định 0x01: Stop

    public volatile float setX = 0.0f;
    public volatile float setY = 0.0f;
    public volatile float setTheta = 0.0f;
    public volatile float setVx = 0.0f;
    public volatile float setVy = 0.0f;
    public volatile float setW = 0.0f;
    public volatile float setW1 = 0.0f;
    public volatile float setW2 = 0.0f;
    public volatile float setW3 = 0.0f;
    public volatile float setW4 = 0.0f;

    public float manualSpeed = 10.0f;

    private volatile float activeJoyX = 0.0f;
    private volatile float activeJoyY = 0.0f;
    private volatile boolean isTurnLeftActive = false;
    private volatile boolean isTurnRightActive = false;

    public void connect(String ip, int port) {
        if (ip != null && !ip.trim().isEmpty()) {
            lastTargetIp = ip.trim();
        }
        targetPort = port;
        if (isConnected) disconnect();

        final String connectIp = lastTargetIp;
        final int connectPort = port;
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                targetAddress = InetAddress.getByName(connectIp);
                targetPort = connectPort;

                socket = new DatagramSocket();
                isConnected = true;
                txSeqCount = 0;
                expectedSeq = 0;
                isFirstPacket = true;
                startTimeMillis = System.currentTimeMillis();
                lastValidLinkPacketMs = 0L;
                lastValidGimbalTelemetryMs = 0L;
                lastValidBleStatusMs = 0L;
                latestGimbalTelemetry = null;
                latestBleStatus = null;
                resetGimbalRuntimeState(false);

                notifyState(true, "Đang gửi Wake-up...");

                byte[] wakeUp = new byte[]{(byte) 0xAA, (byte) 0xFF, 0x00, 0x00, 0x55};
                sendRawPacket(wakeUp);

                notifyState(true, "Đã kết nối UDP tới " + connectIp + ":" + connectPort);

                startGimbalExecutor();
                startReceiveLoop();
                startSendLoop();

            } catch (Exception e) {
                Log.e(TAG, "Lỗi kết nối UDP: " + e.getMessage());
                disconnect();
                notifyState(false, "Lỗi kết nối: " + e.getMessage());
            }
        });
    }

    public void disconnect() {
        // Nếu đang giữ xoay gimbal và socket còn khả dụng: hủy vòng lặp rồi gửi 1 gói STOP trước khi đóng socket
        boolean wasMoving;
        synchronized (gimbalLock) {
            wasMoving = gimbalVelActive;
        }
        if (wasMoving && isConnected && socket != null && targetAddress != null) {
            resetGimbalRuntimeState(true);
        } else {
            resetGimbalRuntimeState(false);
        }

        isConnected = false;
        lastValidLinkPacketMs = 0L;
        lastValidGimbalTelemetryMs = 0L;
        lastValidBleStatusMs = 0L;
        latestGimbalTelemetry = null;
        latestBleStatus = null;

        if (gimbalExecutor != null) {
            gimbalExecutor.shutdownNow();
            gimbalExecutor = null;
        }
        if (sendExecutor != null) {
            sendExecutor.shutdownNow();
            sendExecutor = null;
        }

        if (receiveThread != null) {
            receiveThread.interrupt();
            receiveThread = null;
        }

        try {
            if (socket != null) socket.close();
        } catch (Exception ignored) {}
        socket = null;

        notifyState(false, "Đã ngắt kết nối");
    }

    private void startGimbalExecutor() {
        if (gimbalExecutor != null && !gimbalExecutor.isShutdown()) {
            gimbalExecutor.shutdownNow();
        }
        gimbalExecutor = Executors.newSingleThreadScheduledExecutor();
    }

    private void resetGimbalRuntimeState(boolean sendFinalStop) {
        byte[] stopFrame = null;
        synchronized (gimbalLock) {
            gimbalVelActive = false;
            gimbalPan = 0f;
            gimbalTilt = 0f;
            gimbalRoll = 0f;
            if (gimbalVelFuture != null) {
                gimbalVelFuture.cancel(false);
                gimbalVelFuture = null;
            }
            if (pendingOneShot != null) {
                if (pendingOneShot.retryFuture != null) {
                    pendingOneShot.retryFuture.cancel(false);
                }
                pendingOneShot = null;
            }
            if (sendFinalStop) {
                gimbalSeq = (gimbalSeq + 1) & 0xFFFF;
                stopFrame = buildGimbalCmdFrame(gimbalSeq, GIMBAL_CMD_STOP, 0f, 0f, 0f, gimbalSpeedPct);
            }
        }
        if (stopFrame != null) {
            sendRawPacket(stopFrame);
        }
    }

    private void startSendLoop() {
        if (sendExecutor != null) {
            sendExecutor.shutdownNow();
        }
        sendExecutor = Executors.newSingleThreadScheduledExecutor();
        sendExecutor.scheduleAtFixedRate(() -> {
            if (!isConnected || socket == null || targetAddress == null) return;

            if (permissionMode == ControlPermission.VIEWER && burstPacketsRemaining <= 0) {
                return;
            }

            boolean shouldSend = isActivelyDriving || burstPacketsRemaining > 0;
            if (!shouldSend) {
                return;
            }

            if (burstPacketsRemaining > 0) {
                burstPacketsRemaining--;
            }

            try {
                byte[] frame = new byte[47];

                // 1. Header & SEQ & ID
                frame[0] = (byte) 0xAA;
                frame[1] = (byte) (txSeqCount & 0xFF);
                frame[2] = (byte) ((txSeqCount >> 8) & 0xFF);
                frame[3] = stateRun;

                // 2. Data
                putFloatLE(frame, 4, setX);
                putFloatLE(frame, 8, setY);
                putFloatLE(frame, 12, setTheta);
                putFloatLE(frame, 16, setVx);
                putFloatLE(frame, 20, setVy);
                putFloatLE(frame, 24, setW);
                putFloatLE(frame, 28, setW1);
                putFloatLE(frame, 32, setW2);
                putFloatLE(frame, 36, setW3);
                putFloatLE(frame, 40, setW4);

                // 3. CRC16
                int crc = calculateCRC16(frame, 44);
                frame[44] = (byte) (crc & 0xFF);
                frame[45] = (byte) ((crc >> 8) & 0xFF);

                // 4. Footer
                frame[46] = 0x55;

                DatagramPacket packet = new DatagramPacket(frame, frame.length, targetAddress, targetPort);
                if (socket != null) {
                    socket.send(packet);
                }
                txSeqCount = (txSeqCount + 1) & 0xFFFF;

                // Sau khi burst xong lệnh 0x0D / 0x0E thì giữ nguyên stateRun = 0x01 để tránh gửi nhầm
                if (!isActivelyDriving && burstPacketsRemaining == 0 && (stateRun == 0x0E)) {
                    stateRun = 0x01;
                }
            } catch (Exception e) {
                Log.e(TAG, "Lỗi gửi frame UDP: " + e.getMessage());
            }
        }, 0, SEND_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void startReceiveLoop() {
        receiveThread = new Thread(() -> {
            byte[] buffer = new byte[256];
            while (isConnected && socket != null && !Thread.currentThread().isInterrupted()) {
                try {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    socket.receive(packet);

                    int len = packet.getLength();
                    byte[] data = packet.getData();
                    long nowMs = System.currentTimeMillis();

                    // 1. Frame Telemetry Xe Mecanum (86B) - phân loại theo chiều dài & STX/ETX/CRC trước (vì byte [1] thuộc SEQ)
                    if (len == 86 && (data[0] & 0xFF) == STX && (data[85] & 0xFF) == ETX) {
                        int receivedCrc = getUShortLE(data, 83);
                        int calculatedCrc = calculateCRC16(data, 83);
                        if (receivedCrc != calculatedCrc) continue;

                        lastValidLinkPacketMs = nowMs;

                        int seq = getUShortLE(data, 1);
                        if (isFirstPacket) {
                            expectedSeq = seq;
                            isFirstPacket = false;
                        }
                        expectedSeq = (seq + 1) & 0xFFFF;

                        if ((nowMs - lastTelemetryUiDispatchMs) < TELEMETRY_UI_INTERVAL_MS) {
                            continue;
                        }
                        lastTelemetryUiDispatchMs = nowMs;

                        float[] floats = new float[20];
                        for (int i = 0; i < 20; i++) {
                            int offset = 3 + (i * 4);
                            floats[i] = getFloatLE(data, offset);
                        }

                        double elapsedSec = (nowMs - startTimeMillis) / 1000.0;

                        RobotTelemetry telemetry = new RobotTelemetry(
                            seq, elapsedSec,
                            floats[0], floats[1],
                            floats[2], floats[3],
                            floats[4], floats[5],
                            floats[6], floats[7],
                            floats[8], floats[9],
                            floats[10], floats[11],
                            floats[12], floats[13],
                            floats[14], floats[15],
                            floats[16], floats[17],
                            floats[18], floats[19]
                        );

                        mainHandler.post(() -> {
                            if (onTelemetryReceived != null) {
                                onTelemetryReceived.onTelemetryReceived(telemetry);
                            }
                        });
                        continue;
                    }

                    // 2. Frame Telemetry Gimbal & ACK (0x21, 24B)
                    GimbalTelemetry gimbalTel = parseGimbalTelemetryFrame(data, len, nowMs);
                    if (gimbalTel != null) {
                        lastValidGimbalTelemetryMs = nowMs;
                        latestGimbalTelemetry = gimbalTel;
                        handleGimbalAck(gimbalTel);
                        mainHandler.post(() -> {
                            for (OnGimbalTelemetryListener l : gimbalTelemetryListeners) {
                                try {
                                    l.onGimbalTelemetry(gimbalTel);
                                } catch (Exception ignored) {}
                            }
                        });
                        continue;
                    }

                    // 3. Frame Trạng thái thiết bị BLE (0x22, 9 + 6*N B)
                    BleStatus bleStatus = parseBleStatusFrame(data, len, nowMs);
                    if (bleStatus != null) {
                        lastValidLinkPacketMs = nowMs;
                        lastValidBleStatusMs = nowMs;
                        latestBleStatus = bleStatus;
                        mainHandler.post(() -> {
                            for (OnBleStatusListener l : bleStatusListeners) {
                                try {
                                    l.onBleStatus(bleStatus);
                                } catch (Exception ignored) {}
                            }
                        });
                    }
                } catch (Exception ignored) {
                    if (!isConnected) break;
                }
            }
        }, "RobotUdpReceiver");
        receiveThread.start();
    }

    private void requestMissingPacket(int missingSeq) {
        try {
            byte[] reqPacket = new byte[5];
            reqPacket[0] = (byte) 0xAA;
            reqPacket[1] = (byte) 0xFF;
            reqPacket[2] = (byte) (missingSeq & 0xFF);
            reqPacket[3] = (byte) ((missingSeq >> 8) & 0xFF);
            reqPacket[4] = 0x55;
            sendRawPacket(reqPacket);
        } catch (Exception ignored) {}
    }

    public void sendWakeUpPacket() {
        ScheduledExecutorService exec = gimbalExecutor != null ? gimbalExecutor : sendExecutor;
        byte[] wakeUp = new byte[]{(byte) 0xAA, (byte) 0xFF, 0x00, 0x00, 0x55};
        if (exec != null && !exec.isShutdown()) {
            exec.execute(() -> sendRawPacket(wakeUp));
        }
    }

    private void sendRawPacket(byte[] bytes) {
        try {
            DatagramSocket s = socket;
            InetAddress addr = targetAddress;
            if (s != null && !s.isClosed() && addr != null) {
                DatagramPacket packet = new DatagramPacket(bytes, bytes.length, addr, targetPort);
                s.send(packet);
            }
        } catch (Exception ignored) {}
    }

    private void notifyState(boolean connected, String message) {
        mainHandler.post(() -> {
            if (onConnectionStateChanged != null) {
                onConnectionStateChanged.onConnectionStateChanged(connected, message);
            }
        });
    }

    public void setPermission(ControlPermission mode) {
        setPermission(mode, "");
    }

    public void setPermission(ControlPermission mode, String reason) {
        permissionMode = mode;
        if (mode == ControlPermission.VIEWER) {
            isActivelyDriving = false;
            burstPacketsRemaining = 0;
            stateRun = 0x01;
            setW1 = 0.0f; setW2 = 0.0f; setW3 = 0.0f; setW4 = 0.0f;
        }
        mainHandler.post(() -> {
            if (onPermissionChanged != null) {
                onPermissionChanged.onPermissionChanged(mode, reason);
            }
        });
    }

    public ControlPermission cyclePermissionMode() {
        ControlPermission prev = permissionMode;
        ControlPermission next;
        if (prev == ControlPermission.AUTO) next = ControlPermission.MASTER;
        else if (prev == ControlPermission.MASTER) next = ControlPermission.VIEWER;
        else next = ControlPermission.AUTO;

        setPermission(next);
        if (next == ControlPermission.MASTER) {
            ButtonSyncManager.sendButtonEvent("PERMISSION", "MASTER", "TABLET");
        } else if (prev == ControlPermission.MASTER) {
            ButtonSyncManager.sendButtonEvent("PERMISSION", "RELEASE", "TABLET");
        }
        return next;
    }

    public void yieldControlToRemote() {
        isActivelyDriving = false;
        burstPacketsRemaining = 0;
        stateRun = 0x01;
        setW1 = 0.0f; setW2 = 0.0f; setW3 = 0.0f; setW4 = 0.0f;
    }

    public void moveForward(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (isPressed) {
            stateRun = 0x03;
            setW1 = manualSpeed; setW2 = manualSpeed; setW3 = manualSpeed; setW4 = manualSpeed;
            isActivelyDriving = true;
            burstPacketsRemaining = 0;
        } else {
            stopMotors();
        }
    }

    public void moveBackward(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (isPressed) {
            stateRun = 0x03;
            setW1 = -manualSpeed; setW2 = -manualSpeed; setW3 = -manualSpeed; setW4 = -manualSpeed;
            isActivelyDriving = true;
            burstPacketsRemaining = 0;
        } else {
            stopMotors();
        }
    }

    public void strafeLeft(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (isPressed) {
            stateRun = 0x03;
            setW1 = -manualSpeed; setW2 = manualSpeed; setW3 = manualSpeed; setW4 = -manualSpeed;
            isActivelyDriving = true;
            burstPacketsRemaining = 0;
        } else {
            stopMotors();
        }
    }

    public void strafeRight(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (isPressed) {
            stateRun = 0x03;
            setW1 = manualSpeed; setW2 = -manualSpeed; setW3 = -manualSpeed; setW4 = manualSpeed;
            isActivelyDriving = true;
            burstPacketsRemaining = 0;
        } else {
            stopMotors();
        }
    }

    public void turnLeft(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        isTurnLeftActive = isPressed;
        updateCombinedManualDrive();
    }

    public void turnRight(boolean isPressed) {
        if (permissionMode == ControlPermission.VIEWER) return;
        isTurnRightActive = isPressed;
        updateCombinedManualDrive();
    }

    public void driveJoystick(float nx, float ny) {
        if (permissionMode == ControlPermission.VIEWER) return;
        float mag = (float) Math.hypot(nx, ny);
        if (mag < 0.12f) {
            activeJoyX = 0.0f;
            activeJoyY = 0.0f;
        } else {
            activeJoyX = Math.max(-1f, Math.min(1f, nx));
            activeJoyY = Math.max(-1f, Math.min(1f, ny));
        }
        updateCombinedManualDrive();
    }

    public void driveGamepad(float lx, float ly, float rx) {
        if (permissionMode == ControlPermission.VIEWER) return;
        float mag = (float) Math.hypot(lx, ly);
        if (mag < 0.12f) {
            activeJoyX = 0.0f;
            activeJoyY = 0.0f;
        } else {
            activeJoyX = Math.max(-1f, Math.min(1f, lx));
            activeJoyY = Math.max(-1f, Math.min(1f, ly));
        }

        if (Math.abs(rx) < 0.12f) {
            isTurnLeftActive = false;
            isTurnRightActive = false;
        } else if (rx < 0) {
            isTurnLeftActive = true;
            isTurnRightActive = false;
        } else {
            isTurnLeftActive = false;
            isTurnRightActive = true;
        }
        updateCombinedManualDrive();
    }

    private void ensureConnectedForDrive() {
        if (!isConnected && lastTargetIp != null && !lastTargetIp.isEmpty()) {
            connect(lastTargetIp, targetPort);
        }
    }

    private void updateCombinedManualDrive() {
        if (permissionMode == ControlPermission.VIEWER) return;

        float tx = activeJoyX;
        float ty = activeJoyY;
        float joyMag = (float) Math.hypot(tx, ty);
        boolean hasJoy = joyMag >= 0.12f;

        float turnDir = 0.0f;
        if (isTurnLeftActive && !isTurnRightActive) turnDir = -1.0f;
        else if (isTurnRightActive && !isTurnLeftActive) turnDir = 1.0f;
        boolean hasTurn = turnDir != 0.0f;

        if (!hasJoy && !hasTurn) {
            stopMotors();
            return;
        }
        ensureConnectedForDrive();

        float t1 = hasJoy ? (ty + tx) : 0.0f;
        float t2 = hasJoy ? (ty - tx) : 0.0f;
        float t3 = hasJoy ? (ty - tx) : 0.0f;
        float t4 = hasJoy ? (ty + tx) : 0.0f;

        float rotWeight = hasJoy ? 0.85f : 1.0f;
        float r1 = turnDir * rotWeight;
        float r2 = turnDir * rotWeight;
        float r3 = -turnDir * rotWeight;
        float r4 = -turnDir * rotWeight;

        float raw1 = t1 + r1;
        float raw2 = t2 + r2;
        float raw3 = t3 + r3;
        float raw4 = t4 + r4;

        float peak = Math.max(1.0f, Math.max(Math.abs(raw1), Math.max(Math.abs(raw2), Math.max(Math.abs(raw3), Math.abs(raw4)))));

        stateRun = 0x03;
        setW1 = (raw1 / peak) * manualSpeed;
        setW2 = (raw2 / peak) * manualSpeed;
        setW3 = (raw3 / peak) * manualSpeed;
        setW4 = (raw4 / peak) * manualSpeed;
        isActivelyDriving = true;
        burstPacketsRemaining = 0;
    }

    public void stopMotors() {
        activeJoyX = 0.0f;
        activeJoyY = 0.0f;
        isTurnLeftActive = false;
        isTurnRightActive = false;
        stateRun = 0x01;
        setW1 = 0.0f;
        setW2 = 0.0f;
        setW3 = 0.0f;
        setW4 = 0.0f;
        isActivelyDriving = false;
        burstPacketsRemaining = 8;
        sendImmediateStopPacket();
    }

    private void sendImmediateStopPacket() {
        ScheduledExecutorService exec = sendExecutor;
        if (!isConnected || socket == null || targetAddress == null || exec == null || exec.isShutdown()) {
            return;
        }
        try {
            exec.execute(() -> {
                if (!isConnected || socket == null || targetAddress == null || isActivelyDriving) return;
                try {
                    byte[] frame = new byte[47];
                    frame[0] = (byte) 0xAA;
                    frame[1] = (byte) (txSeqCount & 0xFF);
                    frame[2] = (byte) ((txSeqCount >> 8) & 0xFF);
                    frame[3] = 0x01;
                    int crc = calculateCRC16(frame, 44);
                    frame[44] = (byte) (crc & 0xFF);
                    frame[45] = (byte) ((crc >> 8) & 0xFF);
                    frame[46] = 0x55;
                    DatagramPacket packet = new DatagramPacket(frame, frame.length, targetAddress, targetPort);
                    if (socket != null) {
                        socket.send(packet);
                    }
                    txSeqCount = (txSeqCount + 1) & 0xFFFF;
                } catch (Exception ignored) {}
            });
        } catch (Exception ignored) {}
    }

    public void setWheelVelocities(float w1, float w2, float w3, float w4) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (w1 == 0f && w2 == 0f && w3 == 0f && w4 == 0f) {
            stopMotors();
            return;
        }
        stateRun = 0x02;
        setW1 = w1;
        setW2 = w2;
        setW3 = w3;
        setW4 = w4;
        isActivelyDriving = true;
        burstPacketsRemaining = 0;
    }

    public void setAutoWheelVelocities(float w1, float w2, float w3, float w4, float vx, float vy, float w) {
        if (permissionMode == ControlPermission.VIEWER) return;
        if (Math.abs(w1) < 0.05f && Math.abs(w2) < 0.05f && Math.abs(w3) < 0.05f && Math.abs(w4) < 0.05f) {
            stopMotors();
            return;
        }
        stateRun = 0x03;
        setVx = vx;
        setVy = vy;
        setW = w;
        setW1 = w1;
        setW2 = w2;
        setW3 = w3;
        setW4 = w4;
        isActivelyDriving = true;
        burstPacketsRemaining = 4;
    }

    public void resetWheelVelocities() {
        stopMotors();
    }

    public void circleLine() {
        if (permissionMode == ControlPermission.VIEWER) return;
        stateRun = 0x04;
        isActivelyDriving = true;
        burstPacketsRemaining = 0;
    }

    public void returnHome() {
        if (permissionMode == ControlPermission.VIEWER) return;
        stateRun = 0x05;
        setX = 0.0f;
        setY = 0.0f;
        setTheta = 0.0f;
        isActivelyDriving = true;
        burstPacketsRemaining = 0;
    }

    public void emergencyStop() {
        activeJoyX = 0.0f;
        activeJoyY = 0.0f;
        isTurnLeftActive = false;
        isTurnRightActive = false;
        stateRun = 0x01;
        setX = 0.0f;
        setY = 0.0f;
        setTheta = 0.0f;
        setVx = 0.0f;
        setVy = 0.0f;
        setW = 0.0f;
        setW1 = 0.0f;
        setW2 = 0.0f;
        setW3 = 0.0f;
        setW4 = 0.0f;
        isActivelyDriving = false;
        burstPacketsRemaining = 16;
        sendControlJsonToPi8001("{\"auto_enable\":false,\"cmd\":\"STOP\"}");
    }

    public void setRobotValues(float vx, float vy, float w, float x, float y, float thetaDeg) {
        if (permissionMode == ControlPermission.VIEWER) return;
        setVx = vx;
        setVy = vy;
        setW = w;
        setX = x;
        setY = y;
        setTheta = (float) (thetaDeg * Math.PI / 180.0);
        stateRun = 0x06;
        isActivelyDriving = true;
        burstPacketsRemaining = 0;
    }

    public void resetRobotValues() {
        setVx = 0.0f;
        setVy = 0.0f;
        setW = 0.0f;
        setX = 0.0f;
        setY = 0.0f;
        setTheta = 0.0f;
        isActivelyDriving = false;
        burstPacketsRemaining = 8;
    }

    // =========================================================================
    // ĐIỀU KHIỂN GIMBAL QUA UDP CỔNG 5001 (FRAME 0x20 / ACK 0x21)
    // =========================================================================

    public void setGimbalSpeedPct(int speedPct) {
        if (speedPct == 0) {
            this.gimbalSpeedPct = 0;
        } else {
            this.gimbalSpeedPct = Math.max(10, Math.min(100, speedPct));
        }
    }

    /**
     * Bắt đầu hoặc cập nhật tốc độ xoay Gimbal (0x01 MOVE_VEL) lặp ở ~15.4Hz (trong 10-20Hz).
     * Nếu cả 3 trục đều bằng 0 -> tự động chuyển sang stopGimbalMotion() (hủy vòng lặp + gửi STOP 0x00).
     */
    public void setGimbalVelocity(float pan, float tilt, float roll) {
        if (permissionMode == ControlPermission.VIEWER) return;
        float cp = clampUnit(pan);
        float ct = clampUnit(tilt);
        float cr = clampUnit(roll);
        if (Math.abs(cp) < 0.01f && Math.abs(ct) < 0.01f && Math.abs(cr) < 0.01f) {
            stopGimbalMotion();
            return;
        }
        if (!isConnected || socket == null || targetAddress == null) return;

        synchronized (gimbalLock) {
            gimbalPan = cp;
            gimbalTilt = ct;
            gimbalRoll = cr;
            gimbalVelActive = true;

            if (gimbalExecutor == null || gimbalExecutor.isShutdown()) {
                startGimbalExecutor();
            }
            if (gimbalVelFuture == null || gimbalVelFuture.isCancelled() || gimbalVelFuture.isDone()) {
                gimbalVelFuture = gimbalExecutor.scheduleAtFixedRate(() -> {
                    byte[] frame = null;
                    synchronized (gimbalLock) {
                        if (!gimbalVelActive || !isConnected || socket == null || targetAddress == null) {
                            return;
                        }
                        gimbalSeq = (gimbalSeq + 1) & 0xFFFF;
                        frame = buildGimbalCmdFrame(
                                gimbalSeq, GIMBAL_CMD_MOVE_VEL,
                                gimbalPan, gimbalTilt, gimbalRoll, gimbalSpeedPct
                        );
                    }
                    sendRawPacket(frame);
                }, 0L, GIMBAL_VEL_INTERVAL_MS, TimeUnit.MILLISECONDS);
            }
        }
    }

    /**
     * Dừng xoay Gimbal an toàn (chống race):
     * 1. Hủy vòng gửi MOVE_VEL trước dưới gimbalLock.
     * 2. Gửi ngay lệnh STOP (0x00) kể cả khi đang chờ ACK lệnh khác.
     */
    public void stopGimbalMotion() {
        boolean canSend;
        synchronized (gimbalLock) {
            gimbalVelActive = false;
            gimbalPan = 0f;
            gimbalTilt = 0f;
            gimbalRoll = 0f;
            if (gimbalVelFuture != null) {
                gimbalVelFuture.cancel(false);
                gimbalVelFuture = null;
            }
            canSend = isConnected && socket != null && targetAddress != null;
        }
        if (canSend) {
            sendGimbalOneShot(GIMBAL_CMD_STOP);
        }
    }

    /**
     * Gửi lệnh Gimbal bấm 1 lần (STOP 0x00 hoặc 0x02..0x08):
     * - Tăng SEQ (wrap uint16 0..65535).
     * - Gửi lần đầu + tối đa 3 lần retry (mỗi lần cách 90ms, giữ nguyên SEQ) tới khi nhận 0x21 ACK khớp (LAST_CMD, LAST_CMD_SEQ).
     * - Cho phép STOP hoặc lệnh mới ngắt retry của lệnh cũ ngay lập tức.
     */
    public int sendGimbalOneShot(int cmd) {
        int cleanCmd = cmd & 0xFF;
        if (permissionMode == ControlPermission.VIEWER && cleanCmd != GIMBAL_CMD_STOP && cleanCmd != GIMBAL_CMD_TELEMETRY_REFRESH) {
            return -1;
        }
        if (!isConnected || socket == null || targetAddress == null) {
            notifyGimbalAck(cleanCmd, -1, false, 0, "Chưa kết nối UDP 5001");
            return -1;
        }

        final int assignedSeq;
        final byte[] frame;
        final PendingOneShot pending;

        synchronized (gimbalLock) {
            // Nếu gửi lệnh dừng hoặc recenter/sleep -> đảm bảo tắt vòng gửi velocity trước
            if (cleanCmd == GIMBAL_CMD_STOP || cleanCmd == GIMBAL_CMD_RECENTER || cleanCmd == GIMBAL_CMD_SLEEP) {
                gimbalVelActive = false;
                gimbalPan = 0f;
                gimbalTilt = 0f;
                gimbalRoll = 0f;
                if (gimbalVelFuture != null) {
                    gimbalVelFuture.cancel(false);
                    gimbalVelFuture = null;
                }
            }

            if (pendingOneShot != null && pendingOneShot.retryFuture != null) {
                pendingOneShot.retryFuture.cancel(false);
            }

            gimbalSeq = (gimbalSeq + 1) & 0xFFFF;
            assignedSeq = gimbalSeq;
            frame = buildGimbalCmdFrame(assignedSeq, cleanCmd, 0f, 0f, 0f, gimbalSpeedPct);
            pending = new PendingOneShot(cleanCmd, assignedSeq);
            pendingOneShot = pending;

            if (gimbalExecutor == null || gimbalExecutor.isShutdown()) {
                startGimbalExecutor();
            }

            // Gửi lần đầu ngay trên executor (tránh NetworkOnMainThreadException)
            gimbalExecutor.execute(() -> sendRawPacket(frame));

            // Lên lịch tối đa 3 lần retry (mỗi lần cách 90ms, cùng SEQ) + kiểm tra timeout ở nhịp thứ 4
            pending.retryFuture = gimbalExecutor.scheduleAtFixedRate(() -> {
                boolean shouldResend = false;
                boolean timedOut = false;
                int retriesUsed = 0;
                synchronized (gimbalLock) {
                    if (pendingOneShot != pending || !isConnected) {
                        if (pending.retryFuture != null) pending.retryFuture.cancel(false);
                        return;
                    }
                    if (pending.retriesSent < GIMBAL_MAX_RETRIES) {
                        pending.retriesSent++;
                        shouldResend = true;
                    } else {
                        timedOut = true;
                        retriesUsed = pending.retriesSent;
                        pendingOneShot = null;
                        if (pending.retryFuture != null) pending.retryFuture.cancel(false);
                    }
                }
                if (shouldResend) {
                    sendRawPacket(frame);
                } else if (timedOut) {
                    notifyGimbalAck(cleanCmd, assignedSeq, false, retriesUsed,
                            getGimbalCmdName(cleanCmd) + " #" + assignedSeq + ": Hết thời gian chờ ACK");
                }
            }, GIMBAL_RETRY_INTERVAL_MS, GIMBAL_RETRY_INTERVAL_MS, TimeUnit.MILLISECONDS);
        }

        return assignedSeq;
    }

    private void handleGimbalAck(GimbalTelemetry tel) {
        PendingOneShot matched = null;
        int retriesUsed = 0;
        synchronized (gimbalLock) {
            if (pendingOneShot != null
                    && tel.lastCmdSeq == pendingOneShot.seq
                    && tel.lastCmd == pendingOneShot.cmd) {
                matched = pendingOneShot;
                retriesUsed = matched.retriesSent;
                if (matched.retryFuture != null) {
                    matched.retryFuture.cancel(false);
                }
                pendingOneShot = null;
            }
        }
        if (matched != null) {
            notifyGimbalAck(matched.cmd, matched.seq, true, retriesUsed,
                    getGimbalCmdName(matched.cmd) + " #" + matched.seq + ": ACK OK"
                            + (retriesUsed > 0 ? " (retry " + retriesUsed + ")" : ""));
        }
    }

    private void notifyGimbalAck(int cmd, int seq, boolean acked, int retriesUsed, String message) {
        mainHandler.post(() -> {
            for (OnGimbalAckListener l : gimbalAckListeners) {
                try {
                    l.onGimbalCommandResult(cmd, seq, acked, retriesUsed, message);
                } catch (Exception ignored) {}
            }
        });
    }

    public int gimbalRecenter() { return sendGimbalOneShot(GIMBAL_CMD_RECENTER); }
    public int gimbalSleep() { return sendGimbalOneShot(GIMBAL_CMD_SLEEP); }
    public int gimbalWake() { return sendGimbalOneShot(GIMBAL_CMD_WAKE); }
    public int gimbalToggleMotor() { return sendGimbalOneShot(GIMBAL_CMD_MOTOR_TOGGLE); }
    public int gimbalCalibrateZero() { return sendGimbalOneShot(GIMBAL_CMD_CALIBRATE_ZERO); }
    public int gimbalClearCalibrateZero() { return sendGimbalOneShot(GIMBAL_CMD_CALIBRATE_CLEAR); }
    public int gimbalRefreshTelemetry() { return sendGimbalOneShot(GIMBAL_CMD_TELEMETRY_REFRESH); }

    public static float clampUnit(float v) {
        if (Float.isNaN(v) || Float.isInfinite(v)) return 0f;
        return Math.max(-1.0f, Math.min(1.0f, v));
    }

    /**
     * Đóng gói Frame 0x20 (21 bytes) điều khiển Gimbal theo đúng đặc tả UDP 5001.
     */
    public static byte[] buildGimbalCmdFrame(int seq, int cmd, float pan, float tilt, float roll, int speedPct) {
        byte[] f = new byte[21];
        f[0] = (byte) STX;
        f[1] = (byte) FRAME_TYPE_GIMBAL_CMD;
        int s = seq & 0xFFFF;
        f[2] = (byte) (s & 0xFF);
        f[3] = (byte) ((s >>> 8) & 0xFF);
        f[4] = (byte) (cmd & 0xFF);
        putFloatLE(f, 5, clampUnit(pan));
        putFloatLE(f, 9, clampUnit(tilt));
        putFloatLE(f, 13, clampUnit(roll));
        int effSpeed = (speedPct == 0) ? 0 : Math.max(10, Math.min(100, speedPct));
        f[17] = (byte) (effSpeed & 0xFF);
        int crc = calculateCRC16(f, 18);
        f[18] = (byte) (crc & 0xFF);
        f[19] = (byte) ((crc >>> 8) & 0xFF);
        f[20] = (byte) ETX;
        return f;
    }

    /**
     * Giải mã Frame 0x21 (24 bytes) Telemetry Gimbal & ACK. Trả về null nếu sai chiều dài/STX/ETX/CRC.
     */
    public static GimbalTelemetry parseGimbalTelemetryFrame(byte[] data, int len, long nowMs) {
        if (data == null || len != 24 || data.length < 24) return null;
        if ((data[0] & 0xFF) != STX || (data[1] & 0xFF) != FRAME_TYPE_GIMBAL_TELEMETRY || (data[23] & 0xFF) != ETX) {
            return null;
        }
        int rxCrc = getUShortLE(data, 21);
        if (rxCrc != calculateCRC16(data, 21)) return null;

        int seq = getUShortLE(data, 2);
        int flags = data[4] & 0xFF;
        int batPct = data[5] & 0xFF;
        float panDeg = getFloatLE(data, 6);
        float tiltDeg = getFloatLE(data, 10);
        float rollDeg = getFloatLE(data, 14);
        int lastCmd = data[18] & 0xFF;
        int lastCmdSeq = getUShortLE(data, 19);
        return new GimbalTelemetry(seq, flags, batPct, panDeg, tiltDeg, rollDeg, lastCmd, lastCmdSeq, nowMs);
    }

    /**
     * Giải mã Frame 0x22 (9 + 6*N bytes, 0 <= N <= 12) Trạng thái thiết bị BLE.
     * Trả về null nếu sai chiều dài/N/STX/ETX/CRC.
     */
    public static BleStatus parseBleStatusFrame(byte[] data, int len, long nowMs) {
        if (data == null || len < 9 || data.length < len) return null;
        if ((data[0] & 0xFF) != STX || (data[1] & 0xFF) != FRAME_TYPE_BLE_STATUS || (data[len - 1] & 0xFF) != ETX) {
            return null;
        }
        int count = data[5] & 0xFF;
        if (count > 12 || len != 9 + 6 * count) return null;

        int bodyLen = 6 + 6 * count;
        int rxCrc = getUShortLE(data, bodyLen);
        if (rxCrc != calculateCRC16(data, bodyLen)) return null;

        int seq = getUShortLE(data, 2);
        int adapterFlags = data[4] & 0xFF;
        List<BleDeviceInfo> devices = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            int o = 6 + i * 6;
            int devId = data[o] & 0xFF;
            int state = data[o + 1] & 0xFF;
            int devFlags = data[o + 2] & 0xFF;
            byte rssiSigned = data[o + 3]; // int8 có dấu!
            int batPct = data[o + 4] & 0xFF;
            int errCode = data[o + 5] & 0xFF;
            devices.add(new BleDeviceInfo(devId, state, devFlags, rssiSigned, batPct, errCode));
        }
        return new BleStatus(seq, adapterFlags, devices, nowMs);
    }

    /**
     * Bật chế độ Tự động (AUTO) trên Pi / SSH:
     * - App Android KHÔNG tự detect hay tự tính vận tốc bánh xe.
     * - Gửi mã lệnh 0x0D qua cổng 5001 (báo udp_node kích hoạt /follow/start)
     *   và gói lệnh JSON {"auto_enable":true,"cmd":"START"} sang cổng 8001 của Pi,
     *   sau đó nhường toàn quyền điều khiển động cơ cho node Auto trên SSH/Pi.
     */
    public void startRemoteAutoFollow() {
        if (permissionMode == ControlPermission.VIEWER) return;
        activeJoyX = 0.0f;
        activeJoyY = 0.0f;
        isTurnLeftActive = false;
        isTurnRightActive = false;
        setW1 = 0.0f;
        setW2 = 0.0f;
        setW3 = 0.0f;
        setW4 = 0.0f;
        stateRun = 0x0D;
        isActivelyDriving = false;
        burstPacketsRemaining = 6;
        sendControlJsonToPi8001("{\"auto_enable\":true,\"cmd\":\"START\"}");
    }

    /**
     * Tắt chế độ Tự động trên Pi / SSH và thu hồi quyền về Manual / Stop trên App Android:
     * - Gửi mã 0x0E / 0x01 qua cổng 5001 và gói JSON {"auto_enable":false,"cmd":"STOP"} sang cổng 8001.
     */
    public void stopRemoteAutoFollow() {
        if (permissionMode == ControlPermission.VIEWER) return;
        sendControlJsonToPi8001("{\"auto_enable\":false,\"cmd\":\"STOP\",\"found\":false,\"valid\":false,\"distance_m\":0.0}");
        stopMotors();
    }

    private void sendControlJsonToPi8001(final String jsonPayload) {
        Executors.newSingleThreadExecutor().execute(() -> {
            try {
                InetAddress addr = (targetAddress != null) ? targetAddress : InetAddress.getByName(DEFAULT_IP);
                byte[] bytes = jsonPayload.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                try (DatagramSocket s = new DatagramSocket()) {
                    for (int i = 0; i < 3; i++) {
                        DatagramPacket pkt = new DatagramPacket(bytes, bytes.length, addr, 8001);
                        s.send(pkt);
                    }
                }
            } catch (Exception e) {
                Log.w(TAG, "Không thể gửi lệnh điều khiển Auto tới cổng 8001: " + e.getMessage());
            }
        });
    }

    public static int calculateCRC16(byte[] data, int length) {
        int crc = 0xFFFF;
        for (int i = 0; i < length; i++) {
            crc ^= (data[i] & 0xFF);
            for (int j = 0; j < 8; j++) {
                if ((crc & 1) != 0) {
                    crc = (crc >>> 1) ^ 0xA001;
                } else {
                    crc >>>= 1;
                }
            }
        }
        return crc & 0xFFFF;
    }

    private static void putFloatLE(byte[] buffer, int offset, float value) {
        int bits = Float.floatToIntBits(value);
        buffer[offset] = (byte) (bits & 0xFF);
        buffer[offset + 1] = (byte) ((bits >>> 8) & 0xFF);
        buffer[offset + 2] = (byte) ((bits >>> 16) & 0xFF);
        buffer[offset + 3] = (byte) ((bits >>> 24) & 0xFF);
    }

    private static float getFloatLE(byte[] buffer, int offset) {
        int bits = (buffer[offset] & 0xFF) |
                ((buffer[offset + 1] & 0xFF) << 8) |
                ((buffer[offset + 2] & 0xFF) << 16) |
                ((buffer[offset + 3] & 0xFF) << 24);
        float v = Float.intBitsToFloat(bits);
        return (Float.isNaN(v) || Float.isInfinite(v)) ? 0.0f : v;
    }

    private static int getUShortLE(byte[] buffer, int offset) {
        return (buffer[offset] & 0xFF) | ((buffer[offset + 1] & 0xFF) << 8);
    }
}
