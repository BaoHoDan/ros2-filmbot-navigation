/**
 * @file person_orbit_360_node.cpp
 * @brief Node C++ thuần (Zero Python trên Pi) thực hiện đồng thời:
 *        1. Lắng nghe trực tiếp kết quả Detect JSON từ Laptop của Trí qua UDP (cổng 8001).
 *        2. Điều khiển Robot Mecanum 4 bánh Auto-Following & Xoay tròn 360 độ xung quanh người.
 *
 * Thuật toán động học Mecanum Holonomic Orbit:
 * 1. Bám tâm hình ảnh (Yaw Control w_z): Giữ camera luôn hướng thẳng vào người.
 * 2. Duy trì khoảng cách quỹ đạo (Radial Control v_x): Giữ cự ly R_target (mặc định 1.5m).
 * 3. Chạy tịnh tiến ngang tiếp tuyến (Tangential Strafe v_y): Tạo quỹ đạo tròn liên tục.
 * 4. Tích phân góc quay 360 độ: Sử dụng Odometry EKF (hoặc fallback tích phân w_cmd nếu chưa có odom)
 *    để xác định đủ 1 vòng 360 độ (2*pi rad) và tự động hãm phanh an toàn.
 */

#include <rclcpp/rclcpp.hpp>
#include <geometry_msgs/msg/twist.hpp>
#include <nav_msgs/msg/odometry.hpp>
#include <std_msgs/msg/float32_multi_array.hpp>
#include <std_msgs/msg/int8.hpp>
#include <std_msgs/msg/string.hpp>
#include <std_srvs/srv/trigger.hpp>
#include <tf2/LinearMath/Quaternion.h>
#include <tf2/LinearMath/Matrix3x3.h>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

using namespace std::chrono_literals;

namespace {

bool find_json_value_pos(const std::string& json, const std::string& key, size_t& val_pos) {
    const std::string pattern = "\"" + key + "\"";
    size_t pos = 0;
    while ((pos = json.find(pattern, pos)) != std::string::npos) {
        size_t p = pos + pattern.size();
        while (p < json.size() && std::isspace(static_cast<unsigned char>(json[p]))) {
            ++p;
        }
        if (p < json.size() && json[p] == ':') {
            ++p;
            while (p < json.size() && std::isspace(static_cast<unsigned char>(json[p]))) {
                ++p;
            }
            if (p < json.size()) {
                val_pos = p;
                return true;
            }
        }
        pos += pattern.size();
    }
    return false;
}

bool extract_json_double(const std::string& json, const std::string& key, double& out) {
    size_t p = 0;
    if (!find_json_value_pos(json, key, p)) {
        return false;
    }
    if (json.compare(p, 4, "null") == 0) {
        return false;
    }
    const char* start = json.c_str() + p;
    char* end = nullptr;
    double v = std::strtod(start, &end);
    if (end == start || !std::isfinite(v)) {
        return false;
    }
    out = v;
    return true;
}

bool extract_json_bool(const std::string& json, const std::string& key, bool& out) {
    size_t p = 0;
    if (!find_json_value_pos(json, key, p)) {
        return false;
    }
    if (json.compare(p, 4, "true") == 0) {
        out = true;
        return true;
    }
    if (json.compare(p, 5, "false") == 0) {
        out = false;
        return true;
    }
    double num = 0.0;
    if (extract_json_double(json, key, num)) {
        out = (num > 0.5);
        return true;
    }
    return false;
}

}  // namespace

