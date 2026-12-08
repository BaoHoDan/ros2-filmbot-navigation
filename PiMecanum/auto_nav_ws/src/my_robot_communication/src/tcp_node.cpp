#include "rclcpp/rclcpp.hpp"
#include "std_msgs/msg/float32_multi_array.hpp"
#include "std_msgs/msg/int8.hpp"
#include <sys/socket.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <cstring>
#include <thread>
#include <vector>

#define STX 0xAA
#define ETX 0x55
#define FRAME_LENGTH_RX 13  // Khung nhận từ App/Client (STX, ID, Val1, Val2, CRC, ETX)
#define FRAME_LENGTH_TX 17  // Khung gửi lên App/Client (Giữ nguyên cấu trúc cũ của bạn)

class TCPBridgeNode : public rclcpp::Node {
public:
    TCPBridgeNode() : Node("tcp_bridge_node"), server_sock_(-1), client_sock_(-1) {
        // 1. Publishers: Gửi lệnh điều khiển thủ công vào bộ điều khiển trung tâm
        manual_cmd_pub_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel_manual", 10);

        mode_pub_ = this->create_publisher<std_msgs::msg::Int8>("robot_mode", 10);

        // 2. Subscribers: Nhận vận tốc thực tế từ UART để phản hồi lên App/TCP
        motor_speed_sub_ = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "motor_speeds", 10, std::bind(&TCPBridgeNode::motor_speed_callback, this, std::placeholders::_1));

        start_server();
        tcp_thread_ = std::thread(&TCPBridgeNode::receive_and_process_tcp, this);
        
        RCLCPP_INFO(this->get_logger(), "TCP Bridge Node Started on Port 5000");
    }

    ~TCPBridgeNode() {
        RCLCPP_INFO(this->get_logger(), "Shutting down TCP Node...");
    
        // Đóng socket trước để các hàm accept/recv đang bị chặn sẽ trả về lỗi ngay lập tức
        if (client_sock_ >= 0) shutdown(client_sock_, SHUT_RDWR);
        if (server_sock_ >= 0) shutdown(server_sock_, SHUT_RDWR);

        if (client_sock_ >= 0) close(client_sock_);
        if (server_sock_ >= 0) close(server_sock_);

        if (tcp_thread_.joinable()) tcp_thread_.join();
    }

