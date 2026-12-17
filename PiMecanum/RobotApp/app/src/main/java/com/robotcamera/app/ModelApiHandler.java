package com.robotcamera.app;

import fi.iki.elonen.NanoHTTPD;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ xử lý API HTTP cho kho mô hình 3D Global (/api/models/*) và tài nguyên tĩnh phụ trợ (/favicon.ico).
 * Dùng chung cho cả MjpegServer (8080) và LiveExportServer (8081).
 */
public final class ModelApiHandler {

    private ModelApiHandler() {}

    public static NanoHTTPD.TempFileManagerFactory createTempFileManagerFactory(final File cacheDir) {
        final File tmpRoot = new File(cacheDir != null ? cacheDir : new File(System.getProperty("java.io.tmpdir", "/tmp")), "nanohttpd_tmp");
        if (!tmpRoot.exists()) {
            tmpRoot.mkdirs();
        }
        return new NanoHTTPD.TempFileManagerFactory() {
            @Override
            public NanoHTTPD.TempFileManager create() {
                return new AndroidTempFileManager(tmpRoot);
            }
        };
    }

    private static class AndroidTempFileManager implements NanoHTTPD.TempFileManager {
        private final File tmpDir;
        private final List<NanoHTTPD.TempFile> tempFiles = new ArrayList<>();

        AndroidTempFileManager(File tmpDir) {
            this.tmpDir = tmpDir;
            if (!this.tmpDir.exists()) {
                this.tmpDir.mkdirs();
            }
        }

        @Override
        public void clear() {
            for (NanoHTTPD.TempFile file : tempFiles) {
                try {
                    file.delete();
                } catch (Exception ignored) {}
            }
            tempFiles.clear();
        }

        @Override
        public NanoHTTPD.TempFile createTempFile(String filenameHint) throws Exception {
            AndroidTempFile tempFile = new AndroidTempFile(tmpDir);
            tempFiles.add(tempFile);
            return tempFile;
        }
    }

    private static class AndroidTempFile implements NanoHTTPD.TempFile {
        private final File file;
        private OutputStream fstream;

        AndroidTempFile(File tempdir) throws Exception {
            if (!tempdir.exists()) {
                tempdir.mkdirs();
            }
            this.file = File.createTempFile("NanoHTTPD-", "", tempdir);
            this.fstream = new FileOutputStream(this.file);
        }

        @Override
        public void delete() throws Exception {
            if (this.fstream != null) {
                try {
                    this.fstream.close();
                } catch (Exception ignored) {}
                this.fstream = null;
            }
            if (this.file.exists() && !this.file.delete()) {
                throw new Exception("Could not delete temp file: " + this.file.getAbsolutePath());
            }
        }

        @Override
        public String getName() {
            return this.file.getAbsolutePath();
        }

        @Override
        public OutputStream open() throws Exception {
            return this.fstream;
        }
    }

    public static NanoHTTPD.Response handleIfMatched(NanoHTTPD.IHTTPSession session) {
        String uri = session.getUri();
        if (uri == null) return null;

        if ("/favicon.ico".equals(uri)) {
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NO_CONTENT, "image/x-icon", "");
        }

        if (!uri.startsWith("/api/models/")) {
            return null;
        }

        if (session.getMethod() == NanoHTTPD.Method.OPTIONS) {
            NanoHTTPD.Response opt = NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.OK, "text/plain", "");
            addCorsHeaders(opt);
            return opt;
        }

        if ("/api/models/list".equals(uri)) {
            return handleModelsList();
        }
        if ("/api/models/upload-obj".equals(uri)) {
            return handleUploadObj(session);
        }
        if ("/api/models/upload-glb".equals(uri)) {
            return handleUploadGlb(session);
        }
        if ("/api/models/asset".equals(uri)) {
            return handleModelAsset(session);
        }
        if ("/api/models/download".equals(uri)) {
            return handleModelDownload(session);
        }
        if ("/api/models/delete".equals(uri)) {
            return handleModelDelete(session);
        }

        return null;
    }

    private static void addCorsHeaders(NanoHTTPD.Response res) {
        res.addHeader("Access-Control-Allow-Origin", "*");
        res.addHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
        res.addHeader("Access-Control-Allow-Headers", "Content-Type");
    }

    private static NanoHTTPD.Response jsonError(NanoHTTPD.Response.IStatus status, String message) {
        String body;
        try {
            JSONObject obj = new JSONObject();
            obj.put("status", "error");
            obj.put("message", message != null ? message : "Lỗi xử lý máy chủ");
            body = obj.toString();
        } catch (Exception e) {
            body = "{\"status\":\"error\",\"message\":\"Internal error\"}";
        }
        NanoHTTPD.Response res = NanoHTTPD.newFixedLengthResponse(status, "application/json; charset=utf-8", body);
        res.addHeader("Cache-Control", "no-store");
        addCorsHeaders(res);
        return res;
    }

    private static String getParam(NanoHTTPD.IHTTPSession session, String key) {
        Map<String, List<String>> multi = session.getParameters();
        if (multi != null) {
            List<String> vals = multi.get(key);
            if (vals != null && !vals.isEmpty()) {
                return vals.get(0);
            }
        }
        @SuppressWarnings("deprecation")
        Map<String, String> parms = session.getParms();
        return parms != null ? parms.get(key) : null;
    }

    private static NanoHTTPD.Response handleModelsList() {
        try {
            JSONArray list = ModelStorageManager.listAllModels();
            JSONObject res = new JSONObject();
            res.put("status", "success");
            res.put("count", list.length());
            res.put("models", list);
            NanoHTTPD.Response resp = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK,
                    "application/json; charset=utf-8",
                    res.toString()
            );
            resp.addHeader("Cache-Control", "no-store");
            addCorsHeaders(resp);
            return resp;
        } catch (Throwable t) {
            return jsonError(NanoHTTPD.Response.Status.INTERNAL_ERROR, t.getMessage());
        }
    }

    private static NanoHTTPD.Response handleUploadObj(NanoHTTPD.IHTTPSession session) {
        try {
            Map<String, String> files = new HashMap<>();
            session.parseBody(files);

            String modelName = getParam(session, "model_name");
            String unit = getParam(session, "unit");

            File objTempFile = null;
            String objOriginalName = null;
            List<File> assetTempFiles = new ArrayList<>();
            List<String> assetOriginalNames = new ArrayList<>();

            for (Map.Entry<String, String> entry : files.entrySet()) {
                String fieldKey = entry.getKey();
                String tempPath = entry.getValue();
                String origName = getParam(session, fieldKey);
                if (origName == null || origName.isEmpty()) origName = fieldKey;

                String lower = origName.toLowerCase();
                if (lower.endsWith(".glb")) {
                    return jsonError(
                            NanoHTTPD.Response.Status.BAD_REQUEST,
                            "Nút 'Nhập mô hình 3D' KHÔNG nhận file .glb. Vui lòng sử dụng nút 'Nhập file GLB'."
                    );
                }
                if (lower.endsWith(".obj") || "obj_file".equals(fieldKey)) {
                    objTempFile = new File(tempPath);
                    objOriginalName = origName;
                } else {
                    assetTempFiles.add(new File(tempPath));
                    assetOriginalNames.add(origName);
                }
            }

            if (objTempFile == null || !objTempFile.exists() || objTempFile.length() == 0) {
                return jsonError(
                        NanoHTTPD.Response.Status.BAD_REQUEST,
                        "Không tìm thấy tệp .OBJ hợp lệ trong yêu cầu tải lên."
                );
            }

            JSONObject meta = ModelStorageManager.saveObjSession(
                    modelName, unit, objTempFile, objOriginalName, assetTempFiles, assetOriginalNames
            );
            JSONObject resp = new JSONObject();
            resp.put("status", "success");
            resp.put("message", "Đã tải lên và lưu Database Global mô hình OBJ thành công");
            resp.put("metadata", meta);

            NanoHTTPD.Response r = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK,
                    "application/json; charset=utf-8",
                    resp.toString()
            );
            addCorsHeaders(r);
            return r;
        } catch (IllegalArgumentException iae) {
            return jsonError(NanoHTTPD.Response.Status.BAD_REQUEST, iae.getMessage());
        } catch (OutOfMemoryError oom) {
            System.gc();
            return jsonError(
                    NanoHTTPD.Response.Status.INTERNAL_ERROR,
                    "Bộ nhớ thiết bị tạm hết khi nhận tệp quá lớn. Vui lòng thử lại hoặc giảm dung lượng texture."
            );
        } catch (Throwable t) {
            return jsonError(
                    NanoHTTPD.Response.Status.INTERNAL_ERROR,
                    "Lỗi máy chủ khi xử lý OBJ: " + t.getMessage()
            );
        }
    }

    private static NanoHTTPD.Response handleUploadGlb(NanoHTTPD.IHTTPSession session) {
        try {
            Map<String, String> files = new HashMap<>();
            session.parseBody(files);

            String modelName = getParam(session, "model_name");

            File glbTempFile = null;
            String glbOriginalName = null;

            for (Map.Entry<String, String> entry : files.entrySet()) {
                String fieldKey = entry.getKey();
                String tempPath = entry.getValue();
                String origName = getParam(session, fieldKey);
                if (origName == null || origName.isEmpty()) origName = fieldKey;

                String lower = origName.toLowerCase();
                if (lower.endsWith(".glb") || "glb_file".equals(fieldKey)) {
                    glbTempFile = new File(tempPath);
                    glbOriginalName = origName;
                    break;
                } else {
                    return jsonError(
                            NanoHTTPD.Response.Status.BAD_REQUEST,
                            "Nút 'Nhập file GLB' CHỈ chấp nhận tệp có định dạng .glb."
                    );
                }
            }

            if (glbTempFile == null || !glbTempFile.exists() || glbTempFile.length() == 0) {
                return jsonError(
                        NanoHTTPD.Response.Status.BAD_REQUEST,
                        "Không tìm thấy tệp .GLB trong yêu cầu tải lên."
                );
            }

            JSONObject meta = ModelStorageManager.saveGlbSession(modelName, glbTempFile, glbOriginalName);
            JSONObject resp = new JSONObject();
            resp.put("status", "success");
            resp.put("message", "Đã tải lên và lưu Database Global tệp GLB thành công");
            resp.put("metadata", meta);

            NanoHTTPD.Response r = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK,
                    "application/json; charset=utf-8",
                    resp.toString()
            );
            addCorsHeaders(r);
            return r;
        } catch (IllegalArgumentException iae) {
            return jsonError(NanoHTTPD.Response.Status.BAD_REQUEST, iae.getMessage());
        } catch (OutOfMemoryError oom) {
            System.gc();
            return jsonError(
                    NanoHTTPD.Response.Status.INTERNAL_ERROR,
                    "Bộ nhớ thiết bị tạm hết khi nhận tệp GLB quá lớn."
            );
        } catch (Throwable t) {
            return jsonError(
                    NanoHTTPD.Response.Status.INTERNAL_ERROR,
                    "Lỗi máy chủ khi xác thực GLB: " + t.getMessage()
            );
        }
    }

    private static NanoHTTPD.Response handleModelAsset(NanoHTTPD.IHTTPSession session) {
        try {
            String id = getParam(session, "id");
            String file = getParam(session, "file");
            if (id == null || id.trim().isEmpty() || file == null || file.trim().isEmpty()) {
                return jsonError(NanoHTTPD.Response.Status.BAD_REQUEST, "Thiếu tham số id hoặc file");
            }
            File targetFile = ModelStorageManager.getAssetFile(id, file);
            if (targetFile == null) {
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "Asset not found");
            }
            String mime = ModelStorageManager.guessMimeType(targetFile.getName());
            FileInputStream fis = new FileInputStream(targetFile);
            NanoHTTPD.Response res = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK, mime, fis, targetFile.length()
            );
            res.addHeader("Cache-Control", "public, max-age=3600");
            addCorsHeaders(res);
            return res;
        } catch (Throwable t) {
            return jsonError(NanoHTTPD.Response.Status.INTERNAL_ERROR, "Lỗi đọc asset: " + t.getMessage());
        }
    }

    private static NanoHTTPD.Response handleModelDownload(NanoHTTPD.IHTTPSession session) {
        try {
            String id = getParam(session, "id");
            String type = getParam(session, "type");
            String fileParam = getParam(session, "file");

            if (id == null || id.trim().isEmpty()) {
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.BAD_REQUEST, NanoHTTPD.MIME_PLAINTEXT, "Thiếu tham số id");
            }

            File dir = ModelStorageManager.getModelDirectory(id);
            if (dir == null || !dir.exists()) {
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "Không tìm thấy phiên mô hình");
            }

            File targetFile = null;
            if ("meta".equals(type)) {
                targetFile = new File(dir, "room_metadata.json");
            } else if (fileParam != null && !fileParam.trim().isEmpty()) {
                targetFile = ModelStorageManager.getAssetFile(id, fileParam);
            } else {
                String mainName = ModelStorageManager.getMainFileName(id);
                if (mainName != null) {
                    targetFile = ModelStorageManager.getAssetFile(id, mainName);
                }
            }

            if (targetFile == null || !targetFile.exists()) {
                return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.NOT_FOUND, NanoHTTPD.MIME_PLAINTEXT, "Tệp không tồn tại");
            }

            String fname = targetFile.getName();
            String mime = ModelStorageManager.guessMimeType(fname);
            FileInputStream fis = new FileInputStream(targetFile);
            NanoHTTPD.Response res = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK, mime, fis, targetFile.length()
            );
            res.addHeader("Content-Disposition", "attachment; filename=\"" + fname + "\"");
            addCorsHeaders(res);
            return res;
        } catch (Throwable t) {
            return NanoHTTPD.newFixedLengthResponse(NanoHTTPD.Response.Status.INTERNAL_ERROR, NanoHTTPD.MIME_PLAINTEXT, "Lỗi tải tệp: " + t.getMessage());
        }
    }

    private static NanoHTTPD.Response handleModelDelete(NanoHTTPD.IHTTPSession session) {
        try {
            String id = getParam(session, "id");
            if (id == null || id.trim().isEmpty()) {
                return jsonError(NanoHTTPD.Response.Status.BAD_REQUEST, "Thiếu id");
            }
            boolean ok = ModelStorageManager.deleteModel(id);
            NanoHTTPD.Response resp = NanoHTTPD.newFixedLengthResponse(
                    NanoHTTPD.Response.Status.OK,
                    "application/json; charset=utf-8",
                    "{\"status\":\"" + (ok ? "success" : "error") + "\"}"
            );
            addCorsHeaders(resp);
            return resp;
        } catch (Throwable t) {
            return jsonError(NanoHTTPD.Response.Status.INTERNAL_ERROR, t.getMessage());
        }
    }
}
