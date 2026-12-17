# Đo khoảng cách từ webcam Raspberry Pi 4

Pi phát hình qua HTTP MJPEG (TCP 8000). Laptop chạy YOLO và tính khoảng cách, sau đó gửi kết quả về chính Pi qua UDP 8001. Khi sử dụng hằng ngày, chạy hai chương trình trên Pi và một chương trình trên laptop.

## Cấu trúc dự án

```text
pi/
  pi4_webcam_stream.cpp       Phát hình webcam qua HTTP
  pi_distance_receiver.cpp    Nhận và in kết quả qua UDP
laptop/
  main.py                     Đo khoảng cách và gửi kết quả
  ground_calibration.py       Hiệu chuẩn mặt sàn
  laptop_stream_viewer.py     Xem thử hình từ Pi
  distance_measurement.py     Tính khoảng cách từ thông số camera
  utils/                      Đọc stream, nhận diện, lọc và gửi kết quả
  config/                     ground_plane_config.json
  calibration/                Dữ liệu camera và kết quả hiệu chuẩn mặt sàn
  models/                     Trọng số yolov8n-pose.pt
.venv/                        Môi trường Python trên laptop
```

Các lệnh dành cho laptop bên dưới chạy từ **thư mục gốc dự án**. Ví dụ dùng tài khoản `hodanbao` và IP `192.168.2.93`. Nếu IP thay đổi, xem IP mới bằng `hostname -I` trên Pi rồi sửa `camera.stream_url` trong `laptop/config/ground_plane_config.json`.

## Cài thư viện trên laptop sau khi clone

Từ thư mục gốc dự án, tạo môi trường ảo bằng Python 3.12 và cài các thư viện dùng để xem hình, hiệu chuẩn và đo khoảng cách:

```bash
python3.12 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
laptop/main.py --help
```

## Chuẩn bị Pi sau khi tải mã nguồn

Trên laptop, chép thư mục chứa hai file C++ sang Pi:

```bash
scp -r pi hodanbao@192.168.2.93:~/
```

Trên Pi, cài thư viện và biên dịch. Chạy lại lệnh biên dịch tương ứng mỗi khi cập nhật mã nguồn.

```bash
sudo apt update
sudo apt install -y g++ pkg-config libopencv-dev libjson-c-dev
cd ~/pi
g++ -O2 -std=c++17 -pthread pi4_webcam_stream.cpp -o pi4_webcam_stream $(pkg-config --cflags --libs opencv4)
g++ -O2 -std=c++17 pi_distance_receiver.cpp -o pi_distance_receiver $(pkg-config --cflags --libs json-c)
```

## Chạy hằng ngày

**Pi, terminal 1** — phát hình từ webcam USB:

```bash
~/pi/pi4_webcam_stream --camera-jpeg --fps 15
```

Khi webcam hỗ trợ MJPG, Pi có thể gửi trực tiếp JPEG cho laptop. Giữ độ phân giải mặc định 1280×720 để khớp dữ liệu hiệu chuẩn. Dùng `--device /dev/video2` nếu webcam ở thiết bị khác. Để thử đường truyền khi chưa gắn webcam, chạy với `--test-pattern`.

**Pi, terminal 2** — nhận kết quả:

```bash
~/pi/pi_distance_receiver
```

**Laptop** — đo khoảng cách bằng nguồn stream đã lưu trong cấu hình:

```bash
.venv/bin/python laptop/main.py
```

Để chọn IP khác cho lần chạy hiện tại, thêm `--url IP_CUA_PI`. Terminal 2 trên Pi sẽ in từng kết quả, ví dụ:

```json
{ "timestamp": 1790000000.0, "distance_cm": 182.5, "reliable": true }
```

Khoảng cách tính bằng cm. Giá trị có thể là `null` khi không đo được. Trường `reliable` cho biết kết quả có đạt điều kiện tin cậy hay không. UDP có thể mất gói. Nếu dùng kết quả cho chương trình khác, kiểm tra độ mới của bản tin.

## Xem thử và hiệu chuẩn

Để xem hình trên laptop hoặc hiệu chuẩn lại sau khi đổi vị trí hay góc đặt webcam, chọn lệnh tương ứng:

```bash
.venv/bin/python laptop/laptop_stream_viewer.py --url 192.168.2.93
.venv/bin/python laptop/ground_calibration.py --url 192.168.2.93
```

Giữ webcam cố định và lấy mốc gần, xa, trái, phải. Đo trên sàn từ hình chiếu tâm camera đến điểm chân chạm sàn. Khi lưu, chương trình ghi `laptop/calibration/ground_calibration_result.json`. Lần chạy tiếp theo, `main.py` tự đọc file này. Cấu hình hiện tại dùng `camera.flip = -1` trên laptop. Khi chạy Pi với lệnh ở trên, trình đọc của dự án nhận hình gốc, còn trình duyệt xem `/video` nhận hình xoay 180°.

## Kiểm tra kết nối

- **Chưa có hình trên laptop.** Mở `http://192.168.2.93:8000/health` để xem trạng thái camera, độ phân giải và FPS thực tế. Mở `http://192.168.2.93:8000/` để xem hình. Kiểm tra thiết bị trên Pi bằng `ls /dev/video*`.
- **Có hình nhưng Pi chưa in kết quả.** Kiểm tra laptop đang chạy `laptop/main.py`, Pi đang chạy bộ nhận và hai máy cùng mạng. Nếu có tường lửa trên Pi, cho phép TCP 8000 và UDP 8001 từ laptop.
- **Đổi cổng.** Cổng video được đặt bằng `pi4_webcam_stream --port` và phải khớp với URL trên laptop. Cổng nhận kết quả được đặt bằng `pi_distance_receiver --port` và phải khớp với `result_port` trong file cấu hình.
