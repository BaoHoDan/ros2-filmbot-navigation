# RobotApp (`RobotCameraApp`)

Ứng dụng Android (Java) điều khiển robot Mecanum 4 bánh, Gimbal DJI RS 3 Mini, giám sát trạng thái BLE trên Raspberry Pi và phát/nhận luồng camera FPV độ trễ thấp.

## Tính năng chính
- **Hai vai trò thiết bị:**
  - **Thiết bị điều khiển (Controller):** Buồng lái FPV toàn màn hình với Joystick ảo 360°, nút xoay, E-Stop nổi, chế độ Thủ công / Tự động (Auto Follow), bảng Giám sát Telemetry thời gian thực.
  - **Thiết bị streaming (Streamer):** Máy chủ MJPEG HTTP cổng `8080` (CameraX), chụp ảnh, quay video HD, zoom và điều khiển từ xa.
- **Giao thức thống nhất UDP cổng `5001`:**
  - Lái xe Mecanum (`47B`), nhận Telemetry xe (`86B`), yêu cầu gửi lại gói mất (`5B`).
  - Điều khiển Gimbal DJI RS 3 Mini qua frame `0x20` (`21B`, `MOVE_VEL` ~15 Hz, `STOP` và các lệnh một lần `0x02–0x08` có retry + ACK), nhận Telemetry Gimbal qua `0x21` (`24B`) và trạng thái BLE trên Raspberry Pi (`GameSir T1d`, `DJI RS 3 Mini`, cờ `E-Stop`) qua `0x22` (`9 + 6×N` byte).
- **Đồng bộ nút bấm & Auto Follow:** UDP cổng `5005` giữa Android và ứng dụng PC WinForms.
- **Giao diện tự co giãn chống chồng chéo:** Khóa `fontScale = 1.0f` và sử dụng đơn vị `dp` cho mọi điều khiển để hiển thị ổn định trên điện thoại nhỏ, điện thoại lớn và tablet.

## Build ứng dụng
Mở dự án bằng Android Studio hoặc chạy Gradle Wrapper:

```bash
# Windows
.\gradlew.bat assembleDebug

# Linux / macOS
./gradlew assembleDebug
```

File APK debug sau khi build nằm tại:
`app/build/outputs/apk/debug/app-debug.apk`
