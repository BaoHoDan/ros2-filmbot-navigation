#include <vector>
#include <stdexcept>
#include <string>
#include <functional>
#include <rcl_interfaces/msg/parameter_descriptor.hpp>
#include <memory>
#include <chrono>
#include <algorithm>
#include <cmath>
#include "rclcpp/rclcpp.hpp"
#include "std_msgs/msg/float32_multi_array.hpp"
#include "std_msgs/msg/int8.hpp"
#include "nav_msgs/msg/odometry.hpp"
#include <tf2/LinearMath/Quaternion.h>
#include <tf2/LinearMath/Matrix3x3.h>

using namespace std::chrono_literals;

// Đã sửa thành 4 bánh
struct WheelSpeeds {
    float w1; // Trái sau  (RL)
    float w2; // Trái trước (FL)
    float w3; // Phải sau  (RR)
    float w4; // Phải trước (FR)
};

struct Waypoint {
    double x;
    double y;
};

class RobotMainController : public rclcpp::Node {
public:
    RobotMainController() : Node("robot_main_controller") {
        // Khoảng cách toàn phần giữa tâm bánh. Đặt cùng giá trị ở controller và EKF.
        R = positive_parameter("wheel_radius_m", 0.0625);
        const double wheelbase = positive_parameter("wheelbase_m", 0.440);
        const double track = positive_parameter("track_width_m", 0.270);
        L = (wheelbase + track) / 2.0;

        // --- THÔNG SỐ ĐIỀU KHIỂN ---
        k_p_linear = 1.0;
        k_p_angular = 1.3;
        dist_threshold = 0.02;  // Cách đích 2cm
        angle_threshold = 0.05; // Sai số góc chấp nhận (rad)
        wheel_speed_limit_ = positive_parameter("max_wheel_rad_s", 4.8);
        v_max = positive_parameter("max_linear_m_s", 0.30);
        w_max = positive_parameter("max_yaw_rad_s", 1.5);

        // --- TẠO QUỸ ĐẠO MẪU CHO PURE PURSUIT (Mode 0x04) ---
        path_.clear();
        circle_center_x = 1.0; // Gán giá trị cho tâm
        circle_center_y = -1.0;
        double radius = 1.0;
        int num_points = 360; 
        for (int i = 0; i < num_points; ++i) {
            double angle = i * (2.0 * M_PI / num_points);
            path_.push_back({circle_center_x + radius * std::cos(angle), circle_center_y + radius * std::sin(angle)});
        }

        // 1. Publishers
        pub_cmd_to_uart = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel", 10);
        pub_telemetry = this->create_publisher<std_msgs::msg::Float32MultiArray>("telemetry_data", 10);

        // 2. Subscribers
        sub_mode = this->create_subscription<std_msgs::msg::Int8>(
            "robot_mode", 10, [this](const std_msgs::msg::Int8::SharedPtr msg) {
                this->current_state_run = msg->data;
            });

        sub_manual_cmd = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "cmd_vel_manual", 10, std::bind(&RobotMainController::manual_cb, this, std::placeholders::_1));

        sub_odom_filtered = this->create_subscription<nav_msgs::msg::Odometry>(
            "odom/filtered", 10, std::bind(&RobotMainController::odom_callback, this, std::placeholders::_1));

        sub_motor_speeds = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "motor_speeds", 10, [this](const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
                if (msg->data.size() < 4) return;
                current_w1 = msg->data[0];
                current_w2 = msg->data[1];
                current_w3 = msg->data[2];
                current_w4 = msg->data[3];
            });

        sub_imu_status = this->create_subscription<std_msgs::msg::Int8>(
            "imu/status", 10, [this](const std_msgs::msg::Int8::SharedPtr msg) {
                this->imu_calib_status = msg->data;
            });

        // 3. Timer (50Hz)
        timer_ = this->create_wall_timer(20ms, std::bind(&RobotMainController::control_loop, this));
        last_manual_time = this->now();
        
        RCLCPP_INFO(this->get_logger(), "--- Mecanum Main Controller Started ---");
    }

