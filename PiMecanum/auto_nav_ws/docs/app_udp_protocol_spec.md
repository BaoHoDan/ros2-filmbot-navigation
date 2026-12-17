# Tài liệu Đặc tả Giao thức Giao tiếp App ↔ Robot (UDP Cổng 5001)

> [!IMPORTANT]
> Tài liệu này tổng hợp toàn bộ thay đổi mới trên Raspberry Pi (`filmbot.service` / ROS 2 `my_robot_communication`) để cập nhật phía **App (Android / PC)** tương thích hoàn toàn.

---

## 1. Tóm tắt các thay đổi chính (Migration Notes)

### Các phần ĐÃ GỠ BỎ (cần dọn trên App)
1. **Bỏ hoàn toàn HTTP REST API cổng `8787`** (`/move/hold`, `/move/stop`, `/center`, `/wake`, `/status`, `/gimbal/*`): toàn bộ điều khiển Gimbal và trạng thái kết nối Bluetooth nay đi **trực tiếp qua UDP cổng `5001`** (nhẹ hơn, độ trễ thấp hơn, có CRC16 và watchdog tự dừng an toàn).
2. **Bỏ `phone_camera_control_node` (điều khiển camera điện thoại qua USB/ADB)**: các mã `state_run` cũ `0x07`–`0x0C` trong frame xe 47-byte (`take_photo`, `start_video`, `stop_video`, `switch_camera`, `start_stream`, `stop_stream`) không còn xử lý trên Pi.

### Các phần GIỮ NGUYÊN 100% (không phải sửa trên App)
- **Frame điều khiển xe Mecanum (`47 bytes`, App → Pi, UDP `5001`)**: giữ nguyên cấu trúc và các mode `0x01` (Stop), `0x02`/`0x03` (Manual), `0x04` (Circle), `0x05` (Return Home), `0x06` (Waypoint), `0x0D` (Bật Auto Follow), `0x0E` (Tắt Auto Follow).
- **Frame yêu cầu gửi lại telemetry thiếu (`5 bytes`, App → Pi, UDP `5001`)**: `[0xAA][0xFF][SEQ:2][0x55]`.
- **Frame telemetry xe Mecanum (`86 bytes`, Pi → App, UDP `5001`, 50Hz)**: giữ nguyên 20 float.
- **Đồng bộ nút Auto Follow từ tay cầm lên App**: giữ nguyên UDP Broadcast cổng `5005` (`BTN:AUTO_MODE:AUTO:GAMEPAD` / `BTN:AUTO_MODE:MANUAL:GAMEPAD`).

---

## 2. Quy ước chung trên cổng UDP `5001`

| Thông số | Quy ước |
| :--- | :--- |
| Giao thức & Cổng | **UDP**, cổng **`5001`** (cả 2 chiều App ↔ Pi dùng chung 1 socket) |
| Byte Order (Endianness) | **Little-Endian** (`uint16`, `float32` IEEE 754) |
| Header / Footer | `STX = 0xAA` (byte đầu), `ETX = 0x55` (byte cuối) |
| Kiểm tra toàn vẹn | **CRC16 Modbus** (`init = 0xFFFF`, `poly = 0xA001`), tính từ byte `[0]` (`STX`) đến ngay trước 2 byte `CRC16`, lưu Little-Endian (`crc_lo`, `crc_hi`) |
| Tự nhận diện địa chỉ App | Pi tự lưu IP/Port nguồn của App khi nhận bất kỳ gói hợp lệ nào (`5B`, `21B`, `47B`) trên cổng `5001` và đẩy các frame phản hồi (`86B`, `24B`, `9+6N B`) về đúng IP/Port đó |

### Tổng quan tất cả Frame trên cổng `5001`

