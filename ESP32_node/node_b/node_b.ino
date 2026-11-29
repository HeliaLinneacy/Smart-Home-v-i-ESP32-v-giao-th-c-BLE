/*
 * ============================================================================
 *  NODE B - CẢM BIẾN CHUYỂN ĐỘNG PIR (BROADCASTER BLE + NGỦ SÂU)   (bản v4, dựa trên v2)
 *  Board   : ESP32-S3-WROOM-1 (N16R8)      Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  - Bình thường chip NGỦ SÂU (vài chục µA), cảm biến PIR nối GPIO4 đánh thức (EXT0).
 *  - Khi có chuyển động: tăng mã sự kiện, bật LED GPIO7, phát quảng bá BLE 3 giây
 *    gói "MOTION:<id>|<hmac>" trong Manufacturer Data để Node S bắt được.
 *  - Chờ PIR nhả về mức LOW (tối đa 8 s) rồi ngủ lại.
 *  Thay đổi so với v2: thêm chú thích; giữ điện trở kéo xuống của GPIO4 cả trong
 *  lúc ngủ sâu (rtc_gpio_pulldown_en) để chân không bị "trôi" gây thức dậy nhầm.
 * ============================================================================
 */
#include <Arduino.h>
#include <NimBLEDevice.h>
#include "mbedtls/md.h"
#include "esp_sleep.h"
#include "driver/rtc_io.h"

#define PIN_PIR_SENSOR   GPIO_NUM_4   // Chân tín hiệu cảm biến PIR (phải là chân RTC để đánh thức)
#define PIN_ALERT_LED    7            // LED báo có chuyển động
#define AWAKE_DURATION   3000         // Thời gian phát quảng bá BLE (ms)

const char* SECRET_KEY = "DOI_KHOA_BI_MAT_NAY";   // Khoá HMAC dùng chung

#define SERVICE_UUID_B   "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
#define CHAR_MOTION_UUID "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

// Biến nằm trong bộ nhớ RTC: KHÔNG bị xoá khi ngủ sâu -> đếm tăng dần qua các lần thức
RTC_DATA_ATTR uint32_t motionCounter = 0;

// HMAC-SHA256 rút gọn 8 ký tự hex: Node S dùng để kiểm tra gói tin là thật
String computeShortHMAC(const String& message, const char* key) {
    byte hmacResult[32];
    mbedtls_md_context_t ctx;
    mbedtls_md_init(&ctx);
    mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);
    mbedtls_md_hmac_starts(&ctx, (const unsigned char*)key, strlen(key));
    mbedtls_md_hmac_update(&ctx, (const unsigned char*)message.c_str(), message.length());
    mbedtls_md_hmac_finish(&ctx, hmacResult);
    mbedtls_md_free(&ctx);
    char hexStr[9];
    for (int i = 0; i < 4; i++) sprintf(hexStr + (i * 2), "%02x", hmacResult[i]);
    hexStr[8] = '\0';
    return String(hexStr);
}

void setup() {
    Serial.begin(115200);
    pinMode(PIN_PIR_SENSOR, INPUT_PULLDOWN);
    pinMode(PIN_ALERT_LED, OUTPUT);

    esp_sleep_wakeup_cause_t wakeupReason = esp_sleep_get_wakeup_cause();

    // ---- Thức dậy do PIR (hoặc PIR đang ở mức cao) -> có chuyển động thật
    if (wakeupReason == ESP_SLEEP_WAKEUP_EXT0 || digitalRead(PIN_PIR_SENSOR) == HIGH) {
        motionCounter++;                                   // Mỗi lần chuyển động 1 mã mới
        digitalWrite(PIN_ALERT_LED, HIGH);
        Serial.printf("[NODE B] PHÁT HIỆN CHUYỂN ĐỘNG! (#%u)\n", motionCounter);

        // Gói tin có ký: "MOTION:12|a1b2c3d4"
        String msg = "MOTION:" + String(motionCounter);
        String securePacket = msg + "|" + computeShortHMAC(msg, SECRET_KEY);

        // Khởi tạo BLE và phát quảng bá gói tin trong Manufacturer Data
        NimBLEDevice::init("NODE_B");
        NimBLEServer* pServer = NimBLEDevice::createServer();
        NimBLEService* pService = pServer->createService(SERVICE_UUID_B);
        NimBLECharacteristic* pMotionChar = pService->createCharacteristic(
            CHAR_MOTION_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY);
        pMotionChar->setValue(securePacket.c_str());
        pService->start();

        NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
        pAdvertising->setManufacturerData(std::string(securePacket.c_str()));
        pAdvertising->start();
        Serial.println("[NODE B] Đã phát sóng BLE: " + securePacket);

        // 1. Phát đúng 3 giây (Node S quét liên tục nên chắc chắn bắt được)
        unsigned long startTime = millis();
        while (millis() - startTime < AWAKE_DURATION) {
            pMotionChar->notify();
            delay(300);
        }
        NimBLEDevice::deinit(true);                        // Tắt BLE để tiết kiệm pin
        digitalWrite(PIN_ALERT_LED, LOW);

        // 2. Chờ PIR nhả về LOW (tối đa 8 s) để không bị đánh thức lại ngay
        Serial.println("[NODE B] Chờ cảm biến PIR nhả về mức LOW...");
        unsigned long waitLowStart = millis();
        while (digitalRead(PIN_PIR_SENSOR) == HIGH && (millis() - waitLowStart < 8000)) delay(200);
    }

    digitalWrite(PIN_ALERT_LED, LOW);

    // ---- Cấu hình đánh thức và đi ngủ
    rtc_gpio_pullup_dis(PIN_PIR_SENSOR);
    rtc_gpio_pulldown_en(PIN_PIR_SENSOR);                  // Giữ kéo xuống khi ngủ (chống thức nhầm)
    esp_sleep_enable_ext0_wakeup(PIN_PIR_SENSOR, 1);       // PIR lên mức HIGH -> thức dậy
    Serial.println("[NODE B] Vào Deep Sleep chờ chuyển động tiếp theo...\n");
    esp_deep_sleep_start();
}

void loop() {}   // Không dùng: mỗi lần thức dậy chương trình chạy lại từ setup()
