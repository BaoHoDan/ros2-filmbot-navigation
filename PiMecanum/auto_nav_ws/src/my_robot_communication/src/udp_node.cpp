#include "rclcpp/rclcpp.hpp"
#include "std_msgs/msg/float32_multi_array.hpp"
#include "std_msgs/msg/int8.hpp"
#include <sys/socket.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <cstring>
#include <thread>
#include <vector>
#include <chrono>
#include <std_srvs/srv/trigger.hpp>

using namespace std::chrono_literals;

#define STX 0xAA
#define ETX 0x55
#define UDP_PORT 5001          

// KÍCH THƯỚC MỚI GỬI LÊN APP: 20 SỐ FLOAT
// 1(STX) + 2(SEQ) + 80(20*4 byte) + 2(CRC) + 1(ETX) = 86 bytes
#pragma pack(push, 1)          
struct RobotFrameTX {
    uint8_t stx = STX;
    uint16_t seq = 0;          
    float data[20] = {0.0f};   // ĐÃ SỬA: 20 số float cho xe Mecanum
    uint16_t crc = 0;          
    uint8_t etx = ETX;
};
#pragma pack(pop)

class UDPBridgeNode : public rclcpp::Node {
public:
    UDPBridgeNode() : Node("udp_bridge_node"), sock_fd_(-1), seq_count_(0), client_connected_(false) {
        
        manual_cmd_pub_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel_manual", 10);
        mode_pub_ = this->create_publisher<std_msgs::msg::Int8>("robot_mode", 10);
        
        telemetry_sub_ = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "telemetry_data", 10, std::bind(&UDPBridgeNode::telemetry_callback, this, std::placeholders::_1));

        // Khởi tạo các Service Client để giao tiếp với node Camera
        photo_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/take_photo");
        vid_start_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/start_video");
        vid_stop_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/stop_video");
        cam_switch_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/switch_camera");
        stream_start_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/start_stream");
        stream_stop_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/stop_stream");
        follow_start_cli_ = this->create_client<std_srvs::srv::Trigger>("follow/start");
        follow_stop_cli_ = this->create_client<std_srvs::srv::Trigger>("follow/stop");

        ring_buffer_.resize(256);

        start_udp_server();
        udp_thread_ = std::thread(&UDPBridgeNode::receive_and_process_udp, this);
        
