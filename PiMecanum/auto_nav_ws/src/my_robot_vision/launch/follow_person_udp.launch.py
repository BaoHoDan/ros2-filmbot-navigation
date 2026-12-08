from launch import LaunchDescription
from launch.actions import DeclareLaunchArgument
from launch.substitutions import LaunchConfiguration
from launch_ros.actions import Node
from launch_ros.parameter_descriptions import ParameterValue


def generate_launch_description():
    device_arg = DeclareLaunchArgument("device", default_value="/dev/video0")
    width_arg = DeclareLaunchArgument("width", default_value="640")
    height_arg = DeclareLaunchArgument("height", default_value="480")
    fps_arg = DeclareLaunchArgument("fps", default_value="15")
    target_ip_arg = DeclareLaunchArgument("target_ip", default_value="")
    auto_start_arg = DeclareLaunchArgument("auto_start", default_value="false")
    target_distance_arg = DeclareLaunchArgument("target_distance", default_value="1.00")
    safety_stop_distance_arg = DeclareLaunchArgument("safety_stop_distance", default_value="0.85")
    kp_dist_arg = DeclareLaunchArgument("kp_dist", default_value="0.70")
    kp_yaw_arg = DeclareLaunchArgument("kp_yaw", default_value="-0.95")
    max_v_linear_arg = DeclareLaunchArgument("max_v_linear", default_value="0.35")
    max_w_yaw_arg = DeclareLaunchArgument("max_w_yaw", default_value="0.65")

    # 1. Pure C++ Node: Đọc V4L2 MJPEG và gửi sang Laptop qua UDP 8002
    udp_webcam_sender = Node(
        package="my_robot_vision",
        executable="udp_webcam_sender_node",
        name="udp_webcam_sender_node",
        output="screen",
        parameters=[{
            "device": LaunchConfiguration("device"),
            "width": ParameterValue(LaunchConfiguration("width"), value_type=int),
            "height": ParameterValue(LaunchConfiguration("height"), value_type=int),
            "fps": ParameterValue(LaunchConfiguration("fps"), value_type=int),
            "listen_port": 8002,
            "target_ip": LaunchConfiguration("target_ip"),
            "target_port": 8002,
            "idle_timeout_sec": 10.0,
        }],
    )

    # 2. Pure C++ Node: Nhận UDP 8001 & Bám chân người ở giữa khung hình (Pure P-Control)
    person_follow_p = Node(
        package="my_robot_vision",
        executable="person_follow_p_node",
        name="person_follow_p_node",
        output="screen",
        parameters=[{
            "udp_port": 8001,
            "enable_udp_receiver": True,
            "auto_start": ParameterValue(LaunchConfiguration("auto_start"), value_type=bool),
            "target_distance": ParameterValue(LaunchConfiguration("target_distance"), value_type=float),
            "safety_stop_distance": ParameterValue(LaunchConfiguration("safety_stop_distance"), value_type=float),
            "kp_dist": ParameterValue(LaunchConfiguration("kp_dist"), value_type=float),
            "kp_yaw": ParameterValue(LaunchConfiguration("kp_yaw"), value_type=float),
            "max_v_linear": ParameterValue(LaunchConfiguration("max_v_linear"), value_type=float),
            "max_w_yaw": ParameterValue(LaunchConfiguration("max_w_yaw"), value_type=float),
        }],
    )

    return LaunchDescription([
        device_arg,
        width_arg,
        height_arg,
        fps_arg,
        target_ip_arg,
        auto_start_arg,
        target_distance_arg,
        safety_stop_distance_arg,
        kp_dist_arg,
        kp_yaw_arg,
        max_v_linear_arg,
        max_w_yaw_arg,
        udp_webcam_sender,
        person_follow_p,
    ])
