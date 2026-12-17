"""
Distance Filter module: lọc nhiễu và làm mượt khoảng cách đo được.
Sử dụng Median kết hợp Moving Average, phản ứng tức thì khi người di chuyển,
không bao giờ bị khóa/kẹt giá trị cũ.
"""

from collections import deque
import numpy as np


class DistanceFilter:
    """Bộ lọc mượt khoảng cách thích ứng, không bị kẹt khi di chuyển."""

    def __init__(self, window_size: int = 5, max_missing_frames: int = 10):
        """
        Args:
            window_size: Số lượng frame để lọc (3-7 frame là tối ưu cho realtime)
            max_missing_frames: Số frame mất dấu liên tiếp trước khi reset bộ lọc
        """
        self.buffer = deque(maxlen=window_size)
        self.missing_count = 0
        self.max_missing_frames = max_missing_frames

    def update(self, distance):
        """
        Cập nhật giá trị khoảng cách mới.

        Args:
            distance: Khoảng cách mới (cm), hoặc None nếu không đo được frame này.

        Returns:
            Khoảng cách đã lọc (cm), hoặc None nếu không có dữ liệu.
        """
        if distance is None:
            self.missing_count += 1
            if self.missing_count >= self.max_missing_frames:
                # Quá lâu không thấy chân -> xóa bộ đệm để tránh giữ số cũ
                self.buffer.clear()
                return None
            return self.get_filtered()

        # Nhận được giá trị hợp lệ -> reset bộ đếm mất dấu
        self.missing_count = 0
        self.buffer.append(float(distance))

        return self.get_filtered()

    def get_filtered(self):
        """
        Tính giá trị lọc bằng Median (loại bỏ nhiễu giật)
        kết hợp trung bình để số đo mượt mà.
        """
        if not self.buffer:
            return None

        arr = np.array(self.buffer)
        if len(arr) <= 2:
            return float(np.mean(arr))

        # Dùng Median để không bị ảnh hưởng bởi 1 frame nhảy đột ngột
        # nhưng khi người di chuyển liên tục, median bám theo ngay lập tức
        return float(np.median(arr))

    def reset(self):
        """Xóa toàn bộ bộ đệm."""
        self.buffer.clear()
        self.missing_count = 0

    @property
    def sample_count(self):
        """Số lượng mẫu hiện có trong bộ đệm."""
        return len(self.buffer)