class PersonOrbit360Node : public rclcpp::Node {
public:
    PersonOrbit360Node() : Node("person_orbit_360_node") {
        // --- 1. KHAI BÁO CÁC THAM SỐ THUẬT TOÁN (ROS 2 Parameters) ---
        this->declare_parameter<double>("target_distance", 1.5);       // Cự ly cách người (mét)
        this->declare_parameter<double>("orbit_speed", 0.20);          // Vận tốc tiếp tuyến v_y (m/s)
        this->declare_parameter<double>("kp_yaw", 1.8);                // Hệ số P quay hướng camera
        this->declare_parameter<double>("kp_dist", 1.2);               // Hệ số P cự ly tịnh tiến v_x
        this->declare_parameter<double>("kd_dist", 0.15);              // Hệ số D cự ly
        this->declare_parameter<double>("max_v_linear", 0.35);         // Vận tốc tịnh tiến tối đa (m/s)
        this->declare_parameter<double>("max_w_yaw", 1.2);             // Tốc độ góc tối đa (rad/s)
        this->declare_parameter<int>("orbit_direction", 1);            // 1: CW, -1: CCW
        this->declare_parameter<double>("frame_width", 640.0);         // Chiều ngang khung hình
        this->declare_parameter<double>("frame_height", 480.0);        // Chiều dọc khung hình
        this->declare_parameter<double>("focal_length_px", 520.0);     // Tiêu cự camera f (pixels)
        this->declare_parameter<double>("person_real_height", 1.65);   // Chiều cao trung bình người (m)

        // Tham số UDP & Auto-Following tích hợp trực tiếp vào C++
        this->declare_parameter<int>("udp_port", 8001);
        this->declare_parameter<bool>("enable_udp_receiver", true);
        this->declare_parameter<bool>("auto_start", false);
        this->declare_parameter<bool>("continuous_orbit", false);
        this->declare_parameter<double>("person_lost_timeout", 0.8);

        load_parameters();

        // --- 2. THIẾT LẬP CƠ HỌC MECANUM 4 BÁNH ---
        wheel_radius_ = 0.04;  // 40mm
        lx_ = 0.126;
        ly_ = 0.152;
        L_ = lx_ + ly_;  // 0.278m

        // --- 3. ĐĂNG KÝ CÁC PUBLISHER ---
        pub_manual_cmd_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel_manual", 10);
        pub_cmd_vel_twist_ = this->create_publisher<geometry_msgs::msg::Twist>("cmd_vel_orbit", 10);
        pub_robot_mode_ = this->create_publisher<std_msgs::msg::Int8>("robot_mode", 10);
        pub_status_ = this->create_publisher<std_msgs::msg::String>("orbit/status", 10);
        pub_person_detected_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("vision/person_detected", 10);

        // --- 4. ĐĂNG KÝ CÁC SUBSCRIBER ---
        // Vẫn hỗ trợ nhận qua topic nếu có node khác publish, nhưng mặc định nhận thẳng UDP ở C++
        sub_person_detection_ = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "vision/person_detected", 10,
            std::bind(&PersonOrbit360Node::person_detection_cb, this, std::placeholders::_1));

        sub_odom_ = this->create_subscription<nav_msgs::msg::Odometry>(
            "odom/filtered", 10,
            std::bind(&PersonOrbit360Node::odom_cb, this, std::placeholders::_1));

        // --- 5. ĐĂNG KÝ SERVICE ĐIỀU KHIỂN ---
        srv_start_orbit_ = this->create_service<std_srvs::srv::Trigger>(
            "orbit/start",
            std::bind(&PersonOrbit360Node::srv_start_orbit_cb, this, std::placeholders::_1, std::placeholders::_2));

        srv_stop_orbit_ = this->create_service<std_srvs::srv::Trigger>(
            "orbit/stop",
            std::bind(&PersonOrbit360Node::srv_stop_orbit_cb, this, std::placeholders::_1, std::placeholders::_2));

        srv_toggle_dir_ = this->create_service<std_srvs::srv::Trigger>(
            "orbit/toggle_direction",
            std::bind(&PersonOrbit360Node::srv_toggle_dir_cb, this, std::placeholders::_1, std::placeholders::_2));

        // --- 6. KHỞI ĐỘNG UDP RECEIVER TRONG C++ (KHÔNG CẦN PYTHON TRÊN PI) ---
        if (enable_udp_receiver_) {
            start_udp_receiver();
        }

        // --- 7. VÒNG LẶP ĐIỀU KHIỂN CHÍNH 50Hz (20ms) ---
        timer_ = this->create_wall_timer(20ms, std::bind(&PersonOrbit360Node::control_loop, this));