| Chiều | `FRAME_TYPE` (Byte `[1]`) | Độ dài | Tần suất | Chức năng |
| :--- | :--- | :--- | :--- | :--- |
| App → Pi | `0xFF` *(cũ)* | `5 B` | Khi mất gói | Yêu cầu gửi lại telemetry xe |
| App → Pi | *(SEQ cũ)* | `47 B` | 40 Hz | Điều khiển xe Mecanum |
| **App → Pi** | **`0x20`** | **`21 B`** | 10–20 Hz (xoay) / On-demand | **Lệnh điều khiển Gimbal** |
| Pi → App | *(SEQ cũ)* | `86 B` | 50 Hz | Telemetry xe Mecanum |
| **Pi → App** | **`0x21`** | **`24 B`** | 4 Hz + tức thì khi ACK | **Telemetry riêng của Gimbal + ACK lệnh** |
| **Pi → App** | **`0x22`** | **`9 + 6×N B`** | 1 Hz + tức thì khi đổi trạng thái | **Trạng thái kết nối toàn bộ thiết bị BLE** |

---

## 3. Chi tiết cấu trúc 3 Frame mới

### 3.1. Frame `0x20` — Lệnh điều khiển Gimbal (App → Pi, `21 bytes`)

| Byte | Trường | Kiểu | Mô tả |
| :--- | :--- | :--- | :--- |
| `[0]` | `STX` | `uint8` | `0xAA` |
| `[1]` | `FRAME_TYPE` | `uint8` | `0x20` (cố định) |
| `[2..3]` | `SEQ` | `uint16` | Số thứ tự gói (tăng dần mỗi lần bấm lệnh mới) |
| `[4]` | `GIMBAL_CMD` | `uint8` | Mã lệnh chức năng (bảng bên dưới) |
| `[5..8]` | `PAN` | `float32` | `-1.0 .. +1.0` (xoay ngang trái/phải; `0.0` nếu không xoay) |
| `[9..12]` | `TILT` | `float32` | `-1.0 .. +1.0` (cúi xuống/ngẩng lên; `0.0` nếu không xoay) |
| `[13..16]` | `ROLL` | `float32` | `-1.0 .. +1.0` (nghiêng trái/phải; `0.0` nếu không xoay) |
| `[17]` | `SPEED_PCT` | `uint8` | Trần tốc độ `10..100` (%); gửi `0` → Pi dùng mặc định `75%` |
| `[18..19]` | `CRC16` | `uint16` | CRC16 Modbus tính trên **18 byte đầu `[0..17]`** |
| `[20]` | `ETX` | `uint8` | `0x55` |

#### Bảng mã `GIMBAL_CMD` (Byte `[4]`)
| Mã | Tên lệnh | Cách App gửi | Hành vi phía Pi |
| :--- | :--- | :--- | :--- |
| `0x00` | `STOP` | Gửi khi nhả nút xoay (hoặc nút Dừng) | Dừng xoay ngay (gửi 3 gói `neutral` liên tiếp) + trả ACK |
| `0x01` | `MOVE_VEL` | **Gửi lặp `10–20Hz`** trong lúc giữ nút / kéo joystick | Xoay mượt 3 trục theo `PAN/TILT/ROLL × SPEED_PCT`. **Watchdog `350ms`**: nếu mất Wi-Fi quá `350ms` không có gói mới, Pi tự động dừng Gimbal |
| `0x02` | `RECENTER` | One-shot (retry theo `SEQ`) | Căn giữa cơ khí Gimbal + trả ACK |
| `0x03` | `SLEEP` | One-shot (retry theo `SEQ`) | Cho motor Gimbal ngủ (giữ BLE) + trả ACK |
| `0x04` | `WAKE` | One-shot (retry theo `SEQ`) | Đánh thức motor Gimbal + trả ACK |
| `0x05` | `MOTOR_TOGGLE` | One-shot (retry theo `SEQ`) | Đảo trạng thái `AWAKE` ↔ `ASLEEP` + trả ACK |
| `0x06` | `CALIBRATE_ZERO` | One-shot (retry theo `SEQ`) | Đặt góc hiện tại làm mốc 0 phần mềm (`pan=0, tilt=0, roll=0`) + trả ACK |
| `0x07` | `CALIBRATE_CLEAR` | One-shot (retry theo `SEQ`) | Xóa mốc 0 phần mềm (về góc gốc) + trả ACK |
| `0x08` | `TELEMETRY_REFRESH` | One-shot (retry theo `SEQ`) | Làm mới luồng góc/pin từ Gimbal (không recenter) + trả ACK |
| `0x09` | `HW_CALIBRATE` | *Dự phòng tương lai* | Chưa gán lệnh BLE phần cứng (DJI RS 3 Mini đóng lệnh Auto-Tune) |

