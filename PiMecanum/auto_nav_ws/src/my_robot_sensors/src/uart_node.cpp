#include <algorithm>
#include <chrono>
#include <cstdint>
#include <functional>
#include <memory>
#include <fcntl.h>
#include <termios.h>
#include <unistd.h>
#include <cstring>
#include <vector>

#include "rclcpp/rclcpp.hpp"
#include "std_msgs/msg/float32_multi_array.hpp"
#include "std_msgs/msg/int32_multi_array.hpp"
#include "std_msgs/msg/int8.hpp"

using namespace std::chrono_literals;

// Kích thước Frame từ STM32 gửi lên: 1(STX) + 1(ID) + 16(4*float) + 8(4*int16) + 2(CRC) + 1(ETX) = 29 bytes
#pragma pack(push, 1)
struct RobotFrame {
    uint8_t stx;
    uint8_t id;
    float speed[4];       // Vận tốc 4 động cơ
    int16_t pulse[4];     // Xung 4 động cơ
    uint16_t crc;
    uint8_t etx;
};
#pragma pack(pop)

// Kích thước Frame gửi xuống STM32: 1(STX) + 1(ID) + 16(4*float) + 2(CRC) + 1(ETX) = 21 bytes
#pragma pack(push, 1)
struct ControlFrame {
    uint8_t stx;
    uint8_t id;
    float set_vel[4];     // Vận tốc đặt 4 động cơ
    uint16_t crc;
    uint8_t etx;
};
#pragma pack(pop)

class UARTNode : public rclcpp::Node {
public:
    UARTNode() : Node("uart_node") {
        // Cấu hình cổng Serial
        serial_port_ = open("/dev/ttyAMA0", O_RDWR | O_NOCTTY);
        if (serial_port_ < 0) {
            RCLCPP_ERROR(this->get_logger(), "Không thể mở cổng Serial!");
            return;
        }

        configure_serial();

        // Lắng nghe topic cmd_vel dạng mảng float để điều khiển 4 bánh
        sub_cmd_vel = this->create_subscription<std_msgs::msg::Float32MultiArray>(
            "cmd_vel", 10, std::bind(&UARTNode::cmd_vel_callback, this, std::placeholders::_1));

        // Lắng nghe topic đổi trạng thái (Stop: 0x01, Run: 0x02)
        sub_control_id = this->create_subscription<std_msgs::msg::Int8>(
            "robot_control_id", 10, [this](const std_msgs::msg::Int8::SharedPtr msg) {
                this->current_id_ = msg->data;
            });

        // 0x01 tương đương với CMD_STOP_ROBOT trong STM32
        current_id_ = 0x01; 

        // Publisher cho vận tốc (rad/s) và số xung 4 bánh
        pub_speeds = this->create_publisher<std_msgs::msg::Float32MultiArray>("motor_speeds", 10);
        pub_pulses = this->create_publisher<std_msgs::msg::Int32MultiArray>("motor_pulses", 10);
        
        // Timer đọc Serial
        read_timer_ = this->create_wall_timer(10ms, std::bind(&UARTNode::uart_loop, this));
        
        RCLCPP_INFO(this->get_logger(), "UART Node (4 Motors) - Ready.");
    }

private:
    void configure_serial() 
    {
        struct termios tty;
        if(tcgetattr(serial_port_, &tty) != 0) {
            RCLCPP_ERROR(this->get_logger(), "Không thể lấy cấu hình serial hiện tại");
            return;
        }

        cfsetospeed(&tty, B115200);
        cfsetispeed(&tty, B115200);

        tty.c_cflag &= ~CSIZE;
        tty.c_cflag |= CS8;
        tty.c_cflag &= ~PARENB;
        tty.c_cflag &= ~CSTOPB;
        tty.c_cflag |= (CLOCAL | CREAD);

        tty.c_lflag &= ~(ICANON | ECHO | ECHOE | ISIG);
        tty.c_iflag &= ~(IXON | IXOFF | IXANY);
        tty.c_iflag &= ~(IGNBRK | BRKINT | PARMRK | ISTRIP | INLCR | IGNCR | ICRNL);
        tty.c_oflag &= ~OPOST;

        tty.c_cc[VMIN] = 0;
        tty.c_cc[VTIME] = 0;

        tcsetattr(serial_port_, TCSANOW, &tty);
        tcflush(serial_port_, TCIOFLUSH);
        fcntl(serial_port_, F_SETFL, 0);
    }

    void cmd_vel_callback(const std_msgs::msg::Float32MultiArray::SharedPtr msg) 
    {
        // Có 2 format có thể gửi qua topic cmd_vel:
        // Format 1 (5 giá trị): [ID, V1, V2, V3, V4]
        if (msg->data.size() >= 5) 
        {
            uint8_t id_from_msg = static_cast<uint8_t>(msg->data[0]);
            float speeds[4] = {msg->data[1], msg->data[2], msg->data[3], msg->data[4]};
            send_control_frame(speeds, id_from_msg);
        }
        // Format 2 (4 giá trị): [V1, V2, V3, V4], dùng current_id_ hiện tại
        else if (msg->data.size() == 4)
        {
            float speeds[4] = {msg->data[0], msg->data[1], msg->data[2], msg->data[3]};
            send_control_frame(speeds, current_id_);
        }
        else 
        {
            RCLCPP_WARN(this->get_logger(), "Dữ liệu cmd_vel cần có 4 hoặc 5 phần tử!");
        }
    }

