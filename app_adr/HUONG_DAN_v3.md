# Bản tối ưu v3 – Firmware 3 node + App Android

## 1. Việc cần làm 1 lần trên Supabase
Chạy trong SQL Editor (thêm cột lưu thời điểm xảy ra thật của sự kiện):

```sql
alter table public.system_logs add column if not exists event_time timestamptz;
```
Nếu chưa chạy câu này Node S vẫn hoạt động: lần đầu bị lỗi 400 nó tự bỏ cột event_time và gửi lại.

## 2. Nạp firmware
| Node | Thư viện | Ghi chú |
|---|---|---|
| node_a | NimBLE-Arduino 2.x | Nhớ trạng thái 4 LED trong flash (NVS) – mất điện bật lại vẫn đúng |
| node_b | NimBLE-Arduino 2.x | Chỉ LED của Node B sáng khi có chuyển động, sau đó ngủ sâu |
| node_s | NimBLE-Arduino 2.x, Blynk, ArduinoJson 7 | **Tools → Partition Scheme: "Huge APP (3MB No OTA/1MB SPIFFS)"**. Chương trình khoảng 1,34 MB nên không vừa vùng 1,2 MB của "Default 4MB"; cần phân vùng SPIFFS vì log offline lưu ở `/pending_logs.txt`. Flash 8 MB thì chọn được "8M with spiffs (3MB APP/1.5MB SPIFFS)" |

## 3. Đồng bộ dữ liệu khi mất Wi-Fi (node_s/logSync.h)
1. Mọi sự kiện (bật/tắt đèn, chuyển động) → hàng đợi RAM (30 bản ghi) → ghi ngay xuống flash LittleFS.
2. Có Wi-Fi: đẩy lên Supabase theo lô 10 bản ghi/lần; thành công mới xoá khỏi flash.
3. Mất Wi-Fi / lỗi mạng: giữ trong flash (tối đa 1000 bản ghi, đầy thì bỏ bản cũ nhất), thử lại sau 5→10→20→40→60 s.
4. Thời điểm xảy ra thật được giữ lại (NTP; nếu lúc đó chưa có giờ thì tính bù theo thời gian chạy).
5. Nếu LittleFS hỏng → tự chuyển sang lưu tạm trong RAM (200 bản ghi).
6. App hiển thị số bản ghi còn chờ (`SYNC:<n>`) ở thẻ "Đồng bộ dữ liệu".

App cũng có lớp đệm riêng: nhật ký Supabase được lưu vào Room (SQLite) nên mất mạng vẫn xem được lần đồng bộ cuối; sự kiện BLE nhận trực tiếp được lưu ngay vào máy.

## 4. App Android (ble-esp32-controller)
4 tab: **Trang chủ** (kết nối, banner chuyển động, 4 ô đèn, bật/tắt tất cả, đồng bộ) · **Cảnh báo** · **Nhật ký** (Cloud / Trong máy, lọc Đèn / Chuyển động) · **Cài đặt** (tự kết nối lại, thông báo, Blynk, Supabase, xoá dữ liệu).
Tự theo chế độ sáng/tối của điện thoại. Mở bằng Android Studio → Sync Gradle → Run.

Giao thức BLE (Notify từ thiết bị → app): `STATE:1010`, `OK:<lệnh>`, `ERR:<lệnh>`, `ALERT:MOTION:<id>`, `SYNC:<số log chờ>`. App gửi: `LED1_ON` … `LED4_OFF`, `ALL_ON`, `ALL_OFF`, `STATUS`.

## 5. Tiện ích thông minh (v3.1)
Vào **Trang chủ → thẻ "Tiện ích thông minh"**. Chỉnh chi tiết ở **Cài đặt → Tiện ích thông minh**. Không phải nạp lại firmware vì app chỉ gửi các lệnh cũ (`ALL_ON`, `LEDn_ON`).

### 5.1 Đến gần tự bật đèn
- App đo RSSI (cường độ sóng BLE) của thiết bị kết nối gần nhất, nên dùng Node S:
  - Đang kết nối thì đọc RSSI mỗi 1,5 giây.
  - Chưa kết nối thì cứ 20 giây quét một lần. Thấy thiết bị là tự kết nối.
- Cách lọc nhiễu, để không bật nhầm:
  - RSSI được làm mượt (EMA), phải ≥ ngưỡng 3 mẫu liên tiếp mới tính là "ở gần".
  - Có vùng trễ 10 dBm, đứng ngay mép ngưỡng không bị bật tắt liên tục.
