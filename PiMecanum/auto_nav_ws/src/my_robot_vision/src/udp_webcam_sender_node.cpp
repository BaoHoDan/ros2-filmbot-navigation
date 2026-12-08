/**
 * @file udp_webcam_sender_node.cpp
 * @brief Node C++ thuần (Zero Python) đọc trực tiếp MJPEG phần cứng từ USB Webcam qua V4L2
 *        và phát qua UDP riêng (mặc định cổng 8002) sang Laptop của Trí để nhận diện AI.
 *
 * Ưu điểm giảm tải CPU/nhiệt độ cho Raspberry Pi 4:
 *  - Không chạy Python, không nén lại JPEG bằng phần mềm (lấy nguyên khung MJPEG từ webcam).
 *  - Chế độ Auto-Subscribe: Chỉ mở webcam và phát khi Laptop gửi gói "SUB" (hoặc cấu hình target_ip).
 *  - Tự động đóng webcam về 0% CPU sau idle_timeout_sec nếu Laptop ngắt kết nối hoặc gửi "UNSUB".
 *
 * Giao thức gói UDP Chunk ('TR' header 8 byte, Big-Endian):
 *  - Byte 0..1 : 'T', 'R'
 *  - Byte 2..3 : uint16 frame_id
 *  - Byte 4..5 : uint16 chunk_idx (0 .. total_chunks - 1)
 *  - Byte 6..7 : uint16 total_chunks
 *  - Byte 8..N : Dữ liệu JPEG slice (tối đa chunk_size bytes, mặc định 1400B an toàn MTU)
 */

#include <rclcpp/rclcpp.hpp>

#include <arpa/inet.h>
#include <errno.h>
#include <fcntl.h>
#include <linux/videodev2.h>
#include <netinet/in.h>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/select.h>
#include <sys/socket.h>
#include <unistd.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

#ifdef HAS_OPENCV
#include <opencv2/opencv.hpp>
#endif

namespace {

struct V4L2Buffer {
    void* start = nullptr;
    size_t length = 0;
};

int xioctl(int fd, unsigned long request, void* arg) {
    int r = 0;
    do {
        r = ioctl(fd, request, arg);
    } while (r == -1 && errno == EINTR);
    return r;
}

}  // namespace

class UdpWebcamSenderNode : public rclcpp::Node {
public:
    UdpWebcamSenderNode() : Node("udp_webcam_sender_node") {
        this->declare_parameter<std::string>("device", "/dev/video0");
        this->declare_parameter<int>("width", 640);
        this->declare_parameter<int>("height", 480);
        this->declare_parameter<int>("fps", 15);
        this->declare_parameter<int>("listen_port", 8002);
        this->declare_parameter<std::string>("target_ip", "");
        this->declare_parameter<int>("target_port", 8002);
        this->declare_parameter<int>("jpeg_quality", 55);
        this->declare_parameter<double>("idle_timeout_sec", 10.0);
        this->declare_parameter<int>("chunk_size", 1400);

        device_ = this->get_parameter("device").as_string();
        width_ = std::max(160, static_cast<int>(this->get_parameter("width").as_int()));
        height_ = std::max(120, static_cast<int>(this->get_parameter("height").as_int()));
        fps_ = std::clamp(static_cast<int>(this->get_parameter("fps").as_int()), 1, 60);
        listen_port_ = static_cast<int>(this->get_parameter("listen_port").as_int());
        target_ip_ = this->get_parameter("target_ip").as_string();
        target_port_ = static_cast<int>(this->get_parameter("target_port").as_int());
        jpeg_quality_ = std::clamp(static_cast<int>(this->get_parameter("jpeg_quality").as_int()), 10, 95);
        idle_timeout_sec_ = std::max(1.0, this->get_parameter("idle_timeout_sec").as_double());
        chunk_size_ = std::clamp(static_cast<int>(this->get_parameter("chunk_size").as_int()), 512, 60000);

        if (!setup_udp_socket()) {
            RCLCPP_FATAL(this->get_logger(), "Không thể khởi tạo UDP socket cổng %d", listen_port_);
            return;
        }

        if (!target_ip_.empty()) {
            std::memset(&static_addr_, 0, sizeof(static_addr_));
            static_addr_.sin_family = AF_INET;
            static_addr_.sin_port = htons(static_cast<uint16_t>(target_port_));
            if (inet_pton(AF_INET, target_ip_.c_str(), &static_addr_.sin_addr) == 1) {
                has_static_target_ = true;
            } else {
                RCLCPP_WARN(this->get_logger(), "target_ip không hợp lệ: '%s' -> chỉ dùng Auto-Subscribe.", target_ip_.c_str());
            }
        }

        running_ = true;
        sub_thread_ = std::thread(&UdpWebcamSenderNode::sub_listener_loop, this);
        cap_thread_ = std::thread(&UdpWebcamSenderNode::capture_loop, this);

        RCLCPP_INFO(this->get_logger(), "=======================================================");
        RCLCPP_INFO(this->get_logger(), " C++ UDP Webcam Sender Node Đã Khởi Động (Zero Python)");
        RCLCPP_INFO(this->get_logger(), " Camera: %s (%dx%d @ %d fps) | UDP Port: %d",
                    device_.c_str(), width_, height_, fps_, listen_port_);
        if (has_static_target_) {
            RCLCPP_INFO(this->get_logger(), " Đích tĩnh: %s:%d (kèm Auto-Subscribe 'SUB')",
                        target_ip_.c_str(), target_port_);
        } else {
            RCLCPP_INFO(this->get_logger(), " Chế độ chờ Laptop gửi 'SUB' tới cổng %d (0%% CPU khi rảnh)",
                        listen_port_);
        }
        RCLCPP_INFO(this->get_logger(), "=======================================================");
    }

