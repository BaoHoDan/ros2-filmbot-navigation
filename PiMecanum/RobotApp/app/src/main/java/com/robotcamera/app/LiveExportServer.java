package com.robotcamera.app;

import fi.iki.elonen.NanoHTTPD;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * Server phát video thời gian thực độc lập trên Cổng 8081.
 * - Bình thường (chưa quay): Ở chế độ IDLE, KHÔNG gửi dữ liệu, 0% CPU, 0 tải mạng.
 * - Khi bật Quay Video: Tự động kích hoạt phát luồng video realtime cho bên thứ 3 kết nối lấy dữ liệu.
 * - Khi dừng Quay Video: Tự động ngắt luồng ngay lập tức để làm mát xe và giải phóng băng thông.
 */
public class LiveExportServer extends NanoHTTPD {

    public static final int DEFAULT_PORT = 8081;

    public volatile boolean isRecordingActive = false;

    private final CopyOnWriteArrayList<ArrayBlockingQueue<MjpegServer.FramePacket>> clientQueues = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ZeroLatencyExportInputStream> activeStreams = new CopyOnWriteArrayList<>();

    private volatile byte[] latestFrame = null;
    private volatile long latestTimestamp = 0;
    public volatile int currentFps = 0;
    private long lastFpsTime = System.currentTimeMillis();
    private int frameCount = 0;

    public LiveExportServer(int port) {
        super(port);
    }

    public LiveExportServer(int port, java.io.File cacheDir) {
        this(port);
        if (cacheDir != null) {
            setTempFileManagerFactory(ModelApiHandler.createTempFileManagerFactory(cacheDir));
        }
    }

    public LiveExportServer() {
        this(DEFAULT_PORT);
    }

    /**
     * Nhận frame từ Camera Pipeline.
     * Nếu KHÔNG trong trạng thái quay video thì return ngay lập tức (0 tốn CPU).
     */
    public void pushFrame(MjpegServer.FramePacket packet) {
        if (!isRecordingActive) return;
        if (packet == null || packet.bytes == null) return;

        latestFrame = packet.bytes;
        latestTimestamp = packet.timestamp;

        long now = System.currentTimeMillis();
        frameCount++;
        if (now - lastFpsTime >= 1000) {
            currentFps = frameCount;
            frameCount = 0;
            lastFpsTime = now;
        }

        if (clientQueues.isEmpty()) return;

        try {
            for (ArrayBlockingQueue<MjpegServer.FramePacket> queue : clientQueues) {
                while (queue.size() >= 1) {
                    queue.poll();
                }
                queue.offer(packet);
            }
        } catch (Exception ignored) {}
    }

    public void setRecordingActive(boolean active) {
        this.isRecordingActive = active;
        if (!active) {
            // Ngắt kết nối các client đang nhận stream để giải phóng hoàn toàn băng thông
            cleanup();
        }
    }

