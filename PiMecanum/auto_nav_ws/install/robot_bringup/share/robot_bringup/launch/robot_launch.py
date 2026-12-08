import os
from launch import LaunchDescription
from launch_ros.actions import Node

def generate_launch_description():
    # 1. Khởi động UART Node (Giao tiếp phần cứng)
    uart_node = Node(
        package='my_robot_sensors',
        executable='uart_node',  # Tên executable trong CMakeLists.txt
        name='uart_node',
        output='screen'
    )

    # 2. Khởi động IMU Node (Calibrate tĩnh + xoay tự động)
    imu_node = Node(
        package='my_robot_sensors',
        executable='imu_node',
        name='imu_node',
        output='screen'
    )

    # 2. Khởi động IMU Node (Calibrate tĩnh + xoay tự động)
    camera_udp_node = Node(
        package='my_robot_sensors',
        executable='camera_udp_node',
        name='camera_udp_node',
        output='screen'
    )

    # 3. MỚI THÊM: Khởi động TCP Node (Giao tiếp App)
    tcp_node = Node(
        package='my_robot_communication',
        executable='tcp_node',    # Chú ý: Thay tên này bằng đúng tên executable bạn định nghĩa trong CMakeLists.txt của package giao tiếp
        name='tcp_node',
        output='screen'
    )

    udp_node = Node(
        package='my_robot_communication', # Giả sử bạn bỏ node UDP vào cùng package với TCP cũ
        executable='udp_node',            # Đảm bảo tên này khớp với tên executable bạn khai báo trong CMakeLists.txt
        name='udp_bridge_node',
        output='screen'
    )

    # 3.1 MỚI THÊM: Khởi động Gamepad Controller Node C++ (Điều khiển tay cầm trực tiếp)
    gamepad_controller_node = Node(
        package='my_robot_communication',
        executable='controller_node',
        name='gamepad_controller_node',
        output='screen'
    )

    # 4. Khởi động Main Controller
    controller_node = Node(
        package='my_robot_controller',
        executable='robot_main_controller',
        name='robot_main_controller',
        output='screen'
    )

    # 5. Khởi động EKF (Không cần delay vì code C++ đã tự động khóa chờ IMU calib xong)
    ekf_node = Node(
        package='my_robot_controller',
        executable='ekf_fusion_node',
        name='ekf_fusion_node',
        output='screen'
    )

    # 6. Khởi động phone_camera_control_node (Camera / Gimbal bridge)
    phone_camera_control_node = Node(
        package='my_robot_vision',
        executable='phone_camera_control_node',
        name='phone_camera_control_node',
        output='screen'
    )

    # 7. Khởi động Auto Following Node (Pure C++ nhận UDP 8001, mặc định chờ bật từ Tay cầm Y hoặc App Android)
    person_follow_p_node = Node(
        package='my_robot_vision',
        executable='person_follow_p_node',
        name='person_follow_p_node',
        output='screen',
        parameters=[{
            'udp_port': 8001,
            'enable_udp_receiver': True,
            'auto_start': False,
            'target_distance': 1.00,
            'safety_stop_distance': 0.85,
            'kp_dist': 0.70,
            'kp_yaw': -0.95,
            'max_v_linear': 0.35,
            'max_w_yaw': 0.65,
        }]
    )

    return LaunchDescription([
        uart_node,
        imu_node,
        tcp_node,         # Gọi TCP Node
        udp_node,
        gamepad_controller_node, # Tay cầm GameSir C++ Native
        controller_node,
        ekf_node,
        phone_camera_control_node,
        person_follow_p_node     # Auto Following (tự chạy khi mở Pi)
    ])