    ~UdpWebcamSenderNode() override {
        running_ = false;
        if (sock_fd_ >= 0) {
            shutdown(sock_fd_, SHUT_RDWR);
            close(sock_fd_);
            sock_fd_ = -1;
        }
        if (sub_thread_.joinable()) {
            sub_thread_.join();
        }
        if (cap_thread_.joinable()) {
            cap_thread_.join();
        }
        close_camera();
    }

private:
    bool setup_udp_socket() {
        sock_fd_ = socket(AF_INET, SOCK_DGRAM, 0);
        if (sock_fd_ < 0) {
            return false;
        }

        int opt = 1;
        setsockopt(sock_fd_, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

        int sndbuf = 512 * 1024;
        setsockopt(sock_fd_, SOL_SOCKET, SO_SNDBUF, &sndbuf, sizeof(sndbuf));

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = INADDR_ANY;
        addr.sin_port = htons(static_cast<uint16_t>(listen_port_));

        if (bind(sock_fd_, reinterpret_cast<sockaddr*>(&addr), sizeof(addr)) < 0) {
            RCLCPP_ERROR(this->get_logger(), "Bind UDP cổng %d thất bại: %s", listen_port_, std::strerror(errno));
            close(sock_fd_);
            sock_fd_ = -1;
            return false;
        }
        return true;
    }

    void sub_listener_loop() {
        char buf[128];
        while (running_ && rclcpp::ok()) {
            sockaddr_in sender{};
            socklen_t len = sizeof(sender);
            ssize_t n = recvfrom(sock_fd_, buf, sizeof(buf) - 1, 0,
                                 reinterpret_cast<sockaddr*>(&sender), &len);
            if (n <= 0) {
                if (!running_ || sock_fd_ < 0) {
                    break;
                }
                continue;
            }
            buf[n] = '\0';

            // Trim trailing CR/LF/spaces
            std::string cmd(buf);
            while (!cmd.empty() && (cmd.back() == '\n' || cmd.back() == '\r' || cmd.back() == ' ')) {
                cmd.pop_back();
            }

            char ip_str[INET_ADDRSTRLEN]{};
            inet_ntop(AF_INET, &sender.sin_addr, ip_str, sizeof(ip_str));
            uint16_t sender_port = ntohs(sender.sin_port);

            if (cmd == "SUB" || cmd == "PING" || cmd == "HELLO") {
                bool is_new = false;
                {
                    std::lock_guard<std::mutex> lock(sub_mutex_);
                    if (!has_subscriber_ ||
                        sub_addr_.sin_addr.s_addr != sender.sin_addr.s_addr ||
                        sub_addr_.sin_port != sender.sin_port) {
                        is_new = true;
                    }
                    sub_addr_ = sender;
                    has_subscriber_ = true;
                    last_sub_time_ = std::chrono::steady_clock::now();
                }
                if (is_new) {
                    RCLCPP_INFO(this->get_logger(), "Laptop %s:%u đã đăng ký nhận luồng UDP Webcam!", ip_str, sender_port);
                }
                const char* ack = "SUB_OK";
                sendto(sock_fd_, ack, std::strlen(ack), 0,
                       reinterpret_cast<sockaddr*>(&sender), sizeof(sender));
            } else if (cmd == "UNSUB") {
                {
                    std::lock_guard<std::mutex> lock(sub_mutex_);
                    has_subscriber_ = false;
                }
                RCLCPP_INFO(this->get_logger(), "Laptop %s:%u đã hủy đăng ký (UNSUB). Tạm ngưng camera.", ip_str, sender_port);
            }
        }
    }

    bool open_v4l2_mjpeg() {
        v4l2_fd_ = open(device_.c_str(), O_RDWR | O_NONBLOCK, 0);
        if (v4l2_fd_ < 0) {
            RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 3000,
                                 "Không mở được thiết bị V4L2 %s: %s", device_.c_str(), std::strerror(errno));
            return false;
        }

        v4l2_format fmt{};
        fmt.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        fmt.fmt.pix.width = static_cast<uint32_t>(width_);
        fmt.fmt.pix.height = static_cast<uint32_t>(height_);
        fmt.fmt.pix.pixelformat = V4L2_PIX_FMT_MJPEG;
        fmt.fmt.pix.field = V4L2_FIELD_ANY;

        if (xioctl(v4l2_fd_, VIDIOC_S_FMT, &fmt) == -1 || fmt.fmt.pix.pixelformat != V4L2_PIX_FMT_MJPEG) {
            RCLCPP_WARN(this->get_logger(), "Camera %s không hỗ trợ MJPEG phần cứng qua V4L2.", device_.c_str());
            close_v4l2();
            return false;
        }

        v4l2_streamparm parm{};
        parm.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        parm.parm.capture.timeperframe.numerator = 1;
        parm.parm.capture.timeperframe.denominator = static_cast<uint32_t>(fps_);
        xioctl(v4l2_fd_, VIDIOC_S_PARM, &parm);

        v4l2_requestbuffers req{};
        req.count = 4;
        req.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        req.memory = V4L2_MEMORY_MMAP;
        if (xioctl(v4l2_fd_, VIDIOC_REQBUFS, &req) == -1 || req.count < 2) {
            RCLCPP_ERROR(this->get_logger(), "V4L2 VIDIOC_REQBUFS thất bại trên %s.", device_.c_str());
            close_v4l2();
            return false;
        }

        v4l2_buffers_.resize(req.count);
        for (uint32_t i = 0; i < req.count; ++i) {
            v4l2_buffer buf{};
            buf.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            buf.memory = V4L2_MEMORY_MMAP;
            buf.index = i;
            if (xioctl(v4l2_fd_, VIDIOC_QUERYBUF, &buf) == -1) {
                close_v4l2();
                return false;
            }
            void* ptr = mmap(nullptr, buf.length, PROT_READ | PROT_WRITE, MAP_SHARED, v4l2_fd_, buf.m.offset);
            if (ptr == MAP_FAILED) {
                close_v4l2();
                return false;
            }
            v4l2_buffers_[i].start = ptr;
            v4l2_buffers_[i].length = buf.length;
        }

        for (uint32_t i = 0; i < req.count; ++i) {
            v4l2_buffer buf{};
            buf.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            buf.memory = V4L2_MEMORY_MMAP;
            buf.index = i;
            if (xioctl(v4l2_fd_, VIDIOC_QBUF, &buf) == -1) {
                close_v4l2();
                return false;
            }
        }

        v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
        if (xioctl(v4l2_fd_, VIDIOC_STREAMON, &type) == -1) {
            RCLCPP_ERROR(this->get_logger(), "V4L2 VIDIOC_STREAMON thất bại trên %s.", device_.c_str());
            close_v4l2();
            return false;
        }

        RCLCPP_INFO(this->get_logger(), "✔ Đã mở V4L2 MJPEG phần cứng: %s (%ux%u)",
                    device_.c_str(), fmt.fmt.pix.width, fmt.fmt.pix.height);
        return true;
    }

