# Smart home với ESP32 qua giao thức BLE

Đồ án tốt nghiệp **"Xây dựng ứng dụng với giao thức BLE trong IoT"** – Bùi Thế Vinh, Trường ĐH Công nghệ Thông tin và Truyền thông (ICTU).

Hệ thống nhà thông minh gồm 3 nút ESP32-S3 giao tiếp với nhau bằng Bluetooth Low Energy (BLE), một ứng dụng Android để điều khiển, và cơ sở dữ liệu Supabase lưu nhật ký, đồng thời làm kênh điều khiển qua Internet.

```
 Node B (PIR) ──quảng bá MOTION──┐
                                 ▼
 Điện thoại ◀──BLE──▶ Node S (gateway) ◀──kết nối thường trực──▶ Node A (4 đèn)
     │                     │
     └────Internet────▶ Supabase (system_logs, device_states)
```

## Cấu trúc thư mục

| Thư mục | Nội dung |
|---|---|
| `ESP32_node/node_a` | Nút chấp hành: 4 LED (GPIO 13, 12, 11, 3) + LED trạng thái GPIO 2. GATT Server cho phép 2 kết nối, nhận lệnh, phản hồi `OK` / `STATE`, nhớ trạng thái trong NVS. |
| `ESP32_node/node_b` | Nút cảm biến: PIR HC-SR501 (GPIO 4), LED cảnh báo (GPIO 7). Ngủ sâu, thức dậy khi có chuyển động và quảng bá gói `MOTION`. |
| `ESP32_node/node_s` | Gateway BLE ↔ Wi-Fi: quét gói MOTION/LOG, giữ kết nối thường trực tới Node A, phục vụ điện thoại, đọc lệnh từ bảng `device_states`, ghi nhật ký có bộ đệm LittleFS (`logSync.h`), cấu hình Wi-Fi qua trang web (`wifiConfig.h`). |
| `ESP32_node/supabase` | `setup_v4.sql`: tạo bảng, chính sách RLS, múi giờ. |
| `app_adr` | Ứng dụng Android (Kotlin, Jetpack Compose). |

## Chức năng

- Điều khiển 4 đèn qua BLE (trực tiếp Node A hoặc qua Node S) và qua Internet (Supabase).
- Cảnh báo chuyển động tức thời trên điện thoại.
- Nhật ký hệ thống có đúng thời điểm xảy ra, không mất khi mất Wi-Fi (gửi bù khi có mạng).
- Mọi gói tin giữa các nút được ký HMAC-SHA256 (8 ký tự hex) để chống giả mạo.
- Ứng dụng: quét khuôn mặt (CameraX + ML Kit + FaceNet) hoặc vân tay để bật đèn, đến gần tự bật đèn (RSSI), điều khiển bằng giọng nói tiếng Việt ("Bật đèn", "Tắt đèn 2", "Tắt tất cả"…).

## Cấu hình trước khi chạy

Các khóa bí mật trong mã nguồn đã được thay bằng giá trị mẫu, cần điền lại:

1. `SECRET_KEY` trong `node_a.ino`, `node_b.ino`, `node_s.ino` – đặt **giống nhau** ở cả 3 nút.
2. `SUPABASE_URL`, `SUPABASE_KEY` trong `node_s.ino` – lấy ở Supabase → Project Settings → API.
3. Chạy `ESP32_node/supabase/setup_v4.sql` trong SQL Editor của Supabase.
4. Ứng dụng: nhập địa chỉ và khóa Supabase trong màn hình **Cài đặt** (hoặc sửa giá trị mặc định trong `SettingsStore.kt`).

## Nạp code ESP32

- Arduino IDE 2.x, gói board **esp32 (Espressif) 3.x**, board **ESP32S3 Dev Module**.
- Flash Size **16MB**, PSRAM **OPI PSRAM** (ESP32-S3-WROOM-1 N16R8).
- Node S: Partition Scheme **8M with spiffs (3MB APP/1.5MB SPIFFS)**.
- Thư viện: **NimBLE-Arduino 2.x**, **ArduinoJson 7.x**.
- Lần đầu chạy, Node S phát Wi-Fi `ESP32-XXXX`; vào `http://192.168.4.1` để chọn mạng. Giữ nút BOOT 5 giây để cấu hình lại.

## Build ứng dụng Android

Mở thư mục `app_adr` bằng Android Studio, chạy **Build → Build APK(s)**. Lần đầu dùng chức năng khuôn mặt, ứng dụng tự tải model FaceNet.
