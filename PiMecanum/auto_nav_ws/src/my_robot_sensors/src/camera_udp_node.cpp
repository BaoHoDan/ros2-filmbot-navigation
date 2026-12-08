#include <rclcpp/rclcpp.hpp>
#include <std_msgs/msg/bool.hpp>
#include <opencv2/opencv.hpp>
#include <sys/socket.h>
#include <arpa/inet.h>
#include <unistd.h>
#include <thread>
#include <vector>

using namespace std::chrono_literals;

class CameraUdpNode : public rclcpp::Node
{
public:
    CameraUdpNode() : Node("camera_udp_node")
    {
        // 1. Cấu hình IP và Port (Thay IP LAPTOP vào đây)
        laptop_ip_ = "192.168.2.77"; 
        laptop_video_port_ = 5005;
        pi_command_port_ = 5006;

        // 2. Khởi tạo ROS 2 Publisher để điều khiển xe
        cmd_pub_ = this->create_publisher<std_msgs::msg::Bool>("/robot/is_close", 10);

        // 3. Khởi tạo Camera OpenCV
        cap_.open(0);
        cap_.set(cv::CAP_PROP_FRAME_WIDTH, 640);
        cap_.set(cv::CAP_PROP_FRAME_HEIGHT, 480);
        if (!cap_.isOpened()) {
            RCLCPP_ERROR(this->get_logger(), "Không thể mở camera!");
        }

        // 4. Setup Sockets UDP
        video_sock_ = socket(AF_INET, SOCK_DGRAM, 0);
        cmd_sock_ = socket(AF_INET, SOCK_DGRAM, 0);

        sockaddr_in cmd_addr{};
        cmd_addr.sin_family = AF_INET;
        cmd_addr.sin_addr.s_addr = INADDR_ANY;
        cmd_addr.sin_port = htons(pi_command_port_);
        bind(cmd_sock_, (struct sockaddr*)&cmd_addr, sizeof(cmd_addr));

        // 5. Mở Timer gửi ảnh (Khoảng 15 FPS)
        timer_ = this->create_wall_timer(
            66ms, std::bind(&CameraUdpNode::stream_camera, this));

        // 6. Chạy Thread ngầm để nhận lệnh từ Laptop
        recv_thread_ = std::thread(&CameraUdpNode::receive_command_loop, this);
        
        RCLCPP_INFO(this->get_logger(), "C++ Camera UDP Node đã khởi động!");
    }

    ~CameraUdpNode()
    {
        RCLCPP_INFO(this->get_logger(), "Đang đóng Node và giải phóng tài nguyên...");
        
        cap_.release();
        
        // 1. Ép ngắt kết nối socket trước để giải phóng hàm recvfrom() đang bị block
        if (cmd_sock_ >= 0) {
            shutdown(cmd_sock_, SHUT_RDWR); // Đánh thức luồng nhận lệnh dậy bằng lỗi ngắt kết nối
            close(cmd_sock_);
        }
        if (video_sock_ >= 0) {
            close(video_sock_);
        }

        // 2. Bây giờ luồng phụ đã thoát, gọi join() sẽ không bị kẹt nữa
        if (recv_thread_.joinable()) {
            recv_thread_.join();
        }
        RCLCPP_INFO(this->get_logger(), "Đã tắt Node thành công!");
    }

private:
    void stream_camera()
    {
        cv::Mat frame;
        cap_ >> frame;
        if (frame.empty()) return;

        // Nén ảnh sang JPEG, chất lượng 50% để đảm bảo size < 64KB cho UDP
        std::vector<uchar> buffer;
        std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, 50};
        cv::imencode(".jpg", frame, buffer, params);

        // Gửi qua UDP
        sockaddr_in dest_addr{};
        dest_addr.sin_family = AF_INET;
        dest_addr.sin_port = htons(laptop_video_port_);
        inet_pton(AF_INET, laptop_ip_.c_str(), &dest_addr.sin_addr);

        sendto(video_sock_, buffer.data(), buffer.size(), 0,
               (struct sockaddr*)&dest_addr, sizeof(dest_addr));
    }

    void receive_command_loop()
    {
        char buffer[10];
        while (rclcpp::ok()) {
            ssize_t bytes_received = recvfrom(cmd_sock_, (char *)buffer, sizeof(buffer) - 1, 
                                             0, nullptr, nullptr);
            
            // Nếu bytes_received <= 0 (do ngắt socket hoặc lỗi), thoát luồng phụ
            if (bytes_received <= 0) {
                break; 
            }

            buffer[bytes_received] = '\0';
            std_msgs::msg::Bool msg;
            
            if (buffer[0] == '1') {
                msg.data = true;
            } else if (buffer[0] == '0') {
                msg.data = false;
            }
            cmd_pub_->publish(msg);
        }
    }

    std::string laptop_ip_;
    int laptop_video_port_;
    int pi_command_port_;
    
    cv::VideoCapture cap_;
    int video_sock_;
    int cmd_sock_;
    
    rclcpp::Publisher<std_msgs::msg::Bool>::SharedPtr cmd_pub_;
    rclcpp::TimerBase::SharedPtr timer_;
    std::thread recv_thread_;
};

int main(int argc, char * argv[])
{
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<CameraUdpNode>());
    rclcpp::shutdown();
    return 0;
}