private:
    double positive_parameter(const std::string &name, double default_value) {
        rcl_interfaces::msg::ParameterDescriptor descriptor;
        descriptor.read_only = true;  // Áp dụng qua launch/YAML khi khởi động.
        const double value = declare_parameter<double>(name, default_value, descriptor);
        if (!std::isfinite(value) || value <= 0.0) {
            throw std::invalid_argument(name + " must be finite and positive");
        }
        return value;
    }

    // --- HÀM ĐỘNG HỌC NGHỊCH MECANUM ---
    // Chuyển đổi vận tốc mong muốn (vx, vy, w) thành vận tốc 4 bánh
    WheelSpeeds compute_inverse_kinematics(double vx, double vy, double omega) {
        WheelSpeeds ws;
        ws.w1 = (vx + vy - omega * L) / R; // M1: Trái sau
        ws.w2 = (vx - vy - omega * L) / R; // M2: Trái trước
        ws.w3 = (vx - vy + omega * L) / R; // M3: Phải sau
        ws.w4 = (vx + vy + omega * L) / R; // M4: Phải trước
        return ws;
    }

    // --- CALLBACKS ---
    void manual_cb(const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
        // Cập nhật mảng manual để nhận 4 bánh (10 phần tử trở lên)
        if (msg->data.size() >= 10) {
            set_x = msg->data[0]; set_y = msg->data[1]; set_theta = msg->data[2];
            set_vx = msg->data[3]; set_vy = msg->data[4]; set_w = msg->data[5];
            set_w1 = msg->data[6]; set_w2 = msg->data[7]; set_w3 = msg->data[8]; set_w4 = msg->data[9];
            last_manual_time = this->now();
        }
    }

    void odom_callback(const nav_msgs::msg::Odometry::SharedPtr msg) {
        // 1. Lấy vị trí thực tế
        current_x = msg->pose.pose.position.x;
        current_y = msg->pose.pose.position.y;

        tf2::Quaternion q(
            msg->pose.pose.orientation.x, msg->pose.pose.orientation.y,
            msg->pose.pose.orientation.z, msg->pose.pose.orientation.w);
        tf2::Matrix3x3 m(q);
        double r, p, yaw;
        m.getRPY(r, p, yaw);
        current_yaw = yaw;

        // 2. Lấy vận tốc Local từ EKF
        current_vx = msg->twist.twist.linear.x;
        current_vy = msg->twist.twist.linear.y;
        current_w  = msg->twist.twist.angular.z;

    }

    // ====================================================================
    // THUẬT TOÁN 1: PURE PURSUIT 
    // (Mecanum vẫn chạy Pure Pursuit theo kiểu bám đường như xe thường)
    // ====================================================================
    WheelSpeeds compute_pure_pursuit() {
        if (path_.empty()) return {0.0, 0.0, 0.0, 0.0};

        // 1. Tìm điểm Củ Cà Rốt (Mục tiêu trên quỹ đạo)
        double min_dist = 1e9; int closest_idx = 0;
        for (size_t i = 0; i < path_.size(); ++i) {
            double dx = current_x - path_[i].x;
            double dy = current_y - path_[i].y;
            double d = std::sqrt(dx * dx + dy * dy);
            if (d < min_dist) { min_dist = d; closest_idx = i; }
        }

        int target_idx = closest_idx;
        for (size_t i = closest_idx; i < closest_idx + path_.size(); ++i) {
            int idx = i % path_.size(); 
            double dx = path_[idx].x - current_x;
            double dy = path_[idx].y - current_y;
            if (std::sqrt(dx * dx + dy * dy) >= lookahead_distance_) {
                target_idx = idx; break;
            }
        }

        target_goal_x = path_[target_idx].x;
        target_goal_y = path_[target_idx].y;

        // 2. ĐIỀU KHIỂN VỊ TRÍ: Tính Vx, Vy (Local) để trượt tới củ cà rốt
        double ex_global = target_goal_x - current_x;
        double ey_global = target_goal_y - current_y;

        // Chiếu sai số Global về Local của xe
        double ex_local = ex_global * std::cos(current_yaw) + ey_global * std::sin(current_yaw);
        double ey_local = -ex_global * std::sin(current_yaw) + ey_global * std::cos(current_yaw);

        double vx_local_d = k_p_linear * ex_local;
        double vy_local_d = k_p_linear * ey_local;

        // Giới hạn vận tốc tịnh tiến
        double v_mag = std::sqrt(vx_local_d * vx_local_d + vy_local_d * vy_local_d);
        if (v_mag > v_max) {
            vx_local_d = (vx_local_d / v_mag) * v_max;
            vy_local_d = (vy_local_d / v_mag) * v_max;
        }

        // 3. ĐIỀU KHIỂN GÓC: Ép mũi xe luôn nhìn về Tâm (circle_center)
        double desired_heading = std::atan2(circle_center_y - current_y, circle_center_x - current_x);
        target_goal_theta = desired_heading;

        double e_theta = normalize_angle(desired_heading - current_yaw);
        double w_d = k_p_angular * e_theta;
        w_d = std::clamp(w_d, -w_max, w_max);

        return compute_inverse_kinematics(vx_local_d, vy_local_d, w_d);
    }

    // ====================================================================
    // THUẬT TOÁN 2: HOLONOMIC POINT-TO-POINT (ĐIỀU KHIỂN TỊNH TIẾN ĐA HƯỚNG)
    // ====================================================================
    WheelSpeeds compute_point_to_point(double goal_x, double goal_y, double goal_theta) {
        target_goal_x = goal_x; 
        target_goal_y = goal_y;
        target_goal_theta = goal_theta;

        // Sai số vị trí trong hệ tọa độ Toàn cục (Global)
        double ex_global = goal_x - current_x;
        double ey_global = goal_y - current_y;
        double distance = std::sqrt(ex_global * ex_global + ey_global * ey_global);

        double vx_local_d = 0.0, vy_local_d = 0.0, w_d = 0.0;

        // Sai số góc
        double e_theta = normalize_angle(goal_theta - current_yaw);

        if (distance > dist_threshold || std::abs(e_theta) > angle_threshold) {
            
            // 1. Xoay tọa độ sai số từ Global sang Local của Robot
            double ex_local = ex_global * std::cos(current_yaw) + ey_global * std::sin(current_yaw);
            double ey_local = -ex_global * std::sin(current_yaw) + ey_global * std::cos(current_yaw);

            // 2. Tính vận tốc tịnh tiến Local (vx, vy)
            vx_local_d = k_p_linear * ex_local;
            vy_local_d = k_p_linear * ey_local;

            // Giới hạn tổng vector vận tốc tịnh tiến để không vượt quá v_max
            double v_mag = std::sqrt(vx_local_d * vx_local_d + vy_local_d * vy_local_d);
            double limit_v = (set_vx > 0.0) ? std::min((double)set_vx, v_max) : v_max;
            
            if (v_mag > limit_v) {
                vx_local_d = (vx_local_d / v_mag) * limit_v;
                vy_local_d = (vy_local_d / v_mag) * limit_v;
            }

            // 3. Tính vận tốc xoay
            w_d = k_p_angular * e_theta;
            
            // Bơm nhẹ lực nếu góc sai số nhỏ nhưng chưa đạt (Chống rít motor)
            if (std::abs(e_theta) > angle_threshold && std::abs(w_d) < 0.3) {
                w_d = (w_d > 0) ? 0.3 : -0.3;
            }
            w_d = std::clamp(w_d, -w_max, w_max);
        }

        return compute_inverse_kinematics(vx_local_d, vy_local_d, w_d);
    }

    // --- LOGIC CHÍNH ---
    void control_loop() {
        WheelSpeeds ws = {0.0, 0.0, 0.0, 0.0};
        float target_id = 1.0; 
        auto now = this->now();

        if ((now - last_manual_time).seconds() > 0.25) { current_state_run = 0x01; }

        if (imu_calib_status == 0) { 
            target_id = 1.0; 
        } 
        else if (imu_calib_status == 1) { 
            // Calib la bàn: Quay tròn tại chỗ
            target_id = 2.0;

            if (!is_calib_started) {
                is_calib_started = true;
                calib_accumulated_yaw = 0.0;
            }

            // TÍCH PHÂN DỰA TRÊN VẬN TỐC THỰC TẾ TỪ ENCODER (current_w)
            // Lấy chính xác những gì động cơ báo về, loại bỏ hoàn toàn sai số trượt/ma sát
            calib_accumulated_yaw += current_w * 0.02; 

            // Tính sai số góc (Target = 4*Pi = 12.56 rad)
            double target_angle = 4.0 * M_PI; 
            double error = target_angle - calib_accumulated_yaw;

            // 1. Nhân hệ số Kp
            double w_cmd = error * 1.5; 

            // 2. Giới hạn vận tốc tối đa (1.0 rad/s)
            if (w_cmd > 1.0) w_cmd = 1.0;
            if (w_cmd < -1.0) w_cmd = -1.0; 

            // 3. Khóa chết vị trí khi sai số cực nhỏ
            if (std::abs(error) < 0.02) { 
                w_cmd = 0.0; // Đã tới đích -> Khóa bánh xe
            } 
            else {
                // Bơm lực tối thiểu để thắng ma sát bánh xe
                if (w_cmd > 0 && w_cmd < 0.3) w_cmd = 0.3;
                if (w_cmd < 0 && w_cmd > -0.3) w_cmd = -0.3;
            }

            ws = compute_inverse_kinematics(0.0, 0.0, w_cmd);
        } 
        else if (imu_calib_status == 3) {
            if (!is_calib_done_latch) { is_calib_done_latch = true; calib_finish_time = this->now(); }
            if ((this->now() - calib_finish_time).seconds() < 2.0) { 
                target_id = 1.0; 
            } 
            else {
                target_id = 2.0;
                switch (current_state_run) {
                    case 0x01: { // STOP / E-STOP: Ngắt ngay ID=1 để STM32 cắt PWM & xả Integral Windup (không để PID đẩy thêm!)
                        ws = {0.0, 0.0, 0.0, 0.0};
                        target_goal_x = current_x; target_goal_y = current_y; target_goal_theta = current_yaw;
                        active_brake_ticks = 0;
                        target_id = 1.0;
                        break;
                    }
                    case 0x02: case 0x03: // MANUAL MOTOR SPEEDS
                        active_brake_ticks = 0;
                        ws.w1 = set_w1; ws.w2 = set_w2; ws.w3 = set_w3; ws.w4 = set_w4;
                        target_goal_x = current_x; target_goal_y = current_y; target_goal_theta = current_yaw;
                        break;
                    case 0x04: // PURE PURSUIT
                        active_brake_ticks = 0;
                        ws = compute_pure_pursuit();
                        break;
                    case 0x05: // GO TO ZERO
                        active_brake_ticks = 0;
                        ws = compute_point_to_point(0.0, 0.0, 0.0);
                        if (ws.w1 == 0.0 && ws.w2 == 0.0 && ws.w3 == 0.0 && ws.w4 == 0.0) target_id = 1.0;
                        break;
                    case 0x06: // GO TO WAYPOINT
                        active_brake_ticks = 0;
                        ws = compute_point_to_point(set_x, set_y, set_theta);
                        if (ws.w1 == 0.0 && ws.w2 == 0.0 && ws.w3 == 0.0 && ws.w4 == 0.0) target_id = 1.0;
                        break;
                    default: 
                        target_id = 1.0; break;
                }
                prev_state_run = current_state_run;
            }
        }
        
        // Giới hạn chung cho manual, tự hành và quay hiệu chuẩn.
        if (!std::isfinite(ws.w1) || !std::isfinite(ws.w2) ||
            !std::isfinite(ws.w3) || !std::isfinite(ws.w4)) {
            ws = {};
            target_id = 1.0;
        }
        const double peak = std::max({std::abs(ws.w1), std::abs(ws.w2),
                                      std::abs(ws.w3), std::abs(ws.w4)});
        if (peak > wheel_speed_limit_) {
            const double scale = wheel_speed_limit_ / peak;
            ws.w1 *= scale;
            ws.w2 *= scale;
            ws.w3 *= scale;
            ws.w4 *= scale;
        }

        // Tốc độ thân xe đặt tương ứng với lệnh bánh thực sự gửi đi.
        const double final_vx_d = R * ( ws.w1 + ws.w2 + ws.w3 + ws.w4) / 4.0;
        const double final_vy_d = R * ( ws.w1 - ws.w2 - ws.w3 + ws.w4) / 4.0;
        const double final_w_d  = R * (-ws.w1 - ws.w2 + ws.w3 + ws.w4) / (4.0 * L);

        // 1. GỬI LỆNH XUỐNG UART NODE (Khớp với format 5 tham số: ID, w1, w2, w3, w4)
        auto cmd_msg = std_msgs::msg::Float32MultiArray();
        cmd_msg.data = {target_id, ws.w1, ws.w2, ws.w3, ws.w4};
        pub_cmd_to_uart->publish(cmd_msg);

        // 2. ĐÓNG GÓI VÀ BẮN LÊN GIAO DIỆN APP C#
        // Vì có 4 bánh nên mảng Data dài hơn: 
        // [x_d, x, y_d, y, theta_d, theta, vx_d, vx, vy_d, vy, w_d, w, w1_d, w1, w2_d, w2, w3_d, w3, w4_d, w4] -> 20 phần tử
        auto graph_msg = std_msgs::msg::Float32MultiArray();
        graph_msg.data.resize(20);
        
        graph_msg.data[0] = target_goal_x;      
        graph_msg.data[1] = current_x;          
        graph_msg.data[2] = target_goal_y;      
        graph_msg.data[3] = current_y;          
        graph_msg.data[4] = target_goal_theta;  
        graph_msg.data[5] = current_yaw;        
        
        graph_msg.data[6] = final_vx_d;          
        graph_msg.data[7] = current_vx;         
        graph_msg.data[8] = final_vy_d;          
        graph_msg.data[9] = current_vy;         
        graph_msg.data[10] = final_w_d;          
        graph_msg.data[11] = current_w;          
        
        graph_msg.data[12] = ws.w1;         
        graph_msg.data[13] = current_w1;        
        graph_msg.data[14] = ws.w2;         
        graph_msg.data[15] = current_w2;        
        graph_msg.data[16] = ws.w3;         
        graph_msg.data[17] = current_w3;
        graph_msg.data[18] = ws.w4;         
        graph_msg.data[19] = current_w4;

        pub_telemetry->publish(graph_msg);
    }

    double normalize_angle(double angle) {
        while (angle > M_PI) angle -= 2.0 * M_PI;
        while (angle < -M_PI) angle += 2.0 * M_PI;
        return angle;
    }

    // Biến thành viên
    double R, L;
    double wheel_speed_limit_;
    double current_x = 0.0, current_y = 0.0, current_yaw = 0.0;
    double current_vx = 0.0, current_vy = 0.0, current_w = 0.0;
    double current_w1 = 0.0, current_w2 = 0.0, current_w3 = 0.0, current_w4 = 0.0;
    
    double target_goal_x = 0.0, target_goal_y = 0.0, target_goal_theta = 0.0;

    double k_p_linear, k_p_angular, dist_threshold, angle_threshold;
    double v_max, w_max;
    int imu_calib_status = 0; 
    bool is_calib_done_latch = false;

    uint8_t current_state_run = 0x01;
    uint8_t prev_state_run = 0x01;
    int active_brake_ticks = 0;
    float set_x = 0.0, set_y = 0.0, set_theta = 0.0;
    float set_vx = 0.0, set_vy = 0.0, set_w = 0.0;
    float set_w1 = 0.0, set_w2 = 0.0, set_w3 = 0.0, set_w4 = 0.0;

    double lookahead_distance_ = 0.15;
    double circle_center_x = 1.0;
    double circle_center_y = -1.0;

    double calib_accumulated_yaw = 0.0;
    double last_calib_yaw = 0.0;
    bool is_calib_started = false;

    std::vector<Waypoint> path_;

    rclcpp::Time calib_finish_time;
    rclcpp::Time last_manual_time;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_cmd_to_uart;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_telemetry; 
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_manual_cmd;
    rclcpp::Subscription<nav_msgs::msg::Odometry>::SharedPtr sub_odom_filtered;
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_motor_speeds;
    rclcpp::Subscription<std_msgs::msg::Int8>::SharedPtr sub_mode;
    rclcpp::Subscription<std_msgs::msg::Int8>::SharedPtr sub_imu_status;
    rclcpp::TimerBase::SharedPtr timer_;
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<RobotMainController>());
    rclcpp::shutdown();
    return 0;
}