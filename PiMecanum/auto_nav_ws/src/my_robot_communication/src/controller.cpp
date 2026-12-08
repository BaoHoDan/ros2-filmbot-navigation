#include <memory>
#include <chrono>
#include <cmath>
#include <algorithm>
#include <thread>
#include <atomic>
#include <cstring>
#include <fcntl.h>
#include <unistd.h>
#include <sys/socket.h>
#include <arpa/inet.h>
#include <linux/joystick.h>

#include <bluetooth/bluetooth.h>
#include <bluetooth/l2cap.h>
#include <bluetooth/hci.h>
#include <bluetooth/hci_lib.h>

#include "rclcpp/rclcpp.hpp"
#include "std_msgs/msg/float32_multi_array.hpp"
#include "std_msgs/msg/int8.hpp"
#include "std_msgs/msg/string.hpp"
#include "std_srvs/srv/trigger.hpp"

using namespace std::chrono_literals;

class GamepadControllerNode : public rclcpp::Node {
public:
    GamepadControllerNode() : Node("controller_node"), running_(true) {
        // --- 1. Khởi tạo Publishers ---
        // Gửi mảng 10 số float điều khiển xuống robot_main_controller
        pub_manual_cmd_ = this->create_publisher<std_msgs::msg::Float32MultiArray>("cmd_vel_manual", 10);
        // Gửi chế độ hoạt động của xe (0x01: Stop, 0x03: Manual, 0x04: Circle, 0x05: Return Home)
        pub_mode_ = this->create_publisher<std_msgs::msg::Int8>("robot_mode", 10);

        // --- 2. Khởi tạo Service Clients điều khiển Camera & Auto Follow ---
        photo_cli_       = this->create_client<std_srvs::srv::Trigger>("phone_camera/take_photo");
        vid_start_cli_   = this->create_client<std_srvs::srv::Trigger>("phone_camera/start_video");
        vid_stop_cli_    = this->create_client<std_srvs::srv::Trigger>("phone_camera/stop_video");
        cam_switch_cli_  = this->create_client<std_srvs::srv::Trigger>("phone_camera/switch_camera");
        stream_start_cli_= this->create_client<std_srvs::srv::Trigger>("phone_camera/start_stream");
        stream_stop_cli_ = this->create_client<std_srvs::srv::Trigger>("phone_camera/stop_stream");
        follow_start_cli_= this->create_client<std_srvs::srv::Trigger>("follow/start");
        follow_stop_cli_ = this->create_client<std_srvs::srv::Trigger>("follow/stop");

        // Theo dõi trạng thái follow/status để đồng bộ biết xe đang AUTO hay MANUAL
        sub_follow_status_ = this->create_subscription<std_msgs::msg::String>(
            "follow/status", 10, [this](const std_msgs::msg::String::SharedPtr msg) {
                bool is_idle = (msg->data.rfind("IDLE", 0) == 0);
                auto_follow_active_.store(!is_idle);
            });

        // Tốc độ góc tối đa mặc định: 10.0 rad/s (giống maxGamepadSpeed trong Form1)
        max_speed_ = 10.0f;
        emergency_stopped_ = false;
        last_heartbeat_time_ = this->now();

        // --- 3. Mở luồng đa nhiệm nhận tín hiệu tay cầm (không chiếm quyền hci0 của BlueZ) ---
        js_thread_       = std::thread(&GamepadControllerNode::joystick_device_loop, this);
        raw_sock_thread_ = std::thread(&GamepadControllerNode::raw_socket_loop, this);

        // Timer watchdog: Tự động ngắt động cơ an toàn nếu mất sóng tay cầm > 0.4s
        watchdog_timer_ = this->create_wall_timer(50ms, std::bind(&GamepadControllerNode::watchdog_check, this));

        RCLCPP_INFO(this->get_logger(), "==========================================================");
        RCLCPP_INFO(this->get_logger(), "  Mecanum C++ Controller Node: DONG BO 100%% THEO FORM1 C#");
        RCLCPP_INFO(this->get_logger(), "  - Can Trai (LS)   : Tien / Lui / Dat ngang Trai-Phai");
        RCLCPP_INFO(this->get_logger(), "  - Can Phai (RS) X : Xoay Tron Tai Cho Trai / Phai");
        RCLCPP_INFO(this->get_logger(), "  - Can Phai (RS) Y : Tang / Giam toc do xe (2.0 - 30 rad/s)");
        RCLCPP_INFO(this->get_logger(), "  - Nut X           : Dung Khan Cap (Emergency Stop)");
        RCLCPP_INFO(this->get_logger(), "  - Nut Y           : BAT / TAT AUTO FOLLOW (Dong bo App Android)");
        RCLCPP_INFO(this->get_logger(), "  - Nut A           : Quay Ve Goc Toa Do (Return Home - Mode 0x05)");
        RCLCPP_INFO(this->get_logger(), "  - Nut B           : Dung Mem & Ve Manual (Mode 0x01)");
        RCLCPP_INFO(this->get_logger(), "  - Co LT (L2)      : Chup anh do phan giai cao (TakePhoto)");
        RCLCPP_INFO(this->get_logger(), "  - Co RT (R2)      : Doi Camera Truoc <-> Sau (SwitchCamera)");
        RCLCPP_INFO(this->get_logger(), "  - Nut LB (L1)     : Bat dau quay Video (StartRecord)");
        RCLCPP_INFO(this->get_logger(), "  - Nut RB (R1)     : Dung quay Video (StopRecord)");
        RCLCPP_INFO(this->get_logger(), "==========================================================");
    }

