/*
 * ============================================================================
 *  NODE A - NÚT CHẤP HÀNH (ĐIỀU KHIỂN 4 ĐÈN LED)
 *  Board : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  Vai trò:
 *   1. Làm BLE GATT Server tên "NODE_A", nhận lệnh điều khiển qua
 *      characteristic CONTROL theo 2 dạng:
 *        - Điện thoại kết nối trực tiếp : "LED1_ON"            (chuỗi thuần)
 *        - Node S (gateway) chuyển tiếp  : "LED1_ON|a1b2c3d4"   (kèm HMAC)
 *   2. Thực thi lệnh bật/tắt LED, phản hồi "OK:<lệnh>" qua Notify.
 *   3. Quảng bá nhật ký thao tác "LOG:<id>:<lệnh>|<hmac>" trong trường
 *      Manufacturer Data để Node S bắt được và ghi lên Supabase.
 *
 *  Tập lệnh hợp lệ: LED1_ON .. LED4_ON, LED1_OFF .. LED4_OFF, ALL_ON, ALL_OFF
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

static const uint32_t LOG_ADV_MIN_GAP_MS = 400;     // Khoảng cách tối thiểu giữa 2 gói log quảng bá
static const uint32_t KEEP_ALIVE_MS      = 15000;   // Chu kỳ Notify giữ kết nối với điện thoại
static const uint8_t  QUEUE_LENGTH       = 20;

// ============================== KIỂU DỮ LIỆU ===============================
enum CommandSource : uint8_t {
    SOURCE_PHONE,     // Điện thoại kết nối trực tiếp vào Node A
    SOURCE_GATEWAY    // Lệnh do Node S chuyển tiếp (từ Blynk hoặc BLE của điện thoại)
};

struct CommandItem {
    char          cmd[24];
    CommandSource source;
};

struct LogBroadcastItem {
    char payload[30];   // "LOG:<id>:<lệnh>|<hmac8>" - tối đa 26 byte để vừa gói quảng bá 31 byte
};

// ============================== BIẾN TOÀN CỤC ==============================
static NimBLECharacteristic* pControlChar = nullptr;
static QueueHandle_t cmdQueue = nullptr;   // Lệnh nhận từ BLE -> loop() thực thi
static QueueHandle_t logQueue = nullptr;   // Log chờ được quảng bá

static uint32_t logCounter       = 0;
static uint32_t lastLogAdvMs     = 0;
static uint32_t lastKeepAliveMs  = 0;

// ============================== BẢO MẬT (HMAC) =============================
// Tính HMAC-SHA256 của message rồi lấy 4 byte đầu (8 ký tự hex) làm chữ ký ngắn.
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

String signMessage(const String& message) {
    return message + "|" + computeShortHMAC(message);
}

// ============================== QUẢNG BÁ BLE ===============================
// Cập nhật gói quảng bá. Tên và UUID dịch vụ đặt trong Scan Response để
// gói chính còn chỗ cho Manufacturer Data (log).
void updateAdvertising(const char* manufacturerPayload) {
    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();

    NimBLEAdvertisementData advData;
    advData.setFlags(0x06);   // LE General Discoverable + BR/EDR not supported
    if (manufacturerPayload && manufacturerPayload[0] != '\0') {
        advData.setManufacturerData(std::string(manufacturerPayload));
    }

    NimBLEAdvertisementData scanRespData;
    scanRespData.setName(DEVICE_NAME);
    scanRespData.addServiceUUID(NimBLEUUID(SERVICE_UUID_A));

    pAdvertising->setAdvertisementData(advData);
    pAdvertising->setScanResponseData(scanRespData);
    if (!pAdvertising->isAdvertising()) {
        pAdvertising->start();
    }
}

// Tạo bản ghi log có chữ ký và đưa vào hàng đợi quảng bá.
void enqueueLog(const String& cmd) {
    logCounter++;
    String packet = signMessage("LOG:" + String(logCounter) + ":" + cmd);

    LogBroadcastItem item;
    strncpy(item.payload, packet.c_str(), sizeof(item.payload) - 1);
    item.payload[sizeof(item.payload) - 1] = '\0';
    xQueueSend(logQueue, &item, 0);
}

// ============================== ĐIỀU KHIỂN LED =============================
// Thực hiện lệnh lên chân GPIO. Trả về false nếu lệnh không hợp lệ.
bool applyLedCommand(const String& cmd) {
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        uint8_t level = (cmd == "ALL_ON") ? HIGH : LOW;
        for (uint8_t i = 0; i < LED_COUNT; i++) digitalWrite(LED_PINS[i], level);
        return true;
    }

    // Dạng "LEDn_ON" hoặc "LEDn_OFF", n = 1..LED_COUNT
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

void executeCommand(const CommandItem& item) {
    String cmd(item.cmd);

    if (!applyLedCommand(cmd)) {
        Serial.println("[NODE A] Lệnh không hợp lệ: " + cmd);
        return;
    }

    Serial.printf("[NODE A] Đã thực thi: %s (Nguồn: %s)\n",
                  cmd.c_str(), item.source == SOURCE_PHONE ? "ĐIỆN THOẠI" : "NODE S");

    // Phản hồi xác nhận cho bên đang kết nối
    if (pControlChar) {
        String ack = "OK:" + cmd;
        pControlChar->setValue(ack.c_str());
        pControlChar->notify();
    }

    // Mọi thao tác điều khiển đều xuất phát từ người dùng -> ghi nhật ký
    enqueueLog(cmd);
}

// ============================== CALLBACK BLE ===============================
class ServerCallbacks : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo) override {
        Serial.println("[NODE A] Có thiết bị kết nối BLE.");
        // Khoảng kết nối 15-30 ms, timeout giám sát 6 s
        pServer->updateConnParams(connInfo.getConnHandle(), 12, 24, 0, 600);
        NimBLEDevice::startAdvertising();   // Tiếp tục quảng bá để Node S vẫn thấy log
    }

    void onDisconnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo, int reason) override {
        Serial.printf("[NODE A] Thiết bị ngắt kết nối (mã %d), quảng bá lại...\n", reason);
        NimBLEDevice::startAdvertising();
    }
};

// Callback chạy trong task của NimBLE: chỉ kiểm tra gói tin rồi đẩy vào hàng
// đợi, việc điều khiển GPIO do loop() đảm nhận để không chặn ngăn xếp BLE.
class ControlCharCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& connInfo) override {
        std::string raw = pChar->getValue();
        String packet = String(raw.c_str());
        packet.trim();
        if (packet.length() == 0) return;

        CommandItem item;
        int sep = packet.indexOf('|');

        if (sep >= 0) {
            // Lệnh từ Node S: phải đúng chữ ký HMAC
            String cmd = packet.substring(0, sep);
            String sig = packet.substring(sep + 1);
            if (!sig.equalsIgnoreCase(computeShortHMAC(cmd))) {
                Serial.println("[NODE A] Sai chữ ký HMAC, bỏ qua gói: " + packet);
                return;
            }
            packet = cmd;
            item.source = SOURCE_GATEWAY;
        } else {
            item.source = SOURCE_PHONE;
        }

        packet.toUpperCase();
        strncpy(item.cmd, packet.c_str(), sizeof(item.cmd) - 1);
        item.cmd[sizeof(item.cmd) - 1] = '\0';
        xQueueSend(cmdQueue, &item, 0);
    }
};

static ServerCallbacks      serverCallbacks;
static ControlCharCallbacks controlCallbacks;

// ============================== KHỞI TẠO ===================================
void setupGpio() {
    for (uint8_t i = 0; i < LED_COUNT; i++) {
        pinMode(LED_PINS[i], OUTPUT);
        digitalWrite(LED_PINS[i], LOW);
    }
    pinMode(PIN_STATUS_LED, OUTPUT);
    digitalWrite(PIN_STATUS_LED, HIGH);
}

void setupBle() {
    NimBLEDevice::init(DEVICE_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    NimBLEDevice::setMTU(128);

    NimBLEServer* pServer = NimBLEDevice::createServer();
    pServer->setCallbacks(&serverCallbacks);
    pServer->advertiseOnDisconnect(true);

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
    logQueue = xQueueCreate(QUEUE_LENGTH, sizeof(LogBroadcastItem));

    setupBle();
    Serial.println("[NODE A] Sẵn sàng nhận lệnh điều khiển LED qua BLE.");
}

// ============================== VÒNG LẶP ===================================
void processCommands() {
    CommandItem item;
    while (xQueueReceive(cmdQueue, &item, 0) == pdTRUE) {
        executeCommand(item);
    }
}

// Mỗi lần chỉ đưa một log lên gói quảng bá, cách nhau tối thiểu 400 ms để
// Node S kịp quét được từng gói.
void processLogBroadcast(uint32_t now) {
    if (now - lastLogAdvMs < LOG_ADV_MIN_GAP_MS) return;

    LogBroadcastItem item;
    if (xQueueReceive(logQueue, &item, 0) == pdTRUE) {
        lastLogAdvMs = now;
        updateAdvertising(item.payload);
    }
}

void processKeepAlive(uint32_t now) {
    if (now - lastKeepAliveMs < KEEP_ALIVE_MS) return;
    lastKeepAliveMs = now;

    if (pControlChar && NimBLEDevice::getServer()->getConnectedCount() > 0) {
        pControlChar->notify();
    }
}

void loop() {
    uint32_t now = millis();
    processCommands();
    processLogBroadcast(now);
    processKeepAlive(now);
    delay(5);
}
