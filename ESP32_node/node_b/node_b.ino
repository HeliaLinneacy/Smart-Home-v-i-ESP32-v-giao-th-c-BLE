/*
 * ============================================================================
 *  NODE B - NÚT CẢM BIẾN CHUYỂN ĐỘNG (PIR)
 *  Board : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  Nguyên lý tiết kiệm năng lượng:
 *   - Bình thường chip ở Deep Sleep, chỉ bộ RTC theo dõi chân PIR (ngắt EXT0).
 *   - Khi PIR lên mức HIGH -> chip thức dậy, tăng bộ đếm sự kiện, quảng bá
 *     gói "MOTION:<id>|<hmac>" qua BLE trong 3 giây cho Node S bắt.
 *   - Tắt BLE, chờ PIR nhả về LOW (tối đa 8 giây) rồi ngủ lại.
 *  Bộ đếm motionCounter nằm trong bộ nhớ RTC nên được giữ qua các lần ngủ.
 * ============================================================================
 */

#include <Arduino.h>
#include <NimBLEDevice.h>
#include "mbedtls/md.h"
#include "esp_sleep.h"
#include "driver/rtc_io.h"

// ============================== CẤU HÌNH ===================================
static const gpio_num_t PIN_PIR_SENSOR = GPIO_NUM_4;   // Chân OUT của cảm biến PIR (RTC GPIO)
static const uint8_t    PIN_ALERT_LED  = 7;            // LED báo đang phát sự kiện

static const char* DEVICE_NAME = "NODE_B";
static const char* SECRET_KEY  = "DOI_KHOA_BI_MAT_NAY";

#define SERVICE_UUID_B   "6e400001-b5a3-f393-e0a9-e50e24dcca9e"
#define CHAR_MOTION_UUID "6e400003-b5a3-f393-e0a9-e50e24dcca9e"

static const uint32_t ADVERTISE_DURATION_MS  = 3000;   // Thời gian phát sóng mỗi sự kiện
static const uint32_t NOTIFY_INTERVAL_MS     = 300;
static const uint32_t PIR_RELEASE_TIMEOUT_MS = 8000;   // Chờ PIR về LOW tối đa

// Giữ giá trị qua các lần Deep Sleep (mất khi rút nguồn)
RTC_DATA_ATTR uint32_t motionCounter = 0;

// ============================== BẢO MẬT (HMAC) =============================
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

// ============================== XỬ LÝ SỰ KIỆN ==============================
bool isMotionWakeup() {
    return esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_EXT0 ||
           digitalRead(PIN_PIR_SENSOR) == HIGH;
}

// Bật BLE, quảng bá gói sự kiện trong ADVERTISE_DURATION_MS rồi tắt hẳn BLE.
void broadcastMotionEvent(const String& packet) {
    NimBLEDevice::init(DEVICE_NAME);

    NimBLEServer*  pServer  = NimBLEDevice::createServer();
    NimBLEService* pService = pServer->createService(SERVICE_UUID_B);
    NimBLECharacteristic* pMotionChar = pService->createCharacteristic(
        CHAR_MOTION_UUID, NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::NOTIFY
    );
    pMotionChar->setValue(packet.c_str());
    pService->start();

    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->setManufacturerData(std::string(packet.c_str()));
    pAdvertising->start();
    Serial.println("[NODE B] Đã phát sóng BLE: " + packet);

    uint32_t start = millis();
    while (millis() - start < ADVERTISE_DURATION_MS) {
        pMotionChar->notify();
        delay(NOTIFY_INTERVAL_MS);
    }

    NimBLEDevice::deinit(true);
}

// Tránh thức dậy liên tục: PIR thường giữ mức HIGH vài giây sau khi phát hiện.
void waitForPirRelease() {
    Serial.println("[NODE B] Chờ cảm biến PIR nhả về mức LOW...");
    uint32_t start = millis();
    while (digitalRead(PIN_PIR_SENSOR) == HIGH && millis() - start < PIR_RELEASE_TIMEOUT_MS) {
        delay(200);
    }
}

void handleMotionEvent() {
    motionCounter++;
    digitalWrite(PIN_ALERT_LED, HIGH);
    Serial.printf("[NODE B] PHÁT HIỆN CHUYỂN ĐỘNG! (#%u)\n", motionCounter);

    String message = "MOTION:" + String(motionCounter);
    String packet  = message + "|" + computeShortHMAC(message);
    broadcastMotionEvent(packet);

    digitalWrite(PIN_ALERT_LED, LOW);
    waitForPirRelease();
}

void enterDeepSleep() {
    // Giữ chân PIR ở mức LOW khi ngủ để không bị đánh thức do nhiễu
    rtc_gpio_pullup_dis(PIN_PIR_SENSOR);
    rtc_gpio_pulldown_en(PIN_PIR_SENSOR);
    esp_sleep_enable_ext0_wakeup(PIN_PIR_SENSOR, 1);   // Thức dậy khi PIR = HIGH

    Serial.println("[NODE B] Vào Deep Sleep chờ chuyển động tiếp theo...\n");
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
        handleMotionEvent();
    }
    enterDeepSleep();
}

void loop() {
    // Không dùng: chip luôn vào Deep Sleep ở cuối setup()
}
