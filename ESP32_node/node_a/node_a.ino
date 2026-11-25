/*
 * ============================================================================
 *  NODE A - NÚT ĐIỀU KHIỂN 4 ĐÈN LED
 *  Board   : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  - BLE GATT Server "NODE_A", characteristic CONTROL nhận lệnh:
 *        + Điện thoại kết nối trực tiếp : "LED1_ON"            (chuỗi thuần)
 *        + Node S chuyển tiếp            : "LED1_ON|a1b2c3d4"   (kèm HMAC)
 *  - Thực thi lệnh, phản hồi "OK:<lệnh>" qua Notify.
 *  - Quảng bá "LOG:<id>:<lệnh>|<hmac>" để Node S đồng bộ Blynk và ghi Supabase.
 *
 *  Lệnh hợp lệ: LED1_ON..LED4_ON, LED1_OFF..LED4_OFF, ALL_ON, ALL_OFF
 * ============================================================================
 */

#include <Arduino.h>
#include <NimBLEDevice.h>
#include "mbedtls/md.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"

// ============================== CẤU HÌNH ===================================
static const uint8_t LED_PINS[]     = {13, 12, 11, 3};   // LED1, LED2, LED3, LED4
static const uint8_t LED_COUNT      = sizeof(LED_PINS) / sizeof(LED_PINS[0]);
static const uint8_t PIN_STATUS_LED = 2;                 // Sáng = Node A đã sẵn sàng

static const char* DEVICE_NAME = "NODE_A";
static const char* SECRET_KEY  = "DOI_KHOA_BI_MAT_NAY";   // Khóa HMAC dùng chung

#define SERVICE_UUID_A        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_CONTROL_UUID_A   "beb5483e-36e1-4688-b7f5-ea07361b26a8"

static const uint32_t LOG_ADV_MIN_GAP_MS = 400;   // Khoảng cách tối thiểu giữa 2 gói log
static const uint8_t  QUEUE_LENGTH       = 20;

// ============================== KIỂU DỮ LIỆU ===============================
struct CommandItem {
    char cmd[24];
    bool fromGateway;   // true: Node S chuyển tiếp, false: điện thoại kết nối trực tiếp
};

struct LogItem {
    char payload[30];   // "LOG:<id>:<lệnh>|<hmac8>", tối đa 26 byte để vừa gói quảng bá
};

// ============================== BIẾN TOÀN CỤC ==============================
static NimBLECharacteristic* pControlChar = nullptr;
static QueueHandle_t cmdQueue = nullptr;   // Callback BLE -> loop(): lệnh cần thực thi
static QueueHandle_t logQueue = nullptr;   // loop(): log chờ quảng bá

static uint32_t logCounter   = 0;
static uint32_t lastLogAdvMs = 0;

// ============================== HMAC =======================================
// HMAC-SHA256, lấy 4 byte đầu (8 ký tự hex) làm chữ ký ngắn.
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

// ============================== ĐIỀU KHIỂN LED =============================
// Ghi mức logic theo lệnh. Trả về false nếu lệnh không hợp lệ.
bool applyLedCommand(const String& cmd) {
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        uint8_t level = (cmd == "ALL_ON") ? HIGH : LOW;
        for (uint8_t i = 0; i < LED_COUNT; i++) digitalWrite(LED_PINS[i], level);
        return true;
    }

    // "LEDn_ON" / "LEDn_OFF", n = 1..LED_COUNT
    if (cmd.startsWith("LED") && cmd.length() >= 7 && cmd.charAt(4) == '_') {
        int    index  = cmd.charAt(3) - '1';
        String action = cmd.substring(5);
        if (index >= 0 && index < LED_COUNT && (action == "ON" || action == "OFF")) {
            digitalWrite(LED_PINS[index], action == "ON" ? HIGH : LOW);
            return true;
        }
    }
    return false;
}

// ============================== QUẢNG BÁ ===================================
// Gói chính: Flags + Manufacturer Data (log). Scan Response: tên + UUID dịch vụ
// để Node S và điện thoại vẫn tìm thấy Node A.
void updateAdvertising(const char* logPayload) {
    NimBLEAdvertisementData advData;
    advData.setFlags(0x06);
    if (logPayload[0] != '\0') {
        advData.setManufacturerData(std::string(logPayload));
    }

    NimBLEAdvertisementData scanRespData;
    scanRespData.setName(DEVICE_NAME);
    scanRespData.addServiceUUID(NimBLEUUID(SERVICE_UUID_A));

    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->setAdvertisementData(advData);
    pAdvertising->setScanResponseData(scanRespData);
    if (!pAdvertising->isAdvertising()) {
        pAdvertising->start();
    }
}