- Mỗi lần về nhà chỉ bật đèn **một lần**. Muốn nó bật lại thì phải rời xa (hoặc mất sóng) ít nhất 30 giây. Hai lần bật cách nhau tối thiểu 2 phút.
- Cách chỉnh ngưỡng: đứng ở chỗ muốn đèn bật, xem số dBm ở Trang chủ, rồi đặt ngưỡng thấp hơn số đó 3–5 dBm.
- Giới hạn: chỉ chạy khi app đang mở. Muốn chạy cả khi tắt màn hình thì phải thêm Foreground Service.

### 5.2 Quét mặt / vân tay
- Dùng `androidx.biometric` (BiometricPrompt). App không nhận ảnh khuôn mặt hay vân tay, hệ điều hành chỉ báo "đúng" hoặc "sai".
- Mức xác thực:
  - **Bật đèn** dùng mức `BIOMETRIC_WEAK`.
  - **Mở cửa** dùng mức `BIOMETRIC_STRONG`. Hiện mới làm xong phần xác thực; lệnh mở cửa để trống ở `MainViewModel.onBiometricSuccess(DOOR)`.
- Lưu ý: nhiều máy Android (Samsung, Xiaomi, Oppo…) không cho app bên thứ ba dùng mở khoá khuôn mặt, khi đó hộp thoại sẽ dùng vân tay.

## 6. Bản sửa v3.2 – quét BLE và tốc độ
- **Không quét thấy ESP:** trên Android 12+ app phải xin cả quyền Vị trí chính xác. Manifest không khai báo `neverForLocation`, nên thiếu quyền này thì Android trả danh sách quét rỗng. Bảng kết nối giờ xin đủ quyền và báo khi Vị trí (GPS) đang tắt.
- **Quét nhanh hơn:** bỏ dò Bluetooth Classic (ESP32-S3 không có Classic, mà dò Classic chiếm sóng khoảng 12 s). Danh sách thiết bị bớt cập nhật thừa nên không còn giật.
- **Nút "Hiện tất cả":** dùng khi ESP chưa hiện tên.
- **Bấm đèn qua Node S nhanh hơn:** Node S ghi lệnh xong là báo `OK` và `STATE` cho app ngay, không phải chờ gói quảng bá của Node A.
- **Bật/Tắt tất cả qua Blynk:** app gửi 1 request (batch) thay vì 4. Node S gộp 4 lệnh LED thành 1 lệnh `ALL_ON`/`ALL_OFF`, nên chỉ kết nối Node A 1 lần.
- **Nạp lại Node S:** có thay đổi firmware (Node A và Node B giữ nguyên).

## 7. Quét khuôn mặt trong app (v3.3) – dùng được trên Xiaomi
**Vì sao phải tự làm:** Xiaomi/Redmi (MIUI/HyperOS) không mở mở-khoá-khuôn-mặt của hệ thống cho app bên thứ ba. Trên Redmi Note 11S, `BiometricPrompt` chỉ dùng được vân tay. Vì vậy app tự nhận diện khuôn mặt bằng camera trước:

| Bước | Công nghệ | Việc làm |
|---|---|---|
| 1 | CameraX | Lấy khung hình camera trước, khoảng 10–20 khung/giây |
| 2 | ML Kit Face Detection | Tìm khuôn mặt, góc quay đầu, xác suất mở mắt |
| 3 | FaceNet (TFLite) | Biến ảnh khuôn mặt thành vector 128 số (embedding) |
| 4 | Cosine similarity | So với 5 mẫu đã đăng ký; đạt ngưỡng (mặc định 0.60) mới tính là đúng người |
| 5 | Chống ảnh giả | Bắt **chớp mắt 1 lần** (mở → nhắm → mở) và khớp **3 khung liên tiếp** |

- **Đăng ký:** vào Trang chủ → "Đăng ký khuôn mặt" (hoặc Cài đặt → Khuôn mặt). App lấy 5 mẫu, chỉ lưu vector số trong máy, **không lưu ảnh**.
- **Sử dụng:** "Bật đèn" hoặc "Mở cửa" (mở cửa: phần khoá sẽ làm sau). Nút "Dùng vân tay" vẫn giữ làm dự phòng.
- **Model `facenet.tflite`:** khi build, Gradle **tự tải** model (khoảng 23 MB) vào `app/src/main/assets/`. Model lấy từ dự án mã nguồn mở shubham0204/OnDevice-Face-Recognition-Android, giấy phép Apache-2.0. Lần build đầu máy phải có mạng. Nếu tải lỗi thì chép tay file vào thư mục đó.
- **Ngưỡng độ giống:** chỉnh ở Cài đặt → Khuôn mặt. Khi quét, màn hình hiện "Độ giống x.xx" để bạn căn ngưỡng.
- **Giới hạn:** đây là nhận diện 2D, chống ảnh chụp tĩnh bằng chớp mắt, nhưng không an toàn bằng Face ID 3D. Phù hợp demo đồ án; mở khoá cửa thật nên kết hợp thêm vân tay hoặc mã PIN.
