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
    target_distance_arg = DeclareLaunchArgument("target_distance", default_value="1.5")
    orbit_speed_arg = DeclareLaunchArgument("orbit_speed", default_value="0.20")
    auto_start_arg = DeclareLaunchArgument("auto_start", default_value="false")
    continuous_orbit_arg = DeclareLaunchArgument("continuous_orbit", default_value="false")

    # 1. Pure C++ Node: Đọc V4L2 MJPEG và gửi sang Laptop Trí qua UDP 8002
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

    # 2. Pure C++ Node: Nhận UDP 8001 trực tiếp & điều khiển bám xoay tròn 360 độ
    person_orbit_360 = Node(
        package="my_robot_vision",
        executable="person_orbit_360_node",
        name="person_orbit_360_node",
        output="screen",
        parameters=[{
            "udp_port": 8001,
            "enable_udp_receiver": True,
            "target_distance": ParameterValue(LaunchConfiguration("target_distance"), value_type=float),
            "orbit_speed": ParameterValue(LaunchConfiguration("orbit_speed"), value_type=float),
            "auto_start": ParameterValue(LaunchConfiguration("auto_start"), value_type=bool),
            "continuous_orbit": ParameterValue(LaunchConfiguration("continuous_orbit"), value_type=bool),
        }],
    )

    return LaunchDescription([
        device_arg,
        width_arg,
        height_arg,
        fps_arg,
        target_ip_arg,
        target_distance_arg,
        orbit_speed_arg,
        auto_start_arg,
        continuous_orbit_arg,
        udp_webcam_sender,
        person_orbit_360,
    ])
