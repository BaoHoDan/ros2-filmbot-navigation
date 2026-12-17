#!/usr/bin/env python3
"""
Script chạy trên Laptop:
Nhận luồng video webcam từ Raspberry Pi 4 và hiển thị trực tiếp với độ trễ thấp.

Cách chạy trên Laptop:
    python laptop_stream_viewer.py --url http://<IP_CUA_PI4>:8000/video
"""

import argparse
import json
import os
import time

import cv2
import numpy as np

from utils.stream_reader import LatestMJPEGReader, normalize_stream_url


def _load_default_flip() -> int | None:
    """Đọc cấu hình flip từ ground_plane_config.json nếu có."""
    cfg_path = os.path.join(os.path.dirname(os.path.abspath(__file__)), "config", "ground_plane_config.json")
    if not os.path.exists(cfg_path):
        return None
    try:
        with open(cfg_path, "r", encoding="utf-8") as f:
            return json.load(f).get("camera", {}).get("flip", None)
    except Exception:
        return None


def create_waiting_canvas(url: str, err_msg: str) -> np.ndarray:
    """Tạo màn hình chờ khi chưa nhận được tín hiệu từ Pi 4."""
    canvas = np.zeros((480, 854, 3), dtype=np.uint8)
    canvas[:] = (28, 30, 38)
    cv2.putText(
        canvas,
        "Dang ket noi toi Raspberry Pi 4...",
        (40, 190),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.95,
        (0, 220, 255),
        2,
    )
    cv2.putText(
        canvas,
        f"URL: {url}",
        (40, 240),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.65,
        (220, 220, 220),
        1,
    )
    if err_msg:
        cv2.putText(
            canvas,
            f"Trang thai: {err_msg[:70]}",
            (40, 285),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.55,
            (120, 140, 255),
            1,
        )
    cv2.putText(
        canvas,
        "Nhan 'q' hoac ESC de thoat",
        (40, 345),
        cv2.FONT_HERSHEY_SIMPLEX,
        0.55,
        (160, 170, 180),
        1,
    )
    return canvas


def main():
    parser = argparse.ArgumentParser(
        description="Nhận và hiển thị luồng webcam từ Raspberry Pi 4 trên Laptop."
    )
    parser.add_argument(
        "--url",
        required=True,
        help="Địa chỉ stream của Pi 4 (ví dụ: 192.168.2.93 hoặc http://192.168.2.93:8000/video)",
    )
    parser.add_argument(
        "--flip",
        type=int,
        choices=[0, 1, -1],
        default=None,
        help="Lật ảnh hiển thị (-1=xoay 180°, 0=lật dọc, 1=lật ngang). Mặc định đọc từ config.",
    )
    parser.add_argument(
        "--no-flip",
        action="store_true",
        help="Tắt lật ảnh kể cả khi config đang bật flip.",
    )
    args = parser.parse_args()

    flip = None if args.no_flip else (args.flip if args.flip is not None else _load_default_flip())
    stream_url = normalize_stream_url(args.url)
    window_name = "Nhan Stream Webcam tu Raspberry Pi 4"

    print("=" * 55)
    print("  LAPTOP - NHẬN STREAM WEBCAM TỪ RASPBERRY PI 4")
    print("=" * 55)
    print(f"  Đang kết nối: {stream_url}")
    print(f"  Chế độ lật ảnh: {flip}")
    print("  Phím tắt: [s] Chụp ảnh | [q / ESC] Thoát")
    print("=" * 55)

    reader = LatestMJPEGReader(stream_url)
    reader.start()

    fps_count = 0
    fps_timer = time.monotonic()
    current_fps = 0.0
    last_frame = None
    snapshot_idx = 0

    try:
        while True:
            has_new, frame = reader.read_latest()
            if has_new and frame is not None:
                if flip is not None:
                    frame = cv2.flip(frame, flip)
                last_frame = frame
                fps_count += 1

            now = time.monotonic()
            elapsed = now - fps_timer
            if elapsed >= 1.0:
                current_fps = fps_count / elapsed
                fps_count = 0
                fps_timer = now

            connected, err_msg = reader.get_status()
            if connected and last_frame is not None:
                display = last_frame.copy()
                h, w = display.shape[:2]
                cv2.rectangle(display, (10, 10), (420, 52), (20, 20, 20), -1)
                cv2.putText(
                    display,
                    f"Pi4 Stream | {w}x{h} | FPS: {current_fps:.1f}",
                    (20, 38),
                    cv2.FONT_HERSHEY_SIMPLEX,
                    0.7,
                    (0, 255, 120),
                    2,
                )
            else:
                display = create_waiting_canvas(stream_url, err_msg)

            cv2.imshow(window_name, display)
            key = cv2.waitKey(10) & 0xFF
            if key == ord("q") or key == 27:
                print("[INFO] Thoát chương trình.")
                break
            elif key == ord("s") and last_frame is not None:
                snapshot_idx += 1
                filename = f"pi4_snapshot_{snapshot_idx:03d}.png"
                cv2.imwrite(filename, last_frame)
                print(f"[INFO] Đã lưu ảnh: {filename}")

    except KeyboardInterrupt:
        print("\n[INFO] Dừng bởi người dùng.")
    finally:
        reader.stop()
        cv2.destroyAllWindows()


if __name__ == "__main__":
    main()
