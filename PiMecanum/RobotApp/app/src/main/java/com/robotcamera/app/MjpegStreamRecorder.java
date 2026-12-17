package com.robotcamera.app;

import android.content.ContentValues;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Trình ghi video từ luồng MJPEG thời gian thực sang định dạng AVI (Motion-JPEG).
 * - Sử dụng trực tiếp dữ liệu nén JPEG của từng frame (Zero CPU Transcoding).
 * - Hoạt động trên background thread, hoàn toàn không gây lag giao diện hoặc trễ điều khiển.
 * - Lưu trực tiếp vào thư mục Movies/RobotCamera của thiết bị điều khiển.
 */
public class MjpegStreamRecorder {

    private static final String TAG = "MjpegStreamRecorder";

    private static class AviIndexEntry {
        final int offset;
        final int length;

        AviIndexEntry(int offset, int length) {
            this.offset = offset;
            this.length = length;
        }
    }

    private final ExecutorService recordExecutor = Executors.newSingleThreadExecutor();
    private volatile boolean isRecording = false;

    private File tempFile = null;
    private RandomAccessFile raf = null;
    private final List<AviIndexEntry> indexEntries = new ArrayList<>();
    private int moviListOffset = 0;
    private int moviDataSize = 0;
    private int frameCount = 0;
    private int videoWidth = 1280;
    private int videoHeight = 720;
    private int fps = 25;
    private long startTimeMs = 0;
    private Context appContext = null;
    private String finalFileName = null;

    public synchronized boolean isRecording() {
        return isRecording;
    }

    public synchronized void startRecording(Context context, int width, int height, int expectedFps) {
        if (isRecording) return;
        this.appContext = context.getApplicationContext();
        this.videoWidth = width > 0 ? width : 1280;
        this.videoHeight = height > 0 ? height : 720;
        this.fps = expectedFps > 0 ? expectedFps : 25;
        this.frameCount = 0;
        this.indexEntries.clear();
        this.moviDataSize = 0;
        this.startTimeMs = System.currentTimeMillis();

        String timeStamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
        this.finalFileName = "ROBOT_CONTROLLER_" + timeStamp + ".avi";

        try {
            File cacheDir = context.getExternalCacheDir() != null ? context.getExternalCacheDir() : context.getCacheDir();
            tempFile = new File(cacheDir, "rec_temp_" + System.currentTimeMillis() + ".avi");
            raf = new RandomAccessFile(tempFile, "rw");

            // Viết Header tạm thời (sẽ cập nhật lại kích thước khi kết thúc)
            writeDummyHeader(raf, videoWidth, videoHeight, fps);
            moviListOffset = (int) raf.getFilePointer();

            isRecording = true;
            Log.i(TAG, "Bắt đầu ghi video MJPEG sang file: " + tempFile.getAbsolutePath());
        } catch (Exception e) {
            Log.e(TAG, "Lỗi khởi tạo file ghi: " + e.getMessage(), e);
            cleanup();
        }
    }

    public void feedFrame(byte[] jpegBytes, int width, int height) {
        if (!isRecording || raf == null || jpegBytes == null || jpegBytes.length == 0) return;

        recordExecutor.execute(() -> {
            synchronized (MjpegStreamRecorder.this) {
                if (!isRecording || raf == null) return;
                try {
                    if (width > 0 && height > 0) {
                        videoWidth = width;
                        videoHeight = height;
                    }

                    int curOffset = (int) (raf.getFilePointer() - moviListOffset);
                    int length = jpegBytes.length;

                    // Chunk ID: '00dc' (Video frame)
                    raf.writeBytes("00dc");
                    writeLittleEndianInt(raf, length);
                    raf.write(jpegBytes);

                    // Padding byte nếu chiều dài lẻ
                    if (length % 2 != 0) {
                        raf.write(0);
                    }

                    indexEntries.add(new AviIndexEntry(curOffset, length));
                    moviDataSize += 8 + length + (length % 2 != 0 ? 1 : 0);
                    frameCount++;
                } catch (Exception e) {
                    Log.w(TAG, "Lỗi ghi frame: " + e.getMessage());
                }
            }
        });
    }