        RCLCPP_INFO(this->get_logger(), "Mecanum UDP Bridge Node Started on Port %d", UDP_PORT);
    }

    ~UDPBridgeNode() {
        RCLCPP_INFO(this->get_logger(), "Shutting down UDP Node...");
        if (sock_fd_ >= 0) {
            shutdown(sock_fd_, SHUT_RDWR);
            close(sock_fd_);
        }
        if (udp_thread_.joinable()) udp_thread_.join();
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

    void start_udp_server() {
        sock_fd_ = socket(AF_INET, SOCK_DGRAM, 0);
        int opt = 1;
        setsockopt(sock_fd_, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = INADDR_ANY;
        addr.sin_port = htons(UDP_PORT);

        if (bind(sock_fd_, (sockaddr*)&addr, sizeof(addr)) < 0) {
            RCLCPP_ERROR(this->get_logger(), "Bind UDP Socket thất bại!");
        }
    }

    void receive_and_process_udp() {
        uint8_t recv_buf[128]; // Nới rộng buffer an toàn
        sockaddr_in temp_client_addr{};
        socklen_t addr_len = sizeof(temp_client_addr);

        while (rclcpp::ok()) {
            ssize_t n = recvfrom(sock_fd_, recv_buf, sizeof(recv_buf), 0, 
                                 (sockaddr*)&temp_client_addr, &addr_len);
            
            if (n <= 0) continue;

            // KỊCH BẢN 1: Gói Request gửi lại dữ liệu (Giữ nguyên)
            if (n == 5 && recv_buf[0] == STX && recv_buf[1] == 0xFF && recv_buf[4] == ETX) {

                // MỚI: Cập nhật địa chỉ Port liên tục nếu nhận đúng Frame
                client_addr_ = temp_client_addr; 
                client_connected_ = true;

                uint16_t req_seq = recv_buf[2] | (recv_buf[3] << 8);
                RobotFrameTX missing_frame = ring_buffer_[req_seq % 256];
                if (missing_frame.seq == req_seq) {
                    sendto(sock_fd_, &missing_frame, sizeof(RobotFrameTX), 0, 
                           (sockaddr*)&client_addr_, sizeof(client_addr_));
                }
                continue;
            }

            // =========================================================================
            // KỊCH BẢN 2 (ĐÃ SỬA): Gói điều khiển từ C# giờ phải là 47 BYTES
            // Cấu trúc: [STX:1] [SEQ:2] [ID:1] [10xFloat=40B] [CRC:2] [ETX:1] = 47 bytes
            // Các Float: x, y, theta, vx, vy, w, w1, w2, w3, w4
            // =========================================================================
            if (n == 47 && recv_buf[0] == STX && recv_buf[46] == ETX) {
                
                // 1. Kiểm tra CRC16 (Tính trên 44 byte đầu tiên: từ index 0 đến 43)
                uint16_t received_crc = recv_buf[44] | (recv_buf[45] << 8);
                uint16_t calculated_crc = calculate_crc16(recv_buf, 44);
                
                if (received_crc != calculated_crc) continue;
                
                // Không để dong-hub nội bộ (127.0.0.1) cướp kênh telemetry của Tablet/PC bên ngoài
                bool is_loopback = (ntohl(temp_client_addr.sin_addr.s_addr) == INADDR_LOOPBACK);
                if (!is_loopback) {
                    client_addr_ = temp_client_addr;
                    client_connected_ = true;

                    static std::string last_pc_ip = "";
                    char pc_ip_str[INET_ADDRSTRLEN];
                    inet_ntop(AF_INET, &(client_addr_.sin_addr), pc_ip_str, INET_ADDRSTRLEN);
                    if (last_pc_ip != pc_ip_str) {
                        FILE* f = fopen("/tmp/pc_ip.txt", "w");
                        if (f) {
                            fprintf(f, "%s", pc_ip_str);
                            fclose(f);
                        }
                        last_pc_ip = pc_ip_str;
                    }
                }

                // 2. Bóc tách dữ liệu
                uint8_t state_run = recv_buf[3];

                // -------------------------------------------------------------
                // XỬ LÝ GỌI SERVICE CAMERA (CHỈ GỌI 1 LẦN KHI STATE THAY ĐỔI)
                // -------------------------------------------------------------
                if (state_run != last_state_run_) {
                    auto req = std::make_shared<std_srvs::srv::Trigger::Request>();
                    
                    if (state_run == 0x07) photo_cli_->async_send_request(req);
                    else if (state_run == 0x08) vid_start_cli_->async_send_request(req);
                    else if (state_run == 0x09) vid_stop_cli_->async_send_request(req);
                    else if (state_run == 0x0A) cam_switch_cli_->async_send_request(req);
                    else if (state_run == 0x0B) stream_start_cli_->async_send_request(req); // 0x0B: Bật Stream
                    else if (state_run == 0x0C) stream_stop_cli_->async_send_request(req);  // 0x0C: Tắt Stream
                    else if (state_run == 0x0D) follow_start_cli_->async_send_request(req); // 0x0D: Bật Auto Follow trên Pi
                    else if (state_run == 0x0E || state_run == 0x01 || state_run == 0x02 || state_run == 0x03) {
                        if (last_state_run_ == 0x0D) {
                            follow_stop_cli_->async_send_request(req); // Ngắt Auto Follow khi về Manual/Stop
                        }
                    }
                    
                    last_state_run_ = state_run; // Lưu lại để chống gọi liên tục 40 lần/giây
                }

                // Nếu đang ở chế độ 0x0D (Bật Auto Follow trên Pi), nhường quyền publish cho person_follow_p_node
                if (state_run == 0x0D) {
                    continue;
                }

                float set_x, set_y, set_theta, set_vx, set_vy, set_w, set_w1, set_w2, set_w3, set_w4;
                
                std::memcpy(&set_x,     &recv_buf[4],  4);
                std::memcpy(&set_y,     &recv_buf[8],  4);
                std::memcpy(&set_theta, &recv_buf[12], 4);
                std::memcpy(&set_vx,    &recv_buf[16], 4);
                std::memcpy(&set_vy,    &recv_buf[20], 4);
                std::memcpy(&set_w,     &recv_buf[24], 4);
                std::memcpy(&set_w1,    &recv_buf[28], 4);
                std::memcpy(&set_w2,    &recv_buf[32], 4);
                std::memcpy(&set_w3,    &recv_buf[36], 4);
                std::memcpy(&set_w4,    &recv_buf[40], 4);

                // 3. Publish dữ liệu
                auto mode_msg = std_msgs::msg::Int8();
                mode_msg.data = state_run; 
                mode_pub_->publish(mode_msg);

                // Gom 10 thông số đẩy xuống Controller
                auto cmd_msg = std_msgs::msg::Float32MultiArray();
                cmd_msg.data = {set_x, set_y, set_theta, set_vx, set_vy, set_w, set_w1, set_w2, set_w3, set_w4}; 
                manual_cmd_pub_->publish(cmd_msg);
            }
        }
    }

    void telemetry_callback(const std_msgs::msg::Float32MultiArray::SharedPtr msg) {
        if (!client_connected_) return;

        RobotFrameTX frame;
        frame.seq = seq_count_;

        // Giờ copy tối đa 20 phần tử thay vì 14
        size_t copy_elements = std::min(static_cast<size_t>(20), msg->data.size());
        for (size_t i = 0; i < copy_elements; ++i) {
            frame.data[i] = msg->data[i];
        }

        // Tính CRC16 cho phần dữ liệu (1 STX + 2 SEQ + 80 DATA = 83 bytes)
        uint16_t crc = calculate_crc16(reinterpret_cast<uint8_t*>(&frame), 83);
        frame.crc = crc;

        ring_buffer_[seq_count_ % 256] = frame;

        sendto(sock_fd_, &frame, sizeof(RobotFrameTX), 0, (sockaddr*)&client_addr_, sizeof(client_addr_));

        seq_count_++;
    }

    int sock_fd_;
    sockaddr_in client_addr_;
    bool client_connected_;
    uint16_t seq_count_;
    uint8_t last_state_run_ = 0x01; // Biến chống Spam Service
    
    std::vector<RobotFrameTX> ring_buffer_; 
    std::thread udp_thread_;
    
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr manual_cmd_pub_;
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr telemetry_sub_;
    rclcpp::Publisher<std_msgs::msg::Int8>::SharedPtr mode_pub_;

    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr photo_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr vid_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr vid_stop_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr cam_switch_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr stream_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr stream_stop_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr follow_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr follow_stop_cli_;
};

int main(int argc, char* argv[]) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<UDPBridgeNode>());
    rclcpp::shutdown();
    return 0;
}