#!/usr/bin/env python3
"""
Chương trình chính: Đo khoảng cách từ webcam đến người
bằng phương pháp Ground Plane 3D (mặt phẳng sàn).

Sử dụng:
    python main.py

Phím tắt:
    q / ESC  - Thoát
    [ / ]    - Tinh chỉnh góc ngẩng pitch (±0.15°, nâng/hạ đường chân trời ~2.6 px)
    { / }    - Chỉnh nhanh góc ngẩng pitch (±1.0°)
    , / .    - Tinh chỉnh góc nghiêng ngang roll (±0.2°)
    < / >    - Chỉnh nhanh góc nghiêng ngang roll (±1.0°)
    w        - Lưu góc pitch / roll hiện tại vào cấu hình
    c        - Reset góc đặt camera về mặc định ban đầu
    r        - Reset bộ lọc khoảng cách
    s        - Chụp ảnh màn hình
"""

import argparse
import json
import math
import os
import sys
import time

from urllib.parse import urlsplit

import cv2

from distance_measurement import GroundPlaneDistanceMeter
from utils.camera import (
    CameraStream,
    add_camera_cli_args,
    discover_pi_stream_url,
    resolve_flip_setting,
    select_camera_source,
)
from utils.result_sender import ResultSender
from utils.detector import PersonDetector
from utils.distance_filter import DistanceFilter


CONFIG_FILE = "config/ground_plane_config.json"
CALIB_RESULT_FILE = "calibration/ground_calibration_result.json"


def load_config(config_path: str = CONFIG_FILE) -> dict:
    """Đọc file cấu hình JSON."""
    with open(config_path, "r", encoding="utf-8") as f:
        return json.load(f)


def save_angles_to_config(
    pitch_deg: float,
    roll_deg: float,
    config_path: str = CONFIG_FILE,
    calib_path: str = CALIB_RESULT_FILE,
) -> None:
    """Lưu góc pitch và roll vào file cấu hình (và đồng bộ file hiệu chỉnh nếu có)."""
    config = load_config(config_path)
    config["camera"]["pitch_deg"] = round(float(pitch_deg), 2)
    config["camera"]["roll_deg"] = round(float(roll_deg), 2)
    with open(config_path, "w", encoding="utf-8") as f:
        json.dump(config, f, indent=4, ensure_ascii=False)
        f.write("\n")

    if os.path.exists(calib_path):
        with open(calib_path, "r", encoding="utf-8") as f:
            calib_data = json.load(f)
        if "pitch_deg" in calib_data:
            calib_data["pitch_deg"] = round(float(pitch_deg), 2)
            calib_data["roll_deg"] = round(float(roll_deg), 2)
            with open(calib_path, "w", encoding="utf-8") as f:
                json.dump(calib_data, f, indent=2, ensure_ascii=False)


def parse_args():
    """Đọc tham số dòng lệnh tùy chọn để chọn nhanh nguồn camera."""
    parser = argparse.ArgumentParser(
        description="Đo khoảng cách Ground Plane 3D từ webcam cục bộ hoặc stream Raspberry Pi 4."
    )
    add_camera_cli_args(parser)
    return parser.parse_args()


