#!/usr/bin/env python3
"""
Script hiệu chỉnh Ground Plane 3D (thuần NumPy, không cần scipy).

Quy trình:
1. Đặt điểm/vật tham chiếu ở các khoảng cách đã biết trên mặt sàn
   (nên lấy cả điểm ở chính giữa và lệch trái/phải để hiệu chỉnh góc roll nếu có)
2. Click vào vị trí điểm chạm sàn trên ảnh
3. Nhập khoảng cách thực tế tính từ vị trí thẳng đứng dưới camera tới điểm đó (cm)
4. Lặp lại ít nhất 3-6 lần ở các khoảng cách và góc khác nhau
5. Nhấn 'q' để fit thông số (pitch_deg, roll_deg, h_cam_eff) và lưu kết quả

Sử dụng:
    python ground_calibration.py
"""

import argparse
import json
import os
import sys
from typing import List, Optional, Tuple

import cv2
import numpy as np

from distance_measurement import (
    compute_floor_basis,
    horizon_y_at_u,
    project_pixel_to_ground,
)
from utils.camera import (
    CameraStream,
    add_camera_cli_args,
    resolve_flip_setting,
    select_camera_source,
)


def _predict_3d_vec(
    u_arr: np.ndarray,
    v_arr: np.ndarray,
    fx: float,
    fy: float,
    cx: float,
    cy: float,
    h_cam: float,
    pitch_deg: float,
    roll_deg: float,
) -> Optional[np.ndarray]:
    """Dự đoán khoảng cách sàn 3D cho mảng điểm (u, v)."""
    n_c, _, _ = compute_floor_basis(pitch_deg, roll_deg)
    x_n = (u_arr - cx) / fx
    y_n = (v_arr - cy) / fy

    denom = n_c[0] * x_n + n_c[1] * y_n + n_c[2]
    if np.any(denom <= 1e-4):
        return None

    scale = h_cam / denom
    ray_sq = x_n * x_n + y_n * y_n + 1.0
    ground_sq = (scale * scale) * ray_sq - (h_cam * h_cam)
    if np.any(ground_sq <= 0.0):
        return None

    return np.sqrt(ground_sq)


def _eval_3d_rmse(
    u_arr: np.ndarray,
    v_arr: np.ndarray,
    d_arr: np.ndarray,
    fx: float,
    fy: float,
    cx: float,
    cy: float,
    h_cam: float,
    pitch_deg: float,
    roll_deg: float,
) -> float:
    """Tính RMSE (cm) giữa khoảng cách dự đoán 3D và khoảng cách thực tế."""
    pred = _predict_3d_vec(u_arr, v_arr, fx, fy, cx, cy, h_cam, pitch_deg, roll_deg)
    if pred is None:
        return 1e9
    return float(np.sqrt(np.mean((pred - d_arr) ** 2)))


