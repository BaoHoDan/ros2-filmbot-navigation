"""
Ground Plane Distance Measurement module.
Tính khoảng cách thực tế trên mặt sàn (cm) từ tọa độ pixel (u_foot, v_foot)
bằng phép giao tia 3D (ray-plane intersection) với mặt phẳng sàn.

Hỗ trợ đầy đủ:
- Góc ngẩng / chúc camera (pitch_deg): dương (+) khi camera hướng lên trên mặt sàn
- Góc nghiêng ngang camera (roll_deg): bù lệch trái/phải của giá đỡ
- Khoảng cách ngang/xiên (u_foot lệch tâm): tính đúng khoảng cách sàn
  D_ground = sqrt(X_w^2 + Z_w^2) thay vì chỉ tính chiều sâu Z_w.
"""

import math
from typing import Optional, Tuple


def compute_floor_basis(pitch_deg: float, roll_deg: float):
    """
    Tính các vector đơn vị của mặt sàn trong hệ tọa độ camera (X phải, Y xuống, Z tiến).

    Returns:
        (n_c, f_c, r_c):
            - n_c: Pháp tuyến mặt sàn hướng xuống dưới
            - f_c: Hướng tiến song song mặt sàn (hình chiếu trục quang học lên sàn)
            - r_c: Hướng sang phải song song mặt sàn
    """
    th = math.radians(pitch_deg)
    ro = math.radians(roll_deg)

    sin_t, cos_t = math.sin(th), math.cos(th)
    sin_r, cos_r = math.sin(ro), math.cos(ro)

    n_c = (-sin_r * cos_t, cos_r * cos_t, -sin_t)
    f_c = (-sin_r * sin_t, cos_r * sin_t, cos_t)
    r_c = (cos_r, sin_r, 0.0)
    return n_c, f_c, r_c


def horizon_y_at_u(
    u: float,
    fx: float,
    fy: float,
    cx: float,
    cy: float,
    pitch_deg: float,
    roll_deg: float = 0.0,
) -> float:
    """Tính tọa độ Y của đường chân trời tại cột pixel u."""
    n_c, _, _ = compute_floor_basis(pitch_deg, roll_deg)
    x_n = (u - cx) / fx
    if abs(n_c[1]) < 1e-6:
        return cy
    y_n = -(n_c[0] * x_n + n_c[2]) / n_c[1]
    return cy + fy * y_n


def project_pixel_to_ground(
    u: float,
    v: float,
    fx: float,
    fy: float,
    cx: float,
    cy: float,
    h_cam: float,
    pitch_deg: float,
    roll_deg: float = 0.0,
) -> Optional[dict]:
    """
    Chiếu điểm pixel (u, v) xuống mặt phẳng sàn có độ cao camera h_cam.

    Returns:
        dict hoặc None nếu tia nhìn song song hoặc hướng lên trên đường chân trời.
    """
    n_c, f_c, r_c = compute_floor_basis(pitch_deg, roll_deg)

    x_n = (u - cx) / fx
    y_n = (v - cy) / fy

    # Thành phần dọc pháp tuyến sàn: > 0 nghĩa là tia hướng xuống mặt sàn
    denom = n_c[0] * x_n + n_c[1] * y_n + n_c[2]
    if denom <= 1e-4:
        return None

    scale = h_cam / denom
    px = scale * x_n
    py = scale * y_n
    pz = scale

    # Tọa độ trên mặt sàn: X_w (trái/phải), Z_w (tiến thẳng)
    x_w = px * r_c[0] + py * r_c[1] + pz * r_c[2]
    z_w = px * f_c[0] + py * f_c[1] + pz * f_c[2]
    if z_w <= 0.0:
        return None

    distance_cm = math.hypot(x_w, z_w)
    v_horizon = horizon_y_at_u(u, fx, fy, cx, cy, pitch_deg, roll_deg)

    return {
        "distance_cm": distance_cm,
        "distance_m": distance_cm / 100.0,
        "depth_z_cm": z_w,
        "lateral_x_cm": x_w,
        "v_foot": float(v),
        "u_foot": float(u),
        "horizon_y": float(v_horizon),
        "delta_v": float(v - v_horizon),
    }


