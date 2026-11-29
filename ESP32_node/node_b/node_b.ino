/*
 * ============================================================================
 *  NODE B - NÚT CẢM BIẾN CHUYỂN ĐỘNG (PIR HC-SR501)           (phiên bản v3)
 *  Board   : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x, Preferences (có sẵn trong gói esp32)
 * ----------------------------------------------------------------------------
 *  Nguyên lý hoạt động:
 *   - Bình thường chip ở chế độ Deep Sleep (rất ít tốn điện), chỉ khối RTC
 *     theo dõi chân PIR (GPIO4). Khi PIR lên mức HIGH thì chip thức dậy.
 *   - Khi có chuyển động: bật LED cảnh báo, tăng mã sự kiện, quảng bá gói
 *     "MOTION:<id>|<hmac>" trong 3 giây cho Node S bắt được.
 *   - Giữ LED sáng tới khi PIR trở về LOW (hết chuyển động), rồi ngủ lại.
 *   - Mã sự kiện lưu trong NVS (flash) nên không bị lặp lại kể cả khi rút pin,
 *     tránh việc Node S tưởng là gói trùng và bỏ qua.
 * ============================================================================
 */

#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>          // Lưu mã sự kiện vào flash
#include "mbedtls/md.h"           // Tính chữ ký HMAC-SHA256
#include "esp_sleep.h"            // Hàm Deep Sleep và nguồn đánh thức
#include "driver/rtc_io.h"        // Điện trở kéo xuống cho chân RTC khi ngủ

// ============================== CẤU HÌNH ===================================
static const gpio_num_t PIN_PIR_SENSOR = GPIO_NUM_4;   // Chân OUT của HC-SR501 (phải là RTC GPIO)
static const uint8_t    PIN_ALERT_LED  = 7;            // LED sáng khi có chuyển động

static const char* DEVICE_NAME = "NODE_B";
static const char* SECRET_KEY  = "DOI_KHOA_BI_MAT_NAY";   // Khóa HMAC dùng chung

static const uint32_t ADVERTISE_DURATION_MS  = 3000;   // Thời gian phát gói mỗi sự kiện
static const uint32_t PIR_RELEASE_TIMEOUT_MS = 8000;   // Chờ PIR về LOW tối đa 8 s

// ============================== HMAC =======================================
// Tính HMAC-SHA256 của message, lấy 8 ký tự hex đầu làm chữ ký (giống Node A, Node S)
String computeShortHMAC(const String& message) {
    uint8_t hmac[32];
    mbedtls_md_context_t ctx;
    mbedtls_md_init(&ctx);
    mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);
    mbedtls_md_hmac_starts(&ctx, (const unsigned char*)SECRET_KEY, strlen(SECRET_KEY));
    mbedtls_md_hmac_update(&ctx, (const unsigned char*)message.c_str(), message.length());
    mbedtls_md_hmac_finish(&ctx, hmac);
    mbedtls_md_free(&ctx);

    char hex[9];
    for (int i = 0; i < 4; i++) sprintf(hex + i * 2, "%02x", hmac[i]);
    hex[8] = '\0';
    return String(hex);
}

// ============================== CHỨC NĂNG ==================================
// Kiểm tra chip vừa thức dậy có phải do cảm biến PIR hay không
bool isMotionWakeup() {
    return esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_EXT0 ||
           digitalRead(PIN_PIR_SENSOR) == HIGH;
}

// Tăng mã sự kiện và lưu vào NVS, trả về mã mới
uint32_t nextMotionId() {
    Preferences nvs;
    nvs.begin("node_b", false);
    uint32_t id = nvs.getUInt("motionId", 0) + 1;
    nvs.putUInt("motionId", id);
    nvs.end();
    return id;
}

// Bật BLE, đặt gói sự kiện vào Manufacturer Data, quảng bá 3 s rồi tắt hẳn BLE.
// Node B chỉ phát (Broadcaster), không cần ai kết nối nên rất nhanh và tiết kiệm.
void broadcastMotionEvent(const String& packet) {
    NimBLEDevice::init(DEVICE_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->setManufacturerData(std::string(packet.c_str()));
    pAdvertising->start();
    Serial.println("[NODE B] Đang quảng bá: " + packet);

    delay(ADVERTISE_DURATION_MS);

    NimBLEDevice::deinit(true);                    // Tắt BLE, giải phóng bộ nhớ trước khi ngủ
}

// Chờ PIR trở về LOW (hết chuyển động). Nếu ngủ khi chân còn HIGH thì chip sẽ
// bị đánh thức lại ngay bởi chính sự kiện vừa xử lý.
void waitForPirRelease() {
    uint32_t start = millis();
    while (digitalRead(PIN_PIR_SENSOR) == HIGH && millis() - start < PIR_RELEASE_TIMEOUT_MS) {
        delay(100);
    }
}

// Xử lý trọn vẹn một lần phát hiện chuyển động
void handleMotion() {
    digitalWrite(PIN_ALERT_LED, HIGH);             // Báo hiệu ngay tại Node B
    uint32_t id = nextMotionId();
    Serial.printf("[NODE B] PHÁT HIỆN CHUYỂN ĐỘNG #%u\n", id);

    String msg = "MOTION:" + String(id);
    broadcastMotionEvent(msg + "|" + computeShortHMAC(msg));

    waitForPirRelease();
    digitalWrite(PIN_ALERT_LED, LOW);
}

// Cấu hình đánh thức bằng chân PIR (EXT0, mức HIGH) rồi vào Deep Sleep
void enterDeepSleep() {
    rtc_gpio_pullup_dis(PIN_PIR_SENSOR);
    rtc_gpio_pulldown_en(PIN_PIR_SENSOR);              // Giữ chân ở LOW khi ngủ, chống nhiễu
    esp_sleep_enable_ext0_wakeup(PIN_PIR_SENSOR, 1);   // Thức dậy khi PIR = HIGH

    Serial.println("[NODE B] Vào Deep Sleep.\n");
    Serial.flush();
    esp_deep_sleep_start();                            // Từ đây chip ngủ, thức dậy sẽ chạy lại setup()
}

// ============================== CHƯƠNG TRÌNH CHÍNH =========================
// Mỗi lần thức dậy chip chạy lại từ setup(), nên toàn bộ xử lý nằm ở đây
void setup() {
    Serial.begin(115200);
    pinMode(PIN_PIR_SENSOR, INPUT_PULLDOWN);
    pinMode(PIN_ALERT_LED, OUTPUT);
    digitalWrite(PIN_ALERT_LED, LOW);

    if (isMotionWakeup()) handleMotion();          // Có chuyển động thì xử lý
    enterDeepSleep();                              // Luôn kết thúc bằng việc ngủ lại
}

void loop() {
    // Không dùng: chip luôn vào Deep Sleep ở cuối setup()
}