    void close_v4l2() {
        if (v4l2_fd_ >= 0) {
            v4l2_buf_type type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
            xioctl(v4l2_fd_, VIDIOC_STREAMOFF, &type);
        }
        for (auto& b : v4l2_buffers_) {
            if (b.start != nullptr && b.start != MAP_FAILED) {
                munmap(b.start, b.length);
            }
        }
        v4l2_buffers_.clear();
        if (v4l2_fd_ >= 0) {
            close(v4l2_fd_);
            v4l2_fd_ = -1;
        }
    }

    bool open_camera() {
        if (open_v4l2_mjpeg()) {
            using_opencv_ = false;
            camera_open_ = true;
            return true;
        }
#ifdef HAS_OPENCV
        RCLCPP_INFO(this->get_logger(), "Thử mở camera qua OpenCV fallback...");
        if (cap_.open(device_, cv::CAP_V4L2) || cap_.open(0)) {
            cap_.set(cv::CAP_PROP_FRAME_WIDTH, width_);
            cap_.set(cv::CAP_PROP_FRAME_HEIGHT, height_);
            cap_.set(cv::CAP_PROP_FPS, fps_);
            using_opencv_ = true;
            camera_open_ = true;
            RCLCPP_INFO(this->get_logger(), "✔ Đã mở Camera OpenCV fallback (%dx%d)", width_, height_);
            return true;
        }
#endif
        camera_open_ = false;
        return false;
    }