void enqueueLog(const String& cmd) {
    logCounter++;
    String msg    = "LOG:" + String(logCounter) + ":" + cmd;
    String packet = msg + "|" + computeShortHMAC(msg);

    LogItem item;
    strncpy(item.payload, packet.c_str(), sizeof(item.payload) - 1);
    item.payload[sizeof(item.payload) - 1] = '\0';
    xQueueSend(logQueue, &item, 0);
}

// ============================== XỬ LÝ LỆNH =================================
void executeCommand(const CommandItem& item) {
    String cmd(item.cmd);
    if (!applyLedCommand(cmd)) {
        Serial.println("[NODE A] Lệnh không hợp lệ: " + cmd);
        return;
    }
    Serial.printf("[NODE A] Đã thực thi: %s (nguồn: %s)\n",
                  cmd.c_str(), item.fromGateway ? "NODE S" : "ĐIỆN THOẠI");

    String ack = "OK:" + cmd;
    pControlChar->setValue(ack.c_str());
    pControlChar->notify();

    enqueueLog(cmd);
}

// ============================== CALLBACK BLE ===============================
class ServerCallbacks : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo) override {
        Serial.println("[NODE A] Có thiết bị kết nối.");
        // Khoảng kết nối 15-30 ms, timeout 6 s
        pServer->updateConnParams(connInfo.getConnHandle(), 12, 24, 0, 600);
        // Tiếp tục quảng bá để Node S vẫn nhận được log khi điện thoại đang kết nối
        NimBLEDevice::startAdvertising();
    }

    void onDisconnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo, int reason) override {
        Serial.printf("[NODE A] Thiết bị ngắt kết nối (mã %d).\n", reason);
        NimBLEDevice::startAdvertising();
    }
};

// Chạy trong task NimBLE: chỉ kiểm tra gói rồi đẩy vào hàng đợi.
class ControlCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& connInfo) override {
        std::string raw = pChar->getValue();
        String packet = String(raw.c_str());
        packet.trim();
        if (packet.length() == 0) return;

        CommandItem item;
        item.fromGateway = false;

        int sep = packet.indexOf('|');
        if (sep >= 0) {   // Lệnh từ Node S: bắt buộc đúng HMAC
            String cmd = packet.substring(0, sep);
            if (!packet.substring(sep + 1).equalsIgnoreCase(computeShortHMAC(cmd))) {
                Serial.println("[NODE A] Sai chữ ký HMAC, bỏ qua: " + packet);
                return;
            }
            packet = cmd;
            item.fromGateway = true;
        }

        packet.toUpperCase();
        strncpy(item.cmd, packet.c_str(), sizeof(item.cmd) - 1);
        item.cmd[sizeof(item.cmd) - 1] = '\0';
        xQueueSend(cmdQueue, &item, 0);
    }
};

static ServerCallbacks  serverCallbacks;
static ControlCallbacks controlCallbacks;

// ============================== KHỞI TẠO ===================================
void setupGpio() {
    for (uint8_t i = 0; i < LED_COUNT; i++) {
        pinMode(LED_PINS[i], OUTPUT);
        digitalWrite(LED_PINS[i], LOW);
    }
    pinMode(PIN_STATUS_LED, OUTPUT);
}

void setupBle() {
    NimBLEDevice::init(DEVICE_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);

    NimBLEServer* pServer = NimBLEDevice::createServer();
    pServer->setCallbacks(&serverCallbacks);

    NimBLEService* pService = pServer->createService(SERVICE_UUID_A);
    pControlChar = pService->createCharacteristic(
        CHAR_CONTROL_UUID_A,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE |
        NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::NOTIFY
    );
    pControlChar->setCallbacks(&controlCallbacks);
    pControlChar->setValue("READY");
    pService->start();

    updateAdvertising("");
}

void setup() {
    Serial.begin(115200);
    setupGpio();

    cmdQueue = xQueueCreate(QUEUE_LENGTH, sizeof(CommandItem));
    logQueue = xQueueCreate(QUEUE_LENGTH, sizeof(LogItem));

    setupBle();
    digitalWrite(PIN_STATUS_LED, HIGH);
    Serial.println("[NODE A] Sẵn sàng nhận lệnh điều khiển LED qua BLE.");
}

// ============================== VÒNG LẶP ===================================
void loop() {
    CommandItem cmd;
    while (xQueueReceive(cmdQueue, &cmd, 0) == pdTRUE) {
        executeCommand(cmd);
    }

    // Mỗi lần đưa một log lên gói quảng bá, cách nhau >= 400 ms để Node S kịp bắt
    if (millis() - lastLogAdvMs >= LOG_ADV_MIN_GAP_MS) {
        LogItem log;
        if (xQueueReceive(logQueue, &log, 0) == pdTRUE) {
            lastLogAdvMs = millis();
            updateAdvertising(log.payload);
        }
    }

    delay(5);
}