    public synchronized void stopRecording(OnRecordingSavedListener listener) {
        if (!isRecording) return;
        isRecording = false;

        recordExecutor.execute(() -> {
            File outputTemp = tempFile;
            Context ctx = appContext;
            String fileName = finalFileName;

            try {
                synchronized (MjpegStreamRecorder.this) {
                    if (raf != null) {
                        // Tính toán FPS thực tế dựa trên thời gian ghi
                        long elapsed = System.currentTimeMillis() - startTimeMs;
                        if (elapsed > 1000 && frameCount > 0) {
                            fps = Math.max(1, (int) Math.round((frameCount * 1000.0) / elapsed));
                        }

                        // Viết idx1 chunk (Index)
                        int idx1Size = indexEntries.size() * 16;
                        raf.writeBytes("idx1");
                        writeLittleEndianInt(raf, idx1Size);
                        for (AviIndexEntry entry : indexEntries) {
                            raf.writeBytes("00dc");
                            writeLittleEndianInt(raf, 0x10); // AVIIF_KEYFRAME
                            writeLittleEndianInt(raf, entry.offset);
                            writeLittleEndianInt(raf, entry.length);
                        }

                        int totalFileSize = (int) raf.length();

                        // Quay lại cập nhật các trường độ dài trong Header
                        raf.seek(0);
                        writeRealHeader(raf, totalFileSize, videoWidth, videoHeight, fps, frameCount, moviDataSize);

                        raf.close();
                        raf = null;
                    }
                }

                // Chuyển file từ Cache sang MediaStore Movies/RobotCamera
                if (outputTemp != null && outputTemp.exists() && outputTemp.length() > 1024 && ctx != null) {
                    Uri savedUri = exportToMediaStore(ctx, outputTemp, fileName);
                    outputTemp.delete();
                    if (listener != null) {
                        listener.onSaved(savedUri, fileName, frameCount);
                    }
                } else {
                    if (outputTemp != null) outputTemp.delete();
                    if (listener != null) {
                        listener.onError("File quay quá ngắn hoặc không có dữ liệu");
                    }
                }
            } catch (Exception e) {
                Log.e(TAG, "Lỗi hoàn tất file video: " + e.getMessage(), e);
                if (listener != null) listener.onError(e.getMessage());
            } finally {
                cleanup();
            }
        });
    }

