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
| node_s | NimBLE-Arduino 2.x, Blynk, ArduinoJson 7 | **Tools → Partition Scheme** phải chọn loại có SPIFFS/LittleFS (vd. "Default 4MB with spiffs" hoặc "8M with spiffs") vì log offline lưu ở `/pending_logs.txt` |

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