    @Override
    public Response serve(IHTTPSession session) {
        String uri = session.getUri();
        Map<String, String> headers = session.getHeaders();
        String acceptHeader = headers != null ? headers.get("accept") : null;
        boolean wantsHtml = acceptHeader != null && acceptHeader.contains("text/html");

        if ("/player".equals(uri) || "/outplayed".equals(uri) || "/dvr".equals(uri) || ("/".equals(uri) && wantsHtml)) {
            return newFixedLengthResponse(
                Response.Status.OK, "text/html; charset=utf-8",
                WebPlayerHtml.getHtml(getListeningPort())
            );
        }

        if ("/video".equals(uri) || "/video.mjpeg".equals(uri) || "/stream.mjpeg".equals(uri) || "/".equals(uri)) {
            if (!isRecordingActive) {
                return newFixedLengthResponse(
                    Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT,
                    "Cổng 8081 đang ở chế độ CHỜ. Luồng video chỉ phát khi xe BẬT QUAY VIDEO."
                );
            }
            return serveStream();
        }

        if ("/shot.jpg".equals(uri) || "/photo.jpg".equals(uri) || "/snapshot".equals(uri) || "/frame".equals(uri)) {
            return serveSnapshot();
        }

        if ("/download".equals(uri) || "/video/latest".equals(uri) || "/latest.mp4".equals(uri)) {
            return serveLatestVideoDownload();
        }

        if ("/status".equals(uri)) {
            return newFixedLengthResponse(
                Response.Status.OK, "application/json",
                "{\"service\":\"LiveExportServer\",\"port\":" + getListeningPort() +
                ",\"recordingActive\":" + isRecordingActive +
                ",\"fps\":" + (isRecordingActive ? currentFps : 0) +
                ",\"clients\":" + clientQueues.size() +
                ",\"timestamp\":" + latestTimestamp + "}"
            );
        }

        Response apiResp = ModelApiHandler.handleIfMatched(session);
        if (apiResp != null) {
            return apiResp;
        }

        return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "404 Not Found");
    }

    private Response serveSnapshot() {
        byte[] frame = latestFrame;
        if (frame != null) {
            Response response = newFixedLengthResponse(
                Response.Status.OK, "image/jpeg",
                new ByteArrayInputStream(frame), (long) frame.length
            );
            response.addHeader("Cache-Control", "no-cache, no-store, must-revalidate");
            response.addHeader("Pragma", "no-cache");
            response.addHeader("Expires", "0");
            response.addHeader("X-Timestamp", String.valueOf(latestTimestamp));
            return response;
        } else {
            return newFixedLengthResponse(
                Response.Status.SERVICE_UNAVAILABLE, MIME_PLAINTEXT,
                "Chưa có frame ảnh nào sẵn sàng"
            );
        }
    }

    private Response serveLatestVideoDownload() {
        try {
            java.io.File dir = new java.io.File(
                android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_MOVIES),
                "RobotCamera"
            );
            if (!dir.exists() || !dir.isDirectory()) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Chưa có thư mục Movies/RobotCamera");
            }
            java.io.File[] files = dir.listFiles((d, name) -> name != null && name.toLowerCase().endsWith(".mp4"));
            if (files == null || files.length == 0) {
                return newFixedLengthResponse(Response.Status.NOT_FOUND, MIME_PLAINTEXT, "Thư mục Movies/RobotCamera chưa có video .mp4 nào");
            }
            java.io.File newest = files[0];
            for (java.io.File f : files) {
                if (f.lastModified() > newest.lastModified()) {
                    newest = f;
                }
            }
            Response resp = newFixedLengthResponse(
                Response.Status.OK, "video/mp4",
                new java.io.FileInputStream(newest), newest.length()
            );
            resp.addHeader("Content-Disposition", "attachment; filename=\"" + newest.getName() + "\"");
            return resp;
        } catch (Exception e) {
            return newFixedLengthResponse(Response.Status.INTERNAL_ERROR, MIME_PLAINTEXT, "Lỗi đọc video: " + e.getMessage());
        }
    }

    private Response serveStream() {
        ArrayBlockingQueue<MjpegServer.FramePacket> queue = new ArrayBlockingQueue<>(2);
        clientQueues.add(queue);

        ZeroLatencyExportInputStream stream = new ZeroLatencyExportInputStream(queue, () -> {
            clientQueues.remove(queue);
        });
        activeStreams.add(stream);

        Response res = newChunkedResponse(
            Response.Status.OK,
            "multipart/x-mixed-replace; boundary=--frame",
            stream
        );
        res.addHeader("Cache-Control", "no-cache, private");
        res.addHeader("Connection", "close");
        return res;
    }

    public int getClientCount() {
        return clientQueues.size();
    }

    public void cleanup() {
        for (ZeroLatencyExportInputStream s : activeStreams) {
            try { s.closeStream(); } catch (Exception ignored) {}
        }
        activeStreams.clear();
        clientQueues.clear();
        latestFrame = null;
    }

    @Override
    public void stop() {
        cleanup();
        super.stop();
    }

    private class ZeroLatencyExportInputStream extends InputStream {
        private final ArrayBlockingQueue<MjpegServer.FramePacket> queue;
        private final Runnable onCloseCallback;
        private byte[] currentBuffer;
        private int bufferPos = 0;
        private volatile boolean isClosed = false;

        public ZeroLatencyExportInputStream(ArrayBlockingQueue<MjpegServer.FramePacket> queue, Runnable onCloseCallback) {
            this.queue = queue;
            this.onCloseCallback = onCloseCallback;
        }

        public void closeStream() {
            isClosed = true;
            queue.clear();
        }

        @Override
        public int read() {
            if (isClosed || !isRecordingActive) return -1;
            if (!prepareBuffer()) return -1;
            return currentBuffer[bufferPos++] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) {
            if (isClosed || !isRecordingActive) return -1;
            if (!prepareBuffer()) return -1;
            int available = currentBuffer.length - bufferPos;
            int toRead = Math.min(len, available);
            System.arraycopy(currentBuffer, bufferPos, b, off, toRead);
            bufferPos += toRead;
            return toRead;
        }

        private boolean prepareBuffer() {
            while (!isClosed && isRecordingActive && (currentBuffer == null || bufferPos >= currentBuffer.length)) {
                try {
                    if (isClosed || !isRecordingActive) return false;
                    MjpegServer.FramePacket packet = queue.poll(500, TimeUnit.MILLISECONDS);
                    if (isClosed || !isRecordingActive) return false;
                    if (packet == null) {
                        byte[] fallback = latestFrame;
                        if (fallback != null && !isClosed) {
                            packet = new MjpegServer.FramePacket(fallback, System.currentTimeMillis());
                        } else {
                            if (isClosed) return false;
                            continue;
                        }
                    }

                    while (!queue.isEmpty()) {
                        MjpegServer.FramePacket next = queue.poll();
                        if (next != null) packet = next;
                    }

                    byte[] nextFrame = packet.bytes;
                    String header = "--frame\r\nContent-Type: image/jpeg\r\nContent-Length: " + nextFrame.length + "\r\n\r\n";
                    byte[] headerBytes = header.getBytes(StandardCharsets.US_ASCII);
                    byte[] footerBytes = "\r\n".getBytes(StandardCharsets.US_ASCII);

                    byte[] packetBytes = new byte[headerBytes.length + nextFrame.length + footerBytes.length];
                    System.arraycopy(headerBytes, 0, packetBytes, 0, headerBytes.length);
                    System.arraycopy(nextFrame, 0, packetBytes, headerBytes.length, nextFrame.length);
                    System.arraycopy(footerBytes, 0, packetBytes, headerBytes.length + nextFrame.length, footerBytes.length);

                    currentBuffer = packetBytes;
                    bufferPos = 0;
                } catch (InterruptedException e) {
                    return false;
                }
            }
            return !isClosed && isRecordingActive;
        }

        @Override
        public void close() {
            isClosed = true;
            try {
                super.close();
            } catch (Exception ignored) {}
            if (onCloseCallback != null) {
                onCloseCallback.run();
            }
        }
    }
}