    ~GamepadControllerNode() {
        running_ = false;
        if (ble_thread_.joinable()) ble_thread_.join();
        if (js_thread_.joinable()) js_thread_.join();
        if (raw_sock_thread_.joinable()) raw_sock_thread_.join();
    }

private:
    // =========================================================================
    // HÀM PUBLISH CHẾ ĐỘ HOẠT ĐỘNG
    // =========================================================================
    void publish_state(int8_t state) {
        auto mode_msg = std_msgs::msg::Int8();
        mode_msg.data = state;
        pub_mode_->publish(mode_msg);
    }

    void broadcast_mode_to_app(bool is_auto) {
        int sock = socket(AF_INET, SOCK_DGRAM, 0);
        if (sock < 0) return;
        int bcast = 1;
        setsockopt(sock, SOL_SOCKET, SO_BROADCAST, &bcast, sizeof(bcast));
        const std::string payload = is_auto ? "BTN:AUTO_MODE:AUTO:GAMEPAD" : "BTN:AUTO_MODE:MANUAL:GAMEPAD";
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

    void send_follow_udp_8001(bool enable) {
        int sock = socket(AF_INET, SOCK_DGRAM, 0);
        if (sock < 0) return;
        const std::string payload = enable
            ? "{\"auto_enable\":true,\"cmd\":\"START\"}"
            : "{\"auto_enable\":false,\"cmd\":\"STOP\"}";
        sockaddr_in dst{};
        dst.sin_family = AF_INET;
        dst.sin_port = htons(8001);
        inet_pton(AF_INET, "127.0.0.1", &dst.sin_addr);
        sendto(sock, payload.c_str(), payload.size(), 0,
               reinterpret_cast<sockaddr*>(&dst), sizeof(dst));
        close(sock);
    }

    void set_auto_follow(bool enable) {
        auto_follow_active_.store(enable);
        auto req = std::make_shared<std_srvs::srv::Trigger::Request>();
        if (enable) {
            emergency_stopped_ = false;
            was_driving_ = false;
            if (follow_start_cli_->service_is_ready()) {
                follow_start_cli_->async_send_request(req);
            }
            send_follow_udp_8001(true);
            broadcast_mode_to_app(true);
            RCLCPP_INFO(this->get_logger(), "[TAY CAM] BAT CHE DO AUTO FOLLOW -> Dong bo len App Android!");
        } else {
            if (follow_stop_cli_->service_is_ready()) {
                follow_stop_cli_->async_send_request(req);
            }
            send_follow_udp_8001(false);
            publish_state(0x01);
            broadcast_mode_to_app(false);
            RCLCPP_INFO(this->get_logger(), "[TAY CAM] TAT AUTO FOLLOW -> Ve che do MANUAL (Dong bo len App Android)!");
        }
    }

    // =========================================================================
    // TÍNH TOÁN ĐỘNG HỌC 4 BÁNH MECANUM VÀ PUBLISH LÊN ROS 2
    // =========================================================================
    void process_control(float lx, float ly, float rx, float ry, uint16_t buttons) {
        last_heartbeat_time_ = this->now();

        // 1. Cần Analog Phải trục Y: Điều chỉnh vô cấp trần tốc độ [2.0 - 30.0 rad/s]
        if (ry > 0.60f) {
            max_speed_ = std::min(30.0f, max_speed_ + 0.15f);
        } else if (ry < -0.60f) {
            max_speed_ = std::max(2.0f, max_speed_ - 0.15f);
        }

        // 2. Xử lý các nút bấm chức năng chuẩn Form1 (X, Y, A, B, LT, RT, LB, RB)
        handle_buttons(buttons);

        // 3. Nếu đang trong trạng thái dừng khẩn cấp thì khóa cứng bánh xe
        if (emergency_stopped_) {
            publish_state(0x01); // STOP

            auto cmd_msg = std_msgs::msg::Float32MultiArray();
            cmd_msg.data = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f};
            pub_manual_cmd_->publish(cmd_msg);
            return;
        }

        // 4. Khóa trục chính & Snap thẳng ±1.00 (giống hệt nút bấm trong Form1, không qua mức lửng +0.74)
        const float threshold = 0.35f;
        float cur_lx = 0.0f;
        float cur_ly = 0.0f;
        float cur_rx = 0.0f;

        if (std::abs(rx) > threshold) {
            cur_rx = (rx > 0.0f) ? 1.0f : -1.0f;
        } else if (std::abs(ly) > threshold || std::abs(lx) > threshold) {
            if (std::abs(ly) >= std::abs(lx)) {
                cur_ly = (ly > 0.0f) ? 1.0f : -1.0f;
                cur_lx = 0.0f;
            } else {
                cur_lx = (lx > 0.0f) ? 1.0f : -1.0f;
                cur_ly = 0.0f;
            }
        }

        bool is_moving = (cur_lx != 0.0f || cur_ly != 0.0f || cur_rx != 0.0f);
        int8_t state_run = is_moving ? 0x03 : 0x01;

        float w1 = 0.0f, w2 = 0.0f, w3 = 0.0f, w4 = 0.0f;
        float vx = 0.0f, vy = 0.0f, w = 0.0f;

        if (is_moving) {
            if (auto_follow_active_.load()) {
                set_auto_follow(false);
            }
            was_driving_ = true;
            // Động học Mecanum chuẩn Form1.cs & robot_controller.cpp:
            // w1 (M1: Trái sau)   = ly + lx + rx
            // w2 (M2: Trái trước) = ly - lx + rx
            // w3 (M3: Phải sau)   = ly - lx - rx
            // w4 (M4: Phải trước) = ly + lx - rx
            float raw_w1 = cur_ly + cur_lx + cur_rx;
            float raw_w2 = cur_ly - cur_lx + cur_rx;
            float raw_w3 = cur_ly - cur_lx - cur_rx;
            float raw_w4 = cur_ly + cur_lx - cur_rx;

            float max_val = std::max({1.0f, std::abs(raw_w1), std::abs(raw_w2), std::abs(raw_w3), std::abs(raw_w4)});
            w1 = (raw_w1 / max_val) * max_speed_;
            w2 = (raw_w2 / max_val) * max_speed_;
            w3 = (raw_w3 / max_val) * max_speed_;
            w4 = (raw_w4 / max_val) * max_speed_;

            vx = cur_ly * (max_speed_ * 0.05f);
            vy = cur_lx * (max_speed_ * 0.05f);
            w  = cur_rx * (max_speed_ * 0.20f);

            publish_state(state_run);
        } else if (was_driving_) {
            was_driving_ = false;
            publish_state(0x01);
        }

        // 5. Publish 10 tham số vận tốc cho robot_main_controller (chỉ gửi khi KHÔNG ở chế độ Auto Follow)
        if (!auto_follow_active_.load()) {
            auto cmd_msg = std_msgs::msg::Float32MultiArray();
            cmd_msg.data = {0.0f, 0.0f, 0.0f, vx, vy, w, w1, w2, w3, w4};
            pub_manual_cmd_->publish(cmd_msg);
        }
    }

