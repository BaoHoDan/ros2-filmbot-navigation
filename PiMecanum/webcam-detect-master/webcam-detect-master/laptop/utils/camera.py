"""
Camera module: mở webcam cục bộ hoặc nhận stream từ Raspberry Pi 4, undistort frame.
Sử dụng dữ liệu calibration từ file .npz.
"""

import concurrent.futures
import socket
import urllib.request
from typing import Optional, Tuple, Union
from urllib.parse import urlsplit

import cv2
import numpy as np

from utils.stream_reader import LatestMJPEGReader, normalize_stream_url


def _probe_pi_health(ip: str, port: int = 8000, timeout: float = 0.4) -> bool:
    """Kiểm tra nhanh xem IP:port có phải server pi4_webcam_stream không."""
    sock = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        if sock.connect_ex((ip, port)) != 0:
            return False
    except OSError:
        return False
    finally:
        sock.close()
    try:
        with urllib.request.urlopen(f"http://{ip}:{port}/health", timeout=1.0) as resp:
            body = resp.read().decode("utf-8", "ignore")
            return "trang_thai" in body or "fps_camera" in body
    except Exception:
        return False


def _get_local_ipv4_prefixes() -> list:
    """Lấy danh sách prefix /24 cục bộ của laptop (ví dụ ['192.168.2'])."""
    prefixes = []
    candidates = []
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        candidates.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            candidates.append(info[4][0])
    except OSError:
        pass
    for ip in candidates:
        if ip.startswith(("127.", "169.254.")):
            continue
        parts = ip.split(".")
        if len(parts) == 4:
            prefix = ".".join(parts[:3])
            if prefix not in prefixes:
                prefixes.append(prefix)
    return prefixes


def discover_pi_stream_url(preferred_url: str = "", port: int = 8000) -> Optional[str]:
    """Tự động tìm IP thật của Raspberry Pi 4 đang chạy webcam stream trên cùng mạng Wi-Fi/LAN."""
    pref_host = ""
    if preferred_url:
        try:
            parsed = urlsplit(normalize_stream_url(preferred_url, default_port=port))
            pref_host = parsed.hostname or ""
            if parsed.port:
                port = parsed.port
        except Exception:
            pref_host = ""

    # 1. Thử IP cấu hình trước nếu hợp lệ (không phải placeholder xxx)
    if pref_host and "x" not in pref_host.lower():
        if _probe_pi_health(pref_host, port=port, timeout=0.5):
            return f"http://{pref_host}:{port}/video"

    # 2. Quét nhanh toàn bộ dải /24 hiện tại của laptop (~1.5 giây)
    prefixes = _get_local_ipv4_prefixes()
    if pref_host and pref_host.count(".") == 3:
        p = ".".join(pref_host.split(".")[:3])
        if p not in prefixes and "x" not in p.lower():
            prefixes.insert(0, p)

    for prefix in prefixes:
        print(f"[CAMERA] Đang tự động dò Raspberry Pi 4 trong mạng {prefix}.0/24 (cổng {port})...")
        ips = [f"{prefix}.{i}" for i in range(1, 255)]
        with concurrent.futures.ThreadPoolExecutor(max_workers=80) as ex:
            future_map = {ex.submit(_probe_pi_health, ip, port, 0.35): ip for ip in ips}
            for fut in concurrent.futures.as_completed(future_map):
                try:
                    if fut.result():
                        found_ip = future_map[fut]
                        found_url = f"http://{found_ip}:{port}/video"
                        print(f"[CAMERA] Đã tự tìm thấy Pi 4 tại: {found_url}")
                        return found_url
                except Exception:
                    pass
    return None


