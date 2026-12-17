"""
Person Detector module: phát hiện người và xác định vị trí tiếp xúc mặt sàn.
Sử dụng YOLOv8n-pose kết hợp đáy Bounding Box với keypoints mắt cá chân và đầu gối
để đo ổn định cả khi đứng chính diện lẫn đứng xéo, đồng thời phát hiện chân bị cắt mép dưới.
"""

import time
from typing import Dict, List, Optional, Tuple

import cv2
import numpy as np
from ultralytics import YOLO


# Index keypoints trong COCO pose format
KEYPOINT_LEFT_KNEE = 13
KEYPOINT_RIGHT_KNEE = 14
KEYPOINT_LEFT_ANKLE = 15
KEYPOINT_RIGHT_ANKLE = 16


def _extract_kpt(
    keypoints_xy: np.ndarray,
    keypoints_conf: Optional[np.ndarray],
    idx: int,
    min_conf: float = 0.3,
) -> Optional[Tuple[float, float, float]]:
    """Lấy tọa độ (x, y, conf) của 1 keypoint nếu đạt ngưỡng tin cậy."""
    pt = keypoints_xy[idx]
    conf = float(keypoints_conf[idx]) if keypoints_conf is not None else 1.0
    if conf > min_conf and pt[0] > 0 and pt[1] > 0:
        return float(pt[0]), float(pt[1]), conf
    return None


