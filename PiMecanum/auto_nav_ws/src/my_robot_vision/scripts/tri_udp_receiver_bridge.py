#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
@file tri_udp_receiver_bridge.py
@brief Tích hợp trực tiếp từ /home/hodanbao/tri/pi_distance_receiver.py:
       - Lắng nghe gói tin JSON qua UDP cổng 8001 từ Laptop gửi xuống Pi.
       - Trích xuất distance_cm (và cx / angle_deg nếu có) để chuyển thành ROS 2 topic
         "/vision/person_detected" cho node C++ person_orbit_360_node chạy xoay 360 độ.
"""

import argparse
import json
import socket
import threading

import rclpy
from rclpy.node import Node
from std_msgs.msg import Float32MultiArray


class TriUdpReceiverBridge(Node):
    def __init__(self, port=8001):
        super().__init__('tri_udp_receiver_bridge')
        self.declare_parameter('udp_port', port)
        self.port = self.get_parameter('udp_port').value

        self.pub_person = self.create_publisher(Float32MultiArray, 'vision/person_detected', 10)

        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind(("", self.port))
        self.sock.settimeout(0.5)

        self.running = True
        self.thread = threading.Thread(target=self.udp_loop, daemon=True)
        self.thread.start()

        self.get_logger().info("===========================================================")
        self.get_logger().info(f" Đang nhận kết quả Detect người qua UDP cổng {self.port} (Code của Trí)")
        self.get_logger().info(" Dữ liệu được đẩy thẳng sang C++ Node: person_orbit_360_node")
        self.get_logger().info("===========================================================")

    def udp_loop(self):
        while self.running and rclpy.ok():
            try:
                packet, addr = self.sock.recvfrom(4096)
            except socket.timeout:
                continue
            except OSError:
                break

            try:
                result = json.loads(packet.decode('utf-8'))
            except (UnicodeError, ValueError):
                continue

            if not isinstance(result, dict):
                continue

            if "distance_cm" in result:
                dist_cm = float(result.get("distance_cm", 0.0))
                dist_m = dist_cm / 100.0 if dist_cm > 0 else 0.0

                # Hỗ trợ linh hoạt nếu Laptop gửi kèm tọa độ tâm cx / góc angle_deg
                found = 1.0 if (result.get("found", True) and dist_m > 0.05) else 0.0
                cx = -1.0
                for key in ("cx", "center_x", "x_px"):
                    if key in result and result[key] is not None:
                        cx = float(result[key])
                        break

                # Nếu gửi góc lệch ngang angle_deg (độ), quy đổi xấp xỉ ra pixel (FOV 60 độ, w=640)
                if cx < 0 and "angle_deg" in result and result["angle_deg"] is not None:
                    angle_deg = float(result["angle_deg"])
                    cx = 320.0 + (angle_deg / 30.0) * 320.0

                cy = float(result.get("cy", result.get("center_y", 240.0)))
                bw = float(result.get("box_w", result.get("w", 100.0)))
                bh = float(result.get("box_h", result.get("h", 200.0)))

                msg = Float32MultiArray()
                msg.data = [found, cx, cy, bw, bh, dist_m]
                self.pub_person.publish(msg)

                self.get_logger().info(
                    f"[UDP {self.port}] Dist: {dist_m:.2f}m ({dist_cm:.1f}cm) | cx: {cx:.1f}",
                    throttle_duration_sec=0.5
                )

    def destroy_node(self):
        self.running = False
        try:
            self.sock.close()
        except Exception:
            pass
        super().destroy_node()


def main(args=None):
    rclpy.init(args=args)
    node = TriUdpReceiverBridge(port=8001)
    try:
        rclpy.spin(node)
    except KeyboardInterrupt:
        pass
    finally:
        node.destroy_node()
        rclpy.shutdown()


if __name__ == '__main__':
    main()