> [!TIP]
> **Đảm bảo độ tin cậy cho lệnh bấm 1 lần (One-shot) trên UDP:**
> - Với các lệnh `0x00`, `0x02`–`0x08`, App tăng `SEQ` thêm 1 cho mỗi lần bấm mới, sau đó **gửi lại tối đa 3 lần (cách nhau `80–100ms`, giữ nguyên `SEQ`)** cho tới khi nhận được Frame `0x21` có `LAST_CMD_SEQ == SEQ`.
> - Phía Pi đã có cơ chế chống thực thi trùng theo `(GIMBAL_CMD, SEQ)` nên gửi lặp cùng `SEQ` sẽ **không bao giờ chạy lệnh 2 lần**, và Pi trả ngay Frame `0x21` để xác nhận.
> - **Lưu ý phần cứng DJI RS 3 Mini**: để Gimbal ở chế độ **`M2 (PTF)`** để xoay được đầy đủ cả 2 trục Pan & Tilt.

---

### 3.2. Frame `0x21` — Telemetry riêng của Gimbal & ACK (Pi → App, `24 bytes`)

| Byte | Trường | Kiểu | Mô tả |
| :--- | :--- | :--- | :--- |
| `[0]` | `STX` | `uint8` | `0xAA` |
| `[1]` | `FRAME_TYPE` | `uint8` | `0x21` (cố định) |
| `[2..3]` | `SEQ` | `uint16` | Số thứ tự gói telemetry Gimbal |
| `[4]` | `GIMBAL_FLAGS` | `uint8` | `bit0`: `motor_awake` (`1`=AWAKE, `0`=ASLEEP)<br>`bit1`: `moving` (`1`=đang xoay)<br>`bit2`: `ref_zero_set` (`1`=đã calibrate mốc 0)<br>`bit3`: `telemetry_valid` (`1`=dữ liệu góc mới < 5s) |
| `[5]` | `BATTERY_PCT` | `uint8` | Pin Gimbal `0..100` (%); `0xFF` (`255`) = chưa có dữ liệu / mất kết nối |
| `[6..9]` | `PAN_DEG` | `float32` | Góc Pan (độ, đã trừ mốc 0 nếu `ref_zero_set = 1`) |
| `[10..13]` | `TILT_DEG` | `float32` | Góc Tilt (độ) |
| `[14..17]` | `ROLL_DEG` | `float32` | Góc Roll (độ) |
| `[18]` | `LAST_CMD` | `uint8` | Mã `GIMBAL_CMD` vừa thực thi gần nhất |
| `[19..20]` | `LAST_CMD_SEQ` | `uint16` | `SEQ` của gói `0x20` vừa nhận (dùng làm ACK cho App) |
| `[21..22]` | `CRC16` | `uint16` | CRC16 Modbus tính trên **21 byte đầu `[0..20]`** |
| `[23]` | `ETX` | `uint8` | `0x55` |

---

### 3.3. Frame `0x22` — Trạng thái thiết bị Bluetooth BLE (Pi → App, `9 + 6×N bytes`)

Thiết kế dạng danh sách động theo số thiết bị `N` để sau này thêm thiết bị BLE mới **không cần sửa parser trên App**.

**Header (`6 bytes`):**
| Byte | Trường | Kiểu | Mô tả |
| :--- | :--- | :--- | :--- |
| `[0]` | `STX` | `uint8` | `0xAA` |
| `[1]` | `FRAME_TYPE` | `uint8` | `0x22` (cố định) |
| `[2..3]` | `SEQ` | `uint16` | Số thứ tự gói BLE status |
| `[4]` | `ADAPTER_FLAGS` | `uint8` | `bit0`: `hci0_up` (Bluetooth Pi hoạt động)<br>`bit1`: `scanning` (đang quét BLE)<br>`bit2`: `emergency_stop` (đang khóa dừng khẩn cấp từ tay cầm) |
| `[5]` | `DEVICE_COUNT` | `uint8` | Số thiết bị `N` trong gói (hiện tại `N = 2`, tối đa `12`) |

