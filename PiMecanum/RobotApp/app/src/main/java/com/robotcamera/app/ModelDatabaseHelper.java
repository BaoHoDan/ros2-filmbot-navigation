package com.robotcamera.app;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.List;

/**
 * SQLite Database tích hợp trong RobotCameraApp để lưu trữ Global danh sách mô hình 3D
 * (OBJ kèm MTL/textures và GLB), bảo đảm mọi trình duyệt/thiết bị kết nối đều thấy và tải lại được.
 */
public class ModelDatabaseHelper extends SQLiteOpenHelper {

    public static final String DATABASE_NAME = "robot_models_global.db";
    public static final int DATABASE_VERSION = 1;

    private static final String TABLE_MODELS = "models_3d";
    private static final String TABLE_ASSETS = "model_assets";

    public static class AssetRecord {
        public final String fileName;
        public final String assetType;
        public final String mimeType;
        public final long fileSizeBytes;

        public AssetRecord(String fileName, String assetType, String mimeType, long fileSizeBytes) {
            this.fileName = fileName;
            this.assetType = assetType;
            this.mimeType = mimeType;
            this.fileSizeBytes = fileSizeBytes;
        }
    }

    public ModelDatabaseHelper(Context context) {
        super(context, DATABASE_NAME, null, DATABASE_VERSION);
    }

    @Override
    public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        db.enableWriteAheadLogging();
        db.setForeignKeyConstraintsEnabled(true);
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS " + TABLE_MODELS + " (" +
            "session_id TEXT PRIMARY KEY, " +
            "model_name TEXT NOT NULL, " +
            "format TEXT NOT NULL, " +
            "main_file TEXT NOT NULL, " +
            "file_size_bytes INTEGER NOT NULL DEFAULT 0, " +
            "input_unit TEXT, " +
            "width_meters REAL NOT NULL DEFAULT 0, " +
            "height_meters REAL NOT NULL DEFAULT 0, " +
            "length_meters REAL NOT NULL DEFAULT 0, " +
            "furniture_count INTEGER NOT NULL DEFAULT 0, " +
            "preview_image TEXT, " +
            "metadata_json TEXT NOT NULL, " +
            "storage_dir TEXT NOT NULL, " +
            "uploaded_at TEXT NOT NULL, " +
            "created_epoch_ms INTEGER NOT NULL" +
            ")"
        );

        db.execSQL(
            "CREATE TABLE IF NOT EXISTS " + TABLE_ASSETS + " (" +
            "asset_id INTEGER PRIMARY KEY AUTOINCREMENT, " +
            "session_id TEXT NOT NULL, " +
            "file_name TEXT NOT NULL, " +
            "asset_type TEXT NOT NULL, " +
            "mime_type TEXT NOT NULL, " +
            "file_size_bytes INTEGER NOT NULL DEFAULT 0, " +
            "created_epoch_ms INTEGER NOT NULL, " +
            "FOREIGN KEY(session_id) REFERENCES " + TABLE_MODELS + "(session_id) ON DELETE CASCADE" +
            ")"
        );

        db.execSQL("CREATE INDEX IF NOT EXISTS idx_model_assets_session ON " + TABLE_ASSETS + "(session_id)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // Giữ nguyên dữ liệu khi nâng cấp schema trong tương lai
    }

