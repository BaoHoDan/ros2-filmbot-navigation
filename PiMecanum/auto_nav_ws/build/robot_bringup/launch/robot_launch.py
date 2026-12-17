import os
from ament_index_python.packages import get_package_share_directory
from launch import LaunchDescription
from launch_ros.actions import Node


def generate_launch_description():
    controller_share = get_package_share_directory('my_robot_controller')
    robot_controller_params = os.path.join(controller_share, 'config', 'robot_controller_params.yaml')
    cinematic_params = os.path.join(controller_share, 'config', 'cinematic_params.yaml')

    # 1. Khởi động UART Node (Giao tiếp phần cứng STM32)
    uart_node = Node(
        package='my_robot_sensors',
        executable='uart_node',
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

    # 3. Khởi động UDP Node (Giao tiếp App: Xe 47B/86B + Gimbal 0x20/0x21 + BLE Status 0x22)
    udp_node = Node(
        package='my_robot_communication',
        executable='udp_node',
        name='udp_bridge_node',
        output='screen'
    )

    # 3.1 Khởi động BLE Hub Node C++ (Quản lý Bluetooth tập trung: GameSir T1d + Gimbal DJI RS 3 Mini)
    ble_hub_node = Node(
        package='my_robot_communication',
        executable='ble_hub_node',
        name='ble_hub_node',
        output='screen'
    )

    # 4. Khởi động Main Controller (nạp tham số từ robot_controller_params.yaml)
    controller_node = Node(
        package='my_robot_controller',
        executable='robot_main_controller',
        name='robot_main_controller',
        output='screen',
        parameters=[robot_controller_params]
    )

    # 5. Khởi động EKF Fusion Node (dùng chung thông số hình học từ robot_controller_params.yaml)
    ekf_node = Node(
        package='my_robot_controller',
        executable='ekf_fusion_node',
        name='ekf_fusion_node',
        output='screen',
        parameters=[robot_controller_params]
    )

    # 6. Khởi động Target Perception Node (nhận UDP 8001 -> /perception/target_state)
    target_perception_node = Node(
        package='my_robot_vision',
        executable='target_perception_node',
        name='target_perception_node',
        output='screen',
        parameters=[{
            'udp_port': 8001,
            'enable_lidar_fusion': False,
        }]
    )

    # 7. Khởi động Autonomous Cinematic Controller (GIMBAL_ONLY / FOLLOW / ORBIT_360, mặc định auto_start=false)
    cinematic_controller_node = Node(
        package='my_robot_controller',
        executable='cinematic_controller_node',
        name='cinematic_controller_node',
        output='screen',
        parameters=[cinematic_params]
    )

    return LaunchDescription([
        uart_node,
        imu_node,
        udp_node,
        ble_hub_node,
        controller_node,
        ekf_node,
        target_perception_node,
        cinematic_controller_node,
    ])
