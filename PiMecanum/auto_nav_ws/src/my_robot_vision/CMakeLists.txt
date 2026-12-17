cmake_minimum_required(VERSION 3.8)
project(my_robot_vision)

# find dependencies
find_package(ament_cmake REQUIRED)
find_package(rclcpp REQUIRED)
find_package(geometry_msgs REQUIRED)
find_package(nav_msgs REQUIRED)
find_package(std_msgs REQUIRED)
find_package(std_srvs REQUIRED)
find_package(sensor_msgs REQUIRED)
find_package(tf2 REQUIRED)
find_package(OpenCV QUIET)

# 0. Node nhận thức mục tiêu duy nhất (UDP 8001 -> /perception/target_state, sẵn sàng hook /scan LiDAR)
add_executable(target_perception_node src/target_perception_node.cpp)
ament_target_dependencies(target_perception_node
  rclcpp
  std_msgs
  sensor_msgs
)

# 1. Node điều khiển Xoay 360 độ quanh người (DEPRECATED - đã chuyển sang cinematic_controller_node)
add_executable(person_orbit_360_node src/person_orbit_360_node.cpp)
ament_target_dependencies(person_orbit_360_node
  rclcpp
  geometry_msgs
  nav_msgs
  std_msgs
  std_srvs
  tf2
)

# 3. Node C++ thuần phát UDP Webcam qua V4L2 MJPEG (cổng 8002, OpenCV dự phòng nếu có)
add_executable(udp_webcam_sender_node src/udp_webcam_sender_node.cpp)
ament_target_dependencies(udp_webcam_sender_node
  rclcpp
)
if(OpenCV_FOUND)
  target_compile_definitions(udp_webcam_sender_node PRIVATE HAS_OPENCV)
  target_include_directories(udp_webcam_sender_node PRIVATE ${OpenCV_INCLUDE_DIRS})
  target_link_libraries(udp_webcam_sender_node ${OpenCV_LIBS})
endif()

# 4. Node C++ thuần điều khiển bám người theo luật P (giữ chân ở giữa khung, an toàn 0.8-1.2m)
add_executable(person_follow_p_node src/person_follow_p_node.cpp)
ament_target_dependencies(person_follow_p_node
  rclcpp
  geometry_msgs
  nav_msgs
  std_msgs
  std_srvs
  tf2
)

# Cài đặt file thực thi nhị phân
install(TARGETS
  target_perception_node
  person_orbit_360_node
  udp_webcam_sender_node
  person_follow_p_node
  DESTINATION lib/${PROJECT_NAME}
)

# Cài đặt file launch và cấu hình camera (Mục 3.4)
install(DIRECTORY
  launch
  config
  DESTINATION share/${PROJECT_NAME}
)

# Cài đặt script python (chạy trên Laptop của Trí, giữ sẵn trong package)
install(PROGRAMS
  scripts/tri_person_detector_bridge.py
  scripts/tri_udp_receiver_bridge.py
  scripts/tri_udp_person_detector.py
  DESTINATION lib/${PROJECT_NAME}
)

ament_package()
