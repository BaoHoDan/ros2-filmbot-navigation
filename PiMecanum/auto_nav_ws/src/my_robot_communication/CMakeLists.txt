cmake_minimum_required(VERSION 3.8)
project(my_robot_communication)

# 1. Tìm các dependencies cần thiết
find_package(ament_cmake REQUIRED)
find_package(rclcpp REQUIRED)
find_package(std_msgs REQUIRED)
find_package(std_srvs REQUIRED)

# 2. Định nghĩa file thực thi (Executable)
# Node giao tiếp TCP, UDP và Node điều khiển tay cầm C++ (controller.cpp)
add_executable(tcp_node src/tcp_node.cpp)
add_executable(udp_node src/udp_node.cpp)
add_executable(controller_node src/controller.cpp)

# 3. Khai báo các thư viện phụ thuộc cho node
ament_target_dependencies(tcp_node
  rclcpp
  std_msgs
)

ament_target_dependencies(udp_node
  rclcpp
  std_msgs
  std_srvs
)

ament_target_dependencies(controller_node
  rclcpp
  std_msgs
  std_srvs
)

# Liên kết thư viện Bluetooth và luồng POSIX cho controller_node
target_link_libraries(controller_node bluetooth pthread)

# 4. Cài đặt (Install) - Để ROS 2 có thể tìm thấy file chạy sau khi build
install(TARGETS
  tcp_node
  udp_node
  controller_node
  DESTINATION lib/${PROJECT_NAME}
)

# 5. Cài đặt thư mục launch hoặc config nếu có (Tùy chọn)
# install(DIRECTORY launch DESTINATION share/${PROJECT_NAME})

ament_package()