    void close_camera() {
        close_v4l2();
#ifdef HAS_OPENCV
        if (cap_.isOpened()) {
            cap_.release();
        }
#endif
        using_opencv_ = false;
        camera_open_ = false;
    }

    void send_jpeg_to_addr(const uint8_t* data, size_t len, uint16_t fid, uint64_t capture_ts_ms, const sockaddr_in& dest) {
        const size_t max_payload = static_cast<size_t>(chunk_size_);
        const uint16_t total_chunks = static_cast<uint16_t>((len + max_payload - 1) / max_payload);
        if (total_chunks == 0) {
            return;
        }

        // Header 16 bytes (Mục 3.4): 'TR' (2B) + frame_id (2B) + chunk_idx (2B) + total_chunks (2B) + capture_ts_ms (8B)
        constexpr size_t kHeaderSize = 16;
        std::vector<uint8_t> packet(kHeaderSize + max_payload);
        packet[0] = 'T';
        packet[1] = 'R';
        uint16_t fid_net = htons(fid);
        uint16_t tot_net = htons(total_chunks);
        std::memcpy(packet.data() + 2, &fid_net, 2);
        std::memcpy(packet.data() + 6, &tot_net, 2);
        for (int i = 0; i < 8; ++i) {
            packet[8 + i] = static_cast<uint8_t>((capture_ts_ms >> (56 - 8 * i)) & 0xFFU);
        }

        for (uint16_t idx = 0; idx < total_chunks; ++idx) {
            size_t offset = static_cast<size_t>(idx) * max_payload;
            size_t slice_len = std::min(max_payload, len - offset);
            uint16_t idx_net = htons(idx);
            std::memcpy(packet.data() + 4, &idx_net, 2);
            std::memcpy(packet.data() + kHeaderSize, data + offset, slice_len);

            sendto(sock_fd_, packet.data(), kHeaderSize + slice_len, 0,
                   reinterpret_cast<const sockaddr*>(&dest), sizeof(dest));
        }
    }

    void broadcast_jpeg(const uint8_t* data, size_t len, uint64_t capture_ts_ms, bool send_sub, const sockaddr_in& sub_copy) {
        if (len < 4 || sock_fd_ < 0) {
            return;
        }
        const uint16_t fid = frame_id_++;
        if (send_sub) {
            send_jpeg_to_addr(data, len, fid, capture_ts_ms, sub_copy);
        }
        if (has_static_target_) {
            bool same_as_sub = send_sub &&
                               (static_addr_.sin_addr.s_addr == sub_copy.sin_addr.s_addr) &&
                               (static_addr_.sin_port == sub_copy.sin_port);
            if (!same_as_sub) {
                send_jpeg_to_addr(data, len, fid, capture_ts_ms, static_addr_);
            }
        }
    }

    void capture_loop() {
        const auto min_interval = std::chrono::microseconds(1000000 / fps_);
        auto last_sent_time = std::chrono::steady_clock::now() - min_interval;

        while (running_ && rclcpp::ok()) {
            bool send_sub = false;
            sockaddr_in sub_copy{};
            {
                std::lock_guard<std::mutex> lock(sub_mutex_);
                if (has_subscriber_) {
                    double elapsed = std::chrono::duration<double>(
                        std::chrono::steady_clock::now() - last_sub_time_).count();
                    if (elapsed > idle_timeout_sec_) {
                        has_subscriber_ = false;
                        RCLCPP_INFO(this->get_logger(), "Laptop hết timeout %.0fs không PING/SUB -> Tạm tắt camera để hạ nhiệt Pi.",
                                    idle_timeout_sec_);
                    } else {
                        send_sub = true;
                        sub_copy = sub_addr_;
                    }
                }
            }

            if (!send_sub && !has_static_target_) {
                if (camera_open_) {
                    close_camera();
                }
                std::this_thread::sleep_for(std::chrono::milliseconds(50));
                continue;
            }

            if (!camera_open_) {
                if (!open_camera()) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(1000));
                    continue;
                }
            }