private:
    uint16_t calculate_crc16(const uint8_t* data, uint16_t length) {
        uint16_t crc = 0xFFFF;
        for (uint16_t i = 0; i < length; ++i) {
            crc ^= data[i];
            for (uint8_t j = 0; j < 8; ++j) {
                if (crc & 1) { crc >>= 1; crc ^= 0xA001; }
                else { crc >>= 1; }
            }
        }
        return crc;
    }

    void start_server() {
        server_sock_ = socket(AF_INET, SOCK_STREAM, 0);
        int opt = 1;
        setsockopt(server_sock_, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = INADDR_ANY;
        addr.sin_port = htons(5000);

        bind(server_sock_, (sockaddr*)&addr, sizeof(addr));
        listen(server_sock_, 1);
    }

    void receive_and_process_tcp() 
    {
        std::vector<uint8_t> buffer;
        while (rclcpp::ok()) {
            if (client_sock_ < 0) {
                sockaddr_in client_addr{};
                socklen_t len = sizeof(client_addr);
                client_sock_ = accept(server_sock_, (sockaddr*)&client_addr, &len);
                if (client_sock_ >= 0) RCLCPP_INFO(this->get_logger(), "App Connected.");
                continue;
            }

            uint8_t recv_buf[64];
            ssize_t n = recv(client_sock_, recv_buf, sizeof(recv_buf), 0);
            if (n <= 0) {
                RCLCPP_WARN(this->get_logger(), "App Disconnected.");
                close(client_sock_);
                client_sock_ = -1;
                continue;
            }

            buffer.insert(buffer.end(), recv_buf, recv_buf + n);

            while (buffer.size() >= FRAME_LENGTH_RX) {
                if (buffer[0] != STX) {
                    buffer.erase(buffer.begin());
                    continue;
                }

                if (buffer[FRAME_LENGTH_RX - 1] != ETX) {
                    buffer.erase(buffer.begin());
                    continue;
                }

                // Kiểm tra CRC
                uint16_t received_crc = buffer[10] | (buffer[11] << 8);
                uint16_t calculated_crc = calculate_crc16(&buffer[1], 9);
                if (received_crc != calculated_crc) {
                    buffer.erase(buffer.begin(), buffer.begin() + FRAME_LENGTH_RX);
                    continue;
                }

                // Giải mã dữ liệu
                float val1, val2;
                std::memcpy(&val1, &buffer[2], 4);
                std::memcpy(&val2, &buffer[6], 4);

                // Publish lệnh điều khiển (ID 0x02, 0x03 thường là lệnh di chuyển manual)
                if (buffer[1] == 0x02 || buffer[1] == 0x03) 
                {
                    auto mode_msg = std_msgs::msg::Int8();
                    mode_msg.data = 0; // Chuyển sang Manual
                    mode_pub_->publish(mode_msg);

                    auto msg = std_msgs::msg::Float32MultiArray();
                    msg.data = {val1, val2}; // Gửi [v_l, v_r] vào cmd_vel_manual
                    manual_cmd_pub_->publish(msg);
                }

                else if (buffer[1] == 0x01) 
                {
                    auto mode_msg = std_msgs::msg::Int8();
                    mode_msg.data = 0; // Chuyển sang Manual khi bấm Stop
                    mode_pub_->publish(mode_msg);

                    auto msg = std_msgs::msg::Float32MultiArray();
                    msg.data = {0.0f, 0.0f}; // Gửi vận tốc 0
                    manual_cmd_pub_->publish(msg);
                }

                else if (buffer[1] == 0x04) 
                { // Nhận lệnh AUTO từ App
                    auto mode_msg = std_msgs::msg::Int8();
                    mode_msg.data = 1; // 1 nghĩa là AUTO
                    mode_pub_->publish(mode_msg);
                    //RCLCPP_INFO(this->get_logger(), "Switching to AUTO Mode");
                }

                buffer.erase(buffer.begin(), buffer.begin() + FRAME_LENGTH_RX);
            }
        }
    }

    // Callback nhận vận tốc từ UART và gửi ngược lại lên App qua TCP
    void motor_speed_callback(const std_msgs::msg::Float32MultiArray::SharedPtr msg) 
    {
        if (client_sock_ < 0 || msg->data.size() < 4) return;

        uint8_t frame[FRAME_LENGTH_TX] = {0};
        frame[0] = STX;
        frame[1] = 0x09; // ID phản hồi vận tốc
        
        float v_l = msg->data[0];
        float v_r = msg->data[1];
        // Chuyển ngược từ float về int16_t cho số xung
        int16_t p_l = static_cast<int16_t>(msg->data[2]);
        int16_t p_r = static_cast<int16_t>(msg->data[3]);

        std::memcpy(&frame[2], &v_l, 4);
        std::memcpy(&frame[6], &v_r, 4);
        std::memcpy(&frame[10], &p_l, 2);  
        std::memcpy(&frame[12], &p_r, 2);
        
        // Byte 10-13 để trống hoặc ghi dữ liệu khác tùy App của bạn
        uint16_t crc = calculate_crc16(&frame[1], 13);
        frame[14] = crc & 0xFF;
        frame[15] = (crc >> 8) & 0xFF;
        frame[16] = ETX;

        send(client_sock_, frame, FRAME_LENGTH_TX, 0);
    }

    int server_sock_, client_sock_;
    std::thread tcp_thread_;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr manual_cmd_pub_;
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr motor_speed_sub_;
    rclcpp::Publisher<std_msgs::msg::Int8>::SharedPtr mode_pub_;
};

int main(int argc, char* argv[]) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<TCPBridgeNode>());
    rclcpp::shutdown();
    return 0;
}