class GroundPlaneDistanceMeter:
    """Đo khoảng cách mặt sàn 3D từ vị trí tiếp xúc chân."""

    def __init__(
        self,
        fy: float,
        cy: float,
        h_cam: float = 30.0,
        min_reliable_cm: float = 120.0,
        max_reliable_cm: float = 400.0,
        fx: Optional[float] = None,
        cx: Optional[float] = None,
        pitch_deg: float = 0.0,
        roll_deg: float = 0.0,
    ):
        """
        Args:
            fy: Focal length trục Y (pixel) sau undistort
            cy: Principal point Y (pixel) sau undistort + flip
            h_cam: Chiều cao camera so với mặt sàn (cm)
            min_reliable_cm: Khoảng cách tối thiểu dải tối ưu (cm)
            max_reliable_cm: Khoảng cách tối đa dải tối ưu (cm)
            fx: Focal length trục X (mặc định bằng fy)
            cx: Principal point X (mặc định 0.0 nếu không truyền)
            pitch_deg: Góc ngẩng của camera (độ, >0 là hướng lên trên)
            roll_deg: Góc nghiêng ngang của camera (độ)
        """
        self.fy = float(fy)
        self.cy_orig = float(cy)
        self.fx = float(fx) if fx is not None else float(fy)
        self.cx = float(cx) if cx is not None else 0.0
        self.h_cam = float(h_cam)
        self.min_reliable = float(min_reliable_cm)
        self.max_reliable = float(max_reliable_cm)
        self.pitch_deg = float(pitch_deg)
        self.roll_deg = float(roll_deg)

        # Chỉ dùng nếu nạp file hiệu chuẩn cũ dạng 1D (fy_h_eff, cy_eff)
        self._legacy_mode = False
        self._legacy_fy_h = self.fy * self.h_cam
        self._legacy_cy = self.cy_orig

        print("[DISTANCE] Khởi tạo Ground Plane 3D Distance Meter:")
        print(
            f"  fx={self.fx:.1f}, fy={self.fy:.1f}, cx={self.cx:.1f}, "
            f"cy={self.cy_orig:.1f}, h_cam={self.h_cam:.1f} cm"
        )
        print(
            f"  Góc đặt: pitch={self.pitch_deg:+.2f}°, roll={self.roll_deg:+.2f}° | "
            f"Dải tối ưu: {self.min_reliable:.0f} - {self.max_reliable:.0f} cm"
        )

    @property
    def cy(self) -> float:
        """Tọa độ Y đường chân trời tại tâm ngang (cx)."""
        if self._legacy_mode:
            return self._legacy_cy
        return horizon_y_at_u(
            self.cx, self.fx, self.fy, self.cx, self.cy_orig,
            self.pitch_deg, self.roll_deg
        )

    def compute(self, v_foot: float, u_foot: Optional[float] = None) -> Optional[dict]:
        """
        Tính khoảng cách thực tế trên mặt sàn từ điểm tiếp xúc sàn (u_foot, v_foot).

        Args:
            v_foot: Tọa độ pixel Y của điểm chạm sàn
            u_foot: Tọa độ pixel X của điểm chạm sàn (nếu None sẽ lấy tại cx)
        """
        u = self.cx if u_foot is None else float(u_foot)
        v = float(v_foot)

        if self._legacy_mode:
            delta_v = v - self._legacy_cy
            if delta_v <= 0.5:
                return None
            z_w = self._legacy_fy_h / delta_v
            x_n = (u - self.cx) / self.fx if self.fx > 0 else 0.0
            x_w = z_w * x_n
            distance_cm = math.hypot(x_w, z_w)
            res = {
                "distance_cm": distance_cm,
                "distance_m": distance_cm / 100.0,
                "depth_z_cm": z_w,
                "lateral_x_cm": x_w,
                "v_foot": v,
                "u_foot": u,
                "horizon_y": float(self._legacy_cy),
                "delta_v": float(delta_v),
            }
        else:
            res = project_pixel_to_ground(
                u=u,
                v=v,
                fx=self.fx,
                fy=self.fy,
                cx=self.cx,
                cy=self.cy_orig,
                h_cam=self.h_cam,
                pitch_deg=self.pitch_deg,
                roll_deg=self.roll_deg,
            )
            if res is None:
                return None

        res["reliable"] = self.min_reliable <= res["distance_cm"] <= self.max_reliable
        return res

    def get_horizon_y(self, u: Optional[float] = None) -> float:
        """Lấy tọa độ Y đường chân trời tại cột u (mặc định tại cx)."""
        if self._legacy_mode:
            return self._legacy_cy
        target_u = self.cx if u is None else float(u)
        return horizon_y_at_u(
            target_u, self.fx, self.fy, self.cx, self.cy_orig,
            self.pitch_deg, self.roll_deg
        )

    def get_horizon_line(self, width: int) -> Tuple[Tuple[int, int], Tuple[int, int]]:
        """Trả về 2 đầu mút đường chân trời để vẽ trên ảnh rộng `width`."""
        y_left = int(round(self.get_horizon_y(0.0)))
        y_right = int(round(self.get_horizon_y(float(max(1, width - 1)))))
        return (0, y_left), (max(1, width - 1), y_right)

    def set_angles(self, pitch_deg: float, roll_deg: Optional[float] = None):
        """Đặt lại góc ngẩng (pitch) và góc nghiêng ngang (roll) của camera."""
        self._legacy_mode = False
        self.pitch_deg = float(max(-30.0, min(45.0, pitch_deg)))
        if roll_deg is not None:
            self.roll_deg = float(max(-20.0, min(20.0, roll_deg)))

    def adjust_angles(self, delta_pitch_deg: float = 0.0, delta_roll_deg: float = 0.0):
        """Điều chỉnh tăng/giảm góc ngẩng và góc nghiêng ngang."""
        self.set_angles(
            self.pitch_deg + delta_pitch_deg,
            self.roll_deg + delta_roll_deg,
        )

    def set_cy(self, new_cy: float):
        """Điều chỉnh vị trí đường chân trời tại tâm ngang (quy đổi sang pitch_deg)."""
        if self._legacy_mode:
            self._legacy_cy = float(new_cy)
            return
        cos_r = math.cos(math.radians(self.roll_deg))
        tan_p = ((float(new_cy) - self.cy_orig) / self.fy) * cos_r
        self.pitch_deg = math.degrees(math.atan(tan_p))

    def set_calibration(
        self,
        h_cam_eff: Optional[float] = None,
        pitch_deg: Optional[float] = None,
        roll_deg: Optional[float] = None,
        fy_h_eff: Optional[float] = None,
        cy_eff: Optional[float] = None,
    ):
        """Nạp thông số đã hiệu chỉnh (hỗ trợ cả mô hình 3D mới và file cũ)."""
        if pitch_deg is not None:
            self._legacy_mode = False
            if h_cam_eff is not None:
                self.h_cam = float(h_cam_eff)
            self.set_angles(
                pitch_deg=float(pitch_deg),
                roll_deg=float(roll_deg) if roll_deg is not None else self.roll_deg,
            )
            print(
                f"[DISTANCE] Đã nạp hiệu chỉnh 3D: h={self.h_cam:.1f} cm, "
                f"pitch={self.pitch_deg:+.2f}°, roll={self.roll_deg:+.2f}°"
            )
        elif fy_h_eff is not None and cy_eff is not None:
            self._legacy_mode = True
            self._legacy_fy_h = float(fy_h_eff)
            self._legacy_cy = float(cy_eff)
            print(
                f"[DISTANCE] Đã nạp hiệu chỉnh (chuẩn cũ): "
                f"fy×h={self._legacy_fy_h:.1f}, cy={self._legacy_cy:.1f}"
            )
