"""
Stream Reader module: đọc luồng HTTP MJPEG (từ Raspberry Pi 4) với độ trễ thấp.
Chạy một luồng nền liên tục rút dữ liệu từ socket và chỉ giữ frame JPEG mới nhất.
"""

import threading
import time
import urllib.error
import urllib.request
from typing import Optional, Tuple

import cv2
import numpy as np


def normalize_stream_url(raw_url: str, default_port: int = 8000) -> str:
    """Chuẩn hóa URL stream nếu người dùng chỉ nhập IP hoặc thiếu /video."""
    url = raw_url.strip()
    if not url:
        raise ValueError("URL stream không được để trống.")

    if not url.startswith(("http://", "https://")):
        url = f"http://{url}"

    scheme_end = url.find("://") + 3
    path_start = url.find("/", scheme_end)

    if path_start == -1:
        host_part = url[scheme_end:]
        if ":" not in host_part:
            url = f"{url}:{default_port}"
        return f"{url}/video"

    if path_start == len(url) - 1:
        return f"{url}video"

    return url


class LatestMJPEGReader:
    """Đọc luồng HTTP MJPEG ở luồng nền và luôn giữ frame JPEG mới nhất."""

    JPEG_SOI = b"\xff\xd8"
    JPEG_EOI = b"\xff\xd9"

    def __init__(self, url: str, reconnect_delay: float = 2.0):
        self.url = normalize_stream_url(url)
        self.reconnect_delay = reconnect_delay

        self._lock = threading.Lock()
        self._cond = threading.Condition(self._lock)
        self._running = False
        self._thread: Optional[threading.Thread] = None

        self._latest_jpeg: Optional[bytes] = None
        self._frame_seq = 0
        self._last_read_seq = -1
        self._connected = False
        self._last_error = ""

    def start(self):
        """Khởi động luồng đọc mạng."""
        with self._lock:
            if self._running:
                return
            self._running = True
        self._thread = threading.Thread(
            target=self._reader_loop,
            name="MJPEGReaderThread",
            daemon=True,
        )
        self._thread.start()

    def stop(self):
        """Dừng luồng đọc mạng và giải phóng các luồng đang chờ."""
        with self._cond:
            self._running = False
            self._cond.notify_all()
        if self._thread is not None:
            self._thread.join(timeout=3.0)
            self._thread = None

    def get_status(self) -> Tuple[bool, str]:
        """Trả về trạng thái kết nối và thông báo lỗi gần nhất (nếu có)."""
        with self._lock:
            return self._connected, self._last_error

    def wait_until_ready(self, timeout: float = 5.0) -> bool:
        """
        Chờ đến khi nhận được frame JPEG đầu tiên từ stream.
        Không đánh dấu đã đọc để lần gọi read tiếp theo vẫn lấy được frame này.
        """
        with self._cond:
            return self._cond.wait_for(
                lambda: (not self._running) or (self._latest_jpeg is not None),
                timeout=timeout,
            ) and (self._latest_jpeg is not None)

    def read_latest(self) -> Tuple[bool, Optional[np.ndarray]]:
        """
        Giải mã và trả về frame mới nhất ngay lập tức nếu có (không chờ).

        Returns:
            (has_new_frame, frame_bgr)
        """
        with self._lock:
            if self._latest_jpeg is None or self._frame_seq == self._last_read_seq:
                return False, None
            jpeg_bytes = self._latest_jpeg
            self._last_read_seq = self._frame_seq

        return self._decode_jpeg(jpeg_bytes)

    def wait_and_read_latest(
        self, timeout: float = 0.2
    ) -> Tuple[bool, Optional[np.ndarray]]:
        """
        Chờ tối đa `timeout` giây cho đến khi có frame mới rồi giải mã và trả về.
        Giúp vòng lặp xử lý (như YOLO) không bị ngủ thừa và đạt FPS tối đa.
        """
        with self._cond:
            if not self._running:
                return False, None

            if self._latest_jpeg is None or self._frame_seq == self._last_read_seq:
                self._cond.wait_for(
                    lambda: (not self._running)
                    or (
                        self._latest_jpeg is not None
                        and self._frame_seq > self._last_read_seq
                    ),
                    timeout=timeout,
                )

            if (
                not self._running
                or self._latest_jpeg is None
                or self._frame_seq == self._last_read_seq
            ):
                return False, None

            jpeg_bytes = self._latest_jpeg
            self._last_read_seq = self._frame_seq

        return self._decode_jpeg(jpeg_bytes)

    @staticmethod
    def _decode_jpeg(jpeg_bytes: bytes) -> Tuple[bool, Optional[np.ndarray]]:
        arr = np.frombuffer(jpeg_bytes, dtype=np.uint8)
        frame = cv2.imdecode(arr, cv2.IMREAD_COLOR)
        if frame is None:
            return False, None
        return True, frame

    def _is_running(self) -> bool:
        with self._lock:
            return self._running

    def _reader_loop(self):
        """Đọc byte thô từ HTTP MJPEG stream và tách từng khung JPEG."""
        while self._is_running():
            response = None
            try:
                req = urllib.request.Request(
                    self.url,
                    headers={"User-Agent": "GroundPlaneStreamReader/1.0"},
                )
                response = urllib.request.urlopen(req, timeout=5.0)
                with self._lock:
                    self._connected = True
                    self._last_error = ""
                print(f"[NHẬN STREAM] Đã kết nối tới: {self.url}")

                buffer = bytearray()
                while self._is_running():
                    chunk = response.read(16384)
                    if not chunk:
                        raise ConnectionError("Luồng stream từ Pi 4 đã đóng.")
                    buffer.extend(chunk)

                    # Lấy toàn bộ ảnh JPEG hoàn chỉnh trong buffer, chỉ giữ ảnh mới nhất
                    latest_complete = None
                    while True:
                        start = buffer.find(self.JPEG_SOI)
                        if start == -1:
                            if len(buffer) > 65536:
                                buffer.clear()
                            break

                        end = buffer.find(self.JPEG_EOI, start + 2)
                        if end == -1:
                            if start > 0:
                                del buffer[:start]
                            break

                        latest_complete = bytes(buffer[start : end + 2])
                        del buffer[: end + 2]

                    if latest_complete is not None:
                        with self._cond:
                            self._latest_jpeg = latest_complete
                            self._frame_seq += 1
                            self._cond.notify_all()

            except (urllib.error.URLError, OSError, ConnectionError) as exc:
                with self._lock:
                    self._connected = False
                    self._last_error = str(exc)
                if self._is_running():
                    print(
                        f"[CẢNH BÁO] Mất kết nối stream ({exc}). "
                        f"Thử kết nối lại sau {self.reconnect_delay:.0f}s..."
                    )
                    time.sleep(self.reconnect_delay)
            finally:
                if response is not None:
                    try:
                        response.close()
                    except OSError:
                        pass