    // =========================================================================
    // GIẢI MÃ GÓI 20-BYTE GAMESIR T1d BLE (CHUẨN MSB-FIRST 10-BIT)
    // =========================================================================
    void decode_gamesir_packet(const uint8_t* data, size_t len) {
        if (len < 12) return;
        if (data[0] == 0xA1 && data[1] == 0xC5) {
            // 1. Giải mã 4 trục Analog 10-bit (0..1023, tâm = 512, MSB-first)
            uint16_t lx_raw = ((uint16_t)data[2] << 2) | (data[3] >> 6);
            uint16_t ly_raw = ((uint16_t)(data[3] & 0x3F) << 4) | (data[4] >> 4);
            uint16_t rx_raw = ((uint16_t)(data[4] & 0x0F) << 6) | (data[5] >> 2);
            uint16_t ry_raw = ((uint16_t)(data[5] & 0x03) << 8) | data[6];

            // Chuẩn hóa [-1.0 .. +1.0]
            float lx = ((float)lx_raw - 512.0f) / 512.0f;
            float ly = (512.0f - (float)ly_raw) / 512.0f; // Đẩy tới là Dương (+)
            float rx = ((float)rx_raw - 512.0f) / 512.0f;
            float ry = (512.0f - (float)ry_raw) / 512.0f; // Đẩy lên là Dương (+)

            lx = std::clamp(lx, -1.0f, 1.0f);
            ly = std::clamp(ly, -1.0f, 1.0f);
            rx = std::clamp(rx, -1.0f, 1.0f);
            ry = std::clamp(ry, -1.0f, 1.0f);

            // Hỗ trợ D-Pad (Byte 11) để di chuyển xe nếu cần trái đang ở giữa
            uint8_t dpad = data[11];
            if (std::abs(lx) <= 0.12f && std::abs(ly) <= 0.12f && dpad != 0) {
                if (dpad == 0x01) { ly = 1.0f; }
                else if (dpad == 0x05) { ly = -1.0f; }
                else if (dpad == 0x07) { lx = -1.0f; }
                else if (dpad == 0x03) { lx = 1.0f; }
                else if (dpad == 0x02) { ly = 1.0f; lx = 1.0f; }
                else if (dpad == 0x08) { ly = 1.0f; lx = -1.0f; }
                else if (dpad == 0x04) { ly = -1.0f; lx = 1.0f; }
                else if (dpad == 0x06) { ly = -1.0f; lx = -1.0f; }
            }

            // 2. Nút bấm: Byte 9 (A,B,X,Y,L1,R1), Byte 7 (L2), Byte 8 (R2)
            uint16_t buttons = data[9];
            if (data[7] > 128 || (data[10] & 0x10)) buttons |= 0x0100; // LT (L2)
            if (data[8] > 128 || (data[10] & 0x20)) buttons |= 0x0200; // RT (R2)

            process_control(lx, ly, rx, ry, buttons);
        }
    }