class CameraStream:
    """Wrapper cho webcam cục bộ hoặc HTTP MJPEG stream với khả năng undistort tự động."""

    def __init__(
        self,
        calibration_file: str,
        device_id: Union[int, str] = 0,
        width: int = 1280,
        height: int = 720,
        stream_url: Optional[str] = None,
        flip: Optional[int] = None,
    ):
        """
        Args:
            calibration_file: Đường dẫn tới file camera_calibration.npz
            device_id: ID thiết bị webcam cục bộ (mặc định 0) hoặc URL stream
            width: Độ rộng khung hình
            height: Chiều cao khung hình
            stream_url: URL luồng MJPEG từ Pi 4 (nếu dùng camera qua mạng)
            flip: Lật ảnh sau undistort (None=không lật, -1=xoay 180°, 0=lật dọc, 1=lật ngang)
        """
        if flip not in (None, 0, 1, -1):
            raise ValueError("Giá trị flip chỉ hỗ trợ: None, -1, 0 hoặc 1.")

        self.device_id = device_id
        self.width = width
        self.height = height
        self.flip = flip
        self.cap = None
        self.stream_reader: Optional[LatestMJPEGReader] = None
        self._warned_resize = False

        if stream_url and str(stream_url).strip():
            self.stream_url = normalize_stream_url(str(stream_url))
            self.is_network_stream = True
        elif isinstance(device_id, str) and device_id.strip().startswith(("http://", "https://")):
            self.stream_url = normalize_stream_url(device_id)
            self.is_network_stream = True
        else:
            self.stream_url = None
            self.is_network_stream = False

        # Load calibration data (lưu ý: luôn undistort theo chiều cảm biến gốc trước khi lật)
        calib = np.load(calibration_file)
        self.K = calib["camera_matrix"]
        self.dist_coeffs = calib["dist_coeffs"]

        # Tính ma trận camera mới sau undistort
        self.K_new, self.roi = cv2.getOptimalNewCameraMatrix(
            self.K, self.dist_coeffs, (width, height), 1, (width, height)
        )

        # Tạo undistort map dạng cố định CV_16SC2 (nhanh gấp ~3x so với CV_32FC1)
        self.map1, self.map2 = cv2.initUndistortRectifyMap(
            self.K,
            self.dist_coeffs,
            None,
            self.K_new,
            (width, height),
            cv2.CV_16SC2,
        )

        # ROI sau undistort
        self.rx, self.ry, self.rw, self.rh = self.roi
        self.out_width = int(self.rw) if (self.rw > 0 and self.rh > 0) else int(width)
        self.out_height = int(self.rh) if (self.rw > 0 and self.rh > 0) else int(height)

        if self.flip is not None:
            print(
                f"[CAMERA] Bật chế độ lật ảnh flip={self.flip} sau undistort "
                f"(nếu Pi 4 đã chạy --flip thì đặt camera.flip = null)."
            )

    def open(self) -> bool:
        """Mở kết nối webcam cục bộ hoặc stream Pi 4. Trả về True nếu thành công."""
        if self.is_network_stream and self.stream_url:
            print(f"[CAMERA] Đang kết nối tới stream Pi 4: {self.stream_url} ...")
            self.stream_reader = LatestMJPEGReader(self.stream_url)
            self.stream_reader.start()

            if not self.stream_reader.wait_until_ready(timeout=5.0):
                _, err_msg = self.stream_reader.get_status()
                self.stream_reader.stop()
                self.stream_reader = None
                print(f"[LỖI] Không nhận được hình ảnh từ Pi 4 ({self.stream_url}).")
                if err_msg:
                    print(f"      Chi tiết: {err_msg}")
                print("      Hãy kiểm tra pi4_webcam_stream đã chạy trên Pi 4 và cùng mạng Wi-Fi/LAN.")
                return False

            print(f"[CAMERA] Đã kết nối stream Pi 4 thành công!")
            return True

        self.cap = cv2.VideoCapture(self.device_id)
        if not self.cap.isOpened():
            print(f"[LỖI] Không thể mở webcam device {self.device_id}")
            return False

        self.cap.set(cv2.CAP_PROP_FRAME_WIDTH, self.width)
        self.cap.set(cv2.CAP_PROP_FRAME_HEIGHT, self.height)
        self.cap.set(cv2.CAP_PROP_FPS, 30)

        actual_w = int(self.cap.get(cv2.CAP_PROP_FRAME_WIDTH))
        actual_h = int(self.cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
        print(f"[CAMERA] Đã mở webcam: {actual_w}x{actual_h}")
        return True

    def read_undistorted(self):
        """
        Đọc 1 frame và undistort.

        Returns:
            (success, frame_undistorted, frame_raw)
            - success: True nếu đọc thành công
            - frame_undistorted: Frame đã loại bỏ méo, đã crop ROI
            - frame_raw: Frame gốc chưa xử lý (đã chuẩn hóa kích thước nếu cần)
        """
        if self.is_network_stream:
            if self.stream_reader is None:
                return False, None, None
            ret, frame = self.stream_reader.wait_and_read_latest(timeout=0.2)
        else:
            if self.cap is None or not self.cap.isOpened():
                return False, None, None
            ret, frame = self.cap.read()

        if not ret or frame is None:
            return False, None, None

        fh, fw = frame.shape[:2]
        if (fw, fh) != (self.width, self.height):
            if not self._warned_resize:
                print(
                    f"[CẢNH BÁO] Kích thước ảnh nhận về ({fw}x{fh}) khác với cấu hình "
                    f"hiệu chỉnh ({self.width}x{self.height}). Đang tự động resize; "
                    f"nên chạy Pi 4 với --width {self.width} --height {self.height} để đo chuẩn nhất."
                )
                self._warned_resize = True
            frame = cv2.resize(frame, (self.width, self.height), interpolation=cv2.INTER_LINEAR)

        # Undistort theo chiều cảm biến gốc trước khi crop & lật
        frame_undist = cv2.remap(frame, self.map1, self.map2, cv2.INTER_LINEAR)

        # Crop theo ROI
        if self.rw > 0 and self.rh > 0:
            frame_undist = frame_undist[
                self.ry : self.ry + self.rh,
                self.rx : self.rx + self.rw,
            ]

        # Lật ảnh sau undistort để giữ nguyên tâm quang học & hệ số méo ống kính
        if self.flip is not None:
            frame_undist = cv2.flip(frame_undist, self.flip)
            frame = cv2.flip(frame, self.flip)

        return True, frame_undist, frame

    def get_output_size(self) -> Tuple[int, int]:
        """Trả về kích thước (width, height) của khung hình sau undistort + crop ROI."""
        return self.out_width, self.out_height

    def get_intrinsics(self):
        """
        Trả về thông số nội tại sau undistort + crop ROI + lật ảnh (nếu có).

        Returns:
            (fy, cy, fx, cx): focal lengths và principal points
        """
        fx = float(self.K_new[0, 0])
        fy = float(self.K_new[1, 1])
        cx = float(self.K_new[0, 2] - self.rx)  # Bù offset do crop ROI
        cy = float(self.K_new[1, 2] - self.ry)

        if self.flip in (-1, 1):
            cx = float(self.out_width - 1) - cx
        if self.flip in (-1, 0):
            cy = float(self.out_height - 1) - cy

        return fy, cy, fx, cx

    def release(self):
        """Giải phóng webcam hoặc luồng stream."""
        if self.stream_reader is not None:
            self.stream_reader.stop()
            self.stream_reader = None
            print("[CAMERA] Đã đóng kết nối stream Pi 4")

        if self.cap is not None:
            self.cap.release()
            self.cap = None
            print("[CAMERA] Đã đóng webcam")

    def __del__(self):
        self.release()


def scan_webcams(max_index: int = 10):
    """Quét tất cả webcam cục bộ khả dụng trên Laptop."""
    available = []
    for i in range(max_index):
        cap = cv2.VideoCapture(i)
        if cap.isOpened():
            w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH))
            h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT))
            fps = cap.get(cv2.CAP_PROP_FPS)
            available.append((i, w, h, fps))
            cap.release()
    return available


