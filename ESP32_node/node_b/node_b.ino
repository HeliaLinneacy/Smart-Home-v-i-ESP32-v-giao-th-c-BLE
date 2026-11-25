/*
 * ============================================================================
 *  NODE B - NÚT CẢM BIẾN CHUYỂN ĐỘNG (PIR HC-SR501)
 *  Board   : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  - Bình thường ở Deep Sleep, chân PIR (GPIO4) là nguồn đánh thức EXT0.
 *  - Khi có chuyển động: bật LED cảnh báo, quảng bá "MOTION:<id>|<hmac>"
 *    trong 3 giây cho Node S bắt, giữ LED sáng đến khi PIR về LOW, rồi ngủ lại.
 *  - Node B chỉ phát quảng bá (Broadcaster), không cần kết nối.
 *  - motionCounter nằm trong RTC SRAM nên giữ được giá trị qua các lần ngủ.
 * ============================================================================
 */

#include <Arduino.h>
#include <NimBLEDevice.h>
#include "mbedtls/md.h"
#include "esp_sleep.h"
#include "driver/rtc_io.h"

// ============================== CẤU HÌNH ===================================
static const gpio_num_t PIN_PIR_SENSOR = GPIO_NUM_4;   // OUT của HC-SR501 (RTC GPIO)
static const uint8_t    PIN_ALERT_LED  = 7;            // Sáng khi có chuyển động

static const char* DEVICE_NAME = "NODE_B";
static const char* SECRET_KEY  = "DOI_KHOA_BI_MAT_NAY";

static const uint32_t ADVERTISE_DURATION_MS  = 3000;   // Thời gian quảng bá mỗi sự kiện
static const uint32_t PIR_RELEASE_TIMEOUT_MS = 8000;   // Chờ PIR về LOW tối đa

RTC_DATA_ATTR uint32_t motionCounter = 0;

// ============================== HMAC =======================================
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
bool isMotionWakeup() {
    return esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_EXT0 ||
           digitalRead(PIN_PIR_SENSOR) == HIGH;
}

// Bật BLE, đặt gói sự kiện vào Manufacturer Data, quảng bá rồi tắt hẳn BLE.
void broadcastMotionEvent(const String& packet) {
    NimBLEDevice::init(DEVICE_NAME);
    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->setManufacturerData(std::string(packet.c_str()));
    pAdvertising->start();
    Serial.println("[NODE B] Đang quảng bá: " + packet);

    delay(ADVERTISE_DURATION_MS);

    NimBLEDevice::deinit(true);
}

// PIR giữ mức HIGH vài giây sau khi phát hiện; chờ về LOW để không bị
// đánh thức lại ngay bởi chính sự kiện vừa xử lý.
void waitForPirRelease() {
    uint32_t start = millis();
    while (digitalRead(PIN_PIR_SENSOR) == HIGH && millis() - start < PIR_RELEASE_TIMEOUT_MS) {
        delay(100);
    }
}

void handleMotion() {
    digitalWrite(PIN_ALERT_LED, HIGH);
    motionCounter++;
    Serial.printf("[NODE B] PHÁT HIỆN CHUYỂN ĐỘNG #%u\n", motionCounter);

    String msg = "MOTION:" + String(motionCounter);
    broadcastMotionEvent(msg + "|" + computeShortHMAC(msg));

    waitForPirRelease();
    digitalWrite(PIN_ALERT_LED, LOW);
}

void enterDeepSleep() {
    rtc_gpio_pullup_dis(PIN_PIR_SENSOR);
    rtc_gpio_pulldown_en(PIN_PIR_SENSOR);              // Giữ LOW khi ngủ, chống nhiễu
    esp_sleep_enable_ext0_wakeup(PIN_PIR_SENSOR, 1);   // Thức dậy khi PIR = HIGH

    Serial.println("[NODE B] Vào Deep Sleep.\n");
    Serial.flush();
    esp_deep_sleep_start();
}

// ============================== CHƯƠNG TRÌNH CHÍNH =========================
void setup() {
    Serial.begin(115200);
    pinMode(PIN_PIR_SENSOR, INPUT_PULLDOWN);
    pinMode(PIN_ALERT_LED, OUTPUT);
    digitalWrite(PIN_ALERT_LED, LOW);

    if (isMotionWakeup()) {
        handleMotion();
    }
    enterDeepSleep();
}

void loop() {
    // Không dùng: chip luôn vào Deep Sleep ở cuối setup()
}