    // =========================================================================
    // XỬ LÝ CÁC PHÍM CHỨC NĂNG (CHUẨN FORM1 C# 100%)
    // =========================================================================
    void handle_buttons(uint16_t btn) {
        static uint16_t prev_btn = 0;
        uint16_t just_pressed = btn & (~prev_btn);
        prev_btn = btn;

        if (just_pressed == 0) return;

        auto req = std::make_shared<std_srvs::srv::Trigger::Request>();

        // 1. Phím X (0x08): DỪNG KHẨN CẤP (EmergencyStopButton_Click)
        if (just_pressed & 0x08) {
            emergency_stopped_ = !emergency_stopped_;
            if (emergency_stopped_) {
                RCLCPP_WARN(this->get_logger(), "[TAY CÂM] Nut X: DUNG KHAN CAP (EMERGENCY STOP)!");
                set_auto_follow(false);
                publish_state(0x01);
            } else {
                RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Nut X: Da mo khoa phanh khan cap.");
            }
        }

        // 2. Phím Y (0x10): BẬT / TẮT CHẠY TỰ ĐỘNG (AUTO FOLLOW) & ĐỒNG BỘ LÊN APP ANDROID
        if (just_pressed & 0x10) {
            bool next_auto = !auto_follow_active_.load();
            set_auto_follow(next_auto);
        }

        // 3. Phím A (0x01): QUAY VỀ GỐC TỌA ĐỘ (ReturnHomeButton_Click -> Mode 0x05)
        if (just_pressed & 0x01) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Nut A: VE GOC TOA DO (Return Home - Mode 0x05)");
            set_auto_follow(false);
            publish_state(0x05);
        }

