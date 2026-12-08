#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
Script chạy trên LAPTOP (KHÔNG chạy trên Raspberry Pi để giảm nhiệt cho Pi) theo chuẩn Mục 3.4:
1. Nhận luồng UDP từ Pi 192.168.2.93:8002 kèm Frame ID và capture_ts_ms (header 16-byte 'TR').
2. Phát hiện, tracking (giữ ID liên tục) và cho phép click chuột chọn diễn viên cần bám (nhấn 'r' để hủy chọn).
3. Ước lượng khoảng cách & góc lệch theo mô hình mặt phẳng sàn:
       d = h / tan(alpha + arctan((v_b - cy) / fy))
       phi = arctan((cx - u) / fx)
4. Gửi Target State đầy đủ qua UDP (cổng 8001) về node C++ person_follow_p_node trên Pi 192.168.2.93.
"""

import argparse
import json
import math
import pathlib
import socket
import struct
import time
from typing import Dict, List, Optional, Tuple

import cv2
import numpy as np


HEADER_FMT = "!2sHHHQ"
HEADER_SIZE = struct.calcsize(HEADER_FMT)  # 16 bytes: b"TR", frame_id, chunk_idx, total_chunks, capture_ts_ms

DEFAULT_CAMERA_CONFIG = {
    "camera_height_m": 0.35,
    "camera_tilt_deg": 8.0,
    "fx": 520.0,
    "fy": 520.0,
    "cx": 320.0,
    "cy": 240.0,
    "rotate_deg": 180,
    "min_depression_deg": 2.0,
    "min_distance_m": 0.20,
    "max_distance_m": 12.0,
}


def load_camera_config(config_path: Optional[str]) -> dict:
    """Đọc cấu hình vị trí/thông số webcam phục vụ mô hình mặt phẳng sàn."""
    cfg = dict(DEFAULT_CAMERA_CONFIG)
    candidates = []
    if config_path:
        candidates.append(pathlib.Path(config_path))
    else:
        here = pathlib.Path(__file__).resolve()
        candidates.append(here.parent.parent / "config" / "camera_config.json")
        candidates.append(here.parent / "camera_config.json")

    for p in candidates:
        if p.is_file():
            try:
                loaded = json.loads(p.read_text(encoding="utf-8"))
                if isinstance(loaded, dict):
                    cfg.update(loaded)
                print(f"[INFO] Đã nạp cấu hình camera: {p}")
                break
            except Exception as exc:
                print(f"[WARN] Không đọc được {p} ({exc}), dùng thông số mặc định.")
    return cfg


def estimate_ground_plane(
    u: float,
    v_b: float,
    cfg: dict,
    frame_w: int,
    frame_h: int,
) -> Tuple[bool, float, float]:
    """
    Tính khoảng cách d (mét) và góc lệch ngang phi (radian) theo mô hình mặt phẳng sàn (Mục 3.4):
        d   = h / tan(alpha + arctan((v_b - cy) / fy))
        phi = arctan((cx - u) / fx)
    Trả về: (valid, distance_m, phi_rad).
    """
    h = float(cfg.get("camera_height_m", 0.35))
    alpha_rad = math.radians(float(cfg.get("camera_tilt_deg", 8.0)))
    fx_cfg = max(1.0, float(cfg.get("fx", 520.0)))
    fy_cfg = max(1.0, float(cfg.get("fy", 520.0)))

    # Tự scale đồng bộ tâm ảnh (cx, cy) và tiêu cự (fx, fy) theo độ phân giải thực tế (mặc định chuẩn 640x480)
    scale_x = (frame_w / 640.0) if frame_w > 0 else 1.0
    scale_y = (frame_h / 480.0) if frame_h > 0 else 1.0
    fx = fx_cfg * scale_x
    fy = fy_cfg * scale_y
    cx = float(cfg.get("cx", 320.0)) * scale_x
    cy = float(cfg.get("cy", 240.0)) * scale_y

    min_dep_rad = math.radians(float(cfg.get("min_depression_deg", 2.0)))
    min_d = float(cfg.get("min_distance_m", 0.20))
    max_d = float(cfg.get("max_distance_m", 12.0))

    phi_rad = math.atan2(cx - u, fx)
    theta_total = alpha_rad + math.atan2(v_b - cy, fy)

    if theta_total <= min_dep_rad or theta_total >= (math.pi / 2.0 - 0.02):
        return (False, 0.0, phi_rad)

    d_m = h / math.tan(theta_total)
    valid = (min_d <= d_m <= max_d) and math.isfinite(d_m)
    return (valid, max(0.0, d_m) if valid else 0.0, phi_rad)


class UdpWebcamReceiver:
    """
    Nhận ảnh webcam qua UDP từ C++ node `udp_webcam_sender_node` trên Pi,
    giữ nguyên Frame ID và capture_ts_ms của từng khung hình.
    """

    def __init__(self, pi_ip: str = "192.168.2.93", video_port: int = 8002, sub_interval: float = 1.5):
        self.pi_ip = pi_ip
        self.video_port = video_port
        self.sub_interval = sub_interval

        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        try:
            self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1024 * 1024)
        except OSError:
            pass
        self.sock.settimeout(0.05)

        self._last_sub_time = 0.0
        self._frames: Dict[int, Tuple[int, int, Dict[int, bytes]]] = {}
        self._last_completed_fid = -1

    def send_sub(self):
        now = time.monotonic()
        if (now - self._last_sub_time) >= self.sub_interval:
            self.sock.sendto(b"SUB", (self.pi_ip, self.video_port))
            self._last_sub_time = now

    def read_frame_with_meta(self, timeout_sec: float = 0.3) -> Tuple[Optional[np.ndarray], int, int]:
        """Trả về (frame_bgr, frame_id, capture_ts_ms)."""
        self.send_sub()
        deadline = time.monotonic() + timeout_sec
        latest: Optional[Tuple[int, int, bytes]] = None

        while time.monotonic() < deadline:
            try:
                pkt, _ = self.sock.recvfrom(65535)
            except socket.timeout:
                if latest is not None:
                    break
                continue
            except OSError:
                break

            if pkt == b"SUB_OK" or len(pkt) <= HEADER_SIZE:
                continue

            magic, fid, chunk_idx, total_chunks, capture_ts_ms = struct.unpack(HEADER_FMT, pkt[:HEADER_SIZE])
            if magic != b"TR" or total_chunks == 0 or chunk_idx >= total_chunks:
                continue

            payload = pkt[HEADER_SIZE:]
            if fid not in self._frames:
                if len(self._frames) > 4:
                    oldest_fid = next(iter(self._frames))
                    self._frames.pop(oldest_fid, None)
                self._frames[fid] = (total_chunks, capture_ts_ms, {})

            expected_total, _, chunks = self._frames[fid]
            if expected_total != total_chunks:
                self._frames[fid] = (total_chunks, capture_ts_ms, {chunk_idx: payload})
            else:
                chunks[chunk_idx] = payload

            if len(self._frames[fid][2]) == total_chunks:
                _, ts_val, completed_chunks = self._frames.pop(fid)
                jpeg_bytes = b"".join(completed_chunks[i] for i in range(total_chunks))
                latest = (fid, ts_val, jpeg_bytes)
                self._last_completed_fid = fid
                self._frames.clear()
                deadline = min(deadline, time.monotonic() + 0.005)

        if latest is None:
            return (None, -1, 0)

        fid_out, ts_out, jpeg_bytes = latest
        arr = np.frombuffer(jpeg_bytes, dtype=np.uint8)
        frame = cv2.imdecode(arr, cv2.IMREAD_COLOR)
        if frame is None:
            return (None, -1, 0)
        return (frame, fid_out, ts_out)

    def read_frame(self, timeout_sec: float = 0.3) -> Optional[np.ndarray]:
        frame, _, _ = self.read_frame_with_meta(timeout_sec=timeout_sec)
        return frame

    def close(self):
        try:
            self.sock.sendto(b"UNSUB", (self.pi_ip, self.video_port))
        except OSError:
            pass
        try:
            self.sock.close()
        except OSError:
            pass


def send_detection_udp(
    sock: socket.socket,
    pi_ip: str,
    result_port: int,
    found: bool,
    distance_cm: float,
    cx: float,
    cy: float,
    box_w: float,
    box_h: float,
    frame_w: int,
    frame_h: int,
    fov_deg: float = 60.0,
    foot_cx: Optional[float] = None,
    foot_cy: Optional[float] = None,
    frame_id: int = 0,
    capture_ts_ms: int = 0,
    valid: Optional[bool] = None,
    confidence: float = 1.0,
    track_id: int = -1,
    track_state: Optional[str] = None,
    phi_rad: Optional[float] = None,
):
    """Đóng gói Target State JSON chuẩn Mục 3.4 gửi về Pi C++ node."""
    u = cx if foot_cx is None else foot_cx
    v_b = cy if foot_cy is None else foot_cy
    eff_valid = bool(found) if valid is None else bool(valid and found)
    eff_phi = ((frame_w / 2.0) - u) / max(1.0, (frame_w / 2.0)) * math.radians(fov_deg / 2.0) if phi_rad is None else float(phi_rad)
    angle_deg = -math.degrees(eff_phi) if found else 0.0
    dist_m = float(distance_cm) / 100.0 if distance_cm > 0.0 else 0.0

    payload = {
        "frame_id": int(frame_id),
        "capture_ts_ms": int(capture_ts_ms),
        "valid": eff_valid,
        "found": bool(found),
        "track_state": track_state if track_state else ("TRACKING" if eff_valid else "LOST"),
        "track_id": int(track_id),
        "confidence": round(float(confidence), 3),
        "u": round(float(u), 2),
        "v_b": round(float(v_b), 2),
        "cx": round(float(u), 2),
        "cy": round(float(v_b), 2),
        "foot_cx": round(float(u), 2),
        "foot_cy": round(float(v_b), 2),
        "box_w": round(float(box_w), 2),
        "box_h": round(float(box_h), 2),
        "frame_w": int(frame_w),
        "frame_h": int(frame_h),
        "distance_m": round(dist_m, 3),
        "distance_cm": round(float(distance_cm), 2),
        "phi_rad": round(eff_phi, 4),
        "angle_deg": round(float(angle_deg), 2),
    }
    sock.sendto(json.dumps(payload).encode("utf-8"), (pi_ip, result_port))


def _resolve_yolo_device(requested_device: str) -> str:
    """Chọn device chạy YOLO; tự động chuyển về 'cpu' nếu GPU cũ (vd GTX 950M sm_50) không tương thích PyTorch CUDA."""
    if requested_device != "auto":
        return requested_device
    try:
        import torch  # type: ignore

        if torch.cuda.is_available():
            t = torch.zeros((1, 2, 2, 3), device="cuda").permute(0, 3, 1, 2).contiguous()
            _ = float(t.sum().item())
            return "0"
    except Exception as exc:
        print(f"[WARN] GPU CUDA không tương thích với bản PyTorch hiện tại ({exc}) -> Tự chuyển sang chạy CPU.")
    return "cpu"


def _extract_foot_point_from_kpts(
    kpts_xy: Optional[np.ndarray],
    kpts_conf: Optional[np.ndarray],
    bbox: Tuple[int, int, int, int],
    conf_thresh: float = 0.35,
    track_point: str = "ankles",
) -> Tuple[float, float]:
    """
    Lấy tọa độ ngang u của bàn chân và hàng pixel đáy v_b:
    - track_point == "bbox_bottom": luôn dùng tâm ngang đáy bounding box (chuẩn Mục 3.4: u = x + bw/2, v_b = y + bh).
    - track_point == "ankles": trung điểm cổ chân (15, 16) hoặc đầu gối (13, 14) nếu cả x & y hợp lệ
      và nằm bên trong bounding box (tránh keypoint (0, ky) bị kéo về mép trái u=0 -> phi=0.54rad).
    """
    x, y, bw, bh = bbox
    u_box = x + bw / 2.0
    v_b_box = float(y + bh)
    if track_point == "bbox_bottom":
        return (u_box, v_b_box)

    if kpts_xy is not None and len(kpts_xy) >= 17:
        for idx_pair in ((15, 16), (13, 14)):
            pts = []
            for k in idx_pair:
                kx, ky = float(kpts_xy[k][0]), float(kpts_xy[k][1])
                c = float(kpts_conf[k]) if (kpts_conf is not None and len(kpts_conf) > k) else 1.0
                in_frame = (kx > 2.0 and ky > 2.0)
                in_box = ((x + 2.0) <= kx <= (x + bw - 2.0)) and ((y + 2.0) <= ky <= (y + bh + 15.0))
                if c >= conf_thresh and in_frame and in_box:
                    pts.append((kx, ky))
            if pts:
                avg_x = sum(p[0] for p in pts) / len(pts)
                return (avg_x, v_b_box)
    return (u_box, v_b_box)


class TriPersonDetector:
    """Detector + Tracker bám chân người (mặc định YOLOv8n-Pose, fallback OpenCV HOG)."""

    def __init__(
        self,
        backend: str = "auto",
        yolo_model: str = "yolov8n-pose.pt",
        device: str = "auto",
        track_point: str = "ankles",
    ):
        self.backend = backend
        self.yolo = None
        self.hog = None
        self.device = "cpu"
        self.track_point = track_point
        self._use_track = True

        if backend in ("auto", "yolo"):
            try:
                from ultralytics import YOLO  # type: ignore

                self.device = _resolve_yolo_device(device)
                self.yolo = YOLO(yolo_model)
                self.backend = "yolo"
                print(f"[INFO] Đang dùng YOLOv8 Tracking ({yolo_model}) trên Laptop [device={self.device}].")
                return
            except Exception as exc:
                if backend == "yolo":
                    raise RuntimeError(f"Không nạp được YOLO ({yolo_model}): {exc}") from exc

        self.hog = cv2.HOGDescriptor()
        self.hog.setSVMDetector(cv2.HOGDescriptor_getDefaultPeopleDetector())
        self.backend = "hog"
        print("[INFO] Đang dùng OpenCV HOG Detector trên Laptop (cài `ultralytics` để dùng YOLOv8-Pose).")

    def detect_all(self, frame: np.ndarray) -> List[Tuple[int, int, int, int, float, float, int, float]]:
        """
        Trả về danh sách mọi người đang theo dõi:
            (x, y, bw, bh, u_foot, v_b, track_id, confidence)
        """
        detections: List[Tuple[int, int, int, int, float, float, int, float]] = []
        if self.yolo is not None:
            if self._use_track:
                try:
                    results = self.yolo.track(
                        frame, persist=True, classes=[0], conf=0.45,
                        device=self.device, verbose=False,
                    )
                except Exception as exc:
                    print(f"[WARN] Tracker fallback về predict ({exc}).")
                    self._use_track = False
                    results = self.yolo.predict(
                        frame, classes=[0], conf=0.45,
                        device=self.device, verbose=False,
                    )
            else:
                results = self.yolo.predict(
                    frame, classes=[0], conf=0.45,
                    device=self.device, verbose=False,
                )

            for res in results:
                if res.boxes is None:
                    continue
                kpts_all_xy = res.keypoints.xy.cpu().numpy() if getattr(res, "keypoints", None) is not None and res.keypoints.xy is not None else None
                kpts_all_conf = res.keypoints.conf.cpu().numpy() if getattr(res, "keypoints", None) is not None and res.keypoints.conf is not None else None
                ids = res.boxes.id.int().cpu().tolist() if getattr(res.boxes, "id", None) is not None else None
                confs = res.boxes.conf.cpu().tolist() if getattr(res.boxes, "conf", None) is not None else None

                for i, box in enumerate(res.boxes):
                    x1, y1, x2, y2 = box.xyxy[0].tolist()
                    bw = max(1.0, x2 - x1)
                    bh = max(1.0, y2 - y1)
                    bbox = (int(x1), int(y1), int(bw), int(bh))
                    k_xy = kpts_all_xy[i] if (kpts_all_xy is not None and i < len(kpts_all_xy)) else None
                    k_conf = kpts_all_conf[i] if (kpts_all_conf is not None and i < len(kpts_all_conf)) else None
                    u_foot, v_b = _extract_foot_point_from_kpts(
                        k_xy, k_conf, bbox, track_point=self.track_point
                    )
                    tid = int(ids[i]) if (ids is not None and i < len(ids)) else (i + 1)
                    conf = float(confs[i]) if (confs is not None and i < len(confs)) else 0.8
                    detections.append((bbox[0], bbox[1], bbox[2], bbox[3], u_foot, v_b, tid, conf))
            return detections

        # OpenCV HOG fallback
        h, w = frame.shape[:2]
        scale = 480.0 / max(1, w)
        small = cv2.resize(frame, (int(w * scale), int(h * scale))) if w > 480 else frame
        rects, weights = self.hog.detectMultiScale(small, winStride=(8, 8), padding=(8, 8), scale=1.05)
        inv = (1.0 / scale) if w > 480 else 1.0
        for i, r in enumerate(rects):
            bx, by, bw, bh = int(r[0] * inv), int(r[1] * inv), int(r[2] * inv), int(r[3] * inv)
            conf = float(min(1.0, max(0.4, weights[i]))) if i < len(weights) else 0.6
            detections.append((bx, by, bw, bh, bx + bw / 2.0, float(by + bh), i + 1, conf))
        return detections

    def detect(self, frame: np.ndarray) -> Optional[Tuple[int, int, int, int, float, float]]:
        dets = self.detect_all(frame)
        if not dets:
            return None
        best = max(dets, key=lambda d: d[2] * d[3])
        return best[:6]


def parse_args():
    parser = argparse.ArgumentParser(description="Laptop UDP Receiver + Section 3.4 Ground-Plane Follow")
    parser.add_argument("--pi-ip", default="192.168.2.93", help="IP của Raspberry Pi 4 (mặc định 192.168.2.93)")
    parser.add_argument("--video-port", type=int, default=8002, help="Cổng UDP nhận ảnh từ Pi (mặc định 8002)")
    parser.add_argument("--result-port", type=int, default=8001, help="Cổng UDP gửi Target State về Pi (mặc định 8001)")
    parser.add_argument("--camera-config", default="", help="Đường dẫn tới camera_config.json")
    parser.add_argument("--cam-height", type=float, default=None, help="Chiều cao h webcam (m) so với mặt sàn")
    parser.add_argument("--cam-tilt-deg", type=float, default=None, help="Góc nghiêng xuống alpha của webcam (độ)")
    parser.add_argument("--fx", type=float, default=None, help="Tiêu cự fx (pixel)")
    parser.add_argument("--fy", type=float, default=None, help="Tiêu cự fy (pixel)")
    parser.add_argument("--backend", choices=["auto", "yolo", "hog"], default="auto", help="Bộ nhận diện người")
    parser.add_argument("--yolo-model", default="yolov8n-pose.pt", help="Model YOLO-Pose bám chân")
    parser.add_argument("--track-point", choices=["ankles", "bbox_bottom"], default="ankles",
                        help="Điểm bám chân: ankles (cổ chân) hoặc bbox_bottom (đáy giữa bbox chuẩn Mục 3.4)")
    parser.add_argument("--device", default="auto", help="Thiết bị chạy YOLO: auto, cpu, cuda hoặc 0")
    parser.add_argument("--rotate", type=int, choices=[0, 90, 180, 270], default=None,
                        help="Xoay khung hình trên Laptop: 0, 90, 180, 270 độ")
    parser.add_argument("--no-display", action="store_true", help="Tắt cửa sổ hiển thị OpenCV")
    return parser.parse_args()


def _rotate_frame(frame: np.ndarray, angle_deg: int) -> np.ndarray:
    """Xoay khung hình trên Laptop (tránh giải mã/nén lại làm nóng Raspberry Pi)."""
    if angle_deg == 90:
        return cv2.rotate(frame, cv2.ROTATE_90_CLOCKWISE)
    if angle_deg == 180:
        return cv2.rotate(frame, cv2.ROTATE_180)
    if angle_deg == 270:
        return cv2.rotate(frame, cv2.ROTATE_90_COUNTERCLOCKWISE)
    return frame


def main():
    args = parse_args()
    cam_cfg = load_camera_config(args.camera_config or None)
    if args.cam_height is not None:
        cam_cfg["camera_height_m"] = args.cam_height
    if args.cam_tilt_deg is not None:
        cam_cfg["camera_tilt_deg"] = args.cam_tilt_deg
    if args.fx is not None:
        cam_cfg["fx"] = args.fx
    if args.fy is not None:
        cam_cfg["fy"] = args.fy
    rotate_deg = int(args.rotate if args.rotate is not None else cam_cfg.get("rotate_deg", 180))

    receiver = UdpWebcamReceiver(pi_ip=args.pi_ip, video_port=args.video_port)
    detector = TriPersonDetector(
        backend=args.backend,
        yolo_model=args.yolo_model,
        device=args.device,
        track_point=args.track_point,
    )
    tx_sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    last_log_t = 0.0

    win_name = "AI Vision 3.4 - Foot Follow (Click chon nguoi, 'r' bo chon, 'q' thoat)"
    selected_track_id: Optional[int] = None
    last_dets: List[Tuple[int, int, int, int, float, float, int, float]] = []

    def on_mouse(event, mx, my, flags, param):
        nonlocal selected_track_id
        if event == cv2.EVENT_LBUTTONDOWN:
            for bx, by, bw, bh, _, _, tid, _ in last_dets:
                if bx <= mx <= (bx + bw) and by <= my <= (by + bh):
                    selected_track_id = tid
                    print(f"[INFO] Đã chọn khóa diễn viên Track ID #{tid}")
                    return

    if not args.no_display:
        cv2.namedWindow(win_name)
        cv2.setMouseCallback(win_name, on_mouse)

    print(
        f"[INFO] UDP {args.pi_ip}:{args.video_port} -> :{args.result_port} | "
        f"h={cam_cfg['camera_height_m']}m, alpha={cam_cfg['camera_tilt_deg']}deg, rotate={rotate_deg}deg"
    )

    try:
        while True:
            frame, fid, capture_ts_ms = receiver.read_frame_with_meta(timeout_sec=0.3)
            if frame is None:
                continue

            if rotate_deg != 0:
                frame = _rotate_frame(frame, rotate_deg)

            fh, fw = frame.shape[:2]
            mid_x = fw // 2
            dets = detector.detect_all(frame)
            last_dets = dets

            # Chọn diễn viên: ưu tiên ID đang khóa, nếu chưa khóa thì chọn người gần/lớn nhất
            target = None
            if dets:
                if selected_track_id is not None:
                    for d_item in dets:
                        if d_item[6] == selected_track_id:
                            target = d_item
                            break
                else:
                    target = max(dets, key=lambda d_item: d_item[2] * d_item[3])

            if not args.no_display:
                cv2.line(frame, (mid_x, 0), (mid_x, fh), (255, 255, 0), 1)
                for bx, by, bw, bh, _, _, tid, conf in dets:
                    is_tgt = (target is not None and tid == target[6])
                    if not is_tgt:
                        cv2.rectangle(frame, (bx, by), (bx + bw, by + bh), (140, 140, 140), 1)
                        cv2.putText(frame, f"ID #{tid}", (bx, max(18, by - 5)),
                                    cv2.FONT_HERSHEY_SIMPLEX, 0.5, (180, 180, 180), 1)

            if target is not None:
                x, y, bw, bh, u_foot, v_b, tid, conf = target
                valid, dist_m, phi_rad = estimate_ground_plane(u_foot, v_b, cam_cfg, fw, fh)
                dist_cm = dist_m * 100.0
                track_state = "TRACKING" if valid else "INVALID_GEOM"

                send_detection_udp(
                    tx_sock, args.pi_ip, args.result_port,
                    found=True, distance_cm=dist_cm,
                    cx=u_foot, cy=v_b, box_w=bw, box_h=bh,
                    frame_w=fw, frame_h=fh,
                    foot_cx=u_foot, foot_cy=v_b,
                    frame_id=fid, capture_ts_ms=capture_ts_ms,
                    valid=valid, confidence=conf,
                    track_id=tid, track_state=track_state, phi_rad=phi_rad,
                )

                now_log = time.monotonic()
                if (now_log - last_log_t) >= 1.0:
                    last_log_t = now_log
                    print(
                        f"[TX -> {args.pi_ip}:{args.result_port}] ID#{tid} valid={int(valid)} "
                        f"u={u_foot:.1f}/{fw} v_b={v_b:.1f} d={dist_m:.2f}m phi={phi_rad:+.3f}rad ({math.degrees(phi_rad):+.1f}deg)"
                    )

                if not args.no_display:
                    if not valid:
                        color = (0, 128, 255)
                        zone = "INVALID / TOO HIGH"
                    elif dist_m <= 0.80:
                        color = (0, 0, 255)
                        zone = "SAFETY STOP (<=0.80m)"
                    elif dist_m <= 1.20:
                        color = (0, 255, 255)
                        zone = "SAFE ZONE (0.80-1.20m)"
                    else:
                        color = (0, 255, 0)
                        zone = "FOLLOW (>1.20m)"

                    cv2.rectangle(frame, (x, y), (x + bw, y + bh), color, 2)
                    ux, vy = int(u_foot), int(min(fh - 2, max(0, v_b)))
                    cv2.drawMarker(frame, (ux, vy), (0, 0, 255), cv2.MARKER_CROSS, 20, 2)
                    cv2.line(frame, (mid_x, vy), (ux, vy), (0, 165, 255), 2)
                    lock_tag = " [LOCKED]" if selected_track_id == tid else ""
                    cv2.putText(
                        frame,
                        f"ID#{tid}{lock_tag} {zone} | d={dist_m:.2f}m | phi={math.degrees(phi_rad):+.1f}deg",
                        (10, 28),
                        cv2.FONT_HERSHEY_SIMPLEX, 0.55, color, 2,
                    )
            else:
                lost_state = f"LOST_LOCKED_{selected_track_id}" if selected_track_id is not None else "LOST"
                send_detection_udp(
                    tx_sock, args.pi_ip, args.result_port,
                    found=False, distance_cm=0.0,
                    cx=fw / 2.0, cy=fh / 2.0, box_w=0.0, box_h=0.0,
                    frame_w=fw, frame_h=fh,
                    frame_id=fid, capture_ts_ms=capture_ts_ms,
                    valid=False, confidence=0.0,
                    track_id=(-1 if selected_track_id is None else selected_track_id),
                    track_state=lost_state, phi_rad=0.0,
                )

            if not args.no_display:
                cv2.imshow(win_name, frame)
                key = cv2.waitKey(1) & 0xFF
                if key == ord("q"):
                    break
                if key == ord("r"):
                    selected_track_id = None
                    print("[INFO] Đã bỏ chọn diễn viên -> tự bám người gần nhất.")
    except KeyboardInterrupt:
        print("\n[INFO] Đang dừng detector...")
    finally:
        receiver.close()
        tx_sock.close()
        if not args.no_display:
            cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
