#include <cmath>
#include <stdexcept>
#include <string>
#include <functional>
#include <rcl_interfaces/msg/parameter_descriptor.hpp>
#include <rclcpp/rclcpp.hpp>
#include <sensor_msgs/msg/imu.hpp>
#include <std_msgs/msg/float32_multi_array.hpp>
#include <nav_msgs/msg/odometry.hpp>
#include <tf2/LinearMath/Quaternion.h>
#include <tf2_geometry_msgs/tf2_geometry_msgs.hpp>
#include <tf2/LinearMath/Matrix3x3.h>
#include <Eigen/Dense>

using namespace std::chrono_literals;

class EKFFusionNode : public rclcpp::Node {
public:
    EKFFusionNode() : Node("ekf_fusion_node") {
        // Khoảng cách toàn phần giữa tâm bánh. Đặt cùng giá trị ở controller và EKF.
        R = positive_parameter("wheel_radius_m", 0.0625);
        const double wheelbase = positive_parameter("wheelbase_m", 0.440);
        const double track = positive_parameter("track_width_m", 0.270);
        L = (wheelbase + track) / 2.0;

        // --- Khởi tạo Ma trận EKF ---
        X = Eigen::Vector3d::Zero(); // [x, y, theta]
        P = Eigen::Matrix3d::Identity() * 0.1; // Hiệp phương sai ban đầu
        Q = Eigen::Matrix3d::Identity() * 0.05; // Nhiễu Encoder
        R_imu = 0.015; // Nhiễu IMU (Yaw)

        // --- Subscribers ---
        sub_speeds = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "motor_speeds", 10, std::bind(&EKFFusionNode::speed_callback, this, std::placeholders::_1));
        
        sub_imu = this->create_subscription<sensor_msgs::msg::Imu>(
            "/imu/data", 10, std::bind(&EKFFusionNode::imu_callback, this, std::placeholders::_1));

        // --- Publisher ---
        pub_odom = this->create_publisher<nav_msgs::msg::Odometry>("odom/filtered", 10);

        last_time = this->now();
        RCLCPP_INFO(this->get_logger(), "Mecanum EKF Node đã sẵn sàng.");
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

    // --- Bước PREDICT (Dự đoán dựa trên Động học Mecanum) ---
    void speed_callback(const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
        
        // Encoder cung cấp bước dự đoán cả trong lúc IMU đang hiệu chuẩn.
        if (msg->data.size() < 4) return;

        const auto now = this->now();
        double dt = (now - last_time).seconds();
        last_time = now;
        if (dt <= 0) return;

        // Gán biến theo đúng ghi chú của bạn
        float w1 = msg->data[0]; // M1: Trái sau
        float w2 = msg->data[1]; // M2: Trái trước
        float w3 = msg->data[2]; // M3: Phải sau
        float w4 = msg->data[3]; // M4: Phải trước

        // --- 1. ĐỘNG HỌC THUẬN MECANUM (Dựa trên hình ảnh) ---
        double vx_local = (R / 4.0) * ( w1 + w2 + w3 + w4);
        double vy_local = (R / 4.0) * ( w1 - w2 - w3 + w4);
        double omega    = (R / (4.0 * L)) * (-w1 - w2 + w3 + w4);

        // Lưu lại để publish odom twist
        current_vx_ = vx_local;
        current_vy_ = vy_local;
        current_omega_ = omega;

        // --- 2. CHUYỂN TỌA ĐỘ LOCAL -> GLOBAL ---
        double theta = X(2);
        double vx_global = vx_local * cos(theta) - vy_local * sin(theta);
        double vy_global = vx_local * sin(theta) + vy_local * cos(theta);

        // --- 3. CẬP NHẬT TRẠNG THÁI DỰ ĐOÁN X ---
        X(0) += vx_global * dt;
        X(1) += vy_global * dt;
        X(2) += omega * dt;
        X(2) = normalize_angle(X(2));

        // --- 4. MA TRẬN JACOBIAN F (Cho Mecanum có vy) ---
        Eigen::Matrix3d F = Eigen::Matrix3d::Identity();
        // Đạo hàm của X(0) theo theta: -vx_local*sin(theta) - vy_local*cos(theta)
        F(0, 2) = (-vx_local * sin(theta) - vy_local * cos(theta)) * dt;
        // Đạo hàm của X(1) theo theta: vx_local*cos(theta) - vy_local*sin(theta)
        F(1, 2) = ( vx_local * cos(theta) - vy_local * sin(theta)) * dt;

        // Dự đoán hiệp phương sai sai số
        P = F * P * F.transpose() + Q;

        // Publish Odometry liên tục để RViz / Nav2 đọc được
        publish_odometry();
    }

