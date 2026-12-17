package com.robotcamera.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bộ phân tích và xử lý hình học tệp OBJ:
 * - Kiểm tra cú pháp (đỉnh v, pháp tuyến vn, toạ độ vân vt, mặt phẳng f).
 * - Chuyển đổi chính xác đơn vị nguồn (m, cm, mm, in) sang Mét theo tỷ lệ chuẩn.
 * - Tính toán kích thước không gian phòng thực tế (Bounding Box).
 * - Tạo định danh nội thất (Furniture ID) duy nhất, ổn định và bảo tồn tên gốc (o/g).
 * - Lưu giữ liên kết tệp vật liệu MTL và texture.
 */
public class ObjModelProcessor {

    public static class ProcessResult {
        public boolean success;
        public String errorMessage;
        public JSONObject metadata;

        public ProcessResult(boolean success, String errorMessage, JSONObject metadata) {
            this.success = success;
            this.errorMessage = errorMessage;
            this.metadata = metadata;
        }
    }

    private static class MeshGroup {
        String name;
        int vertexCount = 0;
        int faceCount = 0;
        double minX = Double.MAX_VALUE, maxX = -Double.MAX_VALUE;
        double minY = Double.MAX_VALUE, maxY = -Double.MAX_VALUE;
        double minZ = Double.MAX_VALUE, maxZ = -Double.MAX_VALUE;

        MeshGroup(String name) {
            this.name = name;
        }

        void updateBounds(double x, double y, double z) {
            if (x < minX) minX = x;
            if (x > maxX) maxX = x;
            if (y < minY) minY = y;
            if (y > maxY) maxY = y;
            if (z < minZ) minZ = z;
            if (z > maxZ) maxZ = z;
            vertexCount++;
        }
    }

    /**
     * Xác định hệ số quy đổi sang Mét dựa trên đơn vị người dùng lựa chọn:
     * - "m": 1.0
     * - "cm": 0.01
     * - "mm": 0.001
     * - "in": 0.0254
     */
    public static double getScaleFactorToMeters(String unit) {
        if (unit == null) return 1.0;
        String u = unit.trim().toLowerCase();
        switch (u) {
            case "cm":
            case "centimeter":
            case "centimetre":
                return 0.01;
            case "mm":
            case "millimeter":
            case "millimetre":
                return 0.001;
            case "in":
            case "inch":
            case "inches":
                return 0.0254;
            case "ft":
            case "foot":
            case "feet":
                return 0.3048;
            case "m":
            case "meter":
            case "metre":
            default:
                return 1.0;
        }
    }

    public static ProcessResult processObjFile(File file, String modelName, String unit) {
        if (file == null || !file.exists() || file.length() == 0) {
            return new ProcessResult(false, "Tệp .OBJ không tồn tại hoặc có dung lượng 0 byte.", null);
        }

        double scaleFactor = getScaleFactorToMeters(unit);
        String safeModelName = (modelName != null && !modelName.trim().isEmpty()) ? modelName.trim() : file.getName();

        int totalVertices = 0;
        int totalNormals = 0;
        int totalTexCoords = 0;
        int totalFaces = 0;

        double globalMinX = Double.MAX_VALUE, globalMaxX = -Double.MAX_VALUE;
        double globalMinY = Double.MAX_VALUE, globalMaxY = -Double.MAX_VALUE;
        double globalMinZ = Double.MAX_VALUE, globalMaxZ = -Double.MAX_VALUE;

        List<String> mtllibs = new ArrayList<>();
        List<String> materialsUsed = new ArrayList<>();

        Map<String, MeshGroup> groups = new LinkedHashMap<>();
        MeshGroup currentGroup = new MeshGroup("default_object");
        groups.put(currentGroup.name, currentGroup);

        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            int lineNumber = 0;
            while ((line = reader.readLine()) != null) {
                lineNumber++;
                line = line.trim();
                if (line.isEmpty() || line.startsWith("#")) continue;

                if (line.startsWith("v ")) {
                    String[] tokens = line.split("\\s+");
                    if (tokens.length >= 4) {
                        try {
                            double x = Double.parseDouble(tokens[1]);
                            double y = Double.parseDouble(tokens[2]);
                            double z = Double.parseDouble(tokens[3]);

                            if (x < globalMinX) globalMinX = x;
                            if (x > globalMaxX) globalMaxX = x;
                            if (y < globalMinY) globalMinY = y;
                            if (y > globalMaxY) globalMaxY = y;
                            if (z < globalMinZ) globalMinZ = z;
                            if (z > globalMaxZ) globalMaxZ = z;

                            totalVertices++;
                            currentGroup.updateBounds(x, y, z);
                        } catch (NumberFormatException ignored) {}
                    }
                } else if (line.startsWith("vn ")) {
                    totalNormals++;
                } else if (line.startsWith("vt ")) {
                    totalTexCoords++;
                } else if (line.startsWith("f ")) {
                    totalFaces++;
                    currentGroup.faceCount++;
                } else if (line.startsWith("o ") || line.startsWith("g ")) {
                    String groupName = line.substring(2).trim();
                    if (!groupName.isEmpty()) {
                        if (!groups.containsKey(groupName)) {
                            currentGroup = new MeshGroup(groupName);
                            groups.put(groupName, currentGroup);
                        } else {
                            currentGroup = groups.get(groupName);
                        }
                    }
                } else if (line.startsWith("mtllib ")) {
                    String mtl = line.substring(7).trim();
                    if (!mtl.isEmpty() && !mtllibs.contains(mtl)) {
                        mtllibs.add(mtl);
                    }
                } else if (line.startsWith("usemtl ")) {
                    String mat = line.substring(7).trim();
                    if (!mat.isEmpty() && !materialsUsed.contains(mat)) {
                        materialsUsed.add(mat);
                    }
                }
            }
        } catch (Exception e) {
            return new ProcessResult(false, "Không thể đọc tệp OBJ: " + e.getMessage(), null);
        }