        RCLCPP_INFO(this->get_logger(), "=======================================================");
        RCLCPP_INFO(this->get_logger(), " Node Person 360 Orbit Controller (Pure C++ + UDP %d)", udp_port_);
        RCLCPP_INFO(this->get_logger(), " Cự ly: %.2fm | Tốc độ quay: %.2fm/s | auto_start=%s | continuous=%s",
                    target_distance_, orbit_speed_,
                    auto_start_ ? "true" : "false",
                    continuous_orbit_ ? "true" : "false");
        RCLCPP_INFO(this->get_logger(), " Sẵn sàng nhận JSON từ Laptop Trí qua UDP %d hoặc 'orbit/start'", udp_port_);
        RCLCPP_INFO(this->get_logger(), "=======================================================");
    }

    ~PersonOrbit360Node() override {
        udp_running_ = false;
        if (udp_sock_ >= 0) {
            shutdown(udp_sock_, SHUT_RDWR);
            close(udp_sock_);
            udp_sock_ = -1;
        }
        if (udp_thread_.joinable()) {
            udp_thread_.join();
        }
    }

private:
    // Cấu hình tham số
    double target_distance_ = 1.5;
    double orbit_speed_ = 0.20;
    double kp_yaw_ = 1.8;
    double kp_dist_ = 1.2;
    double kd_dist_ = 0.15;
    double max_v_linear_ = 0.35;
    double max_w_yaw_ = 1.2;
    int orbit_direction_ = 1;
    double frame_width_ = 640.0;
    double frame_height_ = 480.0;
    double focal_length_px_ = 520.0;
    double person_real_height_ = 1.65;

    int udp_port_ = 8001;
    bool enable_udp_receiver_ = true;
    bool auto_start_ = false;
    bool continuous_orbit_ = false;
    double person_lost_timeout_ = 0.8;

    // Cơ học xe Mecanum
    double wheel_radius_ = 0.04;
    double lx_ = 0.126;
    double ly_ = 0.152;
    double L_ = 0.278;

    // Trạng thái vận hành
    enum class OrbitState { IDLE, ACQUIRING_TARGET, ORBITING, COMPLETED, SAFETY_STOP };
    OrbitState state_ = OrbitState::IDLE;
    bool was_active_cmd_ = false;

    // Dữ liệu nhận diện người (bảo vệ bằng det_mutex_)
    std::mutex det_mutex_;
    bool person_found_ = false;
    bool has_visual_cx_ = true;
    double person_center_x_ = 320.0;
    double person_center_y_ = 240.0;
    double person_box_h_ = 0.0;
    double person_box_w_ = 0.0;
    double estimated_distance_ = 0.0;
    rclcpp::Time last_detection_time_{0, 0, RCL_ROS_TIME};
    std::chrono::steady_clock::time_point last_udp_publish_time_{};

    // Dữ liệu Odometry
    double odom_x_ = 0.0, odom_y_ = 0.0, current_yaw_ = 0.0;
    double prev_yaw_ = 0.0;
    bool odom_received_ = false;
    bool has_initial_yaw_ = false;
    double accumulated_yaw_rad_ = 0.0;

    // Bộ điều khiển vi phân
    double prev_dist_error_ = 0.0;

    // UDP receiver thread
    int udp_sock_ = -1;
    std::atomic<bool> udp_running_{false};
    std::thread udp_thread_;

    // Publishers / Subscribers / Services
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_manual_cmd_;
    rclcpp::Publisher<geometry_msgs::msg::Twist>::SharedPtr pub_cmd_vel_twist_;
    rclcpp::Publisher<std_msgs::msg::Int8>::SharedPtr pub_robot_mode_;
    rclcpp::Publisher<std_msgs::msg::String>::SharedPtr pub_status_;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_person_detected_;

    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_person_detection_;
    rclcpp::Subscription<nav_msgs::msg::Odometry>::SharedPtr sub_odom_;

    rclcpp::Service<std_srvs::srv::Trigger>::SharedPtr srv_start_orbit_;
    rclcpp::Service<std_srvs::srv::Trigger>::SharedPtr srv_stop_orbit_;
    rclcpp::Service<std_srvs::srv::Trigger>::SharedPtr srv_toggle_dir_;

    rclcpp::TimerBase::SharedPtr timer_;

    void load_parameters() {
        this->get_parameter("target_distance", target_distance_);
        this->get_parameter("orbit_speed", orbit_speed_);
        this->get_parameter("kp_yaw", kp_yaw_);
        this->get_parameter("kp_dist", kp_dist_);
        this->get_parameter("kd_dist", kd_dist_);
        this->get_parameter("max_v_linear", max_v_linear_);
        this->get_parameter("max_w_yaw", max_w_yaw_);
        this->get_parameter("orbit_direction", orbit_direction_);
        this->get_parameter("frame_width", frame_width_);
        this->get_parameter("frame_height", frame_height_);
        this->get_parameter("focal_length_px", focal_length_px_);
        this->get_parameter("person_real_height", person_real_height_);
        this->get_parameter("udp_port", udp_port_);
        this->get_parameter("enable_udp_receiver", enable_udp_receiver_);
        this->get_parameter("auto_start", auto_start_);
        this->get_parameter("continuous_orbit", continuous_orbit_);
        this->get_parameter("person_lost_timeout", person_lost_timeout_);
    }

    void start_udp_receiver() {
        udp_sock_ = socket(AF_INET, SOCK_DGRAM, 0);
        if (udp_sock_ < 0) {
            RCLCPP_ERROR(this->get_logger(), "Không thể tạo UDP socket cổng %d", udp_port_);
            return;
        }
        int opt = 1;
        setsockopt(udp_sock_, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = INADDR_ANY;
        addr.sin_port = htons(static_cast<uint16_t>(udp_port_));

        if (bind(udp_sock_, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0) {
            RCLCPP_ERROR(this->get_logger(), "Bind UDP cổng %d thất bại: %s", udp_port_, std::strerror(errno));
            close(udp_sock_);
            udp_sock_ = -1;
            return;
        }

        udp_running_ = true;
        udp_thread_ = std::thread(&PersonOrbit360Node::udp_receiver_loop, this);
    }

    void udp_receiver_loop() {
        char buf[4096];
        while (udp_running_ && rclcpp::ok()) {
            sockaddr_in sender{};
            socklen_t slen = sizeof(sender);
            ssize_t n = recvfrom(udp_sock_, buf, sizeof(buf) - 1, 0,
                                 reinterpret_cast<sockaddr*>(&sender), &slen);
            if (n <= 0) {
                if (!udp_running_ || udp_sock_ < 0) {
                    break;
                }
                continue;
            }
            buf[n] = '\0';
            process_udp_json(std::string(buf, static_cast<size_t>(n)));
        }
    }

    void process_udp_json(const std::string& json) {
        double dist_cm = -1.0;
        double dist_m = -1.0;
        bool has_dist_cm = extract_json_double(json, "distance_cm", dist_cm);
        bool has_dist_m = extract_json_double(json, "distance_m", dist_m);
        if (has_dist_cm && dist_m <= 0.0) {
            dist_m = (dist_cm > 0.0) ? (dist_cm / 100.0) : 0.0;
        }

        bool found = true;
        bool has_found_key = extract_json_bool(json, "found", found);

        double fw = 0.0, fh = 0.0;
        bool has_fw = extract_json_double(json, "frame_w", fw) || extract_json_double(json, "frame_width", fw);
        bool has_fh = extract_json_double(json, "frame_h", fh) || extract_json_double(json, "frame_height", fh);

        double cx = -1.0;
        bool has_cx = extract_json_double(json, "cx", cx) ||
                      extract_json_double(json, "center_x", cx) ||
                      extract_json_double(json, "x_px", cx);

        double angle_deg = 0.0;
        bool has_angle = extract_json_double(json, "angle_deg", angle_deg);

        double cy = 240.0;
        if (!extract_json_double(json, "cy", cy)) {
            extract_json_double(json, "center_y", cy);
        }

        double bw = 100.0;
        if (!extract_json_double(json, "box_w", bw)) {
            extract_json_double(json, "w", bw);
        }

        double bh = 200.0;
        bool has_bh = extract_json_double(json, "box_h", bh) || extract_json_double(json, "h", bh);

        if (!has_dist_cm && !has_dist_m && !has_found_key && !has_cx && !has_bh) {
            return;
        }

        double eff_fw = (has_fw && fw > 50.0) ? fw : frame_width_;
        double eff_fh = (has_fh && fh > 50.0) ? fh : frame_height_;

        if (!has_cx && has_angle) {
            cx = (eff_fw / 2.0) + (angle_deg / 30.0) * (eff_fw / 2.0);
            has_cx = true;
        }

        if (dist_m <= 0.0 && has_bh && bh > 20.0) {
            dist_m = (focal_length_px_ * person_real_height_) / bh;
        }

        bool valid_found = found && ((dist_m > 0.05) || (has_bh && bh > 20.0));
        if (!has_found_key) {
            valid_found = (dist_m > 0.05);
        }

        {
            std::lock_guard<std::mutex> lock(det_mutex_);
            if (has_fw && fw > 50.0) frame_width_ = fw;
            if (has_fh && fh > 50.0) frame_height_ = fh;

            person_found_ = valid_found;
            if (valid_found) {
                has_visual_cx_ = (has_cx && cx >= 0.0);
                person_center_x_ = has_visual_cx_ ? cx : (eff_fw / 2.0);
                person_center_y_ = cy;
                person_box_w_ = bw;
                person_box_h_ = bh;
                if (dist_m > 0.05) {
                    estimated_distance_ = dist_m;
                }
                last_detection_time_ = this->now();
            }
            last_udp_publish_time_ = std::chrono::steady_clock::now();
        }

        // Phát lại lên ROS 2 topic để tiện giám sát bằng ros2 topic echo
        if (pub_person_detected_->get_subscription_count() > 0) {
            auto msg = std_msgs::msg::Float32MultiArray();
            msg.data = {
                valid_found ? 1.0f : 0.0f,
                static_cast<float>(has_cx ? cx : -1.0),
                static_cast<float>(cy),
                static_cast<float>(bw),
                static_cast<float>(bh),
                static_cast<float>(std::max(0.0, dist_m))
            };
            pub_person_detected_->publish(msg);
        }

        RCLCPP_INFO_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                             "[UDP %d] found=%d | dist=%.2fm | cx=%.1f | bh=%.1f",
                             udp_port_, valid_found ? 1 : 0, std::max(0.0, dist_m),
                             has_cx ? cx : -1.0, bh);
    }

    // --- CALLBACK NHẬN DIỆN NGƯỜI QUA TOPIC (DỰ PHÒNG) ---
    void person_detection_cb(const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
        if (msg->data.size() < 5) {
            return;
        }
        std::lock_guard<std::mutex> lock(det_mutex_);
        // Tránh tự đọc lại message do chính node vừa publish từ UDP
        auto since_udp = std::chrono::duration<double>(
            std::chrono::steady_clock::now() - last_udp_publish_time_).count();
        if (enable_udp_receiver_ && since_udp < 0.05) {
            return;
        }

        person_found_ = (msg->data[0] > 0.5f);
        if (person_found_) {
            has_visual_cx_ = (msg->data[1] >= 0.0f);
            person_center_x_ = has_visual_cx_ ? msg->data[1] : (frame_width_ / 2.0);
            person_center_y_ = msg->data[2];
            person_box_w_ = msg->data[3];
            person_box_h_ = msg->data[4];

            if (msg->data.size() >= 6 && msg->data[5] > 0.05f) {
                estimated_distance_ = msg->data[5];
            } else if (person_box_h_ > 20.0) {
                estimated_distance_ = (focal_length_px_ * person_real_height_) / person_box_h_;
            }

            last_detection_time_ = this->now();
        }
    }

    // --- CALLBACK ODOMETRY EKF ĐO GÓC 360 ĐỘ ---
    void odom_cb(const nav_msgs::msg::Odometry::SharedPtr msg) {
        odom_received_ = true;
        odom_x_ = msg->pose.pose.position.x;
        odom_y_ = msg->pose.pose.position.y;

        tf2::Quaternion q(
            msg->pose.pose.orientation.x,
            msg->pose.pose.orientation.y,
            msg->pose.pose.orientation.z,
            msg->pose.pose.orientation.w);
        tf2::Matrix3x3 m(q);
        double roll = 0.0, pitch = 0.0, yaw = 0.0;
        m.getRPY(roll, pitch, yaw);
        current_yaw_ = yaw;

        if (!has_initial_yaw_) {
            prev_yaw_ = current_yaw_;
            has_initial_yaw_ = true;
            accumulated_yaw_rad_ = 0.0;
        } else if (state_ == OrbitState::ORBITING) {
            double delta_yaw = normalize_angle(current_yaw_ - prev_yaw_);
            accumulated_yaw_rad_ += std::abs(delta_yaw);
            prev_yaw_ = current_yaw_;
        } else {
            prev_yaw_ = current_yaw_;
        }
    }

    double normalize_angle(double angle) {
        while (angle > M_PI) angle -= 2.0 * M_PI;
        while (angle < -M_PI) angle += 2.0 * M_PI;
        return angle;
    }

    void compute_mecanum_speeds(double vx, double vy, double w, float& w1, float& w2, float& w3, float& w4) {
        w1 = (vx + vy - w * L_) / wheel_radius_;  // M1: Trái sau
        w2 = (vx - vy - w * L_) / wheel_radius_;  // M2: Trái trước
        w3 = (vx - vy + w * L_) / wheel_radius_;  // M3: Phải sau
        w4 = (vx + vy + w * L_) / wheel_radius_;  // M4: Phải trước
    }

    // --- VÒNG LẶP ĐIỀU KHIỂN CHÍNH (50Hz) ---
    void control_loop() {
        bool found_snap = false;
        bool has_cx_snap = false;
        double cx_snap = 320.0;
        double fw_snap = 640.0;
        double dist_snap = 0.0;
        rclcpp::Time last_det_snap{0, 0, RCL_ROS_TIME};
        {
            std::lock_guard<std::mutex> lock(det_mutex_);
            found_snap = person_found_;
            has_cx_snap = has_visual_cx_;
            cx_snap = person_center_x_;
            fw_snap = frame_width_;
            dist_snap = estimated_distance_;
            last_det_snap = last_detection_time_;
        }

        auto now = this->now();
        bool has_valid_time = (last_det_snap.nanoseconds() > 0);
        bool is_detection_fresh = has_valid_time && ((now - last_det_snap).seconds() < person_lost_timeout_);

        // Tùy chọn auto_start: Tự động bám ngay khi nhận diện thấy người từ Laptop
        if (auto_start_ && state_ == OrbitState::IDLE && is_detection_fresh && found_snap) {
            state_ = OrbitState::ACQUIRING_TARGET;
            accumulated_yaw_rad_ = 0.0;
            prev_yaw_ = current_yaw_;
            prev_dist_error_ = 0.0;
            RCLCPP_INFO(this->get_logger(), "[Auto-Start] Phát hiện người -> Bắt đầu bám & xoay 360 độ!");
        }

        // Nếu đang ở trạng thái nghỉ / hoàn thành / dừng an toàn -> chỉ gửi lệnh STOP 1 lần rồi nhường kênh
        if (state_ == OrbitState::IDLE || state_ == OrbitState::COMPLETED || state_ == OrbitState::SAFETY_STOP) {
            if (was_active_cmd_) {
                publish_stop_once();
                was_active_cmd_ = false;
            }
            return;
        }

        // Kiểm tra mất dấu người khi đang di chuyển
        if (!is_detection_fresh || !found_snap) {
            if (state_ == OrbitState::ORBITING) {
                RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                                     "Mất dấu người trong khi đang xoay! Hãm phanh tạm dừng.");
            }
            if (was_active_cmd_) {
                publish_stop_once();
                was_active_cmd_ = false;
            }
            return;
        }

        double vx_cmd = 0.0;
        double vy_cmd = 0.0;
        double w_cmd = 0.0;

        if (state_ == OrbitState::ACQUIRING_TARGET) {
            double norm_error_x = has_cx_snap ? ((cx_snap - (fw_snap / 2.0)) / (fw_snap / 2.0)) : 0.0;
            double dist_error = dist_snap - target_distance_;

            if (std::abs(norm_error_x) < 0.03) norm_error_x = 0.0;
            if (std::abs(dist_error) < 0.05) dist_error = 0.0;

            w_cmd = -kp_yaw_ * norm_error_x;
            vx_cmd = kp_dist_ * dist_error;

            w_cmd = std::clamp(w_cmd, -max_w_yaw_, max_w_yaw_);
            vx_cmd = std::clamp(vx_cmd, -max_v_linear_, max_v_linear_);

            if (std::abs(norm_error_x) < 0.12 && std::abs(dist_error) < 0.15) {
                RCLCPP_INFO(this->get_logger(), "Đã khóa mục tiêu chuẩn xác! BẮT ĐẦU XOAY TRÒN 360 ĐỘ...");
                state_ = OrbitState::ORBITING;
                accumulated_yaw_rad_ = 0.0;
                prev_yaw_ = current_yaw_;
                prev_dist_error_ = 0.0;
            }
        } else if (state_ == OrbitState::ORBITING) {
            // 1. Trượt ngang tiếp tuyến (vy)
            vy_cmd = orbit_direction_ * orbit_speed_;

            // 2. Feedforward hình học quỹ đạo (w_ff = -vy / R)
            double radius_eff = std::max(0.5, dist_snap);
            double w_ff = -vy_cmd / radius_eff;

            // 3. Feedback giữ tâm người trong khung hình
            double w_fb = 0.0;
            if (has_cx_snap) {
                double norm_error_x = (cx_snap - (fw_snap / 2.0)) / (fw_snap / 2.0);
                if (std::abs(norm_error_x) < 0.03) norm_error_x = 0.0;
                w_fb = -kp_yaw_ * norm_error_x;
            }
            w_cmd = w_ff + w_fb;

            // 4. PD giữ cự ly bán kính R
            double dist_error = dist_snap - target_distance_;
            if (std::abs(dist_error) < 0.05) dist_error = 0.0;
            double dist_derivative = (dist_error - prev_dist_error_) / 0.02;
            prev_dist_error_ = dist_error;
            vx_cmd = (kp_dist_ * dist_error) + (kd_dist_ * dist_derivative);

            vx_cmd = std::clamp(vx_cmd, -max_v_linear_, max_v_linear_);
            vy_cmd = std::clamp(vy_cmd, -max_v_linear_, max_v_linear_);
            w_cmd = std::clamp(w_cmd, -max_w_yaw_, max_w_yaw_);

            // Fallback tích phân góc quay nếu chưa nhận được odom/filtered
            if (!odom_received_) {
                accumulated_yaw_rad_ += std::abs(w_cmd) * 0.02;
                RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 3000,
                                     "Chưa nhận odom/filtered -> dùng tích phân góc ước lượng theo w_cmd.");
            }

            double target_rot = 2.0 * M_PI;
            double progress_pct = (accumulated_yaw_rad_ / target_rot) * 100.0;

            if (pub_status_->get_subscription_count() > 0) {
                auto stat_msg = std_msgs::msg::String();
                char buf[128];
                std::snprintf(buf, sizeof(buf), "ORBITING: %.1f%% (%.2f/%.2f rad) | Dist: %.2fm",
                              std::min(progress_pct, 100.0), accumulated_yaw_rad_, target_rot, dist_snap);
                stat_msg.data = buf;
                pub_status_->publish(stat_msg);
            }

            if (!continuous_orbit_ && accumulated_yaw_rad_ >= target_rot) {
                RCLCPP_INFO(this->get_logger(),
                            "HOÀN TẤT VÒNG XOAY 360 ĐỘ XUNG QUANH NGƯỜI (%.2f rad)! TỰ ĐỘNG DỪNG XE.",
                            accumulated_yaw_rad_);
                state_ = OrbitState::COMPLETED;
                publish_stop_once();
                was_active_cmd_ = false;
                return;
            }
        }

        send_velocity_commands(vx_cmd, vy_cmd, w_cmd, 0x02);
        was_active_cmd_ = true;
    }

    void send_velocity_commands(double vx, double vy, double w, int8_t robot_mode) {
        float w1 = 0, w2 = 0, w3 = 0, w4 = 0;
        compute_mecanum_speeds(vx, vy, w, w1, w2, w3, w4);

        auto twist_msg = geometry_msgs::msg::Twist();
        twist_msg.linear.x = vx;
        twist_msg.linear.y = vy;
        twist_msg.angular.z = w;
        pub_cmd_vel_twist_->publish(twist_msg);

        auto manual_msg = std_msgs::msg::Float32MultiArray();
        manual_msg.data.resize(10);
        manual_msg.data[0] = static_cast<float>(odom_x_);
        manual_msg.data[1] = static_cast<float>(odom_y_);
        manual_msg.data[2] = static_cast<float>(current_yaw_);
        manual_msg.data[3] = static_cast<float>(vx);
        manual_msg.data[4] = static_cast<float>(vy);
        manual_msg.data[5] = static_cast<float>(w);
        manual_msg.data[6] = w1;
        manual_msg.data[7] = w2;
        manual_msg.data[8] = w3;
        manual_msg.data[9] = w4;
        pub_manual_cmd_->publish(manual_msg);

        auto mode_msg = std_msgs::msg::Int8();
        mode_msg.data = robot_mode;
        pub_robot_mode_->publish(mode_msg);
    }

    void publish_stop_once() {
        send_velocity_commands(0.0, 0.0, 0.0, 0x01);
    }

    // --- SERVICE CALLBACKS ---
    void srv_start_orbit_cb(const std::shared_ptr<std_srvs::srv::Trigger::Request>,
                            std::shared_ptr<std_srvs::srv::Trigger::Response> response) {
        load_parameters();
        state_ = OrbitState::ACQUIRING_TARGET;
        accumulated_yaw_rad_ = 0.0;
        prev_yaw_ = current_yaw_;
        prev_dist_error_ = 0.0;
        has_initial_yaw_ = odom_received_;

        RCLCPP_INFO(this->get_logger(), "Đã nhận lệnh START ORBIT 360. Đang tìm và căn chỉnh mục tiêu...");
        response->success = true;
        response->message = "Bắt đầu chế độ xoay 360 độ xung quanh người";
    }

    void srv_stop_orbit_cb(const std::shared_ptr<std_srvs::srv::Trigger::Request>,
                           std::shared_ptr<std_srvs::srv::Trigger::Response> response) {
        state_ = OrbitState::IDLE;
        publish_stop_once();
        was_active_cmd_ = false;

        RCLCPP_INFO(this->get_logger(), "Đã nhận lệnh STOP ORBIT 360. Đã hãm phanh robot.");
        response->success = true;
        response->message = "Đã dừng xoay 360";
    }

    void srv_toggle_dir_cb(const std::shared_ptr<std_srvs::srv::Trigger::Request>,
                           std::shared_ptr<std_srvs::srv::Trigger::Response> response) {
        orbit_direction_ = -orbit_direction_;
        RCLCPP_INFO(this->get_logger(), "Đổi chiều xoay sang: %s",
                    (orbit_direction_ > 0 ? "Cùng chiều kim đồng hồ (CW)" : "Ngược chiều kim đồng hồ (CCW)"));
        response->success = true;
        response->message = (orbit_direction_ > 0) ? "Đổi sang CW" : "Đổi sang CCW";
    }
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    auto node = std::make_shared<PersonOrbit360Node>();
    rclcpp::spin(node);
    rclcpp::shutdown();
    return 0;
}