def draw_overlay(
    frame,
    detection,
    distance_info,
    filtered_distance,
    fps,
    config,
    distance_meter: GroundPlaneDistanceMeter,
    save_notice_until: float = 0.0,
    all_detections=None,
    selected_track_id=None,
    safety_zone: str = "GREEN",
    click_feedback=None,
):
    """Vẽ thông tin khoảng cách, vùng tốc độ (Xanh/Vàng/Đỏ), đường chân trời và chọn mục tiêu."""
    display_cfg = config.get("display", {})
    h, w = frame.shape[:2]
    all_detections = all_detections or ([] if detection is None else [detection])
    feet_clipped = bool(detection and detection.get("feet_clipped", False))

    # Xác định màu sắc theo đúng vùng an toàn:
    # - RED    (Đỏ)   : Quá gần / bị cắt chân / không đo được -> DỪNG YÊN 100%
    # - YELLOW (Vàng) : Nhận diện khó / khoảng cách gần -> GIẢM TỐC RẤT CHẬM
    # - GREEN  (Xanh) : Nhận diện rõ & an toàn -> BÁM BÌNH THƯỜNG
    if safety_zone == "RED":
        box_color = (0, 0, 255)          # Đỏ: ĐỨNG YÊN
    elif safety_zone == "YELLOW":
        box_color = (0, 255, 255)        # Vàng: RẤT CHẬM
    else:
        box_color = (0, 255, 0)          # Xanh lá: BÌNH THƯỜNG

    # 1a. Vẽ các người khác (chưa được chọn) bằng khung xanh dương xám để dễ click chọn
    font = cv2.FONT_HERSHEY_SIMPLEX
    active_tid = detection.get("track_id") if detection is not None else None
    active_slot = None
    if display_cfg.get("show_bounding_box", True):
        for slot_idx, det in enumerate(all_detections, start=1):
            tid = det.get("track_id", -1)
            if detection is not None and tid == active_tid and det["bbox"] == detection["bbox"]:
                active_slot = slot_idx
                continue
            ox1, oy1, ox2, oy2 = det["bbox"]
            other_color = (215, 165, 70)
            cv2.rectangle(frame, (int(ox1), int(oy1)), (int(ox2), int(oy2)), other_color, 2)
            other_tag = f"[{slot_idx}] #{tid} (Click chon)"
            (tw, th), _ = cv2.getTextSize(other_tag, font, 0.55, 1)
            ty = max(int(oy1) - 8, th + 8)
            cv2.rectangle(frame, (int(ox1), ty - th - 5), (int(ox1) + tw + 8, ty + 3), other_color, -1)
            cv2.putText(frame, other_tag, (int(ox1) + 4, ty - 1), font, 0.55, (15, 15, 15), 1, cv2.LINE_AA)

    # 1b. Vẽ Bounding Box & nhãn khoảng cách trên đầu người ĐANG BÁM
    if detection and display_cfg.get("show_bounding_box", True):
        x1, y1, x2, y2 = detection["bbox"]
        conf = detection["confidence"]
        tid = detection.get("track_id", -1)
        slot_prefix = f"[{active_slot}] " if active_slot is not None else ""
        lock_prefix = f"{slot_prefix}KHOA #{tid} | " if selected_track_id is not None else f"{slot_prefix}AUTO #{tid} | "

        if selected_track_id is not None:
            cv2.rectangle(frame, (int(x1) - 3, int(y1) - 3), (int(x2) + 3, int(y2) + 3), (255, 255, 255), 2)
        cv2.rectangle(frame, (int(x1), int(y1)), (int(x2), int(y2)), box_color, 3)

        if safety_zone == "RED":
            if filtered_distance is not None:
                dist_tag = f"{lock_prefix}DUNG! ({filtered_distance / 100.0:.2f}m)"
            else:
                dist_tag = f"{lock_prefix}DUNG YEN!"
        elif safety_zone == "YELLOW":
            dist_m = (filtered_distance / 100.0) if filtered_distance is not None else 0.0
            dist_tag = f"{lock_prefix}CHAM {dist_m:.2f}m ({conf:.0%})"
        elif filtered_distance is not None:
            dist_m = filtered_distance / 100.0
            dist_tag = f"{lock_prefix}{dist_m:.2f}m ({conf:.0%})"
        else:
            dist_tag = f"{lock_prefix}DUNG YEN!"

        font_scale = 0.68
        thickness = 2
        (text_w, text_h), _ = cv2.getTextSize(dist_tag, font, font_scale, thickness)

        tag_y = max(int(y1) - 10, text_h + 10)
        tag_text_color = (255, 255, 255) if safety_zone == "RED" else (0, 0, 0)
        cv2.rectangle(
            frame,
            (int(x1), tag_y - text_h - 6),
            (int(x1) + text_w + 10, tag_y + 4),
            box_color,
            -1,
        )
        cv2.putText(
            frame,
            dist_tag,
            (int(x1) + 5, tag_y - 2),
            font,
            font_scale,
            tag_text_color,
            thickness,
        )

    # 2. Vẽ điểm tiếp xúc sàn (Foot Point) và tia nối lên đường chân trời
    if detection and not feet_clipped and display_cfg.get("show_foot_point", True):
        fx_pt, fy_pt = detection["foot_point"]
        cv2.circle(frame, (int(fx_pt), int(fy_pt)), 7, (0, 255, 255), -1)
        cv2.circle(frame, (int(fx_pt), int(fy_pt)), 9, (0, 0, 0), 2)

        hy_at_foot = distance_meter.get_horizon_y(fx_pt)
        if fy_pt > hy_at_foot:
            cv2.line(
                frame,
                (int(fx_pt), int(round(hy_at_foot))),
                (int(fx_pt), int(fy_pt)),
                (0, 255, 255),
                1,
                cv2.LINE_AA,
            )

    # 3. Bảng thông số góc trên bên trái
    panel_h = 148
    panel_w = 520
    overlay = frame.copy()
    cv2.rectangle(overlay, (10, 10), (10 + panel_w, 10 + panel_h), (20, 20, 20), -1)
    cv2.addWeighted(overlay, 0.75, frame, 0.25, 0, frame)

    if selected_track_id is not None and detection is None:
        dist_str = f"DANG CHO MUC TIEU #{selected_track_id}..."
        color_text = (0, 215, 255)
    elif safety_zone == "RED":
        if filtered_distance is not None:
            dist_str = f"DO - DUNG YEN! (~{filtered_distance / 100.0:.2f}m)"
        else:
            dist_str = "DO - DUNG YEN!"
        color_text = (0, 0, 255)
    elif safety_zone == "YELLOW":
        dist_m = (filtered_distance / 100.0) if filtered_distance is not None else 0.0
        dist_str = f"VANG - RAT CHAM: {dist_m:.2f} m"
        color_text = (0, 255, 255)
    elif filtered_distance is not None:
        dist_m = filtered_distance / 100.0
        dist_str = f"XANH - BAM: {dist_m:.2f} m"
        color_text = (0, 255, 0)
    else:
        dist_str = "KHOANG CACH: --"
        color_text = (0, 0, 255)

    cv2.putText(
        frame, dist_str, (20, 42), cv2.FONT_HERSHEY_SIMPLEX, 0.78, color_text, 2
    )

    if selected_track_id is not None and detection is None:
        sub_info = f"Khung hinh co {len(all_detections)} nguoi | Chuot phai / u de bo khoa"
    elif safety_zone == "RED":
        sub_info = "QUA GAN / MAT CHAN / KHONG DO DUOC -> KHOA PHANH DUNG YEN!"
    elif safety_zone == "YELLOW":
        sub_info = f"Nhan dien kho / dang tien sat -> Giam toc RAT CHAM | Nguoi: {len(all_detections)}"
    elif distance_info:
        cam_to_front_cm = float(config.get("camera", {}).get("camera_to_front_cm", 33.0))
        z_m = max(0.0, distance_info["depth_z_cm"] - cam_to_front_cm) / 100.0
        x_cm = distance_info["lateral_x_cm"]
        side = "phai" if x_cm >= 0 else "trai"
        sub_info = (
            f"Dau xe: {z_m:.2f}m | Lech: {abs(x_cm)/100.0:.2f}m ({side}) | "
            f"So nguoi: {len(all_detections)}"
        )
    elif detection:
        sub_info = "Chan o tren duong chan troi! (Chinh [ / ])"
    else:
        sub_info = "Khong phat hien nguoi"

    cv2.putText(
        frame, sub_info, (20, 74), cv2.FONT_HERSHEY_SIMPLEX, 0.5, (220, 220, 220), 1
    )

    if selected_track_id is not None:
        target_info = f"Che do: KHOA MUC TIEU #{selected_track_id} ({len(all_detections)} nguoi)"
        target_color = (0, 255, 160)
    else:
        target_info = f"Che do: TU DONG ({len(all_detections)} nguoi) - Click nguoi de khoa"
        target_color = (220, 220, 140)
    cv2.putText(
        frame, target_info, (20, 98), cv2.FONT_HERSHEY_SIMPLEX, 0.48, target_color, 1
    )

    cam_to_front_cm = float(config.get("camera", {}).get("camera_to_front_cm", 33.0))
    angle_info = (
        f"Cao: {distance_meter.h_cam:.0f}cm | Tru dau xe: {cam_to_front_cm:.0f}cm | "
        f"Pitch: {distance_meter.pitch_deg:+.1f} | Roll: {distance_meter.roll_deg:+.1f}"
    )
    cv2.putText(
        frame, angle_info, (20, 120), cv2.FONT_HERSHEY_SIMPLEX, 0.45, (180, 200, 210), 1
    )
    cv2.putText(
        frame,
        "Click trai: chon nguoi | Click phai/u: bo khoa | n/1-9: doi nguoi",
        (20, 142),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.43,
        (165, 220, 185),
        1,
    )

    if time.monotonic() < save_notice_until:
        cv2.putText(
            frame,
            "DA LUU CAU HINH!",
            (w - 230, 62),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.65,
            (0, 255, 140),
            2,
        )

    if click_feedback and time.monotonic() < click_feedback.get("until", 0.0):
        cx_f, cy_f = click_feedback.get("pos", (-1, -1))
        fb_color = click_feedback.get("color", (0, 255, 160))
        fb_msg = click_feedback.get("msg", "")
        if cx_f >= 0 and cy_f >= 0:
            cv2.circle(frame, (int(cx_f), int(cy_f)), 18, fb_color, 2, cv2.LINE_AA)
            cv2.circle(frame, (int(cx_f), int(cy_f)), 5, fb_color, -1, cv2.LINE_AA)
        if fb_msg:
            (fw, fh), _ = cv2.getTextSize(fb_msg, cv2.FONT_HERSHEY_SIMPLEX, 0.65, 2)
            bx = max(10, (w - fw) // 2 - 12)
            cv2.rectangle(frame, (bx, 12), (bx + fw + 24, 18 + fh + 14), (20, 20, 20), -1)
            cv2.rectangle(frame, (bx, 12), (bx + fw + 24, 18 + fh + 14), fb_color, 2)
            cv2.putText(frame, fb_msg, (bx + 12, 16 + fh + 4), cv2.FONT_HERSHEY_SIMPLEX, 0.65, fb_color, 2, cv2.LINE_AA)

    cv2.putText(
        frame, f"FPS: {fps:.0f}", (w - 110, 30), cv2.FONT_HERSHEY_SIMPLEX, 0.6, (255, 255, 255), 1
    )

    return frame


def main():
    """Vòng lặp chính của chương trình."""
    args = parse_args()
    script_dir = os.path.dirname(os.path.abspath(__file__))
    os.chdir(script_dir)

    config = load_config()
    cam_cfg = config["camera"]
    det_cfg = config["detection"]
    dist_cfg = config["distance"]

    print("=" * 60)
    print("  ĐO KHOẢNG CÁCH - PHƯƠNG PHÁP GROUND PLANE 3D")
    print("=" * 60)
    print()

    device_id, stream_url = select_camera_source(
        cam_cfg,
        cli_url=args.url,
        cli_device=args.device,
    )
    flip = resolve_flip_setting(cam_cfg, args)

    camera = CameraStream(
        calibration_file=cam_cfg["calibration_file"],
        device_id=device_id if device_id is not None else 0,
        width=cam_cfg["width"],
        height=cam_cfg["height"],
        stream_url=stream_url,
        flip=flip,
    )

    if not camera.open():
        # Nếu mở stream theo IP cũ thất bại -> tự động dò lại IP mới của Pi 4 trên Wi-Fi
        if stream_url:
            found_url = discover_pi_stream_url(stream_url)
            if found_url and found_url != stream_url:
                stream_url = found_url
                camera = CameraStream(
                    calibration_file=cam_cfg["calibration_file"],
                    device_id=0,
                    width=cam_cfg["width"],
                    height=cam_cfg["height"],
                    stream_url=stream_url,
                    flip=flip,
                )
                if not camera.open():
                    print("[LỖI] Không thể mở webcam. Thoát.")
                    sys.exit(1)
            else:
                print("[LỖI] Không thể mở webcam. Thoát.")
                sys.exit(1)
        else:
            print("[LỖI] Không thể mở webcam. Thoát.")
            sys.exit(1)

    fy, cy_orig, fx, cx = camera.get_intrinsics()
    init_pitch = float(cam_cfg.get("pitch_deg", 0.0))
    init_roll = float(cam_cfg.get("roll_deg", 0.0))
    init_height = float(cam_cfg.get("height_cm", 30.0))
    camera_to_front_cm = float(cam_cfg.get("camera_to_front_cm", 33.0))  # 330mm từ tâm camera tới mép đầu xe
    print(
        f"[INFO] Thông số sau undistort+flip: fx={fx:.1f}, fy={fy:.1f}, cx={cx:.1f}, cy={cy_orig:.1f} | "
        f"Trừ đầu xe={camera_to_front_cm:.0f}cm"
    )

    detector = PersonDetector(
        model_path=det_cfg["model"],
        confidence_threshold=det_cfg["confidence_threshold"],
    )

    distance_meter = GroundPlaneDistanceMeter(
        fy=fy,
        cy=cy_orig,
        h_cam=init_height,
        min_reliable_cm=dist_cfg["min_reliable_cm"],
        max_reliable_cm=dist_cfg["max_reliable_cm"],
        fx=fx,
        cx=cx,
        pitch_deg=init_pitch,
        roll_deg=init_roll,
    )

    if os.path.exists(CALIB_RESULT_FILE):
        with open(CALIB_RESULT_FILE, "r", encoding="utf-8") as f:
            calib_data = json.load(f)
        if "pitch_deg" in calib_data:
            distance_meter.set_calibration(
                h_cam_eff=calib_data.get("h_cam_eff", init_height),
                pitch_deg=calib_data["pitch_deg"],
                roll_deg=calib_data.get("roll_deg", init_roll),
            )
            init_pitch = distance_meter.pitch_deg
            init_roll = distance_meter.roll_deg
        elif "fy_h_eff" in calib_data and "cy_eff" in calib_data:
            distance_meter.set_calibration(
                fy_h_eff=calib_data["fy_h_eff"],
                cy_eff=calib_data["cy_eff"],
            )
        print(f"[INFO] Đã nạp hiệu chỉnh từ {CALIB_RESULT_FILE}")

    dist_filter = DistanceFilter(
        window_size=dist_cfg.get("filter_window_size", 7)
    )

    print()
    print("[INFO] Hệ thống đã sẵn sàng!")
    print("[HƯỚNG DẪN CHỌN NGƯỜI & PHÍM TẮT]:")
    print("  Click chuột TRÁI vào người : Khóa bám đúng người đó (bỏ qua người khác)")
    print("  Click chuột PHẢI / u / 0   : Bỏ khóa (về chế độ tự chọn người)")
    print("  n / TAB                    : Chuyển nhanh sang người tiếp theo")
    print("  1 .. 9                     : Chọn nhanh người theo số thứ tự [1]..[9]")
    print("  q / ESC : Thoát chương trình")
    print("  [ / ]   : Tinh chỉnh góc ngẩng pitch (±0.15°, nâng/hạ đường chân trời)")
    print("  { / }   : Chỉnh nhanh góc ngẩng pitch (±1.0°)")
    print("  , / .   : Chỉnh góc nghiêng ngang roll (±0.2°)")
    print("  < / >   : Chỉnh nhanh góc nghiêng ngang roll (±1.0°)")
    print("  w       : Lưu pitch/roll hiện tại vào ground_plane_config.json")
    print("  c       : Reset góc đặt về giá trị ban đầu")
    print("  r       : Reset bộ lọc khoảng cách")
    print("  s       : Chụp ảnh màn hình")
    print()

    frame_count = 0
    fps_start_time = time.time()
    current_fps = 0.0
    screenshot_count = 0
    save_notice_until = 0.0
    ema_u = None
    last_u_time = 0.0

    # Trạng thái chọn mục tiêu khi có nhiều người trong khung hình
    # Lưu ý: BẮT BUỘC dùng tên cửa sổ thuần ASCII vì ultralytics patch cv2.imshow()
    # đổi ký tự có dấu thành \uXXXX, làm cv2.setMouseCallback() gắn nhầm sang cửa sổ khác!
    raw_window_name = str(config["display"].get("window_name", "Robot Follow - Ground Plane"))
    window_name = raw_window_name.encode("ascii", "ignore").decode("ascii").strip()
    if not window_name:
        window_name = "Robot Follow - Ground Plane"

    selection_state = {
        "selected_track_id": None,  # None = AUTO, int = LOCKED vào đúng track_id
        "auto_track_id": None,      # Ghi nhớ người đang bám ở chế độ AUTO tránh nhảy lung tung
        "last_detections": [],
        "reset_filter": False,
        "click_feedback": None,
    }

    def on_mouse(event, x, y, flags, param):
        if event == cv2.EVENT_LBUTTONDOWN:
            hits = []
            for det in selection_state["last_detections"]:
                x1, y1, x2, y2 = det["bbox"]
                # Mở rộng nhẹ vùng click (+24px 2 bên, +45px phía trên để bấm trúng cả nhãn [1] #ID)
                if (x1 - 24) <= x <= (x2 + 24) and (y1 - 45) <= y <= (y2 + 20):
                    area = max(1.0, (x2 - x1) * (y2 - y1))
                    cx = 0.5 * (x1 + x2)
                    cy = 0.5 * (y1 + y2)
                    dist_center = math.hypot(x - cx, y - cy)
                    inside_exact = (x1 <= x <= x2 and y1 <= y <= y2)
                    hits.append((0 if inside_exact else 1, area, dist_center, det["track_id"]))
            if hits:
                # Ưu tiên click nằm trọn trong khung; nếu 2 khung chồng nhau thì chọn khung nhỏ hơn
                hits.sort(key=lambda item: (item[0], item[1], item[2]))
                chosen_tid = hits[0][3]
                selection_state["selected_track_id"] = chosen_tid
                selection_state["reset_filter"] = True
                selection_state["click_feedback"] = {
                    "pos": (x, y),
                    "color": (0, 255, 160),
                    "msg": f"DA KHOA NGUOI #{chosen_tid}",
                    "until": time.monotonic() + 1.2,
                }
                print(f"[CHỌN MỤC TIÊU] Đã KHÓA bám người #{chosen_tid} (Click chuột phải hoặc bấm 'u' để bỏ khóa)")
            else:
                selection_state["click_feedback"] = {
                    "pos": (x, y),
                    "color": (0, 200, 255),
                    "msg": "Hay click trung khung nguoi!",
                    "until": time.monotonic() + 0.8,
                }
        elif event == cv2.EVENT_RBUTTONDOWN:
            if selection_state["selected_track_id"] is not None:
                print(f"[CHỌN MỤC TIÊU] Đã BỎ KHÓA #{selection_state['selected_track_id']} -> Về chế độ TỰ ĐỘNG")
            selection_state["selected_track_id"] = None
            selection_state["reset_filter"] = True
            selection_state["click_feedback"] = {
                "pos": (x, y),
                "color": (0, 215, 255),
                "msg": "BO KHOA -> TU DONG",
                "until": time.monotonic() + 1.0,
            }

    cv2.namedWindow(window_name, cv2.WINDOW_NORMAL)
    cv2.setMouseCallback(window_name, on_mouse)

    sender = ResultSender(urlsplit(stream_url).hostname, config.get("result_port", 8001)) if stream_url else None
    try:
        while True:
            ret, frame_undist, _ = camera.read_undistorted()
            if not ret:
                dist_filter.reset()
                time.sleep(0.05)
                continue

            all_detections = detector.detect_all(
                frame_undist,
                locked_track_id=selection_state["selected_track_id"],
            )
            selection_state["last_detections"] = all_detections

            if selection_state["reset_filter"]:
                dist_filter.reset()
                ema_u = None
                selection_state["reset_filter"] = False

            selected_tid = selection_state["selected_track_id"]
            detection = None
            if selected_tid is not None:
                # Chế độ KHÓA: chỉ lấy đúng người có track_id đã chọn (nếu khuất thì xe dừng chờ, không bám nhầm người khác)
                for det in all_detections:
                    if det.get("track_id") == selected_tid:
                        detection = det
                        break
            else:
                # Chế độ TỰ ĐỘNG: ưu tiên giữ người đang bám nếu vẫn còn trong khung; nếu mất mới chọn người gần/rõ nhất
                auto_tid = selection_state["auto_track_id"]
                if auto_tid is not None:
                    for det in all_detections:
                        if det.get("track_id") == auto_tid:
                            detection = det
                            break
                if detection is None and all_detections:
                    detection = max(
                        all_detections,
                        key=lambda d: (d["bbox"][3] - d["bbox"][1]) * d["confidence"],
                    )
                    selection_state["auto_track_id"] = detection.get("track_id")
                elif not all_detections:
                    selection_state["auto_track_id"] = None

            distance_info = None
            raw_dist_cm = None
            foot_x = None
            foot_y = None
            h_f, w_f = frame_undist.shape[:2]

            safety_zone = "RED"
            speed_scale = 0.0
            hard_stop = True

            if detection is not None:
                x1, y1, x2, y2 = detection["bbox"]
                box_cx = 0.5 * (x1 + x2)
                box_w = max(20.0, x2 - x1)
                box_h = max(20.0, y2 - y1)
                raw_fx, raw_fy = detection["foot_point"]
                # Ưu tiên tâm ngang thân người (85%) + lọc EMA để tránh bước chân làm xe lắc 2 bên
                raw_u = 0.85 * box_cx + 0.15 * raw_fx
                now_u = time.monotonic()
                if ema_u is None or (now_u - last_u_time) > 0.5:
                    ema_u = raw_u
                else:
                    ema_u = 0.45 * raw_u + 0.55 * ema_u
                last_u_time = now_u
                foot_x = ema_u

                feet_clipped = bool(detection.get("feet_clipped", False))
                width_ratio = box_w / max(1.0, float(w_f))
                # Ước lượng khoảng cách cận từ bề rộng thân người (~42cm) chống lỗi ảo 1.0m khi đứng sát 2cm..80cm
                d_width_cm = (float(distance_meter.fx) * 42.0) / box_w

                if feet_clipped:
                    # Mép dưới khung hình cắt mặt sàn ở ~95cm từ cam (~62cm từ đầu xe) -> người ĐÃ RẤT GẦN!
                    # Trừ luôn 33cm (330mm) khoảng cách từ camera tới đầu xe và KHÓA ĐỎ DỪNG YÊN 100%!
                    raw_cam_cm = max(5.0, min(80.0, d_width_cm))
                    raw_dist_cm = max(0.0, raw_cam_cm - camera_to_front_cm)
                else:
                    foot_y = raw_fy
                    distance_info = distance_meter.compute(foot_y, foot_x)
                    if distance_info is not None:
                        raw_cam_cm = distance_info["distance_cm"]
                        # Chống lỗi giả khoảng cách lớn khi người đứng quá sát làm mất phần chân thật
                        if width_ratio >= 0.42:
                            raw_cam_cm = min(raw_cam_cm, d_width_cm)
                        # Trừ 330mm (33cm) từ camera tới đầu xe -> khoảng cách thực từ MŨI XE tới người
                        raw_dist_cm = max(0.0, raw_cam_cm - camera_to_front_cm)
                    else:
                        # Không chiếu được xuống mặt sàn (chân trên chân trời / khó nhận diện) -> dừng an toàn
                        raw_dist_cm = None

            if raw_dist_cm is None:
                dist_filter.reset()
                filtered_distance = None
            else:
                filtered_distance = dist_filter.update(raw_dist_cm)

            # Phân vùng tốc độ an toàn 3 màu theo khoảng cách THỰC TỪ ĐẦU XE TỚI NGƯỜI (đã trừ 33cm + cộng thêm vùng an toàn né người):
            # - ĐỎ    (<= 95cm từ đầu xe, tức <= 1.28m từ camera) : KHÓA PHANH DỪNG YÊN 100%
            # - VÀNG  (95cm..145cm từ đầu xe, tức 1.28m..1.78m từ camera) : BÒ RẤT CHẬM (<= 0.08 m/s)
            # - XANH  (>= 145cm từ đầu xe, tức >= 1.78m từ camera) : BÁM BÌNH THƯỜNG
            if detection is None or filtered_distance is None:
                safety_zone = "RED"
                speed_scale = 0.0
                hard_stop = True
            else:
                feet_clipped = bool(detection.get("feet_clipped", False))
                box_w_cur = max(20.0, detection["bbox"][2] - detection["bbox"][0])
                width_ratio_cur = box_w_cur / max(1.0, float(w_f))
                is_reliable = bool(distance_info and distance_info.get("reliable", True))
                conf_cur = float(detection.get("confidence", 0.0))

                if feet_clipped or filtered_distance <= 95.0 or width_ratio_cur >= 0.42:
                    # ĐỎ: Cách đầu xe <= 95cm (<= 1.28m từ camera) hoặc chân bị cắt mép dưới -> ĐỨNG YÊN 100%!
                    safety_zone = "RED"
                    speed_scale = 0.0
                    hard_stop = True
                elif (not is_reliable) or (filtered_distance < 145.0) or (conf_cur < 0.65) or (width_ratio_cur >= 0.30):
                    # VÀNG: Cách đầu xe < 145cm (< 1.78m từ camera) hoặc nhận diện khó -> GIẢM TỐC RẤT CHẬM
                    safety_zone = "YELLOW"
                    speed_scale = 0.25
                    hard_stop = False
                else:
                    # XANH LÁ: Nhận diện rõ & cách đầu xe >= 145cm -> BÁM BÌNH THƯỜNG
                    safety_zone = "GREEN"
                    speed_scale = 1.0
                    hard_stop = False

            active_tid = detection.get("track_id", -1) if detection is not None else -1
            if sender:
                reliable_send = (not hard_stop) and (filtered_distance is not None and filtered_distance > 10.0)
                u_val = float(foot_x) if (foot_x is not None and detection is not None) else None
                phi_val = None
                if u_val is not None:
                    # phi_rad = atan2((W/2) - u, fx) -> Dương (+) khi người lệch TRÁI, Âm (-) khi người lệch PHẢI
                    phi_val = math.atan2((w_f / 2.0) - u_val, float(distance_meter.fx))
                sender.send(
                    filtered_distance,
                    reliable_send,
                    u=u_val,
                    phi_rad=phi_val,
                    frame_w=w_f,
                    frame_h=h_f,
                    track_id=active_tid,
                    zone=safety_zone,
                    speed_scale=speed_scale,
                    hard_stop=hard_stop,
                )

            frame_display = frame_undist.copy()
            _, w_frame = frame_display.shape[:2]

            if config["display"].get("show_horizon_line", True):
                pt_left, pt_right = distance_meter.get_horizon_line(w_frame)
                cv2.line(frame_display, pt_left, pt_right, (0, 255, 255), 1, cv2.LINE_AA)
                cv2.putText(
                    frame_display,
                    f"Chan troi (cy={distance_meter.cy:.0f}, pitch={distance_meter.pitch_deg:+.1f} deg)",
                    (max(10, w_frame - 320), max(20, pt_right[1] - 6)),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.45,
                    (0, 255, 255),
                    1,
                )

            draw_overlay(
                frame_display,
                detection,
                distance_info,
                filtered_distance,
                current_fps,
                config,
                distance_meter,
                save_notice_until=save_notice_until,
                all_detections=all_detections,
                selected_track_id=selected_tid,
                safety_zone=safety_zone,
                click_feedback=selection_state["click_feedback"],
            )

            cv2.imshow(window_name, frame_display)

            frame_count += 1
            elapsed = time.time() - fps_start_time
            if elapsed >= 1.0:
                current_fps = frame_count / elapsed
                frame_count = 0
                fps_start_time = time.time()
                if sender and filtered_distance is not None:
                    d_m_dbg = filtered_distance / 100.0
                    p_dbg = phi_val if phi_val is not None else 0.0
                    u_dbg = u_val if u_val is not None else -1.0
                    mode_dbg = f"LOCK#{selected_tid}" if selected_tid is not None else f"AUTO#{active_tid}"
                    print(f"[UDP -> {sender.target[0]}:{sender.target[1]}] {mode_dbg} [{safety_zone}] | FPS={current_fps:.1f} | d={d_m_dbg:.2f}m | u={u_dbg:.0f} | phi={p_dbg:+.3f}rad")

            key = cv2.waitKey(1) & 0xFF
            if key == ord("q") or key == 27:
                print("\n[INFO] Thoát chương trình.")
                break
            elif key in (ord("u"), ord("0")):
                selection_state["selected_track_id"] = None
                selection_state["reset_filter"] = True
                selection_state["click_feedback"] = {
                    "pos": (-1, -1),
                    "color": (0, 215, 255),
                    "msg": "BO KHOA -> TU DONG",
                    "until": time.monotonic() + 1.0,
                }
                print("[CHỌN MỤC TIÊU] Đã BỎ KHÓA -> Về chế độ TỰ ĐỘNG")
            elif key in (ord("n"), 9):  # 'n' hoặc TAB
                if all_detections:
                    tids = [d["track_id"] for d in all_detections]
                    cur_tid = selection_state["selected_track_id"]
                    if cur_tid in tids:
                        next_tid = tids[(tids.index(cur_tid) + 1) % len(tids)]
                    else:
                        next_tid = tids[0]
                    selection_state["selected_track_id"] = next_tid
                    selection_state["reset_filter"] = True
                    selection_state["click_feedback"] = {
                        "pos": (-1, -1),
                        "color": (0, 255, 160),
                        "msg": f"DA KHOA NGUOI #{next_tid}",
                        "until": time.monotonic() + 1.2,
                    }
                    print(f"[CHỌN MỤC TIÊU] Chuyển sang khóa người #{next_tid}")
            elif ord("1") <= key <= ord("9"):
                slot = key - ord("1")
                if all_detections and slot < len(all_detections):
                    chosen_tid = all_detections[slot]["track_id"]
                    selection_state["selected_track_id"] = chosen_tid
                    selection_state["reset_filter"] = True
                    selection_state["click_feedback"] = {
                        "pos": (-1, -1),
                        "color": (0, 255, 160),
                        "msg": f"DA KHOA [{slot + 1}] #{chosen_tid}",
                        "until": time.monotonic() + 1.2,
                    }
                    print(f"[CHỌN MỤC TIÊU] Đã KHÓA bám người [{slot + 1}] #{chosen_tid}")
            elif key == ord("s"):
                screenshot_count += 1
                filename = f"screenshot_{screenshot_count:03d}.png"
                cv2.imwrite(filename, frame_display)
                print(f"[INFO] Đã lưu ảnh: {filename}")
            elif key == ord("r"):
                dist_filter.reset()
                print("[INFO] Đã reset bộ lọc khoảng cách")
            elif key == ord("["):
                distance_meter.adjust_angles(delta_pitch_deg=-0.15)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Giảm pitch: {distance_meter.pitch_deg:+.2f}° (cy={distance_meter.cy:.1f})")
            elif key == ord("]"):
                distance_meter.adjust_angles(delta_pitch_deg=+0.15)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Tăng pitch: {distance_meter.pitch_deg:+.2f}° (cy={distance_meter.cy:.1f})")
            elif key == ord("{"):
                distance_meter.adjust_angles(delta_pitch_deg=-1.0)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Giảm nhanh pitch: {distance_meter.pitch_deg:+.2f}° (cy={distance_meter.cy:.1f})")
            elif key == ord("}"):
                distance_meter.adjust_angles(delta_pitch_deg=+1.0)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Tăng nhanh pitch: {distance_meter.pitch_deg:+.2f}° (cy={distance_meter.cy:.1f})")
            elif key == ord(","):
                distance_meter.adjust_angles(delta_roll_deg=-0.2)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Roll: {distance_meter.roll_deg:+.2f}°")
            elif key == ord("."):
                distance_meter.adjust_angles(delta_roll_deg=+0.2)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Roll: {distance_meter.roll_deg:+.2f}°")
            elif key == ord("<"):
                distance_meter.adjust_angles(delta_roll_deg=-1.0)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Giảm nhanh Roll: {distance_meter.roll_deg:+.2f}°")
            elif key == ord(">"):
                distance_meter.adjust_angles(delta_roll_deg=+1.0)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Tăng nhanh Roll: {distance_meter.roll_deg:+.2f}°")
            elif key == ord("c"):
                distance_meter.set_angles(init_pitch, init_roll)
                dist_filter.reset()
                print(f"[ĐIỀU CHỈNH] Đã reset: pitch={init_pitch:+.2f}°, roll={init_roll:+.2f}°")
            elif key == ord("w"):
                save_angles_to_config(distance_meter.pitch_deg, distance_meter.roll_deg)
                save_notice_until = time.monotonic() + 2.0
                print(
                    f"[LƯU] Đã lưu pitch={distance_meter.pitch_deg:+.2f}°, "
                    f"roll={distance_meter.roll_deg:+.2f}° vào {CONFIG_FILE}"
                )

    except KeyboardInterrupt:
        print("\n[INFO] Dừng bởi người dùng (Ctrl+C)")

    finally:
        if sender:
            sender.close()
        camera.release()
        cv2.destroyAllWindows()
        print("[INFO] Đã dọn dẹp tài nguyên. Tạm biệt!")


if __name__ == "__main__":
    main()