    private Uri exportToMediaStore(Context context, File sourceFile, String displayName) {
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, displayName);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "video/x-msvideo");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                values.put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/RobotCamera");
            }

            Uri uri = context.getContentResolver().insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                try (java.io.InputStream in = new java.io.FileInputStream(sourceFile);
                     java.io.OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                    byte[] buffer = new byte[64 * 1024];
                    int len;
                    while ((len = in.read(buffer)) > 0) {
                        out.write(buffer, 0, len);
                    }
                }
                return uri;
            }
        } catch (Exception e) {
            Log.e(TAG, "Lỗi lưu vào MediaStore: " + e.getMessage(), e);
        }
        return null;
    }

    private void cleanup() {
        try {
            if (raf != null) {
                raf.close();
                raf = null;
            }
        } catch (Exception ignored) {}
        indexEntries.clear();
        tempFile = null;
    }

    private static void writeLittleEndianInt(RandomAccessFile f, int value) throws Exception {
        byte[] b = new byte[4];
        b[0] = (byte) (value & 0xFF);
        b[1] = (byte) ((value >> 8) & 0xFF);
        b[2] = (byte) ((value >> 16) & 0xFF);
        b[3] = (byte) ((value >> 24) & 0xFF);
        f.write(b);
    }

    private static void writeDummyHeader(RandomAccessFile f, int w, int h, int fps) throws Exception {
        writeRealHeader(f, 0, w, h, fps, 0, 0);
    }

    private static void writeRealHeader(RandomAccessFile f, int totalFileSize, int w, int h, int fps, int frames, int moviSize) throws Exception {
        int usPerFrame = fps > 0 ? (1000000 / fps) : 40000;

        f.writeBytes("RIFF");
        writeLittleEndianInt(f, Math.max(0, totalFileSize - 8));
        f.writeBytes("AVI ");

        // LIST hdrl
        f.writeBytes("LIST");
        writeLittleEndianInt(f, 192); // Kích thước hdrl list
        f.writeBytes("hdrl");

        // avih chunk (56 bytes)
        f.writeBytes("avih");
        writeLittleEndianInt(f, 56);
        writeLittleEndianInt(f, usPerFrame); // us per frame
        writeLittleEndianInt(f, 0);          // max bytes/s
        writeLittleEndianInt(f, 0);          // padding
        writeLittleEndianInt(f, 0x110);      // flags: AVIF_HASINDEX | AVIF_ISINTERLEAVED
        writeLittleEndianInt(f, frames);     // total frames
        writeLittleEndianInt(f, 0);          // initial frames
        writeLittleEndianInt(f, 1);          // streams count
        writeLittleEndianInt(f, 1024 * 1024);// suggested buffer
        writeLittleEndianInt(f, w);          // width
        writeLittleEndianInt(f, h);          // height
        writeLittleEndianInt(f, 0);          // scale
        writeLittleEndianInt(f, 0);          // rate
        writeLittleEndianInt(f, 0);          // start
        writeLittleEndianInt(f, 0);          // length

        // LIST strl (116 bytes)
        f.writeBytes("LIST");
        writeLittleEndianInt(f, 116);
        f.writeBytes("strl");

        // strh (56 bytes)
        f.writeBytes("strh");
        writeLittleEndianInt(f, 56);
        f.writeBytes("vids");                // fccType
        f.writeBytes("MJPG");                // fccHandler
        writeLittleEndianInt(f, 0);          // flags
        writeLittleEndianInt(f, 0);          // priority
        writeLittleEndianInt(f, 0);          // initial frames
        writeLittleEndianInt(f, 1);          // scale
        writeLittleEndianInt(f, fps);        // rate
        writeLittleEndianInt(f, 0);          // start
        writeLittleEndianInt(f, frames);     // length
        writeLittleEndianInt(f, 1024 * 1024);// suggested buffer
        writeLittleEndianInt(f, 10000);      // quality
        writeLittleEndianInt(f, 0);          // sample size
        f.writeShort(0);                     // rcFrame left
        f.writeShort(0);                     // rcFrame top
        f.writeShort((short) w);             // rcFrame right
        f.writeShort((short) h);             // rcFrame bottom

        // strf (40 bytes BITMAPINFOHEADER)
        f.writeBytes("strf");
        writeLittleEndianInt(f, 40);
        writeLittleEndianInt(f, 40);         // biSize
        writeLittleEndianInt(f, w);          // biWidth
        writeLittleEndianInt(f, h);          // biHeight
        f.writeShort((short) 1);             // biPlanes
        f.writeShort((short) 24);            // biBitCount
        f.writeBytes("MJPG");                // biCompression
        writeLittleEndianInt(f, w * h * 3);  // biSizeImage
        writeLittleEndianInt(f, 0);          // biXPelsPerMeter
        writeLittleEndianInt(f, 0);          // biYPelsPerMeter
        writeLittleEndianInt(f, 0);          // biClrUsed
        writeLittleEndianInt(f, 0);          // biClrImportant

        // LIST movi
        f.writeBytes("LIST");
        writeLittleEndianInt(f, Math.max(4, moviSize + 4));
        f.writeBytes("movi");
    }

    public interface OnRecordingSavedListener {
        void onSaved(Uri savedUri, String fileName, int frames);
        void onError(String message);
    }
}