    public synchronized void insertOrReplaceModel(
            String sessionId,
            JSONObject meta,
            String previewImage,
            String storageDir,
            long createdEpochMs,
            List<AssetRecord> assets
    ) {
        if (sessionId == null || meta == null) return;

        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            JSONObject dims = meta.optJSONObject("dimensions_meters");
            double widthM = dims != null ? dims.optDouble("width_meters", 0.0) : 0.0;
            double heightM = dims != null ? dims.optDouble("height_meters", 0.0) : 0.0;
            double lengthM = dims != null ? dims.optDouble("length_meters", 0.0) : 0.0;

            ContentValues cv = new ContentValues();
            cv.put("session_id", sessionId);
            cv.put("model_name", meta.optString("model_name", sessionId));
            cv.put("format", meta.optString("format", "OBJ"));
            cv.put("main_file", meta.optString("main_file", ""));
            cv.put("file_size_bytes", meta.optLong("file_size_bytes", 0L));
            cv.put("input_unit", meta.optString("input_unit", ""));
            cv.put("width_meters", widthM);
            cv.put("height_meters", heightM);
            cv.put("length_meters", lengthM);
            cv.put("furniture_count", meta.optInt("furniture_count", 0));
            cv.put("preview_image", previewImage != null ? previewImage : "");
            cv.put("metadata_json", meta.toString());
            cv.put("storage_dir", storageDir != null ? storageDir : "");
            cv.put("uploaded_at", meta.optString("uploaded_at", ""));
            cv.put("created_epoch_ms", createdEpochMs);

            db.insertWithOnConflict(TABLE_MODELS, null, cv, SQLiteDatabase.CONFLICT_REPLACE);
            db.delete(TABLE_ASSETS, "session_id = ?", new String[]{sessionId});

            if (assets != null) {
                for (AssetRecord asset : assets) {
                    if (asset == null || asset.fileName == null || asset.fileName.isEmpty()) continue;
                    ContentValues acv = new ContentValues();
                    acv.put("session_id", sessionId);
                    acv.put("file_name", asset.fileName);
                    acv.put("asset_type", asset.assetType);
                    acv.put("mime_type", asset.mimeType);
                    acv.put("file_size_bytes", asset.fileSizeBytes);
                    acv.put("created_epoch_ms", createdEpochMs);
                    db.insert(TABLE_ASSETS, null, acv);
                }
            }

            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    public synchronized JSONArray listAllModels() {
        JSONArray list = new JSONArray();
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT session_id, preview_image, metadata_json, storage_dir FROM " + TABLE_MODELS +
                " ORDER BY created_epoch_ms DESC",
                null
        )) {
            while (c.moveToNext()) {
                String sessionId = c.getString(0);
                String previewImage = c.getString(1);
                String metaStr = c.getString(2);
                String storageDir = c.getString(3);
                JSONObject item = buildModelJson(db, sessionId, previewImage, metaStr, storageDir);
                if (item != null) {
                    list.put(item);
                }
            }
        }
        return list;
    }

    public synchronized JSONObject getModelById(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return null;
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT session_id, preview_image, metadata_json, storage_dir FROM " + TABLE_MODELS +
                " WHERE session_id = ? LIMIT 1",
                new String[]{sessionId}
        )) {
            if (c.moveToFirst()) {
                return buildModelJson(db, c.getString(0), c.getString(1), c.getString(2), c.getString(3));
            }
        }
        return null;
    }

    public synchronized boolean hasModel(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return false;
        SQLiteDatabase db = getReadableDatabase();
        try (Cursor c = db.rawQuery(
                "SELECT 1 FROM " + TABLE_MODELS + " WHERE session_id = ? LIMIT 1",
                new String[]{sessionId}
        )) {
            return c.moveToFirst();
        }
    }

    public synchronized boolean deleteModel(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return false;
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE_ASSETS, "session_id = ?", new String[]{sessionId});
            int rows = db.delete(TABLE_MODELS, "session_id = ?", new String[]{sessionId});
            db.setTransactionSuccessful();
            return rows > 0;
        } finally {
            db.endTransaction();
        }
    }

    private JSONObject buildModelJson(
            SQLiteDatabase db,
            String sessionId,
            String previewImage,
            String metaStr,
            String storageDir
    ) {
        try {
            JSONObject meta = (metaStr != null && !metaStr.isEmpty()) ? new JSONObject(metaStr) : new JSONObject();
            meta.put("id", sessionId);
            meta.put("session_id", sessionId);
            if (storageDir != null && !storageDir.isEmpty()) {
                meta.put("storage_dir", storageDir);
            }

            List<AssetRecord> assets = queryAssetsForSession(db, sessionId);
            JSONArray assetsArray = new JSONArray();
            JSONArray associatedArray = new JSONArray();
            String firstImage = (previewImage != null && !previewImage.trim().isEmpty()) ? previewImage.trim() : null;

            for (AssetRecord a : assets) {
                JSONObject ao = new JSONObject();
                ao.put("file_name", a.fileName);
                ao.put("asset_type", a.assetType);
                ao.put("mime_type", a.mimeType);
                ao.put("file_size_bytes", a.fileSizeBytes);
                ao.put("url", buildAssetUrl(sessionId, a.fileName));
                assetsArray.put(ao);

                if (!"MAIN".equals(a.assetType)) {
                    associatedArray.put(a.fileName);
                }
                if (firstImage == null && "TEXTURE".equals(a.assetType)) {
                    firstImage = a.fileName;
                }
            }

            meta.put("assets", assetsArray);
            if (assetsArray.length() > 0 || !meta.has("associated_assets")) {
                meta.put("associated_assets", associatedArray);
            }

            if (firstImage != null && !firstImage.isEmpty()) {
                meta.put("preview_image", firstImage);
                meta.put("preview_url", buildAssetUrl(sessionId, firstImage));
            } else {
                meta.put("preview_image", "");
                meta.put("preview_url", "");
            }
            return meta;
        } catch (Exception e) {
            return null;
        }
    }

    private List<AssetRecord> queryAssetsForSession(SQLiteDatabase db, String sessionId) {
        List<AssetRecord> list = new ArrayList<>();
        try (Cursor c = db.rawQuery(
                "SELECT file_name, asset_type, mime_type, file_size_bytes FROM " + TABLE_ASSETS +
                " WHERE session_id = ? ORDER BY asset_id ASC",
                new String[]{sessionId}
        )) {
            while (c.moveToNext()) {
                list.add(new AssetRecord(c.getString(0), c.getString(1), c.getString(2), c.getLong(3)));
            }
        }
        return list;
    }

    public static String buildAssetUrl(String sessionId, String fileName) {
        try {
            return "/api/models/asset?id=" + URLEncoder.encode(sessionId, "UTF-8")
                    + "&file=" + URLEncoder.encode(fileName, "UTF-8");
        } catch (Exception e) {
            return "/api/models/asset?id=" + sessionId + "&file=" + fileName;
        }
    }
}