            if (!using_opencv_) {
                fd_set fds;
                FD_ZERO(&fds);
                FD_SET(v4l2_fd_, &fds);
                timeval tv{};
                tv.tv_sec = 0;
                tv.tv_usec = 500000;

                int r = select(v4l2_fd_ + 1, &fds, nullptr, nullptr, &tv);
                if (r <= 0) {
                    if (r < 0 && errno != EINTR) {
                        RCLCPP_WARN_THROTTLE(this->get_logger(), *this->get_clock(), 3000,
                                             "Lỗi select() V4L2 -> mở lại camera.");
                        close_camera();
                    }
                    continue;
                }

                v4l2_buffer buf{};
                buf.type = V4L2_BUF_TYPE_VIDEO_CAPTURE;
                buf.memory = V4L2_MEMORY_MMAP;
                if (xioctl(v4l2_fd_, VIDIOC_DQBUF, &buf) == -1) {
                    if (errno != EAGAIN) {
                        close_camera();
                    }
                    continue;
                }

                auto now = std::chrono::steady_clock::now();
                const uint8_t* ptr = static_cast<const uint8_t*>(v4l2_buffers_[buf.index].start);
                size_t len = buf.bytesused;
                if ((now - last_sent_time) >= min_interval &&
                    len >= 4 && ptr[0] == 0xFF && ptr[1] == 0xD8) {
                    uint64_t ts_ms = static_cast<uint64_t>(
                        std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count());
                    broadcast_jpeg(ptr, len, ts_ms, send_sub, sub_copy);
                    last_sent_time = now;
                }

                if (xioctl(v4l2_fd_, VIDIOC_QBUF, &buf) == -1) {
                    close_camera();
                }
            } else {
#ifdef HAS_OPENCV
                cv::Mat frame;
                if (!cap_.read(frame) || frame.empty()) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(20));
                    continue;
                }
                auto now = std::chrono::steady_clock::now();
                if ((now - last_sent_time) >= min_interval) {
                    std::vector<uint8_t> jpeg_buf;
                    std::vector<int> params = {cv::IMWRITE_JPEG_QUALITY, jpeg_quality_};
                    if (cv::imencode(".jpg", frame, jpeg_buf, params)) {
                        uint64_t ts_ms = static_cast<uint64_t>(
                            std::chrono::duration_cast<std::chrono::milliseconds>(now.time_since_epoch()).count());
                        broadcast_jpeg(jpeg_buf.data(), jpeg_buf.size(), ts_ms, send_sub, sub_copy);
                        last_sent_time = now;
                    }
                }
#endif
            }
        }
    }

    // Parameters
    std::string device_;
    int width_ = 640;
    int height_ = 480;
    int fps_ = 15;
    int listen_port_ = 8002;
    std::string target_ip_;
    int target_port_ = 8002;
    int jpeg_quality_ = 55;
    double idle_timeout_sec_ = 10.0;
    int chunk_size_ = 1400;

    // Socket & Subscriber
    int sock_fd_ = -1;
    bool has_static_target_ = false;
    sockaddr_in static_addr_{};

    std::mutex sub_mutex_;
    bool has_subscriber_ = false;
    sockaddr_in sub_addr_{};
    std::chrono::steady_clock::time_point last_sub_time_{};

    // Camera V4L2 / OpenCV
    int v4l2_fd_ = -1;
    std::vector<V4L2Buffer> v4l2_buffers_;
    bool using_opencv_ = false;
    bool camera_open_ = false;
#ifdef HAS_OPENCV
    cv::VideoCapture cap_;
#endif

    // Threads
    std::atomic<bool> running_{false};
    uint16_t frame_id_ = 0;
    std::thread sub_thread_;
    std::thread cap_thread_;
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    auto node = std::make_shared<UdpWebcamSenderNode>();
    rclcpp::spin(node);
    rclcpp::shutdown();
    return 0;
}