def _prompt_stream_url(default_url: str = "") -> str:
    """Hỏi người dùng nhập IP hoặc URL stream của Raspberry Pi 4."""
    while True:
        if default_url:
            prompt = f"Nhập IP hoặc URL stream của Pi 4 (Enter = {default_url}): "
        else:
            prompt = "Nhập IP hoặc URL stream của Pi 4 (ví dụ 192.168.2.93): "

        raw = input(prompt).strip()
        if not raw and default_url:
            return normalize_stream_url(default_url)
        if raw:
            return normalize_stream_url(raw)
        print("  Địa chỉ không được để trống, vui lòng nhập lại.")


def select_camera_source(
    cam_cfg: dict,
    cli_url: Optional[str] = None,
    cli_device: Optional[int] = None,
) -> Tuple[Optional[int], Optional[str]]:
    """
    Chọn nguồn camera (webcam cục bộ hoặc stream từ Raspberry Pi 4).

    Returns:
        (device_id, stream_url): Một trong hai giá trị sẽ là None.
    """
    if cli_url and cli_url.strip():
        raw_cli = cli_url.strip()
        if "xxx" in raw_cli.lower() or raw_cli.lower() == "auto":
            auto_url = discover_pi_stream_url(str(cam_cfg.get("stream_url", "")))
            if auto_url:
                return None, auto_url
        url = normalize_stream_url(raw_cli)
        print(f"[CAMERA] Dùng stream từ Pi 4 (CLI): {url}")
        return None, url

    if cli_device is not None:
        print(f"[CAMERA] Dùng webcam cục bộ /dev/video{cli_device} (CLI)")
        return cli_device, None

    source_mode = str(cam_cfg.get("source", "auto")).strip().lower()
    cfg_url = str(cam_cfg.get("stream_url", "")).strip()

    if source_mode == "stream":
        auto_url = discover_pi_stream_url(cfg_url)
        if auto_url:
            return None, auto_url
        if cfg_url:
            url = normalize_stream_url(cfg_url)
            print(f"[CAMERA] Dùng stream Pi 4 từ cấu hình: {url}")
            return None, url

    print("[CAMERA] Đang quét webcam cục bộ...")
    cameras = scan_webcams() if source_mode != "stream" else []

    if not cameras:
        print("[CAMERA] Không tìm thấy webcam cắm trực tiếp trên Laptop.")
        url = _prompt_stream_url(cfg_url)
        print(f"[CAMERA] Đã chọn stream Pi 4: {url}")
        return None, url

    print(f"[CAMERA] Chọn nguồn video:")
    print()
    default_id = cam_cfg.get("device_id", 0)
    for i, (idx, w, h, fps) in enumerate(cameras):
        default_mark = " ← mặc định" if idx == default_id else ""
        print(f"  [{i + 1}] /dev/video{idx}  -  {w}x{h} @ {fps:.0f}fps{default_mark}")

    pi_hint = f" (cấu hình: {cfg_url})" if cfg_url else ""
    print(f"  [P] Nhận stream từ Raspberry Pi 4 qua mạng{pi_hint}")
    print()

    while True:
        choice = input(
            f"Chọn nguồn (1-{len(cameras)}, 'p' = Pi 4 stream, Enter = mặc định): "
        ).strip()

        if choice == "":
            for idx, _, _, _ in cameras:
                if idx == default_id:
                    print(f"[CAMERA] Đã chọn: /dev/video{idx}")
                    return idx, None
            print(f"[CAMERA] Đã chọn: /dev/video{cameras[0][0]}")
            return cameras[0][0], None

        if choice.lower() in ("p", "pi", "pi4"):
            url = _prompt_stream_url(cfg_url)
            print(f"[CAMERA] Đã chọn stream Pi 4: {url}")
            return None, url

        # Cho phép dán trực tiếp IP hoặc URL vào ô chọn
        if "." in choice or choice.startswith(("http://", "https://")):
            url = normalize_stream_url(choice)
            print(f"[CAMERA] Đã chọn stream Pi 4: {url}")
            return None, url

        try:
            num = int(choice)
            if 1 <= num <= len(cameras):
                selected = cameras[num - 1][0]
                print(f"[CAMERA] Đã chọn: /dev/video{selected}")
                return selected, None
            print(f"  Vui lòng nhập số từ 1 đến {len(cameras)} hoặc 'p'")
        except ValueError:
            print("  Lựa chọn không hợp lệ, vui lòng nhập số hoặc 'p'")


