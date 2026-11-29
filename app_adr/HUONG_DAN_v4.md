# Bản v4 – tối ưu từ bản v2 (firmware 3 node + app Android)

## 1. Chạy SQL trên Supabase (1 lần)
Mở **SQL Editor**, chạy file `supabase/setup_v4.sql`. File này làm 4 việc:
- Thêm cột `event_time` vào `system_logs`, lưu thời điểm xảy ra thật.
- Tạo hoặc bổ sung bảng `device_states` (dòng id = 1, cột `led1..led4`, `last_seen`).
- Cho anon key đọc và cập nhật bảng `device_states`.
- Đặt múi giờ CSDL là `Asia/Ho_Chi_Minh`, để Supabase hiển thị giờ Việt Nam thay vì UTC.

## 2. Nạp firmware (ESP32-S3-WROOM-1 N16R8)
Tools: **Flash Size 16MB**, **Partition "8M with spiffs (3MB APP/1.5MB SPIFFS)"**, **PSRAM "OPI PSRAM"**.

| Node | Thay đổi chính so với v2 |
|---|---|
| node_a | Thực thi lệnh ngay khi nhận (bỏ `delay` cố định). Báo `OK:` + `STATE:` cho mọi thiết bị đang nối. Hiểu lệnh `STATUS`. Cho 2 kết nối cùng lúc (điện thoại + Node S). Khoảng kết nối 7,5–15 ms. Nhớ trạng thái đèn khi mất điện. |
| node_s | **Giữ kết nối thường trực tới Node A** (v2: mỗi lệnh kết nối rồi ngắt, 1–3 s). Đọc Supabase **0,7 s/lần bằng kết nối HTTPS giữ mở** (v2: 2,5 s/lần, mỗi lần bắt tay TLS 1–2 s). Ghi log và điều khiển chạy ở **2 luồng riêng**. Log có **event_time từ NTP**, mất Wi-Fi thì lưu vào flash rồi gửi bù. |
| node_b | Giữ nguyên v2, thêm chú thích và giữ kéo xuống chân PIR khi ngủ sâu. |

Thư mục `node_s` cần đủ 3 file: `node_s.ino`, `wifiConfig.h` (giữ nguyên v2, chỉ thêm chú thích), `logSync.h`.

## 3. Độ trễ ước tính
| Đường đi | v2 | v4 |
|---|---|---|
| App → Node A (BLE trực tiếp) | nhanh, nhưng app khoá ô đèn tới khi nhận phản hồi | ~50 ms, bấm liên tục được |
| App → Node S → Node A (BLE) | 1–3 s/lệnh | ~50–100 ms |
| App → Supabase → Node S → Node A (Wi-Fi) | 3–7 s | ~0,5–1,2 s |
| Sự kiện → log trên Supabase | vài giây, giờ hiển thị theo UTC | < 1 s, đúng giờ xảy ra |

## 4. App Android (v4)
- **Điều khiển qua Internet dùng Supabase (`device_states`)** thay cho Blynk, khớp với firmware v4.
- **Ô đèn đổi ngay khi bấm**, không bị khoá chờ phản hồi. Bấm liên tục được.
- **Sửa lỗi kẹt hàng đợi ghi BLE** khi GATT bận: trước đây lệnh sau bị "đứng".
- **Danh sách thiết bị:** chỉ hiện thiết bị **kết nối được** (Node S, Node A); **không nhảy chỗ theo RSSI**. Thứ tự được xếp 1 lần lúc tìm thấy: Node S trước, rồi Node A.
- Giữ các chức năng của v3.3: quét khuôn mặt, vân tay, đến gần tự bật đèn, nhật ký.

## 5. Quét khuôn mặt (v4.1) – tự tải model trên điện thoại
- **Lỗi bản v3.3:** model `facenet.tflite` phải do Gradle tải lúc build. Trên máy bạn bước này không tải được, nên thư mục `assets` không có model và app không nhận diện được.
- **v4.1:** lần đầu bấm quét mặt, nếu app chưa có model thì **app tự tải ngay trên điện thoại** (cần Internet). App thử lần lượt nhiều nguồn: FaceNet (shubham0204), rồi MobileFaceNet (atharvakale31, estebanuri), rồi FaceNet-512.
- File tải về được kiểm tra trước khi dùng: phải > 500 KB, có chữ ký TFLite "TFL3", và nạp thử được. Model được lưu trong bộ nhớ riêng của app, các lần sau không phải tải lại.
- Nếu mọi nguồn đều lỗi: bấm **"Chọn file .tflite trong máy"** và chọn file model đã chép vào điện thoại (lấy từ thư mục `app/src/main/assets` của các dự án trên GitHub).
- Đổi model thì phải **đăng ký lại khuôn mặt**, vì mỗi model tạo ra vector khác nhau.