    void send_control_frame(float* speeds, uint8_t id) 
    {
        ControlFrame frame;

        frame.stx = 0xAA;
        frame.id = id;
        for (int i = 0; i < 4; i++) {
            frame.set_vel[i] = speeds[i];
        }
        frame.etx = 0x55;

        // Tính CRC cho: ID (1 byte) + set_vel (16 byte) = 17 byte
        uint8_t* data_ptr = reinterpret_cast<uint8_t*>(&frame.id);
        frame.crc = CRC16_Calculate(data_ptr, 17);

        // Gửi toàn bộ 21 byte
        ssize_t n = write(serial_port_, &frame, sizeof(ControlFrame));
        if (n < (ssize_t)sizeof(ControlFrame)) {
            RCLCPP_ERROR(this->get_logger(), "UART gửi thiếu byte: %ld/%ld", n, sizeof(ControlFrame));
        }
    }

    // --- Bộ giải mã Sliding-Window chống mất đồng bộ UART khi có nhiễu hoặc byte 0xAA trong payload ---
    void parse_rx_buffer() {
        constexpr size_t FRAME_SIZE = sizeof(RobotFrame); // 29 bytes
        while (rx_len_ >= FRAME_SIZE) {
            // Tìm byte STX (0xAA) đầu tiên
            size_t stx_pos = 0;
            while (stx_pos < rx_len_ && rx_buf_[stx_pos] != 0xAA) {
                ++stx_pos;
            }
            if (stx_pos > 0) {
                rx_len_ -= stx_pos;
                if (rx_len_ > 0) {
                    std::memmove(rx_buf_, rx_buf_ + stx_pos, rx_len_);
                }
                if (rx_len_ < FRAME_SIZE) {
                    break;
                }
            }

            // Kiểm tra ETX + CRC16 trước khi chấp nhận frame
            RobotFrame frame{};
            std::memcpy(&frame, rx_buf_, FRAME_SIZE);
            uint16_t calc_crc = CRC16_Calculate(&rx_buf_[1], 25);

            if (frame.etx == 0x55 && calc_crc == frame.crc) {
                auto speed_msg = std_msgs::msg::Float32MultiArray();
                speed_msg.data = {frame.speed[0], frame.speed[1], frame.speed[2], frame.speed[3]};
                pub_speeds->publish(speed_msg);

                auto pulse_msg = std_msgs::msg::Int32MultiArray();
                pulse_msg.data = {
                    static_cast<int32_t>(frame.pulse[0]),
                    static_cast<int32_t>(frame.pulse[1]),
                    static_cast<int32_t>(frame.pulse[2]),
                    static_cast<int32_t>(frame.pulse[3])
                };
                pub_pulses->publish(pulse_msg);

                // Đã dùng trọn 29 byte hợp lệ -> dịch bỏ 29 byte
                rx_len_ -= FRAME_SIZE;
                if (rx_len_ > 0) {
                    std::memmove(rx_buf_, rx_buf_ + FRAME_SIZE, rx_len_);
                }
            } else {
                // Byte 0xAA giả nằm trong dữ liệu hoặc rớt byte -> chỉ bỏ ĐÚNG 1 byte để tái đồng bộ ngay
                ++resync_drops_;
                RCLCPP_WARN_THROTTLE(
                    this->get_logger(), *this->get_clock(), 2000,
                    "UART resync (tổng số lần trượt/nhiễu: %lu)",
                    static_cast<unsigned long>(resync_drops_));
                --rx_len_;
                if (rx_len_ > 0) {
                    std::memmove(rx_buf_, rx_buf_ + 1, rx_len_);
                }
            }
        }
    }

    void uart_loop() {
        uint8_t temp_buf[256];
        // Đọc cạn FIFO UART trong mỗi chu kỳ 10ms để không bao giờ bị trễ dữ liệu encoder cũ
        for (int iter = 0; iter < 16; ++iter) {
            ssize_t n = read(serial_port_, temp_buf, sizeof(temp_buf));
            if (n <= 0) {
                break;
            }
            size_t count = static_cast<size_t>(n);
            if (rx_len_ + count > sizeof(rx_buf_)) {
                // Tránh tràn buffer: giữ lại phần đuôi mới nhất
                size_t keep = std::min(rx_len_, sizeof(RobotFrame) - 1);
                if (keep > 0) {
                    std::memmove(rx_buf_, rx_buf_ + (rx_len_ - keep), keep);
                }
                rx_len_ = keep;
                if (count > sizeof(rx_buf_) - rx_len_) {
                    count = sizeof(rx_buf_) - rx_len_;
                }
            }
            std::memcpy(rx_buf_ + rx_len_, temp_buf, count);
            rx_len_ += count;
            parse_rx_buffer();
        }
    }

    // --- Hàm tính CRC16 chuẩn (Giống y hệt trên STM32) ---
    unsigned short CRC16_Calculate(const unsigned char* data, size_t length)
    {
        unsigned short crc = 0xFFFF;
        for (size_t i = 0; i < length; ++i)
        {
            crc ^= data[i];
            for (char j = 8; j != 0; --j)
            {
                if ((crc & 0x0001) != 0)
                {
                    crc >>= 1;
                    crc ^= 0xA001;
                }
                else
                    crc = (crc >> 1);
            }
        }
        return crc;
    }

    uint8_t rx_buf_[1024]{};
    size_t rx_len_ = 0;
    uint64_t resync_drops_ = 0;
    int serial_port_;
    uint8_t current_id_;

    rclcpp::TimerBase::SharedPtr read_timer_;
    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_speeds;
    rclcpp::Publisher<std_msgs::msg::Int32MultiArray>::SharedPtr pub_pulses;
    rclcpp::Subscription<std_msgs::msg::Int8>::SharedPtr sub_control_id;
    rclcpp::Subscription<std_msgs::msg::Float32MultiArray>::SharedPtr sub_cmd_vel;
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    rclcpp::spin(std::make_shared<UARTNode>());
    rclcpp::shutdown();
    return 0;
}