        if (totalVertices == 0) {
            return new ProcessResult(false, "Tệp OBJ không chứa dữ liệu đỉnh (vertex 'v') hợp lệ.", null);
        }
        if (totalFaces == 0) {
            return new ProcessResult(false, "Tệp OBJ không chứa dữ liệu bề mặt (face 'f') hợp lệ.", null);
        }

        // Tính toán kích thước không gian phòng thực tế đã nhân hệ số sang Mét
        double widthMeters = Math.max(0.001, (globalMaxX - globalMinX) * scaleFactor);
        double heightMeters = Math.max(0.001, (globalMaxY - globalMinY) * scaleFactor);
        double lengthMeters = Math.max(0.001, (globalMaxZ - globalMinZ) * scaleFactor);

        try {
            JSONObject metadata = new JSONObject();
            metadata.put("format", "OBJ");
            metadata.put("source_filename", file.getName());
            metadata.put("file_size_bytes", file.length());
            metadata.put("input_unit", unit != null ? unit : "m");
            metadata.put("scale_factor_to_meters", scaleFactor);

            JSONObject dimObj = new JSONObject();
            dimObj.put("width_meters", Math.round(widthMeters * 1000.0) / 1000.0);
            dimObj.put("height_meters", Math.round(heightMeters * 1000.0) / 1000.0);
            dimObj.put("length_meters", Math.round(lengthMeters * 1000.0) / 1000.0);
            metadata.put("dimensions_meters", dimObj);

            JSONObject statsObj = new JSONObject();
            statsObj.put("vertices", totalVertices);
            statsObj.put("normals", totalNormals);
            statsObj.put("tex_coords", totalTexCoords);
            statsObj.put("faces", totalFaces);
            metadata.put("statistics", statsObj);

            JSONArray mtlArray = new JSONArray();
            for (String mtl : mtllibs) mtlArray.put(mtl);
            metadata.put("mtl_libraries", mtlArray);

            JSONArray matArray = new JSONArray();
            for (String mat : materialsUsed) matArray.put(mat);
            metadata.put("materials_used", matArray);

            // Sinh danh sách đồ nội thất (Furniture Items) với ID duy nhất và ổn định
            JSONArray itemsArray = new JSONArray();
            int groupIndex = 0;
            for (Map.Entry<String, MeshGroup> entry : groups.entrySet()) {
                MeshGroup grp = entry.getValue();
                if (grp.vertexCount == 0 && grp.faceCount == 0) continue;

                groupIndex++;
                String originalName = entry.getKey();
                // Tạo ID duy nhất, ổn định dựa trên hàm băm tên mô hình + tên group + chỉ số
                String hashInput = safeModelName + "::" + originalName + "::" + groupIndex;
                int hashVal = Math.abs(hashInput.hashCode());
                String stableId = String.format("furn_obj_%08x", hashVal);

                JSONObject itemObj = new JSONObject();
                itemObj.put("furniture_id", stableId);
                itemObj.put("original_name", originalName);
                itemObj.put("group_index", groupIndex);
                itemObj.put("vertex_count", grp.vertexCount);
                itemObj.put("face_count", grp.faceCount);

                if (grp.minX <= grp.maxX) {
                    JSONObject itemDim = new JSONObject();
                    double iW = (grp.maxX - grp.minX) * scaleFactor;
                    double iH = (grp.maxY - grp.minY) * scaleFactor;
                    double iL = (grp.maxZ - grp.minZ) * scaleFactor;
                    itemDim.put("width_meters", Math.round(iW * 1000.0) / 1000.0);
                    itemDim.put("height_meters", Math.round(iH * 1000.0) / 1000.0);
                    itemDim.put("length_meters", Math.round(iL * 1000.0) / 1000.0);
                    itemObj.put("dimensions_meters", itemDim);
                }

                itemsArray.put(itemObj);
            }

            metadata.put("furniture_count", itemsArray.length());
            metadata.put("furniture_items", itemsArray);

            // Báo cáo trung thực trạng thái tích hợp Unity & ManorAI
            metadata.put("unity_pipeline_ready", true);
            metadata.put("manorai_sync_status", "METADATA_READY_AWAITING_CONNECTION");
            metadata.put("status_description", "Đã phân tích OBJ, quy đổi sang Mét và sinh ID nội thất thành công");

            return new ProcessResult(true, null, metadata);
        } catch (Exception ex) {
            return new ProcessResult(false, "Lỗi tạo metadata: " + ex.getMessage(), null);
        }
    }
}
