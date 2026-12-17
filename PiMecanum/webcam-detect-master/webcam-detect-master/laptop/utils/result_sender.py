"""Gửi kết quả từng khung hình về máy phát MJPEG."""
import json
import socket
import time


class ResultSender:
    def __init__(self, host, port):
        self.target = (host, port)
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.setblocking(False)
        self.last_warning = float("-inf")

    def send(
        self,
        distance_cm,
        reliable,
        u=None,
        phi_rad=None,
        frame_w=1280,
        frame_h=720,
        track_id=-1,
        zone="GREEN",
        speed_scale=1.0,
        hard_stop=False,
    ):
        is_ok = (distance_cm is not None and distance_cm > 10.0) and (not hard_stop)
        now_sec = time.time()
        now_ms = int(now_sec * 1000)
        data_dict = {
            "timestamp": now_sec,
            "timestamp_ms": now_ms,
            "capture_ts_ms": now_ms,
            "distance_cm": distance_cm,
            "reliable": bool(reliable),
            "found": bool(distance_cm is not None and distance_cm > 1.0),
            "valid": is_ok,
            "confidence": 0.9 if is_ok else 0.0,
            "track_id": int(track_id) if (track_id is not None and track_id >= 0) else -1,
            "id": int(track_id) if (track_id is not None and track_id >= 0) else -1,
            "zone": str(zone),
            "speed_scale": round(float(speed_scale), 3),
            "hard_stop": bool(hard_stop),
        }
        if is_ok:
            data_dict["distance_m"] = round(float(distance_cm) / 100.0, 3)
            data_dict["distance"] = data_dict["distance_m"]
        if u is not None:
            data_dict["u"] = round(float(u), 1)
            data_dict["foot_cx"] = round(float(u), 1)
            data_dict["cx"] = round(float(u), 1)
        if phi_rad is not None:
            data_dict["phi_rad"] = round(float(phi_rad), 4)
            data_dict["phi"] = data_dict["phi_rad"]
        if frame_w:
            data_dict["frame_w"] = int(frame_w)
            data_dict["frame_width"] = int(frame_w)
        if frame_h:
            data_dict["frame_h"] = int(frame_h)
            data_dict["frame_height"] = int(frame_h)

        data = json.dumps(data_dict, allow_nan=False).encode()
        try:
            self.socket.sendto(data, self.target)
        except OSError as exc:
            if time.monotonic() - self.last_warning >= 5:
                print(f"[UDP] Gửi kết quả thất bại: {exc}")
                self.last_warning = time.monotonic()

    def close(self):
        self.socket.close()
