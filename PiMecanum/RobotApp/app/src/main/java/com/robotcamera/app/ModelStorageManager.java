package com.robotcamera.app;

import android.content.Context;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Quản lý lưu trữ tệp mô hình 3D (OBJ, GLB, MTL, Textures) kết hợp SQLite Database (ModelDatabaseHelper):
 * - Bảo đảm KHÔNG chỉnh sửa hoặc ghi đè tệp gốc của người dùng.
 * - Mỗi phiên tải lên được lưu vào một thư mục cách ly có mã ID định danh duy nhất theo thời gian.
 * - Đồng bộ danh sách & tệp tài nguyên (kèm ảnh texture) vào SQLite để dùng Global cho mọi thiết bị kết nối.
 */
public class ModelStorageManager {

    private static File baseStorageDir = null;
    private static ModelDatabaseHelper dbHelper = null;

    public static synchronized void init(Context context) {
        if (context != null) {
            Context appCtx = context.getApplicationContext();
            File ext = appCtx.getExternalFilesDir("models_3d");
            if (ext != null) {
                baseStorageDir = ext;
            } else {
                baseStorageDir = new File(appCtx.getFilesDir(), "models_3d");
            }
            if (dbHelper == null) {
                dbHelper = new ModelDatabaseHelper(appCtx);
            }
        }
        if (baseStorageDir == null) {
            File docs = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS);
            baseStorageDir = new File(docs, "RobotCamera3DModels");
        }
        if (!baseStorageDir.exists()) {
            baseStorageDir.mkdirs();
        }
        if (dbHelper != null) {
            migrateExistingDiskSessionsToDb();
        }
    }

    public static synchronized File getBaseDir() {
        if (baseStorageDir == null) {
            init(null);
        }
        if (!baseStorageDir.exists()) {
            baseStorageDir.mkdirs();
        }
        return baseStorageDir;
    }

    private static void migrateExistingDiskSessionsToDb() {
        if (dbHelper == null || baseStorageDir == null) return;
        File[] sessionDirs = baseStorageDir.listFiles(File::isDirectory);
        if (sessionDirs == null) return;

        for (File dir : sessionDirs) {
            String sessionId = dir.getName();
            if (dbHelper.hasModel(sessionId)) continue;

            File metaFile = new File(dir, "room_metadata.json");
            if (!metaFile.exists() || metaFile.length() == 0) continue;

            try (FileInputStream fis = new FileInputStream(metaFile)) {
                byte[] data = new byte[(int) metaFile.length()];
                int read = 0;
                while (read < data.length) {
                    int r = fis.read(data, read, data.length - read);
                    if (r < 0) break;
                    read += r;
                }
                JSONObject meta = new JSONObject(new String(data, 0, read, StandardCharsets.UTF_8));
                meta.put("id", sessionId);
                meta.put("session_id", sessionId);

                String mainFile = meta.optString("main_file", "");
                List<ModelDatabaseHelper.AssetRecord> assets = new ArrayList<>();
                String previewImage = null;

                File[] files = dir.listFiles();
                if (files != null) {
                    Arrays.sort(files, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                    for (File f : files) {
                        if (!f.isFile()) continue;
                        String name = f.getName();
                        if ("room_metadata.json".equals(name)) continue;
                        boolean isMain = name.equals(mainFile);
                        String type = classifyAssetType(name, isMain);
                        String mime = guessMimeType(name);
                        assets.add(new ModelDatabaseHelper.AssetRecord(name, type, mime, f.length()));
                        if (previewImage == null && isImageFile(name)) {
                            previewImage = name;
                        }
                    }
                }

                dbHelper.insertOrReplaceModel(
                        sessionId,
                        meta,
                        previewImage,
                        dir.getAbsolutePath(),
                        dir.lastModified(),
                        assets
                );
            } catch (Exception ignored) {}
        }
    }

    private static void copyFile(File src, File dst) throws Exception {
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            byte[] buf = new byte[64 * 1024];
            int len;
            while ((len = in.read(buf)) > 0) {
                out.write(buf, 0, len);
            }
        }
    }

    public static void deleteDirectoryRecursively(File dir) {
        if (dir == null || !dir.exists()) return;
        File[] files = dir.listFiles();
        if (files != null) {
            for (File f : files) {
                if (f.isDirectory()) {
                    deleteDirectoryRecursively(f);
                } else {
                    f.delete();
                }
            }
        }
        dir.delete();
    }

    public static String guessMimeType(String fileName) {
        if (fileName == null) return "application/octet-stream";
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".glb")) return "model/gltf-binary";
        if (lower.endsWith(".obj") || lower.endsWith(".mtl")) return "text/plain; charset=utf-8";
        if (lower.endsWith(".json")) return "application/json; charset=utf-8";
        if (lower.endsWith(".png")) return "image/png";
        if (lower.endsWith(".jpg") || lower.endsWith(".jpeg")) return "image/jpeg";
        if (lower.endsWith(".webp")) return "image/webp";
        if (lower.endsWith(".bmp")) return "image/bmp";
        return "application/octet-stream";
    }

    public static String classifyAssetType(String fileName, boolean isMain) {
        if (isMain) return "MAIN";
        if (fileName == null) return "OTHER";
        String lower = fileName.toLowerCase(Locale.US);
        if (lower.endsWith(".mtl")) return "MTL";
        if (isImageFile(lower)) return "TEXTURE";
        return "OTHER";
    }

    public static boolean isImageFile(String fileName) {
        if (fileName == null) return false;
        String lower = fileName.toLowerCase(Locale.US);
        return lower.endsWith(".png")
                || lower.endsWith(".jpg")
                || lower.endsWith(".jpeg")
                || lower.endsWith(".webp")
                || lower.endsWith(".bmp");
    }

    private static boolean isSafeSingleSegment(String name) {
        return name != null
                && !name.trim().isEmpty()
                && !name.contains("..")
                && !name.contains("/")
                && !name.contains("\\");
    }

    /**
     * Lưu trữ phiên upload tệp OBJ kèm các tài nguyên phụ thuộc (MTL, textures).
     */
    public static synchronized JSONObject saveObjSession(
            String modelName,
            String unit,
            File objTempFile,
            String objOriginalName,
            List<File> assetTempFiles,
            List<String> assetOriginalNames
    ) throws Exception {
        long nowMs = System.currentTimeMillis();
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date(nowMs));
        String shortId = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "obj_" + timestamp + "_" + shortId;

        File sessionDir = new File(getBaseDir(), sessionId);
        if (!sessionDir.exists()) {
            sessionDir.mkdirs();
        }

        try {
            // 1. Sao chép an toàn tệp OBJ chính vào thư mục session
            String safeObjName = (objOriginalName != null && !objOriginalName.trim().isEmpty())
                    ? new File(objOriginalName).getName()
                    : "model.obj";
            File targetObjFile = new File(sessionDir, safeObjName);
            copyFile(objTempFile, targetObjFile);

            List<ModelDatabaseHelper.AssetRecord> assetRecords = new ArrayList<>();
            assetRecords.add(new ModelDatabaseHelper.AssetRecord(
                    safeObjName,
                    "MAIN",
                    guessMimeType(safeObjName),
                    targetObjFile.length()
            ));

            // 2. Sao chép các tệp tài nguyên đi kèm (MTL, PNG, JPG, WEBP, BMP...)
            List<String> savedAssets = new ArrayList<>();
            String previewImage = null;
            if (assetTempFiles != null && assetOriginalNames != null) {
                for (int i = 0; i < assetTempFiles.size() && i < assetOriginalNames.size(); i++) {
                    File tempA = assetTempFiles.get(i);
                    String origName = assetOriginalNames.get(i);
                    if (tempA != null && tempA.exists() && origName != null && !origName.trim().isEmpty()) {
                        String safeAssetName = new File(origName).getName();
                        File targetAsset = new File(sessionDir, safeAssetName);
                        copyFile(tempA, targetAsset);
                        savedAssets.add(safeAssetName);

                        String aType = classifyAssetType(safeAssetName, false);
                        String aMime = guessMimeType(safeAssetName);
                        assetRecords.add(new ModelDatabaseHelper.AssetRecord(
                                safeAssetName,
                                aType,
                                aMime,
                                targetAsset.length()
                        ));
                        if (previewImage == null && isImageFile(safeAssetName)) {
                            previewImage = safeAssetName;
                        }
                    }
                }
            }

            // 3. Phân tích hình học OBJ và sinh Metadata
            ObjModelProcessor.ProcessResult proc = ObjModelProcessor.processObjFile(targetObjFile, modelName, unit);
            if (!proc.success) {
                deleteDirectoryRecursively(sessionDir);
                throw new IllegalArgumentException(proc.errorMessage);
            }

            JSONObject meta = proc.metadata;
            meta.put("id", sessionId);
            meta.put("session_id", sessionId);
            meta.put("model_name", (modelName != null && !modelName.trim().isEmpty()) ? modelName.trim() : safeObjName);
            meta.put("uploaded_at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.getDefault()).format(new Date(nowMs)));
            meta.put("main_file", safeObjName);

            JSONArray assetsArray = new JSONArray();
            for (String a : savedAssets) assetsArray.put(a);
            meta.put("associated_assets", assetsArray);

            JSONArray detailedAssets = new JSONArray();
            for (ModelDatabaseHelper.AssetRecord ar : assetRecords) {
                JSONObject ao = new JSONObject();
                ao.put("file_name", ar.fileName);
                ao.put("asset_type", ar.assetType);
                ao.put("mime_type", ar.mimeType);
                ao.put("file_size_bytes", ar.fileSizeBytes);
                ao.put("url", ModelDatabaseHelper.buildAssetUrl(sessionId, ar.fileName));
                detailedAssets.put(ao);
            }
            meta.put("assets", detailedAssets);

            if (previewImage != null) {
                meta.put("preview_image", previewImage);
                meta.put("preview_url", ModelDatabaseHelper.buildAssetUrl(sessionId, previewImage));
            } else {
                meta.put("preview_image", "");
                meta.put("preview_url", "");
            }

            // Lưu room_metadata.json vào thư mục session
            File metaFile = new File(sessionDir, "room_metadata.json");
            try (FileOutputStream fos = new FileOutputStream(metaFile)) {
                fos.write(meta.toString(2).getBytes(StandardCharsets.UTF_8));
            }

            if (dbHelper != null) {
                dbHelper.insertOrReplaceModel(
                        sessionId,
                        meta,
                        previewImage,
                        sessionDir.getAbsolutePath(),
                        nowMs,
                        assetRecords
                );
            }

            return meta;
        } catch (Exception e) {
            deleteDirectoryRecursively(sessionDir);
            throw e;
        }
    }

    /**
     * Lưu trữ phiên upload tệp GLB.
     */
    public static synchronized JSONObject saveGlbSession(String modelName, File glbTempFile, String glbOriginalName) throws Exception {
        long nowMs = System.currentTimeMillis();
        String timestamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.getDefault()).format(new Date(nowMs));
        String shortId = UUID.randomUUID().toString().substring(0, 8);
        String sessionId = "glb_" + timestamp + "_" + shortId;

        File sessionDir = new File(getBaseDir(), sessionId);
        if (!sessionDir.exists()) {
            sessionDir.mkdirs();
        }

        try {
            // 1. Sao chép an toàn tệp GLB chính vào thư mục session
            String safeGlbName = (glbOriginalName != null && !glbOriginalName.trim().isEmpty())
                    ? new File(glbOriginalName).getName()
                    : "room.glb";
            File targetGlbFile = new File(sessionDir, safeGlbName);
            copyFile(glbTempFile, targetGlbFile);

            // 2. Xác thực cấu trúc nhị phân và dữ liệu GLB
            GlbModelValidator.ValidationResult val = GlbModelValidator.validateGlb(targetGlbFile, modelName);
            if (!val.valid) {
                deleteDirectoryRecursively(sessionDir);
                throw new IllegalArgumentException(val.errorMessage);
            }

            List<ModelDatabaseHelper.AssetRecord> assetRecords = new ArrayList<>();
            assetRecords.add(new ModelDatabaseHelper.AssetRecord(
                    safeGlbName,
                    "MAIN",
                    guessMimeType(safeGlbName),
                    targetGlbFile.length()
            ));

            JSONObject meta = val.metadata;
            meta.put("id", sessionId);
            meta.put("session_id", sessionId);
            meta.put("model_name", (modelName != null && !modelName.trim().isEmpty()) ? modelName.trim() : safeGlbName);
            meta.put("uploaded_at", new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.getDefault()).format(new Date(nowMs)));
            meta.put("main_file", safeGlbName);
            meta.put("associated_assets", new JSONArray());

            JSONArray detailedAssets = new JSONArray();
            JSONObject mainAssetObj = new JSONObject();
            mainAssetObj.put("file_name", safeGlbName);
            mainAssetObj.put("asset_type", "MAIN");
            mainAssetObj.put("mime_type", guessMimeType(safeGlbName));
            mainAssetObj.put("file_size_bytes", targetGlbFile.length());
            mainAssetObj.put("url", ModelDatabaseHelper.buildAssetUrl(sessionId, safeGlbName));
            detailedAssets.put(mainAssetObj);
            meta.put("assets", detailedAssets);
            meta.put("preview_image", "");
            meta.put("preview_url", "");

            // Lưu room_metadata.json vào thư mục session
            File metaFile = new File(sessionDir, "room_metadata.json");
            try (FileOutputStream fos = new FileOutputStream(metaFile)) {
                fos.write(meta.toString(2).getBytes(StandardCharsets.UTF_8));
            }

            if (dbHelper != null) {
                dbHelper.insertOrReplaceModel(
                        sessionId,
                        meta,
                        null,
                        sessionDir.getAbsolutePath(),
                        nowMs,
                        assetRecords
                );
            }

            return meta;
        } catch (Exception e) {
            deleteDirectoryRecursively(sessionDir);
            throw e;
        }
    }

    /**
     * Trả về danh sách tất cả các mô hình đã tải lên cùng metadata từ SQLite Database.
     */
    public static synchronized JSONArray listAllModels() {
        if (dbHelper != null) {
            JSONArray raw = dbHelper.listAllModels();
            JSONArray valid = new JSONArray();
            for (int i = 0; i < raw.length(); i++) {
                JSONObject item = raw.optJSONObject(i);
                if (item == null) continue;
                String sid = item.optString("session_id", "");
                File dir = getModelDirectory(sid);
                if (dir != null && dir.exists()) {
                    valid.put(item);
                } else if (!sid.isEmpty()) {
                    dbHelper.deleteModel(sid);
                }
            }
            return valid;
        }

        // Fallback đọc trực tiếp từ disk nếu chưa init Context
        JSONArray list = new JSONArray();
        File base = getBaseDir();
        File[] sessionDirs = base.listFiles(File::isDirectory);
        if (sessionDirs == null) return list;

        Arrays.sort(sessionDirs, (f1, f2) -> Long.compare(f2.lastModified(), f1.lastModified()));

        for (File dir : sessionDirs) {
            File metaFile = new File(dir, "room_metadata.json");
            if (metaFile.exists() && metaFile.length() > 0) {
                try (FileInputStream fis = new FileInputStream(metaFile)) {
                    byte[] data = new byte[(int) metaFile.length()];
                    fis.read(data);
                    String jsonStr = new String(data, StandardCharsets.UTF_8);
                    JSONObject meta = new JSONObject(jsonStr);
                    meta.put("id", dir.getName());
                    meta.put("session_id", dir.getName());
                    list.put(meta);
                } catch (Exception ignored) {}
            }
        }
        return list;
    }

    public static synchronized File getModelDirectory(String sessionId) {
        if (!isSafeSingleSegment(sessionId)) {
            return null;
        }
        File dir = new File(getBaseDir(), sessionId);
        return (dir.exists() && dir.isDirectory()) ? dir : null;
    }

    public static synchronized File getAssetFile(String sessionId, String fileName) {
        if (!isSafeSingleSegment(sessionId) || !isSafeSingleSegment(fileName)) {
            return null;
        }
        File dir = getModelDirectory(sessionId);
        if (dir == null) return null;
        File f = new File(dir, fileName);
        return (f.exists() && f.isFile()) ? f : null;
    }

    public static synchronized String getMainFileName(String sessionId) {
        if (!isSafeSingleSegment(sessionId)) return null;
        if (dbHelper != null) {
            JSONObject item = dbHelper.getModelById(sessionId);
            if (item != null) {
                String mainFile = item.optString("main_file", "");
                if (!mainFile.isEmpty()) return mainFile;
            }
        }
        File dir = getModelDirectory(sessionId);
        if (dir == null) return null;
        File metaFile = new File(dir, "room_metadata.json");
        if (metaFile.exists()) {
            try (FileInputStream fis = new FileInputStream(metaFile)) {
                byte[] bytes = new byte[(int) metaFile.length()];
                fis.read(bytes);
                JSONObject meta = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
                String main = meta.optString("main_file", "");
                if (!main.isEmpty()) return main;
            } catch (Exception ignored) {}
        }
        File[] files = dir.listFiles(f -> f.isFile() && !"room_metadata.json".equals(f.getName()));
        return (files != null && files.length > 0) ? files[0].getName() : null;
    }

    /**
     * Xóa hoàn toàn một phiên lưu trữ mô hình khỏi SQLite và hệ thống tệp.
     */
    public static synchronized boolean deleteModel(String sessionId) {
        boolean dbDeleted = (dbHelper != null) && dbHelper.deleteModel(sessionId);
        File dir = getModelDirectory(sessionId);
        boolean dirExisted = (dir != null && dir.exists());
        if (dirExisted) {
            deleteDirectoryRecursively(dir);
        }
        return dbDeleted || dirExisted;
    }
}