    // --- Bước UPDATE (Hiệu chỉnh dựa trên IMU) ---
    void imu_callback(const sensor_msgs::msg::Imu::SharedPtr msg) {
        tf2::Quaternion q(
            msg->orientation.x, msg->orientation.y,
            msg->orientation.z, msg->orientation.w);
        tf2::Matrix3x3 m(q);
        double roll, pitch, yaw_raw;
        m.getRPY(roll, pitch, yaw_raw);

        if (!imu_initialized) {
            imu_initialized = true;
            X(2) = yaw_raw; 
            RCLCPP_INFO(this->get_logger(), "EKF đã đồng bộ góc Yaw với IMU MPU9250!");
        }

        double z = yaw_raw; 
        double h = X(2); 
        double y = normalize_angle(z - h);

        // Kalman Gain
        Eigen::Vector3d H(0, 0, 1);
        double S = H.dot(P * H) + R_imu;
        Eigen::Vector3d K = (P * H) / S;

        // Cập nhật trạng thái
        X = X + K * y;
        X(2) = normalize_angle(X(2));

        // Cập nhật hiệp phương sai
        P = (Eigen::Matrix3d::Identity() - K * H.transpose()) * P;
    }

    double normalize_angle(double angle) {
        while (angle > M_PI) angle -= 2.0 * M_PI;
        while (angle < -M_PI) angle += 2.0 * M_PI;
        return angle;
    }

    void publish_odometry() {
        nav_msgs::msg::Odometry odom;
        odom.header.stamp = this->now();
        odom.header.frame_id = "odom";
        odom.child_frame_id = "base_footprint"; // Thường dùng base_footprint cho xe di chuyển

        // 1. Pose (Tọa độ X, Y, Góc Yaw)
        odom.pose.pose.position.x = X(0);
        odom.pose.pose.position.y = X(1);
        
        tf2::Quaternion q;
        q.setRPY(0, 0, X(2));
        odom.pose.pose.orientation = tf2::toMsg(q);

        // 2. Twist (Vận tốc Local của xe - Rất quan trọng cho Navigation/AMCL)
        odom.twist.twist.linear.x = current_vx_;
        odom.twist.twist.linear.y = current_vy_;
        odom.twist.twist.angular.z = current_omega_;

        pub_odom->publish(odom);
    }

    // Biến thành viên
    double R, L;
    double R_imu;
    bool imu_initialized = false;
    Eigen::Vector3d X; 
    Eigen::Matrix3d P, Q;
    rclcpp::Time last_time;

    // Lưu lại vận tốc local để đưa vào gói nav_msgs::Odometry
    double current_vx_ = 0.0, current_vy_ = 0.0, current_omega_ = 0.0;
    
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_speeds;
    rclcpp::Subscription<sensor_msgs::msg::Imu>::SharedPtr sub_imu;
    rclcpp::Publisher<nav_msgs::msg::Odometry>::SharedPtr pub_odom;
};

int main(int argc, char **argv) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<EKFFusionNode>());
    rclcpp::shutdown();
    return 0;
}