def fit_ground_plane_3d(
    points: List[Tuple[float, float, float]],
    fx: float,
    fy: float,
    cx: float,
    cy: float,
    h_cam: float = 30.0,
    init_pitch: float = 0.0,
    init_roll: float = 0.0,
) -> dict:
    """
    Fit mô hình Ground Plane 3D bằng lưới thô + tìm kiếm tọa độ đa bước thuần NumPy.

    Args:
        points: Danh sách (u, v, distance_cm)
    """
    u_arr = np.array([p[0] for p in points], dtype=np.float64)
    v_arr = np.array([p[1] for p in points], dtype=np.float64)
    d_arr = np.array([p[2] for p in points], dtype=np.float64)

    fit_roll = len(points) >= 4 and float(np.ptp(u_arr)) >= 120.0
    fit_h = len(points) >= 5 and float(np.ptp(d_arr)) >= 50.0

    # Bước 1: Quét lưới thô (vectorized) tìm khởi tạo tốt nhất tránh cực tiểu cục bộ
    pitch_grid = np.linspace(-15.0, 25.0, 161)
    roll_grid = np.linspace(-10.0, 10.0, 41) if fit_roll else np.array([init_roll])

    x_n = (u_arr - cx) / fx
    y_n = (v_arr - cy) / fy
    ray_sq = x_n * x_n + y_n * y_n + 1.0

    best_rmse = 1e9
    best_pitch = init_pitch
    best_roll = init_roll if not fit_roll else 0.0
    best_h = float(h_cam)

    for roll in roll_grid:
        ro = np.radians(roll)
        sin_r, cos_r = np.sin(ro), np.cos(ro)
        th = np.radians(pitch_grid)
        sin_t, cos_t = np.sin(th), np.cos(th)

        # Shape (P, N)
        denom = (
            (-sin_r * cos_t)[:, None] * x_n[None, :]
            + (cos_r * cos_t)[:, None] * y_n[None, :]
            - sin_t[:, None]
        )
        valid = np.all(denom > 1e-4, axis=1)
        if not np.any(valid):
            continue

        denom_v = denom[valid]
        p_v = pitch_grid[valid]
        scale = best_h / denom_v
        ground_sq = (scale * scale) * ray_sq[None, :] - (best_h * best_h)
        valid_g = np.all(ground_sq > 0.0, axis=1)
        if not np.any(valid_g):
            continue

        pred = np.sqrt(ground_sq[valid_g])
        rmses = np.sqrt(np.mean((pred - d_arr[None, :]) ** 2, axis=1))
        idx = int(np.argmin(rmses))
        if rmses[idx] < best_rmse:
            best_rmse = float(rmses[idx])
            best_pitch = float(p_v[valid_g][idx])
            best_roll = float(roll)

    # Bước 2: Tinh chỉnh bằng Levenberg-Marquardt thuần NumPy (xử lý tốt liên kết giữa pitch và h)
    h_min = max(5.0, 0.75 * h_cam)
    h_max = 1.25 * h_cam

    # Xây dựng vector tham số cần tối ưu: [pitch, (roll), (h)]
    param_names = ["pitch"]
    theta = [best_pitch]
    bounds = [(-25.0, 35.0)]
    eps_list = [1e-4]
    if fit_roll:
        param_names.append("roll")
        theta.append(best_roll)
        bounds.append((-15.0, 15.0))
        eps_list.append(1e-4)
    if fit_h:
        param_names.append("h")
        theta.append(best_h)
        bounds.append((h_min, h_max))
        eps_list.append(1e-3)

    theta_arr = np.array(theta, dtype=np.float64)

    def unpack(vec: np.ndarray) -> Tuple[float, float, float]:
        p = float(vec[0])
        r = float(vec[param_names.index("roll")]) if "roll" in param_names else best_roll
        h_v = float(vec[param_names.index("h")]) if "h" in param_names else best_h
        return p, r, h_v

    lam = 1e-2
    for _ in range(40):
        p_cur, r_cur, h_cur = unpack(theta_arr)
        pred_cur = _predict_3d_vec(u_arr, v_arr, fx, fy, cx, cy, h_cur, p_cur, r_cur)
        if pred_cur is None:
            break
        res_cur = pred_cur - d_arr

        jac = np.zeros((len(d_arr), len(theta_arr)), dtype=np.float64)
        jac_ok = True
        for j, eps in enumerate(eps_list):
            t_plus = theta_arr.copy()
            t_minus = theta_arr.copy()
            t_plus[j] += eps
            t_minus[j] -= eps
            p_p, r_p, h_p = unpack(t_plus)
            p_m, r_m, h_m = unpack(t_minus)
            y_plus = _predict_3d_vec(u_arr, v_arr, fx, fy, cx, cy, h_p, p_p, r_p)
            y_minus = _predict_3d_vec(u_arr, v_arr, fx, fy, cx, cy, h_m, p_m, r_m)
            if y_plus is None or y_minus is None:
                jac_ok = False
                break
            jac[:, j] = (y_plus - y_minus) / (2.0 * eps)

        if not jac_ok:
            break

        jtj = jac.T @ jac
        diag = np.diag(np.maximum(np.diag(jtj), 1e-6))
        try:
            delta = np.linalg.solve(jtj + lam * diag, -(jac.T @ res_cur))
        except np.linalg.LinAlgError:
            break

        cand = theta_arr + delta
        for j, (lo, hi) in enumerate(bounds):
            cand[j] = float(np.clip(cand[j], lo, hi))

        p_new, r_new, h_new = unpack(cand)
        rmse_new = _eval_3d_rmse(u_arr, v_arr, d_arr, fx, fy, cx, cy, h_new, p_new, r_new)
        if rmse_new + 1e-10 < best_rmse:
            theta_arr = cand
            best_rmse = rmse_new
            lam = max(1e-6, lam * 0.3)
            if float(np.linalg.norm(delta)) < 1e-5:
                break
        else:
            lam *= 5.0
            if lam > 1e6:
                break

    best_pitch, best_roll, best_h = unpack(theta_arr)

    preds = []
    for u_i, v_i in zip(u_arr, v_arr):
        res = project_pixel_to_ground(
            float(u_i), float(v_i), fx, fy, cx, cy, best_h, best_pitch, best_roll
        )
        preds.append(res["distance_cm"] if res else float("nan"))

    pred_arr = np.array(preds, dtype=np.float64)
    errors = np.abs(pred_arr - d_arr)

    return {
        "h_cam_eff": float(best_h),
        "pitch_deg": float(best_pitch),
        "roll_deg": float(best_roll),
        "fit_roll_used": fit_roll,
        "fit_h_used": fit_h,
        "mae_cm": float(np.mean(errors)),
        "rmse_cm": float(best_rmse),
        "predicted": pred_arr,
        "errors": errors,
    }


