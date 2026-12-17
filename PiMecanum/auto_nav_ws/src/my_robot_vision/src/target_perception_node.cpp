/**
 * @file target_perception_node.cpp
 * @brief Node nhận thức mục tiêu duy nhất (UDP 8001 JSON -> /perception/target_state).
 *        Tách hoàn toàn tầng Perception khỏi tầng Điều khiển (cinematic_controller_node),
 *        sẵn sàng cắm thêm subscriber /scan (LaserScan) để làm Camera-LiDAR Fusion.
 */

#include <rclcpp/rclcpp.hpp>
#include <sensor_msgs/msg/laser_scan.hpp>
#include <std_msgs/msg/bool.hpp>
#include <std_msgs/msg/float32_multi_array.hpp>

#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <cctype>
#include <cerrno>
#include <chrono>
#include <cmath>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>

namespace {

bool find_json_value_pos(const std::string& json, const std::string& key, size_t& val_pos) {
    const std::string pattern = "\"" + key + "\"";
    size_t pos = 0;
    while ((pos = json.find(pattern, pos)) != std::string::npos) {
        size_t p = pos + pattern.size();
        while (p < json.size() && std::isspace(static_cast<unsigned char>(json[p]))) ++p;
        if (p < json.size() && json[p] == ':') {
            ++p;
            while (p < json.size() && std::isspace(static_cast<unsigned char>(json[p]))) ++p;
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
    if (!find_json_value_pos(json, key, p)) return false;
    if (json.compare(p, 4, "null") == 0) return false;
    const char* start = json.c_str() + p;
    char* end = nullptr;
    const double v = std::strtod(start, &end);
    if (end == start || !std::isfinite(v)) return false;
    out = v;
    return true;
}

bool extract_json_bool(const std::string& json, const std::string& key, bool& out) {
    size_t p = 0;
    if (!find_json_value_pos(json, key, p)) return false;
    if (json.compare(p, 4, "true") == 0)  { out = true;  return true; }
    if (json.compare(p, 5, "false") == 0) { out = false; return true; }
    double num = 0.0;
    if (extract_json_double(json, key, num)) {
        out = (num > 0.5);
        return true;
    }
    return false;
}

}  // namespace

class TargetPerceptionNode : public rclcpp::Node {
public:
    TargetPerceptionNode() : Node("target_perception_node") {
        udp_port_           = this->declare_parameter<int>("udp_port", 8001);
        frame_width_        = this->declare_parameter<double>("frame_width", 640.0);
        frame_height_       = this->declare_parameter<double>("frame_height", 480.0);
        focal_length_px_    = this->declare_parameter<double>("focal_length_px", 520.0);
        person_real_height_ = this->declare_parameter<double>("person_real_height", 1.65);
        min_confidence_     = this->declare_parameter<double>("min_confidence", 0.40);
        max_data_age_ms_    = this->declare_parameter<double>("max_data_age_ms", 500.0);

        // Hook mở rộng cho Camera-LiDAR Fusion trong tương lai
        enable_lidar_fusion_ = this->declare_parameter<bool>("enable_lidar_fusion", false);
        lidar_scan_topic_    = this->declare_parameter<std::string>("lidar_scan_topic", "/scan");

        // Publishers chuẩn
        pub_target_state_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("/perception/target_state", 10);
        pub_remote_auto_  = this->create_publisher<std_msgs::msg::Bool>("/perception/remote_auto_enable", 10);
        // Tương thích ngược cho công cụ/script cũ
        pub_person_legacy_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("vision/person_detected", 10);

        if (enable_lidar_fusion_) {
            sub_lidar_ = this->create_subscription<sensor_msgs::msg::LaserScan>(
                lidar_scan_topic_, rclcpp::SensorDataQoS(),
                std::bind(&TargetPerceptionNode::lidar_cb, this, std::placeholders::_1));
            RCLCPP_INFO(this->get_logger(), "Camera-LiDAR Fusion hook enabled on topic '%s'",
                        lidar_scan_topic_.c_str());
        }

        start_udp_receiver();

        RCLCPP_INFO(this->get_logger(),
                    "TargetPerceptionNode ready: UDP :%d -> /perception/target_state (LiDAR fusion=%s)",
                    udp_port_, enable_lidar_fusion_ ? "ON" : "OFF");
    }

    ~TargetPerceptionNode() override {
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
    void lidar_cb(const sensor_msgs::msg::LaserScan::SharedPtr msg) {
        std::lock_guard<std::mutex> lk(lidar_mutex_);
        latest_scan_ = msg;
        latest_scan_tp_ = std::chrono::steady_clock::now();
    }

    // Hook kết hợp khoảng cách LiDAR 2D theo góc phương vị phi_rad (nếu enable_lidar_fusion = true)
    void fuse_lidar_distance(double phi_rad, double& dist_m) {
        if (!enable_lidar_fusion_) return;
        sensor_msgs::msg::LaserScan::SharedPtr scan;
        {
            std::lock_guard<std::mutex> lk(lidar_mutex_);
            if (!latest_scan_) return;
            const auto age_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
                std::chrono::steady_clock::now() - latest_scan_tp_).count();
            if (age_ms > 500) return;
            scan = latest_scan_;
        }
        if (scan->angle_increment <= 0.0f || scan->ranges.empty()) return;

        // Lấy khoảng cách nhỏ nhất hợp lệ trong quạt +/-5 độ quanh phi_rad
        constexpr double half_window_rad = 0.087;
        const int idx_min = std::max(0, static_cast<int>(std::floor((phi_rad - half_window_rad - scan->angle_min) / scan->angle_increment)));
        const int idx_max = std::min(static_cast<int>(scan->ranges.size()) - 1,
                                     static_cast<int>(std::ceil((phi_rad + half_window_rad - scan->angle_min) / scan->angle_increment)));
        double best_r = -1.0;
        for (int i = idx_min; i <= idx_max; ++i) {
            const float r = scan->ranges[static_cast<size_t>(i)];
            if (std::isfinite(r) && r >= scan->range_min && r <= scan->range_max) {
                if (best_r < 0.0 || r < best_r) best_r = r;
            }
        }
        if (best_r > 0.05) {
            dist_m = best_r;
        }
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
        udp_thread_ = std::thread(&TargetPerceptionNode::udp_receiver_loop, this);
    }

    void udp_receiver_loop() {
        char buf[4096];
        while (udp_running_ && rclcpp::ok()) {
            sockaddr_in sender{};
            socklen_t slen = sizeof(sender);
            const ssize_t n = recvfrom(udp_sock_, buf, sizeof(buf) - 1, 0,
                                       reinterpret_cast<sockaddr*>(&sender), &slen);
            if (n <= 0) {
                if (!udp_running_ || udp_sock_ < 0) break;
                continue;
            }
            buf[n] = '\0';
            process_udp_json(std::string(buf, static_cast<size_t>(n)));
        }
    }

    void process_udp_json(const std::string& json) {
        // 1. Chuyển tiếp lệnh auto_enable (từ App / tay cầm bắn vào UDP 8001) sang cinematic_controller_node
        bool auto_en_val = false;
        if (extract_json_bool(json, "auto_enable", auto_en_val)) {
            auto msg = std_msgs::msg::Bool();
            msg.data = auto_en_val;
            pub_remote_auto_->publish(msg);
            if (json.find("distance") == std::string::npos &&
                json.find("found") == std::string::npos &&
                json.find("\"u\"") == std::string::npos) {
                return;
            }
        }

        // 2. Parse đầy đủ các trường JSON chuẩn (kèm alias cũ)
        double fid_val = -1.0;
        const bool has_fid = extract_json_double(json, "frame_id", fid_val);
        double ts_ms_val = -1.0;
        const bool has_ts_ms = extract_json_double(json, "capture_ts_ms", ts_ms_val) ||
                               extract_json_double(json, "timestamp_ms", ts_ms_val) ||
                               extract_json_double(json, "timestamp", ts_ms_val);

        bool valid_flag = true;
        const bool has_valid_key = extract_json_bool(json, "valid", valid_flag);

        double conf_val = 1.0;
        const bool has_conf = extract_json_double(json, "confidence", conf_val) ||
                              extract_json_double(json, "conf", conf_val) ||
                              extract_json_double(json, "score", conf_val);

        double track_id_val = -1.0;
        extract_json_double(json, "track_id", track_id_val);

        double dist_cm = -1.0, dist_m = -1.0;
        const bool has_dist_cm = extract_json_double(json, "distance_cm", dist_cm);
        const bool has_dist_m  = extract_json_double(json, "distance_m", dist_m) ||
                                 extract_json_double(json, "distance", dist_m);
        if (has_dist_cm && dist_m <= 0.0) {
            dist_m = (dist_cm > 0.0) ? (dist_cm / 100.0) : 0.0;
        }

        bool found = true;
        const bool has_found_key = extract_json_bool(json, "found", found);

        double fw = 0.0, fh = 0.0;
        const bool has_fw = extract_json_double(json, "frame_w", fw) || extract_json_double(json, "frame_width", fw);
        const bool has_fh = extract_json_double(json, "frame_h", fh) || extract_json_double(json, "frame_height", fh);

        double cx = -1.0;
        bool has_cx = extract_json_double(json, "u", cx) ||
                      extract_json_double(json, "foot_cx", cx) ||
                      extract_json_double(json, "cx", cx) ||
                      extract_json_double(json, "center_x", cx) ||
                      extract_json_double(json, "x_px", cx);

        double cy = -1.0;
        bool has_cy = extract_json_double(json, "v_b", cy) ||
                      extract_json_double(json, "foot_cy", cy) ||
                      extract_json_double(json, "cy", cy) ||
                      extract_json_double(json, "center_y", cy);

        double phi_rad = 0.0;
        bool has_phi = extract_json_double(json, "phi_rad", phi_rad) ||
                       extract_json_double(json, "phi", phi_rad);
        double angle_deg = 0.0;
        const bool has_angle = extract_json_double(json, "angle_deg", angle_deg);

        double bw = 100.0;
        if (!extract_json_double(json, "box_w", bw)) extract_json_double(json, "w", bw);
        double bh = 200.0;
        const bool has_bh = extract_json_double(json, "box_h", bh) || extract_json_double(json, "h", bh);

        if (!has_dist_cm && !has_dist_m && !has_found_key && !has_cx && !has_bh) {
            return;
        }

        // 3. Kiểm tra tuổi dữ liệu (steady clock) & out-of-order frame_id
        const int64_t now_steady_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
            std::chrono::steady_clock::now().time_since_epoch()).count();

        if (has_ts_ms && ts_ms_val > 0.0 && ts_ms_val < 1e11) {
            const double age_ms = static_cast<double>(now_steady_ms) - ts_ms_val;
            if (age_ms > max_data_age_ms_ || age_ms < -5000.0) {
                RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                                     "[UDP %d] Bỏ gói quá cũ: age=%.0fms (> %.0fms)",
                                     udp_port_, age_ms, max_data_age_ms_);
                return;
            }
        }

        if (has_fid && fid_val >= 0.0) {
            const uint16_t fid = static_cast<uint16_t>(static_cast<uint32_t>(fid_val) & 0xFFFFU);
            if (has_last_frame_id_ && (now_steady_ms - last_valid_rx_ms_) < 2000) {
                const int16_t diff = static_cast<int16_t>(fid - last_frame_id_);
                if (diff < 0) return;
            }
            last_frame_id_ = fid;
            has_last_frame_id_ = true;
            last_valid_rx_ms_ = now_steady_ms;
        }

        const double eff_fw = (has_fw && fw > 50.0) ? fw : frame_width_;
        const double eff_fh = (has_fh && fh > 50.0) ? fh : frame_height_;
        if (has_fw && fw > 50.0) frame_width_ = fw;
        if (has_fh && fh > 50.0) frame_height_ = fh;

        if (!has_cx && has_angle) {
            cx = (eff_fw * 0.5) + (angle_deg / 30.0) * (eff_fw * 0.5);
            has_cx = true;
        }
        if (!has_cy) {
            cy = eff_fh * 0.5;
        }
        if (!has_phi && has_cx) {
            phi_rad = std::atan2((eff_fw * 0.5) - cx, focal_length_px_);
            has_phi = true;
        }
        if (dist_m <= 0.0 && has_bh && bh > 20.0) {
            dist_m = (focal_length_px_ * person_real_height_) / bh;
        }
        if (has_phi && dist_m > 0.0) {
            fuse_lidar_distance(phi_rad, dist_m);
        }

        const bool conf_ok = (!has_conf || conf_val >= min_confidence_);
        bool person_found = found && conf_ok && has_cx;
        if (!has_found_key && !has_cx) {
            person_found = (dist_m > 0.05) && conf_ok;
        }
        const bool distance_valid = person_found && (!has_valid_key || valid_flag) && (dist_m > 0.05);
        const double published_dist_m = distance_valid ? dist_m : 0.0;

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

        // 4. Publish /perception/target_state (15 floats chuẩn hóa)
        // [0]person_found [1]dist_m(0 nếu !distance_valid) [2]u_px [3]v_px [4]fw [5]fh [6]has_phi [7]phi_rad
        // [8]conf [9]track_id [10]speed_scale [11]hard_stop [12]box_w [13]box_h [14]distance_valid
        auto state_msg = std_msgs::msg::Float32MultiArray();
        state_msg.data = {
            person_found ? 1.0f : 0.0f,
            static_cast<float>(published_dist_m),
            static_cast<float>(has_cx ? cx : -1.0),
            static_cast<float>(cy),
            static_cast<float>(eff_fw),
            static_cast<float>(eff_fh),
            has_phi ? 1.0f : 0.0f,
            static_cast<float>(phi_rad),
            static_cast<float>(conf_val),
            static_cast<float>(track_id_val),
            static_cast<float>(speed_scale_val),
            hard_stop_val ? 1.0f : 0.0f,
            static_cast<float>(bw),
            static_cast<float>(bh),
            distance_valid ? 1.0f : 0.0f,
        };
        pub_target_state_->publish(state_msg);

        // Giữ tương thích ngược cho topic vision/person_detected (6 floats)
        if (pub_person_legacy_->get_subscription_count() > 0) {
            auto legacy_msg = std_msgs::msg::Float32MultiArray();
            legacy_msg.data = {
                person_found ? 1.0f : 0.0f,
                static_cast<float>(has_cx ? cx : -1.0),
                static_cast<float>(cy),
                static_cast<float>(bw),
                static_cast<float>(bh),
                static_cast<float>(published_dist_m),
            };
            pub_person_legacy_->publish(legacy_msg);
        }

        RCLCPP_INFO_THROTTLE(this->get_logger(), *this->get_clock(), 1000,
                             "[Perception UDP %d] found=%d dist_ok=%d ID=%d conf=%.2f | d=%.2fm | phi=%.2frad | u=%.1f | hard_stop=%d",
                             udp_port_, person_found ? 1 : 0, distance_valid ? 1 : 0,
                             static_cast<int>(track_id_val),
                             conf_val, published_dist_m, phi_rad, has_cx ? cx : -1.0,
                             hard_stop_val ? 1 : 0);
    }

    int    udp_port_           = 8001;
    double frame_width_        = 640.0;
    double frame_height_       = 480.0;
    double focal_length_px_    = 520.0;
    double person_real_height_ = 1.65;
    double min_confidence_     = 0.40;
    double max_data_age_ms_    = 500.0;

    bool        enable_lidar_fusion_ = false;
    std::string lidar_scan_topic_    = "/scan";

    bool     has_last_frame_id_ = false;
    uint16_t last_frame_id_     = 0;
    int64_t  last_valid_rx_ms_  = 0;

    int udp_sock_ = -1;
    std::atomic<bool> udp_running_{false};
    std::thread udp_thread_;

    std::mutex lidar_mutex_;
    sensor_msgs::msg::LaserScan::SharedPtr latest_scan_;
    std::chrono::steady_clock::time_point  latest_scan_tp_{};

    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_target_state_;
    rclcpp::Publisher<std_msgs::msg::Bool>::SharedPtr              pub_remote_auto_;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_person_legacy_;
    rclcpp::Subscription<sensor_msgs::msg::LaserScan>::SharedPtr   sub_lidar_;
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<TargetPerceptionNode>());
    rclcpp::shutdown();
    return 0;
}