**Mỗi bản ghi thiết bị (`6 bytes`, lặp `N` lần bắt đầu từ byte `[6]`):**
| Offset | Trường | Kiểu | Mô tả |
| :--- | :--- | :--- | :--- |
| `+0` | `DEV_ID` | `uint8` | `0x01` = **GameSir T1d** (Tay cầm)<br>`0x02` = **DJI RS 3 Mini** (Gimbal)<br>`0x03..0xFE` = Thiết bị BLE mở rộng sau này |
| `+1` | `STATE` | `uint8` | `0` = `DISCONNECTED`, `1` = `CONNECTING`, `2` = `CONNECTED`, `3` = `ERROR` |
| `+2` | `DEV_FLAGS` | `uint8` | `bit0`: `ready` (đã bật Notify / sẵn sàng điều khiển), `bit1`: `active` |
| `+3` | `RSSI_DBM` | `int8` *(có dấu!)* | Cường độ sóng BLE (dBm, ví dụ `-60`); `0` = chưa đọc được |
| `+4` | `BATTERY_PCT` | `uint8` | Pin `0..100` (%); `0xFF` (`255`) = thiết bị không báo pin |
| `+5` | `ERR_CODE` | `uint8` | `0` = OK, mã lỗi nếu có |

**Footer (`3 bytes`):**
- `[6 + 6N .. 7 + 6N]`: `CRC16` (`uint16` Modbus tính trên `6 + 6N` byte đầu)
- `[8 + 6N]`: `ETX` (`0x55`)

*(Với `N = 2` thiết bị hiện tại, tổng chiều dài gói là `9 + 12 = 21 bytes`.)*

---

## 4. Quy tắc phân loại gói nhận ở phía App (UDP `5001`)

Khi App nhận được mảng byte `buf` có độ dài `len`:
1. **Robot Telemetry (cũ)**: `len == 86 && buf[0] == 0xAA && buf[85] == 0x55` → kiểm tra `CRC16(buf, 83)`.
2. **Gimbal Telemetry (`0x21`)**: `len == 24 && buf[0] == 0xAA && buf[1] == 0x21 && buf[23] == 0x55` → kiểm tra `CRC16(buf, 21)`.
3. **BLE Devices Status (`0x22`)**: `len >= 9 && buf[0] == 0xAA && buf[1] == 0x22 && buf[len - 1] == 0x55`:
   - Đọc `N = buf[5]`, kiểm tra `N <= 12` và `len == 9 + 6 * N`, rồi kiểm tra `CRC16(buf, 6 + 6 * N)`.

---

## 5. Code mẫu tham khảo (CRC16 + Đóng gói `0x20` + Giải mã `0x21` / `0x22`)