def add_camera_cli_args(parser) -> None:
    """Thêm các tham số dòng lệnh chung cho nguồn camera và hướng lật ảnh."""
    parser.add_argument(
        "--url",
        default=None,
        help="IP hoặc URL stream của Pi 4 (ví dụ: 192.168.2.93 hoặc http://192.168.2.93:8000/video)",
    )
    parser.add_argument(
        "--device",
        type=int,
        default=None,
        help="ID webcam cục bộ trên Laptop (ví dụ: 0)",
    )
    parser.add_argument(
        "--flip",
        type=int,
        choices=[0, 1, -1],
        default=None,
        help="Ghi đè kiểu lật ảnh sau undistort (-1=xoay 180°, 0=lật dọc, 1=lật ngang)",
    )
    parser.add_argument(
        "--no-flip",
        action="store_true",
        help="Tắt lật ảnh (dùng nếu đã lật từ phía Pi 4 bằng --flip -1)",
    )


def resolve_flip_setting(cam_cfg: dict, args) -> Optional[int]:
    """Xác định giá trị flip cuối cùng từ CLI và cấu hình JSON."""
    if getattr(args, "no_flip", False):
        return None
    if getattr(args, "flip", None) is not None:
        return int(args.flip)
    cfg_flip = cam_cfg.get("flip", None)
    return int(cfg_flip) if cfg_flip is not None else None