class GroundCalibrator:
    """Hiệu chỉnh thông số Ground Plane 3D từ dữ liệu thực tế."""

    def __init__(
        self,
        camera: CameraStream,
        h_cam: float = 30.0,
        init_pitch: float = 0.0,
        init_roll: float = 0.0,
    ):
        self.camera = camera
        self.fy, self.cy, self.fx, self.cx = camera.get_intrinsics()
        self.h_cam = float(h_cam)
        self.init_pitch = float(init_pitch)
        self.init_roll = float(init_roll)
        self.calibration_points: List[Tuple[float, float, float]] = []
        self.click_point: Optional[Tuple[int, int]] = None
        self.window_name = "Hieu chinh Ground Plane 3D"

    def mouse_callback(self, event, x, y, flags, param):
        """Xử lý click chuột."""
        if event == cv2.EVENT_LBUTTONDOWN:
            self.click_point = (x, y)

    def _draw_guide(self, frame: np.ndarray) -> np.ndarray:
        """Vẽ đường chân trời ước lượng và các điểm đã thu thập lên khung hình."""
        display = frame.copy()
        h, w = display.shape[:2]

        cv2.putText(
            display,
            "Click vao diem CHAM SAN (thu ca o giua & 2 ben de bu dung xeo)",
            (10, 30),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.62,
            (0, 255, 255),
            2,
        )
        cv2.putText(
            display,
            "Nhan 'c' de bo qua luot | 'q' de fit & luu ket qua",
            (10, 58),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.5,
            (210, 210, 210),
            1,
        )

        # Vẽ đường chân trời tham khảo theo cấu hình hiện tại
        y_left = int(round(horizon_y_at_u(0.0, self.fx, self.fy, self.cx, self.cy, self.init_pitch, self.init_roll)))
        y_right = int(round(horizon_y_at_u(float(w - 1), self.fx, self.fy, self.cx, self.cy, self.init_pitch, self.init_roll)))
        cv2.line(display, (0, y_left), (w - 1, y_right), (255, 255, 0), 1, cv2.LINE_AA)

        for i, (pu, pv, d) in enumerate(self.calibration_points):
            cv2.circle(display, (int(pu), int(pv)), 6, (0, 255, 0), -1)
            cv2.putText(
                display,
                f"#{i + 1}: {d:.0f}cm",
                (int(pu) + 8, int(pv) - 4),
                cv2.FONT_HERSHEY_SIMPLEX,
                0.45,
                (0, 255, 0),
                1,
            )

        return display

    def collect_point(self, frame) -> Optional[bool]:
        """
        Thu thập 1 điểm hiệu chỉnh (u, v, distance_cm).

        Returns:
            True nếu thu thập thành công, False nếu hủy, None nếu thoát ('q').
        """
        self.click_point = None
        cv2.imshow(self.window_name, self._draw_guide(frame))
        cv2.setMouseCallback(self.window_name, self.mouse_callback)

        latest_frame = frame
        while self.click_point is None:
            key = cv2.waitKey(50) & 0xFF
            if key == ord("c"):
                return False
            if key == ord("q"):
                return None

            ret, new_frame, _ = self.camera.read_undistorted()
            if ret and new_frame is not None:
                latest_frame = new_frame
                display = self._draw_guide(latest_frame)
                cv2.imshow(self.window_name, display)

        pixel_u, pixel_v = self.click_point
        display_confirm = self._draw_guide(latest_frame)
        cv2.circle(display_confirm, (pixel_u, pixel_v), 10, (0, 0, 255), 2)
        cv2.putText(
            display_confirm,
            f"Diem ({pixel_u}, {pixel_v}). Nhap khoang cach thuc (cm) trong terminal:",
            (10, 90),
            cv2.FONT_HERSHEY_SIMPLEX,
            0.55,
            (0, 180, 255),
            2,
        )
        cv2.imshow(self.window_name, display_confirm)
        cv2.waitKey(100)

        try:
            dist_str = input(
                f"  Nhập khoảng cách thực tế trên sàn (cm) cho điểm (u={pixel_u}, v={pixel_v}): "
            )
            distance_cm = float(dist_str)
            if distance_cm <= 0:
                raise ValueError("Khoảng cách phải > 0")
            self.calibration_points.append((float(pixel_u), float(pixel_v), distance_cm))
            print(f"  -> Đã thêm: (u={pixel_u}, v={pixel_v}), distance={distance_cm:.1f} cm")
            return True
        except (ValueError, EOFError):
            print("  -> Giá trị không hợp lệ, bỏ qua điểm này.")
            return False

    def fit_parameters(self) -> Optional[dict]:
        """Fit thông số Ground Plane 3D từ dữ liệu thu thập."""
        if len(self.calibration_points) < 3:
            print("[LỖI] Cần ít nhất 3 điểm để hiệu chỉnh.")
            return None

        result = fit_ground_plane_3d(
            points=self.calibration_points,
            fx=self.fx,
            fy=self.fy,
            cx=self.cx,
            cy=self.cy,
            h_cam=self.h_cam,
            init_pitch=self.init_pitch,
            init_roll=self.init_roll,
        )

        print("\n=== Kết quả hiệu chỉnh Ground Plane 3D ===")
        print(f"  Độ cao hiệu dụng (h_cam_eff) = {result['h_cam_eff']:.2f} cm")
        print(f"  Góc ngẩng (pitch_deg)        = {result['pitch_deg']:+.2f}°")
        print(f"  Góc nghiêng ngang (roll_deg) = {result['roll_deg']:+.2f}°")
        print(f"  Sai số trung bình (MAE)      = {result['mae_cm']:.2f} cm")
        print(f"  Sai số RMSE                  = {result['rmse_cm']:.2f} cm")
        print("\n  So sánh:")
        print(f"  {'(u, v)':>12} {'Thực tế':>10} {'Dự đoán':>10} {'Sai số':>10}")
        for idx, (u_i, v_i, d_i) in enumerate(self.calibration_points):
            pred_i = result["predicted"][idx]
            err_i = result["errors"][idx]
            uv_str = f"({u_i:.0f},{v_i:.0f})"
            print(f"  {uv_str:>12} {d_i:>10.1f} {pred_i:>10.1f} {err_i:>10.1f}")

        return result

    def run(self):
        """Chạy quy trình hiệu chỉnh."""
        print("=" * 60)
        print("  HIỆU CHỈNH GROUND PLANE 3D (CHÍNH DIỆN & ĐỨNG XÉO)")
        print("=" * 60)
        print(f"  Độ cao camera cấu hình: {self.h_cam:.1f} cm")
        print("  Hướng dẫn:")
        print("    1. Đặt vật/người ở 4-6 vị trí đã đo khoảng cách thẳng trên sàn (cm)")
        print("       (từ điểm ngay dưới webcam đến điểm chạm sàn)")
        print("    2. Nên có cả điểm ở chính giữa lẫn lệch trái/phải để hiệu chỉnh chuẩn")
        print("    3. Click đúng vào vị trí chạm sàn trên ảnh rồi nhập số cm")
        print("    4. Nhấn 'q' khi xong để tính toán và lưu thông số")
        print()

        cv2.namedWindow(self.window_name)

        while True:
            ret, frame, _ = self.camera.read_undistorted()
            if not ret:
                continue

            result = self.collect_point(frame)
            if result is None:
                break

            print(f"  Đã thu thập {len(self.calibration_points)} điểm")

        if len(self.calibration_points) >= 3:
            fit_res = self.fit_parameters()
            if fit_res is not None:
                calib_data = {
                    "version": 2,
                    "h_cam_eff": float(fit_res["h_cam_eff"]),
                    "pitch_deg": float(fit_res["pitch_deg"]),
                    "roll_deg": float(fit_res["roll_deg"]),
                    "mae_cm": float(fit_res["mae_cm"]),
                    "rmse_cm": float(fit_res["rmse_cm"]),
                    "points": [
                        [float(u), float(v), float(d)]
                        for u, v, d in self.calibration_points
                    ],
                    "original_fx": float(self.fx),
                    "original_fy": float(self.fy),
                    "original_cx": float(self.cx),
                    "original_cy": float(self.cy),
                }

                output_file = "calibration/ground_calibration_result.json"
                with open(output_file, "w", encoding="utf-8") as f:
                    json.dump(calib_data, f, indent=2, ensure_ascii=False)

                print(f"\n  Đã lưu kết quả vào: {output_file}")
                print("  Chương trình main.py sẽ tự động nạp thông số 3D này khi khởi chạy.")
        else:
            print(f"\n  Chưa đủ dữ liệu ({len(self.calibration_points)}/3 điểm).")
            print("  Hãy chạy lại và thu thập ít nhất 3 điểm.")

        cv2.destroyAllWindows()


def parse_args():
    """Đọc tham số dòng lệnh tùy chọn để chọn nhanh nguồn camera."""
    parser = argparse.ArgumentParser(
        description="Hiệu chỉnh Ground Plane 3D từ webcam cục bộ hoặc stream Raspberry Pi 4."
    )
    add_camera_cli_args(parser)
    return parser.parse_args()


def main():
    args = parse_args()
    script_dir = os.path.dirname(os.path.abspath(__file__))
    os.chdir(script_dir)

    with open("config/ground_plane_config.json", "r", encoding="utf-8") as f:
        config = json.load(f)
    cam_cfg = config["camera"]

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
        print("[LỖI] Không thể mở webcam.")
        sys.exit(1)

    try:
        calibrator = GroundCalibrator(
            camera=camera,
            h_cam=float(cam_cfg.get("height_cm", 30.0)),
            init_pitch=float(cam_cfg.get("pitch_deg", 0.0)),
            init_roll=float(cam_cfg.get("roll_deg", 0.0)),
        )
        calibrator.run()
    finally:
        camera.release()


if __name__ == "__main__":
    main()