### 5.1. C# (WinForms / .NET)
```csharp
static ushort CalculateCrc16(byte[] data, int length) {
    ushort crc = 0xFFFF;
    for (int i = 0; i < length; i++) {
        crc ^= data[i];
        for (int j = 0; j < 8; j++) {
            crc = (crc & 1) != 0 ? (ushort)((crc >> 1) ^ 0xA001) : (ushort)(crc >> 1);
        }
    }
    return crc;
}

static byte[] BuildGimbalCmdFrame(ushort seq, byte cmd, float pan, float tilt, float roll, byte speedPct = 75) {
    byte[] f = new byte[21];
    f[0] = 0xAA;
    f[1] = 0x20;
    f[2] = (byte)(seq & 0xFF);
    f[3] = (byte)((seq >> 8) & 0xFF);
    f[4] = cmd;
    Buffer.BlockCopy(BitConverter.GetBytes(pan),  0, f, 5,  4);
    Buffer.BlockCopy(BitConverter.GetBytes(tilt), 0, f, 9,  4);
    Buffer.BlockCopy(BitConverter.GetBytes(roll), 0, f, 13, 4);
    f[17] = speedPct;
    ushort crc = CalculateCrc16(f, 18);
    f[18] = (byte)(crc & 0xFF);
    f[19] = (byte)((crc >> 8) & 0xFF);
    f[20] = 0x55;
    return f;
}

static void OnUdpReceive(byte[] buf) {
    int n = buf.Length;
    if (n == 86 && buf[0] == 0xAA && buf[85] == 0x55) {
        // Frame Telemetry Xe Mecanum (giữ nguyên logic cũ)
    } else if (n == 24 && buf[0] == 0xAA && buf[1] == 0x21 && buf[23] == 0x55) {
        ushort crc = (ushort)(buf[21] | (buf[22] << 8));
        if (crc != CalculateCrc16(buf, 21)) return;
        byte flags    = buf[4];
        byte batPct   = buf[5];
        float panDeg  = BitConverter.ToSingle(buf, 6);
        float tiltDeg = BitConverter.ToSingle(buf, 10);
        float rollDeg = BitConverter.ToSingle(buf, 14);
        byte lastCmd  = buf[18];
        ushort ackSeq = (ushort)(buf[19] | (buf[20] << 8));
        // Cập nhật UI Gimbal & xác nhận ACK
    } else if (n >= 9 && buf[0] == 0xAA && buf[1] == 0x22 && buf[n - 1] == 0x55) {
        byte count = buf[5];
        if (count > 12 || n != 9 + 6 * count) return;
        int bodyLen = 6 + 6 * count;
        ushort crc = (ushort)(buf[bodyLen] | (buf[bodyLen + 1] << 8));
        if (crc != CalculateCrc16(buf, bodyLen)) return;
        byte adapterFlags = buf[4];
        for (int i = 0; i < count; i++) {
            int o = 6 + i * 6;
            byte devId  = buf[o];       // 0x01=GameSir, 0x02=DJI RS3 Mini
            byte state  = buf[o + 1];   // 0=Disc, 1=Conn.., 2=Connected, 3=Err
            byte dFlags = buf[o + 2];
            sbyte rssi  = unchecked((sbyte)buf[o + 3]);
            byte bat    = buf[o + 4];   // 255 = N/A
            byte err    = buf[o + 5];
        }
    }
}
```

### 5.2. Kotlin (Android)
```kotlin
fun calculateCrc16(data: ByteArray, length: Int): Int {
    var crc = 0xFFFF
    for (i in 0 until length) {
        crc = crc xor (data[i].toInt() and 0xFF)
        repeat(8) {
            crc = if ((crc and 1) != 0) (crc ushr 1) xor 0xA001 else (crc ushr 1)
        }
    }
    return crc and 0xFFFF
}

fun buildGimbalCmdFrame(
    seq: Int, cmd: Int, pan: Float, tilt: Float, roll: Float, speedPct: Int = 75
): ByteArray {
    val buf = java.nio.ByteBuffer.allocate(21).order(java.nio.ByteOrder.LITTLE_ENDIAN)
    buf.put(0xAA.toByte())
    buf.put(0x20.toByte())
    buf.putShort(seq.toShort())
    buf.put(cmd.toByte())
    buf.putFloat(pan)
    buf.putFloat(tilt)
    buf.putFloat(roll)
    buf.put(speedPct.toByte())
    val arr = buf.array()
    val crc = calculateCrc16(arr, 18)
    arr[18] = (crc and 0xFF).toByte()
    arr[19] = ((crc ushr 8) and 0xFF).toByte()
    arr[20] = 0x55.toByte()
    return arr
}
```

---

## 6. Yêu cầu hiển thị trên giao diện App (UI / UX)

App cần hiển thị **đầy đủ, trực quan và theo thời gian thực** toàn bộ trạng thái và thông số nhận được từ Pi, bố trí gọn gàng, dễ quan sát khi vận hành:

1. **Thanh trạng thái kết nối tổng (nên đặt ở vùng trên cùng / Header)**:
   - **Trạng thái kết nối Xe (Pi ↔ App qua UDP `5001`)**: hiển thị rõ **Đã kết nối** (xanh) / **Mất kết nối** (đỏ, ví dụ khi quá `1.5–2s` không nhận được gói `86B` hoặc `0x22`).
   - **Cảnh báo Dừng khẩn cấp (`E-Stop`)**: nổi bật màu đỏ ngay khi `ADAPTER_FLAGS bit2 = 1` (từ frame `0x22`).
   - **Trạng thái Bluetooth Pi**: biểu thị `hci0_up` (`bit0`) và trạng thái đang quét `scanning` (`bit1`).