class PersonDetector:
    """Phát hiện người và xác định chính xác điểm tiếp xúc sàn."""

    def __init__(
        self,
        model_path: str = "models/yolov8n-pose.pt",
        confidence_threshold: float = 0.5,
        device: str = "auto",
    ):
        self.conf_threshold = confidence_threshold

        if device == "auto":
            device = self._detect_device()

        print(f"[DETECTOR] Đang tải model {model_path} trên {device}...")
        self.model = YOLO(model_path)
        self.device = device
        self._next_track_id = 1
        self._tracks: Dict[int, dict] = {}
        self._track_ttl_sec = 4.0
        self._locked_ttl_sec = 8.0
        print("[DETECTOR] Model đã sẵn sàng")

    @staticmethod
    def _detect_device():
        """Tự động chọn device phù hợp (GTX 950M cc 5.0 fallback về CPU)."""
        try:
            import torch

            if torch.cuda.is_available():
                cc = torch.cuda.get_device_capability(0)
                if cc[0] >= 7:
                    return "cuda"
                gpu_name = torch.cuda.get_device_name(0)
                print(
                    f"[DETECTOR] GPU {gpu_name} (sm_{cc[0]}{cc[1]}) "
                    "không tương thích PyTorch hiện tại -> Dùng CPU."
                )
                return "cpu"
        except Exception:
            pass
        return "cpu"

    @staticmethod
    def _estimate_sole_offset(
        ankle: Tuple[float, float, float],
        knee: Optional[Tuple[float, float, float]],
        bbox_h: float,
    ) -> float:
        """
        Ước lượng khoảng cách pixel từ mắt cá chân xuống đế giày.
        Tỉ lệ giải phẫu: mắt cá->sàn ≈ 8cm, cẳng chân ≈ 40cm (~0.20-0.22 chiều dài cẳng).
        """
        min_off = max(2.0, 0.015 * bbox_h)
        max_off = max(6.0, 0.065 * bbox_h)
        if knee is not None and ankle[1] > knee[1] + 5.0:
            shin_px = ankle[1] - knee[1]
            return float(np.clip(0.21 * shin_px, min_off, max_off))
        return float(0.042 * bbox_h)

    @staticmethod
    def _bbox_iou(box_a: Tuple[float, float, float, float], box_b: Tuple[float, float, float, float]) -> float:
        ax1, ay1, ax2, ay2 = box_a
        bx1, by1, bx2, by2 = box_b
        ix1, iy1 = max(ax1, bx1), max(ay1, by1)
        ix2, iy2 = min(ax2, bx2), min(ay2, by2)
        iw, ih = max(0.0, ix2 - ix1), max(0.0, iy2 - iy1)
        inter = iw * ih
        if inter <= 0.0:
            return 0.0
        area_a = max(1.0, (ax2 - ax1) * (ay2 - ay1))
        area_b = max(1.0, (bx2 - bx1) * (by2 - by1))
        return inter / (area_a + area_b - inter)

    @staticmethod
    def _extract_torso_hist(frame: np.ndarray, bbox: Tuple[float, float, float, float]) -> Optional[np.ndarray]:
        """Trích xuất biểu đồ màu H-S vùng áo/thân người (rất nhẹ <0.1ms) để giữ đúng ID khi giao nhau."""
        h, w = frame.shape[:2]
        x1, y1, x2, y2 = bbox
        bw = x2 - x1
        bh = y2 - y1
        if bw < 16 or bh < 24:
            return None
        tx1 = max(0, int(x1 + 0.22 * bw))
        tx2 = min(w, int(x2 - 0.22 * bw))
        ty1 = max(0, int(y1 + 0.18 * bh))
        ty2 = min(h, int(y1 + 0.62 * bh))
        if tx2 - tx1 < 6 or ty2 - ty1 < 6:
            return None
        crop = cv2.resize(frame[ty1:ty2, tx1:tx2], (24, 24), interpolation=cv2.INTER_AREA)
        hsv = cv2.cvtColor(crop, cv2.COLOR_BGR2HSV)
        hist = cv2.calcHist([hsv], [0, 1], None, [16, 16], [0, 180, 0, 256])
        cv2.normalize(hist, hist, alpha=1.0, norm_type=cv2.NORM_L1)
        return hist

    @staticmethod
    def _hist_similarity(hist_a: Optional[np.ndarray], hist_b: Optional[np.ndarray]) -> float:
        if hist_a is None or hist_b is None:
            return 0.5
        # Bhattacharyya: 0 = giống hệt, 1 = khác hoàn toàn -> đổi sang độ tương đồng 0..1
        dist = float(cv2.compareHist(hist_a, hist_b, cv2.HISTCMP_BHATTACHARYYA))
        return max(0.0, min(1.0, 1.0 - dist))

    def _assign_track_ids(
        self,
        detections: List[dict],
        frame: np.ndarray,
        locked_track_id: Optional[int] = None,
    ) -> None:
        """Gán ID ổn định cho từng người dựa theo IoU + khoảng cách tâm + màu áo thân."""
        now = time.monotonic()
        frame_w = float(frame.shape[1])

        # Xóa các track đã biến mất quá TTL (ưu tiên giữ track đang bị KHÓA lâu hơn)
        stale_ids = []
        for tid, tr in self._tracks.items():
            ttl = self._locked_ttl_sec if (locked_track_id is not None and tid == locked_track_id) else self._track_ttl_sec
            if (now - tr["last_seen"]) > ttl:
                stale_ids.append(tid)
        for tid in stale_ids:
            del self._tracks[tid]

        if not detections:
            return

        det_hists = [self._extract_torso_hist(frame, d["bbox"]) for d in detections]

        # Tính điểm khớp giữa mỗi cặp (det_idx, track_id)
        candidates = []
        for det_idx, det in enumerate(detections):
            bbox = det["bbox"]
            cx = 0.5 * (bbox[0] + bbox[2])
            cy = 0.5 * (bbox[1] + bbox[3])
            bw = max(30.0, bbox[2] - bbox[0])
            dh = det_hists[det_idx]
            for tid, tr in self._tracks.items():
                iou = self._bbox_iou(bbox, tr["bbox"])
                dist = float(np.hypot(cx - tr["cx"], cy - tr["cy"]))
                norm_dist = dist / max(bw, 0.14 * frame_w)
                sim = self._hist_similarity(dh, tr.get("hist"))
                is_locked = (locked_track_id is not None and tid == locked_track_id)
                # Khớp theo vị trí gần/IoU, hoặc re-ID người đang KHÓA nếu màu áo rất giống
                if iou >= 0.12 or norm_dist <= 1.25 or (is_locked and sim >= 0.68 and norm_dist <= 2.4):
                    score = iou * 2.0 + max(0.0, 1.25 - norm_dist) + sim * 1.15
                    if is_locked:
                        score += 0.15
                    candidates.append((score, det_idx, tid))

        candidates.sort(key=lambda item: item[0], reverse=True)
        used_dets = set()
        used_tids = set()

        for _, det_idx, tid in candidates:
            if det_idx in used_dets or tid in used_tids:
                continue
            used_dets.add(det_idx)
            used_tids.add(tid)
            det = detections[det_idx]
            bbox = det["bbox"]
            det["track_id"] = tid
            old_hist = self._tracks[tid].get("hist")
            new_hist = det_hists[det_idx]
            if old_hist is not None and new_hist is not None:
                merged_hist = 0.85 * old_hist + 0.15 * new_hist
            else:
                merged_hist = new_hist if new_hist is not None else old_hist
            self._tracks[tid] = {
                "bbox": bbox,
                "cx": 0.5 * (bbox[0] + bbox[2]),
                "cy": 0.5 * (bbox[1] + bbox[3]),
                "hist": merged_hist,
                "last_seen": now,
            }

        # Gán ID mới cho người chưa khớp track cũ
        for det_idx, det in enumerate(detections):
            if det_idx in used_dets:
                continue
            tid = self._next_track_id
            self._next_track_id += 1
            bbox = det["bbox"]
            det["track_id"] = tid
            self._tracks[tid] = {
                "bbox": bbox,
                "cx": 0.5 * (bbox[0] + bbox[2]),
                "cy": 0.5 * (bbox[1] + bbox[3]),
                "hist": det_hists[det_idx],
                "last_seen": now,
            }

    def _build_detection(self, result, idx: int, frame_h: int) -> dict:
        boxes = result.boxes
        box = boxes.xyxy[idx].cpu().numpy()
        conf = boxes.conf[idx].cpu().item()
        x1, y1, x2, y2 = float(box[0]), float(box[1]), float(box[2]), float(box[3])
        bbox_h = max(1.0, y2 - y1)

        left_ankle = None
        right_ankle = None
        left_knee = None
        right_knee = None

        if result.keypoints is not None:
            kpts = result.keypoints
            if kpts.xy is not None and len(kpts.xy) > idx:
                keypoints_xy = kpts.xy[idx].cpu().numpy()
                keypoints_conf = (
                    kpts.conf[idx].cpu().numpy()
                    if kpts.conf is not None
                    else None
                )
                left_ankle = _extract_kpt(keypoints_xy, keypoints_conf, KEYPOINT_LEFT_ANKLE)
                right_ankle = _extract_kpt(keypoints_xy, keypoints_conf, KEYPOINT_RIGHT_ANKLE)
                left_knee = _extract_kpt(keypoints_xy, keypoints_conf, KEYPOINT_LEFT_KNEE)
                right_knee = _extract_kpt(keypoints_xy, keypoints_conf, KEYPOINT_RIGHT_KNEE)

        # Kiểm tra trường hợp chân bị cắt mất ở mép dưới khung hình
        # (hay xảy ra khi camera đặt thấp 30cm và hơi hướng lên trên)
        lowest_ankle_y = None
        if left_ankle and right_ankle:
            lowest_ankle_y = max(left_ankle[1], right_ankle[1])
        elif left_ankle:
            lowest_ankle_y = left_ankle[1]
        elif right_ankle:
            lowest_ankle_y = right_ankle[1]

        feet_clipped = False
        if y2 >= frame_h - 4:
            if lowest_ankle_y is None or lowest_ankle_y >= frame_h - 8:
                feet_clipped = True

        foot_x = (x1 + x2) / 2.0
        foot_y = y2
        foot_source = "bbox_bottom"

        chosen_ankle = None
        chosen_knee = None
        if left_ankle and right_ankle:
            if left_ankle[1] >= right_ankle[1]:
                chosen_ankle, chosen_knee = left_ankle, left_knee
            else:
                chosen_ankle, chosen_knee = right_ankle, right_knee

            # Nếu hai chân đứng ngang nhau, lấy trung bình X cho ổn định
            # Nếu đứng xéo (1 chân trước 1 chân sau), lấy X của chân trước khớp với y2
            if abs(left_ankle[1] - right_ankle[1]) <= 0.03 * bbox_h:
                foot_x = (left_ankle[0] + right_ankle[0]) / 2.0
            else:
                foot_x = chosen_ankle[0]
            foot_source = "pose_foot_ground"
        elif left_ankle:
            chosen_ankle, chosen_knee = left_ankle, left_knee
            foot_x = left_ankle[0]
            foot_source = "pose_foot_ground"
        elif right_ankle:
            chosen_ankle, chosen_knee = right_ankle, right_knee
            foot_x = right_ankle[0]
            foot_source = "pose_foot_ground"

        if chosen_ankle is not None and not feet_clipped:
            sole_offset = self._estimate_sole_offset(chosen_ankle, chosen_knee, bbox_h)
            ankle_y = chosen_ankle[1]

            # Nếu bbox cắt trên mắt cá hoặc bị dư bóng đổ/ống quần quá dài dưới đế giày,
            # giới hạn foot_y theo tỉ lệ giải phẫu từ mắt cá xuống sàn.
            if y2 < ankle_y + 0.005 * bbox_h:
                foot_y = min(float(frame_h - 1), ankle_y + sole_offset)
                foot_source = "pose_ankle_estimated"
            elif chosen_ankle[2] > 0.45 and y2 > ankle_y + max(2.2 * sole_offset, 0.085 * bbox_h):
                foot_y = min(float(frame_h - 1), ankle_y + sole_offset)
                foot_source = "pose_ankle_clamped"
            else:
                foot_y = y2

        return {
            "track_id": -1,
            "bbox": (x1, y1, x2, y2),
            "confidence": conf,
            "foot_point": (float(foot_x), float(foot_y)),
            "foot_source": foot_source,
            "feet_clipped": feet_clipped,
            "left_ankle": (left_ankle[0], left_ankle[1]) if left_ankle else None,
            "right_ankle": (right_ankle[0], right_ankle[1]) if right_ankle else None,
        }

    def detect_all(self, frame, locked_track_id: Optional[int] = None) -> List[dict]:
        """
        Phát hiện TẤT CẢ người trong khung hình và gán track_id ổn định để chọn mục tiêu.
        """
        results = self.model(
            frame,
            classes=[0],  # class 0 = person
            conf=self.conf_threshold,
            imgsz=320,
            device=self.device,
            verbose=False,
        )

        if len(results) == 0 or len(results[0].boxes) == 0:
            self._assign_track_ids([], frame, locked_track_id=locked_track_id)
            return []

        frame_h, _ = frame.shape[:2]
        result = results[0]
        num_people = len(result.boxes)
        detections = [self._build_detection(result, i, frame_h) for i in range(num_people)]
        self._assign_track_ids(detections, frame, locked_track_id=locked_track_id)
        # Sắp xếp từ trái sang phải để phím 1..9 dễ nhìn trực quan
        detections.sort(key=lambda d: 0.5 * (d["bbox"][0] + d["bbox"][2]))
        return detections

    def detect(self, frame):
        """
        Phát hiện 1 người rõ nhất (giữ tương thích ngược cho các script hiệu chuẩn).
        """
        detections = self.detect_all(frame)
        if not detections:
            return None
        return max(detections, key=lambda d: d["confidence"])
