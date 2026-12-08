/**
 * @file person_follow_p_node.cpp
 * @brief Node C++ thuần (Zero Python trên Pi) điều khiển Robot Mecanum bám theo người
 *        dùng bộ điều khiển P (Pure Proportional - không dùng D để tránh vọt lố / tông người):
 *        1. Giữ chân người (foot_cx / cx) luôn nằm chính giữa khung hình theo trục ngang (w_z = -Kp_yaw * err_x).
 *        2. Vùng khoảng cách an toàn 0.80m -> 1.20m:
 *           - d <= 0.80m: NGẮT XE AN TOÀN (SAFETY_STOP), chỉ chạy lại khi d >= 0.85m.
 *           - 0.80m < d <= 1.05m: Vùng giữ khoảng cách (delta_error = 0 -> vx = 0, vẫn xoay giữ chân giữa khung).
 *           - d > 1.05m: Tăng tốc êm theo luật P (giới hạn gia tốc tăng chậm, giảm tốc phanh nhanh).
 *        3. Nhúng sẵn UDP Receiver cổng 8001 nhận JSON từ Laptop.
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

double slew_toward(double current, double target, double max_step) {
    double diff = target - current;
    if (std::abs(diff) <= max_step) {
        return target;
    }
    return current + ((diff > 0.0) ? max_step : -max_step);
}

}  // namespace

class PersonFollowPNode : public rclcpp::Node {
public:
    PersonFollowPNode() : Node("person_follow_p_node") {
        // --- 1. KHAI BÁO THAM SỐ ĐIỀU KHIỂN P & AN TOÀN ---
        this->declare_parameter<int>("udp_port", 8001);
        this->declare_parameter<bool>("enable_udp_receiver", true);
        this->declare_parameter<bool>("auto_start", false);
        this->declare_parameter<double>("person_lost_timeout", 0.45);

        this->declare_parameter<double>("safety_stop_distance", 0.85);    // <= 0.85m từ đầu xe -> ngắt an toàn chống tông
        this->declare_parameter<double>("safety_resume_distance", 0.96);  // >= 0.96m mới chạy lại
        this->declare_parameter<double>("target_distance", 1.00);         // Cự ly mục tiêu từ đầu xe (m)
        this->declare_parameter<double>("dist_deadband", 0.08);           // 0.85..1.08m -> giữ khoảng cách

        this->declare_parameter<double>("kp_dist", 0.70);                 // P tiến theo khoảng cách
        this->declare_parameter<double>("kp_yaw", -0.95);                 // Phần cứng thực tế: w > 0 quay phải, w < 0 quay trái -> kp_yaw âm để khớp phi
        this->declare_parameter<double>("yaw_deadband", 0.08);            // Vùng chết tâm ngang (+/-8%)

        this->declare_parameter<double>("max_v_linear", 0.35);            // Tốc độ tiến tối đa (m/s)
        this->declare_parameter<double>("max_w_yaw", 0.65);               // Tốc độ xoay tối đa (rad/s)
        this->declare_parameter<double>("max_accel_v", 0.55);             // Tăng tốc êm (m/s^2)
        this->declare_parameter<double>("max_decel_v", 4.50);             // Phanh gắt chống trôi (m/s^2)
        this->declare_parameter<double>("max_accel_w", 1.80);             // Gia tốc xoay êm, dừng xoay gọn

        this->declare_parameter<double>("frame_width", 640.0);
        this->declare_parameter<double>("frame_height", 480.0);
        this->declare_parameter<double>("focal_length_px", 520.0);
        this->declare_parameter<double>("person_real_height", 1.65);
        this->declare_parameter<double>("min_confidence", 0.40);
        this->declare_parameter<double>("max_data_age_ms", 500.0);
        this->declare_parameter<double>("phi_deadband_rad", 0.075);       // +/-4.3 deg giữa khung hình -> đi thẳng

        load_parameters();

        // --- 2. THÔNG SỐ CƠ HỌC MECANUM (Giống robot_controller.cpp) ---
        wheel_radius_ = 0.04;
        lx_ = 0.126;
        ly_ = 0.152;
        L_ = lx_ + ly_;  // 0.278m

        // --- 3. PUBLISHERS ---
        pub_manual_cmd_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel_manual", 10);
        pub_cmd_vel_follow_ = this->create_publisher<geometry_msgs::msg::Twist>("cmd_vel_follow", 10);
        pub_robot_mode_ = this->create_publisher<std_msgs::msg::Int8>("robot_mode", 10);
        pub_status_ = this->create_publisher<std_msgs::msg::String>("follow/status", 10);
        pub_person_detected_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("vision/person_detected", 10);

        // --- 4. SUBSCRIBERS ---
        sub_person_detection_ = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "vision/person_detected", 10,
            std::bind(&PersonFollowPNode::person_detection_cb, this, std::placeholders::_1));

        sub_odom_ = this->create_subscription<nav_msgs::msg::Odometry>(
            "odom/filtered", 10,
            std::bind(&PersonFollowPNode::odom_cb, this, std::placeholders::_1));

        // --- 5. SERVICES ---
        srv_start_ = this->create_service<std_srvs::srv::Trigger>(
            "follow/start",
            std::bind(&PersonFollowPNode::srv_start_cb, this, std::placeholders::_1, std::placeholders::_2));

        srv_stop_ = this->create_service<std_srvs::srv::Trigger>(
            "follow/stop",
            std::bind(&PersonFollowPNode::srv_stop_cb, this, std::placeholders::_1, std::placeholders::_2));

        // --- 6. UDP RECEIVER ---
        if (enable_udp_receiver_) {
            start_udp_receiver();
        }

        // --- 7. VÒNG LẶP 50Hz ---
        timer_ = this->create_wall_timer(20ms, std::bind(&PersonFollowPNode::control_loop, this));

        RCLCPP_INFO(this->get_logger(), "=======================================================");
        RCLCPP_INFO(this->get_logger(), " Node Person Follow P-Controller (Pure C++ + UDP %d)", udp_port_);
        RCLCPP_INFO(this->get_logger(), " Bám chân giữa khung | Ngắt xe <= %.2fm | Giữ <= %.2fm",
                    safety_stop_distance_, target_distance_ + dist_deadband_);
        RCLCPP_INFO(this->get_logger(), " auto_start=%s | Dịch vụ: follow/start, follow/stop",
                    auto_start_ ? "true" : "false");
        RCLCPP_INFO(this->get_logger(), "=======================================================");
    }

    ~PersonFollowPNode() override {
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
    enum class FollowState { IDLE, FOLLOWING, SAFETY_STOP };

    // Parameters
    int udp_port_ = 8001;
    bool enable_udp_receiver_ = true;
    bool auto_start_ = false;
    std::atomic<bool> remote_auto_allowed_{false};
    double person_lost_timeout_ = 1.5;

    double safety_stop_distance_ = 0.85;
    double safety_resume_distance_ = 0.96;
    double target_distance_ = 1.00;
    double dist_deadband_ = 0.08;

    double kp_dist_ = 0.70;
    double kp_yaw_ = -0.95;
    double yaw_deadband_ = 0.08;

    double max_v_linear_ = 0.35;
    double max_w_yaw_ = 0.65;
    double max_accel_v_ = 0.55;
    double max_decel_v_ = 1.50;
    double max_accel_w_ = 1.60;

    double frame_width_ = 640.0;
    double frame_height_ = 480.0;
    double focal_length_px_ = 520.0;
    double person_real_height_ = 1.65;
    double min_confidence_ = 0.40;
    double max_data_age_ms_ = 500.0;
    double phi_deadband_rad_ = 0.075;

    // Kinematics
    double wheel_radius_ = 0.04;
    double lx_ = 0.126;
    double ly_ = 0.152;
    double L_ = 0.278;

    // Control state
    std::atomic<FollowState> state_{FollowState::IDLE};
    bool was_active_cmd_ = false;
    double curr_vx_ = 0.0;
    double curr_w_ = 0.0;
    double filtered_phi_ = 0.0;

    // Odom state (pass-through cho cmd_vel_manual)
    double odom_x_ = 0.0, odom_y_ = 0.0, current_yaw_ = 0.0;

    // Detection state (bảo vệ bằng det_mutex_)
    std::mutex det_mutex_;
    bool person_found_ = false;
    bool has_visual_cx_ = true;
    bool has_phi_rad_ = false;
    double foot_cx_ = 320.0;
    double foot_cy_ = 440.0;
    double phi_rad_ = 0.0;
    double confidence_ = 0.0;
    int track_id_ = -1;
    bool has_last_frame_id_ = false;
    uint16_t last_frame_id_ = 0;
    int64_t last_valid_rx_ms_ = 0;
    double box_w_ = 0.0;
    double box_h_ = 0.0;
    double estimated_distance_ = 0.0;
    double speed_scale_ = 1.0;
    bool hard_stop_ = false;
    rclcpp::Time last_detection_time_{0, 0, RCL_ROS_TIME};
    std::chrono::steady_clock::time_point last_udp_publish_time_{};
    std::chrono::steady_clock::time_point last_mode_bcast_time_{};

    // UDP socket
    int udp_sock_ = -1;
    std::atomic<bool> udp_running_{false};
    std::thread udp_thread_;

    // ROS interfaces
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_manual_cmd_;
    rclcpp::Publisher<geometry_msgs::msg::Twist>::SharedPtr pub_cmd_vel_follow_;
    rclcpp::Publisher<std_msgs::msg::Int8>::SharedPtr pub_robot_mode_;
    rclcpp::Publisher<std_msgs::msg::String>::SharedPtr pub_status_;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_person_detected_;

    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_person_detection_;
    rclcpp::Subscription<nav_msgs::msg::Odometry>::SharedPtr sub_odom_;

    rclcpp::Service<std_srvs::srv::Trigger>::SharedPtr srv_start_;
    rclcpp::Service<std_srvs::srv::Trigger>::SharedPtr srv_stop_;

    rclcpp::TimerBase::SharedPtr timer_;

    void load_parameters() {
        this->get_parameter("udp_port", udp_port_);
        this->get_parameter("enable_udp_receiver", enable_udp_receiver_);
        this->get_parameter("auto_start", auto_start_);
        this->get_parameter("person_lost_timeout", person_lost_timeout_);
        this->get_parameter("safety_stop_distance", safety_stop_distance_);
        this->get_parameter("safety_resume_distance", safety_resume_distance_);
        this->get_parameter("target_distance", target_distance_);
        this->get_parameter("dist_deadband", dist_deadband_);
        this->get_parameter("kp_dist", kp_dist_);
        this->get_parameter("kp_yaw", kp_yaw_);
        this->get_parameter("yaw_deadband", yaw_deadband_);
        this->get_parameter("max_v_linear", max_v_linear_);
        this->get_parameter("max_w_yaw", max_w_yaw_);
        this->get_parameter("max_accel_v", max_accel_v_);
        this->get_parameter("max_decel_v", max_decel_v_);
        this->get_parameter("max_accel_w", max_accel_w_);
        this->get_parameter("frame_width", frame_width_);
        this->get_parameter("frame_height", frame_height_);
        this->get_parameter("focal_length_px", focal_length_px_);
        this->get_parameter("person_real_height", person_real_height_);
        this->get_parameter("min_confidence", min_confidence_);
        this->get_parameter("max_data_age_ms", max_data_age_ms_);
        this->get_parameter("phi_deadband_rad", phi_deadband_rad_);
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
        udp_thread_ = std::thread(&PersonFollowPNode::udp_receiver_loop, this);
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

    void broadcast_mode_to_app(bool is_auto) {
        int sock = socket(AF_INET, SOCK_DGRAM, 0);
        if (sock < 0) {
            return;
        }
        int bcast = 1;
        setsockopt(sock, SOL_SOCKET, SO_BROADCAST, &bcast, sizeof(bcast));
        const std::string payload = is_auto ? "BTN:AUTO_MODE:AUTO:PI" : "BTN:AUTO_MODE:MANUAL:PI";

        const char* targets[] = {"255.255.255.255", "192.168.2.255"};
        for (const char* ip : targets) {
            sockaddr_in dst{};
            dst.sin_family = AF_INET;
            dst.sin_port = htons(5005);
            if (inet_pton(AF_INET, ip, &dst.sin_addr) == 1) {
                sendto(sock, payload.c_str(), payload.size(), 0,
                       reinterpret_cast<sockaddr*>(&dst), sizeof(dst));
            }
        }
        close(sock);
    }

    void process_udp_json(const std::string& json) {
        // --- 0. Kiểm tra lệnh BẬT/TẮT quyền AUTO từ App Android hoặc Tay cầm ---
        bool auto_en_val = true;
        if (extract_json_bool(json, "auto_enable", auto_en_val)) {
            if (!auto_en_val) {
                remote_auto_allowed_.store(false);
                state_.store(FollowState::IDLE);
                broadcast_mode_to_app(false);
                RCLCPP_INFO(this->get_logger(), "[Remote/App] Đã TẮT quyền Auto -> Dừng bám và nhường quyền Manual.");
                return;
            } else {
                remote_auto_allowed_.store(true);
                if (state_.load() == FollowState::IDLE) {
                    state_.store(FollowState::FOLLOWING);
                }
                broadcast_mode_to_app(true);
                RCLCPP_INFO(this->get_logger(), "[Remote/App] Đã BẬT quyền Auto -> Cho phép bám theo người!");
                if (json.find("distance") == std::string::npos) {
                    return;
                }
            }
        }
        // --- 1. Đọc Target State chuẩn Mục 3.4 (hỗ trợ cả alias JSON của Trí) ---
        double fid_val = -1.0;
        bool has_fid = extract_json_double(json, "frame_id", fid_val);
        double ts_ms_val = -1.0;
        bool has_ts_ms = extract_json_double(json, "capture_ts_ms", ts_ms_val) ||
                         extract_json_double(json, "timestamp_ms", ts_ms_val) ||
                         extract_json_double(json, "timestamp", ts_ms_val);

        bool valid_flag = true;
        bool has_valid_key = extract_json_bool(json, "valid", valid_flag);

        double conf_val = 1.0;
        bool has_conf = extract_json_double(json, "confidence", conf_val) ||
                        extract_json_double(json, "conf", conf_val) ||
                        extract_json_double(json, "score", conf_val);

        double track_id_val = -1.0;
        extract_json_double(json, "track_id", track_id_val);

        double dist_cm = -1.0;
        double dist_m = -1.0;
        bool has_dist_cm = extract_json_double(json, "distance_cm", dist_cm);
        bool has_dist_m = extract_json_double(json, "distance_m", dist_m) ||
                          extract_json_double(json, "distance", dist_m);
        if (has_dist_cm && dist_m <= 0.0) {
            dist_m = (dist_cm > 0.0) ? (dist_cm / 100.0) : 0.0;
        }

        bool found = true;
        bool has_found_key = extract_json_bool(json, "found", found);

        double fw = 0.0, fh = 0.0;
        bool has_fw = extract_json_double(json, "frame_w", fw) || extract_json_double(json, "frame_width", fw);
        bool has_fh = extract_json_double(json, "frame_h", fh) || extract_json_double(json, "frame_height", fh);

        // Ưu tiên u / foot_cx, fallback về cx / center_x / x_px
        double cx = -1.0;
        bool has_cx = extract_json_double(json, "u", cx) ||
                      extract_json_double(json, "foot_cx", cx) ||
                      extract_json_double(json, "cx", cx) ||
                      extract_json_double(json, "center_x", cx) ||
                      extract_json_double(json, "x_px", cx);

        double cy = 240.0;
        if (!extract_json_double(json, "v_b", cy) &&
            !extract_json_double(json, "foot_cy", cy) &&
            !extract_json_double(json, "cy", cy)) {
            extract_json_double(json, "center_y", cy);
        }

        double phi_rad = 0.0;
        bool has_phi = extract_json_double(json, "phi_rad", phi_rad) ||
                       extract_json_double(json, "phi", phi_rad);
        double angle_deg = 0.0;
        bool has_angle = extract_json_double(json, "angle_deg", angle_deg);

        double bw = 100.0;
        if (!extract_json_double(json, "box_w", bw)) {
            extract_json_double(json, "w", bw);
        }

        double bh = 200.0;
        bool has_bh = extract_json_double(json, "box_h", bh) || extract_json_double(json, "h", bh);

        if (!has_dist_cm && !has_dist_m && !has_found_key && !has_cx && !has_bh) {
            return;
        }

        // --- 2. Kiểm tra tuổi dữ liệu (timestamp) & Frame ID chống gói cũ / trễ ---
        const int64_t now_steady_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();

        if (has_ts_ms && ts_ms_val > 0.0 && ts_ms_val < 1e11) {
            // Chỉ kiểm tra độ trễ nếu timestamp dạng steady_clock nội bộ (< 1e11),
            // tránh lỗi lệch đồng hồ hệ thống giữa Laptop Windows và Pi làm rơi gói tin!
            double age_ms = static_cast<double>(now_steady_ms) - ts_ms_val;
            if (age_ms > max_data_age_ms_ || age_ms < -5000.0) {
                RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                                     "[UDP %d] Bỏ gói quá cũ: age=%.0fms (> %.0fms)",
                                     udp_port_, age_ms, max_data_age_ms_);
                return;
            }
        }

        if (has_fid && fid_val >= 0.0) {
            uint16_t fid = static_cast<uint16_t>(static_cast<uint32_t>(fid_val) & 0xFFFFU);
            std::lock_guard<std::mutex> lock(det_mutex_);
            if (has_last_frame_id_ && (now_steady_ms - last_valid_rx_ms_) < 2000) {
                int16_t diff = static_cast<int16_t>(fid - last_frame_id_);
                if (diff < 0) {
                    return;  // Gói đến muộn (out-of-order)
                }
            }
            last_frame_id_ = fid;
            has_last_frame_id_ = true;
            last_valid_rx_ms_ = now_steady_ms;
        }

        double eff_fw = (has_fw && fw > 50.0) ? fw : frame_width_;
        double eff_fh = (has_fh && fh > 50.0) ? fh : frame_height_;

        if (!has_cx && has_angle) {
            cx = (eff_fw / 2.0) + (angle_deg / 30.0) * (eff_fw / 2.0);
            has_cx = true;
        }

        if (!has_phi && has_cx) {
            phi_rad = std::atan2((eff_fw / 2.0) - cx, focal_length_px_);
            has_phi = true;
        }

        if (dist_m <= 0.0 && has_bh && bh > 20.0) {
            dist_m = (focal_length_px_ * person_real_height_) / bh;
        }

        bool valid_found = found && (!has_valid_key || valid_flag) &&
                           (!has_conf || conf_val >= min_confidence_) &&
                           ((dist_m > 0.05) || (has_bh && bh > 20.0));
        if (!has_found_key && !has_valid_key) {
            valid_found = (dist_m > 0.05);
        }

        // Đọc vùng an toàn tốc độ (GREEN / YELLOW / RED) từ Laptop detect
        double speed_scale_val = 1.0;
        extract_json_double(json, "speed_scale", speed_scale_val);
        speed_scale_val = std::clamp(speed_scale_val, 0.0, 1.0);
        bool hard_stop_val = false;
        extract_json_bool(json, "hard_stop", hard_stop_val);
        if (json.find("\"RED\"") != std::string::npos) {
            hard_stop_val = true;
            speed_scale_val = 0.0;
        } else if (json.find("\"YELLOW\"") != std::string::npos) {
            speed_scale_val = std::min(speed_scale_val, 0.25);
        }

        {
            std::lock_guard<std::mutex> lock(det_mutex_);
            if (has_fw && fw > 50.0) frame_width_ = fw;
            if (has_fh && fh > 50.0) frame_height_ = fh;

            person_found_ = valid_found;
            confidence_ = conf_val;
            track_id_ = static_cast<int>(track_id_val);
            hard_stop_ = hard_stop_val;
            speed_scale_ = speed_scale_val;
            if (hard_stop_val) {
                last_detection_time_ = this->now();
                if (dist_m > 0.01) {
                    estimated_distance_ = dist_m;
                }
            } else if (valid_found) {
                has_visual_cx_ = (has_cx && cx >= 0.0);
                has_phi_rad_ = has_phi;
                foot_cx_ = has_visual_cx_ ? cx : (eff_fw / 2.0);
                foot_cy_ = cy;
                phi_rad_ = phi_rad;
                box_w_ = bw;
                box_h_ = bh;
                if (dist_m > 0.05) {
                    estimated_distance_ = dist_m;
                }
                last_detection_time_ = this->now();
            }
            last_udp_publish_time_ = std::chrono::steady_clock::now();
        }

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
                             "[UDP %d] valid=%d ID=%d conf=%.2f | d=%.2fm | phi=%.2frad | u=%.1f",
                             udp_port_, valid_found ? 1 : 0, static_cast<int>(track_id_val),
                             conf_val, std::max(0.0, dist_m), phi_rad, has_cx ? cx : -1.0);
    }

    void person_detection_cb(const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
        if (msg->data.size() < 5) {
            return;
        }
        std::lock_guard<std::mutex> lock(det_mutex_);
        auto since_udp = std::chrono::duration<double>(
            std::chrono::steady_clock::now() - last_udp_publish_time_).count();
        if (enable_udp_receiver_ && since_udp < 0.05) {
            return;
        }

        person_found_ = (msg->data[0] > 0.5f);
        if (person_found_) {
            has_visual_cx_ = (msg->data[1] >= 0.0f);
            foot_cx_ = has_visual_cx_ ? msg->data[1] : (frame_width_ / 2.0);
            foot_cy_ = msg->data[2];
            box_w_ = msg->data[3];
            box_h_ = msg->data[4];
            if (msg->data.size() >= 6 && msg->data[5] > 0.05f) {
                estimated_distance_ = msg->data[5];
            } else if (box_h_ > 20.0) {
                estimated_distance_ = (focal_length_px_ * person_real_height_) / box_h_;
            }
            last_detection_time_ = this->now();
        }
    }

    void odom_cb(const nav_msgs::msg::Odometry::SharedPtr msg) {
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
    }

    void compute_mecanum_speeds(double vx, double vy, double w, float& w1, float& w2, float& w3, float& w4) {
        w1 = static_cast<float>((vx + vy - w * L_) / wheel_radius_);  // M1: Trái sau
        w2 = static_cast<float>((vx - vy - w * L_) / wheel_radius_);  // M2: Trái trước
        w3 = static_cast<float>((vx - vy + w * L_) / wheel_radius_);  // M3: Phải sau
        w4 = static_cast<float>((vx + vy + w * L_) / wheel_radius_);  // M4: Phải trước
    }

    void publish_status_text(const char* text) {
        if (pub_status_->get_subscription_count() > 0) {
            auto msg = std_msgs::msg::String();
            msg.data = text;
            pub_status_->publish(msg);
        }
    }

    void control_loop() {
        constexpr double dt = 0.02;  // 50Hz

        bool found_snap = false;
        bool has_cx_snap = false;
        bool has_phi_snap = false;
        bool hard_stop_snap = false;
        double speed_scale_snap = 1.0;
        double cx_snap = 320.0;
        double phi_snap = 0.0;
        double fw_snap = 640.0;
        double dist_snap = 0.0;
        rclcpp::Time last_det_snap{0, 0, RCL_ROS_TIME};
        {
            std::lock_guard<std::mutex> lock(det_mutex_);
            found_snap = person_found_;
            has_cx_snap = has_visual_cx_;
            has_phi_snap = has_phi_rad_;
            hard_stop_snap = hard_stop_;
            speed_scale_snap = speed_scale_;
            cx_snap = foot_cx_;
            phi_snap = phi_rad_;
            fw_snap = frame_width_;
            dist_snap = estimated_distance_;
            last_det_snap = last_detection_time_;
        }

        // Định kỳ 1.5s đồng bộ trạng thái AUTO / MANUAL sang App Android qua UDP 5005
        auto steady_now = std::chrono::steady_clock::now();
        if (std::chrono::duration<double>(steady_now - last_mode_bcast_time_).count() >= 1.5) {
            last_mode_bcast_time_ = steady_now;
            bool is_auto_now = remote_auto_allowed_.load() && (state_.load() != FollowState::IDLE);
            broadcast_mode_to_app(is_auto_now);
        }

        auto now = this->now();
        bool has_valid_time = (last_det_snap.nanoseconds() > 0);
        bool is_fresh = has_valid_time && ((now - last_det_snap).seconds() < person_lost_timeout_);

        if (auto_start_ && remote_auto_allowed_.load() && state_.load() == FollowState::IDLE && is_fresh && found_snap) {
            state_.store(FollowState::FOLLOWING);
            curr_vx_ = 0.0;
            curr_w_ = 0.0;
            broadcast_mode_to_app(true);
            RCLCPP_INFO(this->get_logger(), "[Auto-Start] Phát hiện chân người -> Bắt đầu bám theo (P-Control)!");
        }

        if (state_.load() == FollowState::IDLE || !remote_auto_allowed_.load()) {
            if (was_active_cmd_) {
                publish_stop_once();
                was_active_cmd_ = false;
            }
            curr_vx_ = 0.0;
            curr_w_ = 0.0;
            filtered_phi_ = 0.0;
            publish_status_text("IDLE: STOPPED (MANUAL/PAUSED)");
            return;
        }

        // VÙNG ĐỎ (RED) từ bộ detect: Người quá gần (2cm..90cm) / chân bị cắt / không đo được -> ĐỨNG YÊN 100%!
        if (is_fresh && hard_stop_snap) {
            if (was_active_cmd_) {
                publish_stop_once();
                was_active_cmd_ = false;
            }
            curr_vx_ = 0.0;
            curr_w_ = 0.0;
            filtered_phi_ = 0.0;
            publish_status_text("RED_STOP: QUA GAN / NGUY HIEM - DUNG YEN!");
            RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                                 "RED STOP: Vùng ĐỎ (d=%.2fm) -> Khóa phanh ĐỨNG YÊN chống tông!", dist_snap);
            return;
        }

        // Mất dấu người quá thời gian cho phép -> Dừng xe an toàn
        if (!is_fresh || !found_snap) {
            if (was_active_cmd_) {
                publish_stop_once();
                was_active_cmd_ = false;
            }
            curr_vx_ = 0.0;
            curr_w_ = 0.0;
            filtered_phi_ = 0.0;
            publish_status_text("LOST_TARGET: STOPPED");
            return;
        }

        // Kiểm tra ngưỡng ngắt an toàn <= 0.85m (có trễ hồi phục >= 0.96m chống giật)
        if (state_.load() == FollowState::FOLLOWING && dist_snap <= safety_stop_distance_) {
            state_.store(FollowState::SAFETY_STOP);
            publish_stop_once();
            was_active_cmd_ = false;
            curr_vx_ = 0.0;
            curr_w_ = 0.0;
            filtered_phi_ = 0.0;
            RCLCPP_WARN(this->get_logger(),
                        "SAFETY STOP: Khoảng cách %.2fm <= %.2fm -> Ngắt xe an toàn!",
                        dist_snap, safety_stop_distance_);
            publish_status_text("SAFETY_STOP: <= 0.85m");
            return;
        }

        if (state_.load() == FollowState::SAFETY_STOP) {
            if (dist_snap >= safety_resume_distance_) {
                state_.store(FollowState::FOLLOWING);
                RCLCPP_INFO(this->get_logger(),
                            "An toàn trở lại (%.2fm >= %.2fm) -> Tiếp tục bám theo.",
                            dist_snap, safety_resume_distance_);
            } else {
                if (was_active_cmd_) {
                    publish_stop_once();
                    was_active_cmd_ = false;
                }
                curr_vx_ = 0.0;
                curr_w_ = 0.0;
                filtered_phi_ = 0.0;
                char buf[96];
                std::snprintf(buf, sizeof(buf), "SAFETY_STOP: Dist %.2fm (<= %.2fm)", dist_snap, safety_stop_distance_);
                publish_status_text(buf);
                return;
            }
        }

        // --- BỘ ĐIỀU KHIỂN P MƯỢT (Lọc thông thấp phi + vùng chết trơn + giảm tốc theo màu VÀNG) ---
        double w_target = 0.0;
        double align_err_norm = 0.0;
        if (has_phi_snap) {
            filtered_phi_ += 0.25 * (phi_snap - filtered_phi_);
            double phi_abs = std::abs(filtered_phi_);
            double phi_err = 0.0;
            if (phi_abs > phi_deadband_rad_) {
                double sign = (filtered_phi_ > 0.0) ? 1.0 : -1.0;
                phi_err = sign * (phi_abs - phi_deadband_rad_);
            }
            w_target = std::clamp(kp_yaw_ * phi_err, -max_w_yaw_, max_w_yaw_);
            align_err_norm = std::min(1.0, std::abs(phi_err) / 0.55);
        } else if (has_cx_snap) {
            double norm_err_x = (cx_snap - (fw_snap / 2.0)) / (fw_snap / 2.0);
            filtered_phi_ += 0.25 * ((-norm_err_x * 0.5) - filtered_phi_);
            double err_abs = std::abs(norm_err_x);
            double x_err = 0.0;
            if (err_abs > yaw_deadband_) {
                double sign = (norm_err_x > 0.0) ? 1.0 : -1.0;
                x_err = sign * (err_abs - yaw_deadband_);
            }
            w_target = std::clamp(-kp_yaw_ * x_err, -max_w_yaw_, max_w_yaw_);
            align_err_norm = std::abs(x_err);
        }

        double hold_upper = target_distance_ + dist_deadband_;  // Mặc định 1.08m
        double eff_err = std::max(0.0, dist_snap - hold_upper); // <= 1.08m -> delta_error = 0 -> vx = 0
        double vx_target = std::clamp(kp_dist_ * eff_err, 0.0, max_v_linear_);

        // Ưu tiên xoay chân người về giữa khung trước khi tiến nhanh
        double align_scale = std::clamp(1.0 - 0.65 * align_err_norm, 0.30, 1.0);
        vx_target *= align_scale;

        // VÙNG VÀNG (speed_scale < 0.90): Nhận diện khó / áp sát -> Giảm tốc RẤT CHẬM (tối đa 0.08 m/s)
        bool is_yellow_zone = (speed_scale_snap < 0.90);
        if (is_yellow_zone) {
            vx_target = std::min(vx_target * speed_scale_snap, 0.08);
            w_target = std::clamp(w_target * 0.65, -0.35, 0.35);
            if (vx_target > 0.01 && vx_target < 0.05) {
                vx_target = 0.05;
            }
        } else {
            // Bơm lực tối thiểu thắng ma sát tĩnh cho bánh Mecanum ở vùng XANH
            if (vx_target > 0.01 && vx_target < 0.09) {
                vx_target = 0.09;
            }
        }
        bool robot_rolling = (vx_target > 0.05 || curr_vx_ > 0.05);
        if (!robot_rolling && std::abs(w_target) > 0.03 && std::abs(w_target) < 0.22) {
            w_target = (w_target > 0.0) ? 0.22 : -0.22;
        }

        // Giới hạn gia tốc tăng chậm, giảm tốc / phanh gắt để không trôi tông người
        if (eff_err == 0.0) {
            curr_vx_ = 0.0; // Vào vùng giữ khoảng cách -> cắt tốc độ tiến NGAY LẬP TỨC, không trôi!
        } else {
            double v_step = (vx_target > curr_vx_) ? (max_accel_v_ * dt) : (max_decel_v_ * dt);
            curr_vx_ = slew_toward(curr_vx_, vx_target, v_step);
        }
        curr_w_ = slew_toward(curr_w_, w_target, max_accel_w_ * dt);

        if (w_target == 0.0 && std::abs(curr_w_) < 0.03) {
            curr_w_ = 0.0;
        }

        if (curr_vx_ == 0.0 && curr_w_ == 0.0) {
            // Đứng trong vùng giữ mục tiêu -> gửi 0x01 để robot_controller khóa phanh điện 4 bánh
            send_velocity_commands(0.0, 0.0, 0.0, 0x01);
        } else {
            send_velocity_commands(curr_vx_, 0.0, curr_w_, 0x02);
        }
        was_active_cmd_ = true;

        char buf[128];
        std::snprintf(buf, sizeof(buf),
                      "%s: d=%.2fm | vx=%.2fm/s | w=%.2frad/s | phi=%.2frad",
                      is_yellow_zone ? "FOLLOW_SLOW(YELLOW)" : "FOLLOW",
                      dist_snap, curr_vx_, curr_w_, phi_snap);
        publish_status_text(buf);
        RCLCPP_INFO_THROTTLE(this->get_logger(), *this->get_clock(), 1000, "%s", buf);
    }

    void send_velocity_commands(double vx, double vy, double w, int8_t robot_mode) {
        float w1 = 0, w2 = 0, w3 = 0, w4 = 0;
        compute_mecanum_speeds(vx, vy, w, w1, w2, w3, w4);

        auto twist_msg = geometry_msgs::msg::Twist();
        twist_msg.linear.x = vx;
        twist_msg.linear.y = vy;
        twist_msg.angular.z = w;
        pub_cmd_vel_follow_->publish(twist_msg);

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

    void srv_start_cb(const std::shared_ptr<std_srvs::srv::Trigger::Request>,
                      std::shared_ptr<std_srvs::srv::Trigger::Response> response) {
        load_parameters();
        remote_auto_allowed_.store(true);
        state_.store(FollowState::FOLLOWING);
        curr_vx_ = 0.0;
        curr_w_ = 0.0;
        filtered_phi_ = 0.0;
        broadcast_mode_to_app(true);
        RCLCPP_INFO(this->get_logger(), "Đã nhận lệnh START FOLLOW (P-Control bám chân giữa khung).");
        response->success = true;
        response->message = "Bắt đầu bám người bằng bộ điều khiển P";
    }

    void srv_stop_cb(const std::shared_ptr<std_srvs::srv::Trigger::Request>,
                     std::shared_ptr<std_srvs::srv::Trigger::Response> response) {
        remote_auto_allowed_.store(false);
        state_.store(FollowState::IDLE);
        curr_vx_ = 0.0;
        curr_w_ = 0.0;
        filtered_phi_ = 0.0;
        publish_stop_once();
        broadcast_mode_to_app(false);
        was_active_cmd_ = false;
        RCLCPP_INFO(this->get_logger(), "Đã nhận lệnh STOP FOLLOW. Đã hãm phanh robot.");
        response->success = true;
        response->message = "Đã dừng bám người";
    }
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    auto node = std::make_shared<PersonFollowPNode>();
    rclcpp::spin(node);
    rclcpp::shutdown();
    return 0;
}