2. **Khu vực trạng thái các thiết bị Bluetooth BLE (từ Frame `0x22`)**:
   - Hiển thị danh sách trực quan theo từng thiết bị (`DEVICE_COUNT`), phân biệt rõ bằng màu sắc/icon:
     - **Đã kết nối** (`STATE = 2`, màu xanh lá)
     - **Đang kết nối** (`STATE = 1`, màu vàng)
     - **Chưa kết nối / Ngắt kết nối** (`STATE = 0`, màu xám)
     - **Lỗi** (`STATE = 3`, màu đỏ kèm `ERR_CODE`)
   - Với mỗi thiết bị nhận được (`0x01`: **GameSir T1d**, `0x02`: **DJI RS 3 Mini**, và tự động hiển thị thêm nếu sau này có `DEV_ID` mới), hiển thị đầy đủ các thông tin có sẵn:
     - **Cường độ sóng `RSSI`** (dBm — hiển thị `--` nếu giá trị `= 0`).
     - **Phần trăm pin** (`0–100%` — hiển thị `--` hoặc ẩn nếu giá trị `= 255`).

3. **Khu vực điều khiển & thông số Gimbal (từ Frame `0x21`)**:
   - Đặt cụm thông số ngay cạnh cụm nút điều khiển Gimbal (`Pan/Tilt/Roll`, `Recenter`, `Sleep/Wake`, `Calibrate mốc 0`, `Xóa mốc 0`, thanh chỉnh `SPEED_PCT`):
     - **Góc thực tế**: `Pan`, `Tilt`, `Roll` (đơn vị độ `°`; hiển thị `--` khi `telemetry_valid = 0` hoặc Gimbal mất kết nối).
     - **Pin Gimbal**: `% pin` (hiển thị `--` nếu `= 255`).
     - **Trạng thái hoạt động**: Motor `AWAKE` / `ASLEEP` (`bit0`), trạng thái `Đang xoay` (`bit1`), và nhãn báo đã đặt `Mốc 0 (Calibrated)` (`bit2`).
     - **Phản hồi thao tác**: hiển thị trạng thái đã nhận lệnh (ví dụ toast/highlight nhẹ) khi nhận ACK `LAST_CMD_SEQ` khớp với lệnh bấm 1 lần vừa gửi.

---

## 7. Checklist kiểm thử khi ghép App với Pi

- [ ] **Kết nối & nhận trạng thái BLE (`0x22`)**: App gửi 1 gói hợp lệ lên `<PI_IP>:5001` → nhận lại `0x22` hiển thị đúng `GameSir T1d` (`0x01`) và `DJI RS 3 Mini` (`0x02`), đổi trạng thái ngay khi tắt/bật tay cầm hoặc Gimbal.
- [ ] **Hiển thị Telemetry Gimbal (`0x21`)**: Thấy đúng `% pin`, góc `Pan / Tilt / Roll`, trạng thái `AWAKE / ASLEEP`.
- [ ] **Xoay Gimbal (`0x01 MOVE_VEL`) + Watchdog**: Nhấn giữ xoay Pan/Tilt (gửi `10–20Hz`) → Gimbal xoay mượt (để Gimbal ở chế độ `M2`); thả tay hoặc ngắt Wi-Fi → Gimbal dừng hẳn trong ≤ `350ms`.
- [ ] **Lệnh bấm 1 lần (`0x02..0x08`)**: Test `RECENTER`, `SLEEP`, `WAKE`, `CALIBRATE_ZERO`, `CALIBRATE_CLEAR` → nhận đúng `LAST_CMD_SEQ` khớp `SEQ` đã gửi.
- [ ] **Lái xe Mecanum (`47B`/`86B`)**: Lái xe & Auto Follow vẫn hoạt động bình thường song song với Gimbal.