        // 4. Phím B (0x02): DỪNG MỀM & VỀ THỦ CÔNG (ResetRobotButton_Click -> Mode 0x01)
        if (just_pressed & 0x02) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Nut B: DUNG MEM & VE MANUAL (Mode 0x01)");
            set_auto_follow(false);
            publish_state(0x01);
        }

        // 5. Cò LT / L2 (0x0100): CHỤP ẢNH (TakePhotoButton_Click)
        if (just_pressed & 0x0100) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Co LT (L2): Chup anh (TakePhoto)");
            if (photo_cli_->service_is_ready()) photo_cli_->async_send_request(req);
        }

        // 6. Cò RT / R2 (0x0200): ĐỔI CAMERA TRƯỚC / SAU (SwitchCameraButton_Click)
        if (just_pressed & 0x0200) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Co RT (R2): Doi Camera Truoc <-> Sau");
            if (cam_switch_cli_->service_is_ready()) cam_switch_cli_->async_send_request(req);
        }

        // 7. Nút vai LB / L1 (0x40): BẮT ĐẦU QUAY VIDEO MP4 (StartRecordVideoButton_Click)
        if (just_pressed & 0x40) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Nut LB (L1): Bat dau quay Video MP4");
            if (vid_start_cli_->service_is_ready()) vid_start_cli_->async_send_request(req);
        }

        // 8. Nút vai RB / R1 (0x80): DỪNG QUAY VIDEO MP4 (StopRecordVideoButton_Click)
        if (just_pressed & 0x80) {
            RCLCPP_INFO(this->get_logger(), "[TAY CÂM] Nut RB (R1): Dung quay Video MP4");
            if (vid_stop_cli_->service_is_ready()) vid_stop_cli_->async_send_request(req);
        }
    }

    // =========================================================================
    // LUỒNG 1: KẾT NỐI BLUETOOTH BLE QUA L2CAP NATIVE C++
    // =========================================================================
    void ble_connection_loop() {
        const char* target_mac = "C6:86:A1:05:51:FC";

        while (running_ && rclcpp::ok()) {
            int sock = socket(PF_BLUETOOTH, SOCK_SEQPACKET, BTPROTO_L2CAP);
            if (sock < 0) {
                std::this_thread::sleep_for(2s);
                continue;
            }

            struct sockaddr_l2 dst_addr{};
            dst_addr.l2_family = AF_BLUETOOTH;
            dst_addr.l2_cid = htobs(4);
            dst_addr.l2_bdaddr_type = BDADDR_LE_RANDOM;
            str2ba(target_mac, &dst_addr.l2_bdaddr);

            struct timeval tv{3, 0};
            setsockopt(sock, SOL_SOCKET, SO_RCVTIMEO, &tv, sizeof(tv));

            if (connect(sock, (struct sockaddr*)&dst_addr, sizeof(dst_addr)) == 0) {
                RCLCPP_INFO(this->get_logger(), "Da ket noi truc tiep Bluetooth L2CAP toi GameSir (%s)!", target_mac);

                uint8_t cccd_enable[] = {0x12, 0x12, 0x00, 0x01, 0x00};
                send(sock, cccd_enable, sizeof(cccd_enable), 0);

                uint8_t buf[64];
                while (running_ && rclcpp::ok()) {
                    ssize_t n = recv(sock, buf, sizeof(buf), 0);
                    if (n > 0) {
                        if (n >= 12 && buf[0] == 0x1B) {
                            decode_gamesir_packet(&buf[3], n - 3);
                        } else {
                            decode_gamesir_packet(buf, n);
                        }
                    } else if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
                        continue;
                    } else {
                        break;
                    }
                }
            }

            close(sock);
            std::this_thread::sleep_for(2s);
        }
    }

    // =========================================================================
    // LUỒNG 2: DỰ PHÒNG TAY CẦM TIÊU CHUẨN QUA /dev/input/js*
    // =========================================================================
    void joystick_device_loop() {
        while (running_ && rclcpp::ok()) {
            int fd = open("/dev/input/js0", O_RDONLY);
            if (fd < 0) {
                std::this_thread::sleep_for(2s);
                continue;
            }

            RCLCPP_INFO(this->get_logger(), "Da mo thiet bi Joystick /dev/input/js0!");
            struct js_event e;
            float lx = 0.0f, ly = 0.0f, rx = 0.0f, ry = 0.0f;
            uint16_t btns = 0;

            while (running_ && rclcpp::ok()) {
                ssize_t bytes = read(fd, &e, sizeof(e));
                if (bytes < 0) break;

                if (e.type & JS_EVENT_AXIS) {
                    if (e.number == 0) lx = (float)e.value / 32767.0f;
                    else if (e.number == 1) ly = -(float)e.value / 32767.0f;
                    else if (e.number == 2 || e.number == 3) rx = (float)e.value / 32767.0f;
                    else if (e.number == 4 || e.number == 5) ry = -(float)e.value / 32767.0f;
                    process_control(lx, ly, rx, ry, btns);
                } else if (e.type & JS_EVENT_BUTTON) {
                    if (e.value) btns |= (1 << e.number);
                    else btns &= ~(1 << e.number);
                    process_control(lx, ly, rx, ry, btns);
                }
            }
            close(fd);
            std::this_thread::sleep_for(2s);
        }
    }

    // =========================================================================
    // LUỒNG 3: RAW ZERO-COPY SOCKET (Cổng 5002 nội bộ)
    // =========================================================================
    void raw_socket_loop() {
        int sock = socket(AF_INET, SOCK_DGRAM, 0);
        if (sock < 0) return;

        int opt = 1;
        setsockopt(sock, SOL_SOCKET, SO_REUSEADDR, &opt, sizeof(opt));

        sockaddr_in addr{};
        addr.sin_family = AF_INET;
        addr.sin_addr.s_addr = INADDR_ANY;
        addr.sin_port = htons(5002);

        if (bind(sock, (sockaddr*)&addr, sizeof(addr)) < 0) {
            close(sock);
            return;
        }

        uint8_t buf[128];
        while (running_ && rclcpp::ok()) {
            ssize_t n = recvfrom(sock, buf, sizeof(buf), 0, nullptr, nullptr);
            if (n >= 9) {
                decode_gamesir_packet(buf, n);
            }
        }
        close(sock);
    }

    // =========================================================================
    // WATCHDOG: DỪNG XE AN TOÀN NẾU ĐANG CHẠY MÀ MẤT TÍN HIỆU TAY CẦM
    // =========================================================================
    void watchdog_check() {
        if (was_driving_ && (this->now() - last_heartbeat_time_).seconds() > 0.4) {
            was_driving_ = false;
            publish_state(0x01); // STOP

            auto cmd_msg = std_msgs::msg::Float32MultiArray();
            cmd_msg.data = {0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f};
            pub_manual_cmd_->publish(cmd_msg);
        }
    }

    // Biến thành viên
    std::atomic<bool> running_;
    std::atomic<bool> auto_follow_active_{false};
    float max_speed_;
    bool emergency_stopped_;
    bool was_driving_ = false;
    rclcpp::Time last_heartbeat_time_;

    rclcpp::Publisher<std_msgs::msg::Float32MultiArray>::SharedPtr pub_manual_cmd_;
    rclcpp::Publisher<std_msgs::msg::Int8>::SharedPtr pub_mode_;
    rclcpp::Subscription<std_msgs::msg::String>::SharedPtr sub_follow_status_;

    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr photo_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr vid_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr vid_stop_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr cam_switch_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr stream_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr stream_stop_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr follow_start_cli_;
    rclcpp::Client<std_srvs::srv::Trigger>::SharedPtr follow_stop_cli_;

    std::thread ble_thread_;
    std::thread js_thread_;
    std::thread raw_sock_thread_;
    rclcpp::TimerBase::SharedPtr watchdog_timer_;
};

int main(int argc, char** argv) {
    rclcpp::init(argc, argv);
    auto node = std::make_shared<GamepadControllerNode>();
    rclcpp::spin(node);
    rclcpp::shutdown();
    return 0;
}
