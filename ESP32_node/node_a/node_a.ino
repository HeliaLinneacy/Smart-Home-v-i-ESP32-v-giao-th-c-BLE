/*
 * ============================================================================
 *  NODE A - ĐIỀU KHIỂN 4 ĐÈN LED QUA BLE                    (bản v4, dựa trên v2)
 *  Board   : ESP32-S3-WROOM-1 (N16R8)      Thư viện: NimBLE-Arduino 2.x
 * ----------------------------------------------------------------------------
 *  Nhận lệnh qua 1 characteristic (GHI / GHI KHÔNG PHẢN HỒI / NOTIFY):
 *    - Điện thoại nối trực tiếp: "LED1_ON", "ALL_OFF", "STATUS"... (không ký)
 *    - Node S (nối thường trực): "LED1_ON|<hmac>"  (có ký HMAC-SHA256 8 ký tự)
 *  Sau mỗi lệnh, Node A NOTIFY cho mọi thiết bị đang nối (điện thoại + Node S):
 *    "OK:<lệnh>" rồi "STATE:<4 bit>"  (vd STATE:1010 = đèn 1, 3 bật)
 *  Lệnh từ điện thoại nối trực tiếp còn được phát quảng bá "LOG:<id>:<lệnh>|<hmac>"
 *  để Node S ghi nhật ký lên Supabase (kể cả khi Node S chưa nối tới Node A).
 *
 *  Tối ưu so với v2:
 *   - Thực thi lệnh ngay khi nhận (task chờ hàng đợi, không delay cố định).
 *   - Bấm liên tục không bị chờ: ghi không phản hồi + khoảng kết nối 7,5–15 ms.
 *   - Nhớ trạng thái đèn trong flash (NVS): mất điện bật lại vẫn đúng.
 *   - Cho phép 2 kết nối cùng lúc (điện thoại + Node S).
 * ============================================================================
 */
#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>
#include "mbedtls/md.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"

// ---------------------------------------------------------------- cấu hình chân
const uint8_t LED_PINS[4] = {13, 12, 11, 3};    // Đèn 1..4 (giữ nguyên chân của bản v2)
#define PIN_STATUS_LED 2                         // Đèn báo nguồn / có lệnh

const char* SECRET_KEY = "DOI_KHOA_BI_MAT_NAY";   // Khoá HMAC dùng chung với Node S, Node B

#define SERVICE_UUID_A      "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_CONTROL_UUID_A "beb5483e-36e1-4688-b7f5-ea07361b26a8"

// ---------------------------------------------------------------- biến toàn cục
NimBLECharacteristic* pControlChar = nullptr;
Preferences prefs;                 // Bộ nhớ NVS lưu trạng thái đèn + số thứ tự log
bool ledOn[4] = {false, false, false, false};
uint32_t logCounter = 0;

struct CommandItem {               // Một lệnh trong hàng đợi
    char cmd[24];
    bool fromNodeS;                // true = lệnh đã ký từ Node S, false = điện thoại nối trực tiếp
};
struct LogItem { char payload[31]; };   // Gói LOG chờ phát quảng bá (≤ 31 byte)

QueueHandle_t cmdQueue;
QueueHandle_t logQueue;

// ---------------------------------------------------------------- HMAC
// Tính HMAC-SHA256 của message rồi lấy 4 byte đầu (8 ký tự hex) làm chữ ký ngắn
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

// ---------------------------------------------------------------- trạng thái đèn
// Chuỗi 4 bit trạng thái, vd "1010"
String stateBits() {
    String s;
    for (int i = 0; i < 4; i++) s += ledOn[i] ? '1' : '0';
    return s;
}

// Bật/tắt 1 đèn (chỉ ghi chân, chưa lưu flash)
void setLed(int i, bool on) {
    ledOn[i] = on;
    digitalWrite(LED_PINS[i], on ? HIGH : LOW);
}

// Lưu trạng thái 4 đèn vào NVS (1 byte, mỗi bit 1 đèn)
void saveState() {
    uint8_t bits = 0;
    for (int i = 0; i < 4; i++) if (ledOn[i]) bits |= (1 << i);
    prefs.putUChar("state", bits);
}

// Gửi NOTIFY một dòng tới mọi thiết bị đang đăng ký (điện thoại, Node S)
void notifyAll(const String& text) {
    if (!pControlChar) return;
    pControlChar->setValue((const uint8_t*)text.c_str(), text.length());
    pControlChar->notify();
}

// ---------------------------------------------------------------- quảng bá
// Cập nhật gói quảng bá: Manufacturer Data mang gói LOG (nếu có); tên + UUID ở gói Scan Response
void updateAdvertising(const String& manufacturerPayload) {
    NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
    NimBLEAdvertisementData advData;
    advData.setFlags(0x06);
    if (manufacturerPayload.length() > 0) advData.setManufacturerData(std::string(manufacturerPayload.c_str()));

    NimBLEAdvertisementData scanResp;
    scanResp.setName("NODE_A");
    scanResp.addServiceUUID(NimBLEUUID(SERVICE_UUID_A));

    adv->setAdvertisementData(advData);
    adv->setScanResponseData(scanResp);
    if (!adv->isAdvertising()) adv->start();
}

// Đưa một gói LOG (có ký) vào hàng đợi phát quảng bá
void enqueueLog(const String& cmd) {
    logCounter++;
    prefs.putULong("logId", logCounter);       // Nhớ số thứ tự để Node S không coi là log trùng sau khi khởi động lại
    String msg = "LOG:" + String(logCounter) + ":" + cmd;
    String packet = msg + "|" + computeShortHMAC(msg, SECRET_KEY);
    LogItem item;
    strncpy(item.payload, packet.c_str(), sizeof(item.payload) - 1);
    item.payload[sizeof(item.payload) - 1] = '\0';
    if (xQueueSend(logQueue, &item, 0) != pdTRUE) {
        // Hàng đợi đầy (bấm quá nhanh): bỏ gói cũ nhất để giữ gói mới
        LogItem old;
        xQueueReceive(logQueue, &old, 0);
        xQueueSend(logQueue, &item, 0);
    }
}

// ---------------------------------------------------------------- thực thi lệnh
void executeCommand(const CommandItem& item) {
    String cmd = String(item.cmd);

    if (cmd == "STATUS") {                     // Hỏi trạng thái: chỉ trả lời, không đổi đèn
        notifyAll("STATE:" + stateBits());
        return;
    }

    bool valid = true;
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        for (int i = 0; i < 4; i++) setLed(i, cmd == "ALL_ON");
    } else if (cmd.length() >= 7 && cmd.startsWith("LED") && cmd[3] >= '1' && cmd[3] <= '4' &&
               (cmd.endsWith("_ON") || cmd.endsWith("_OFF"))) {
        setLed(cmd[3] - '1', cmd.endsWith("_ON"));      // "LED3_ON" -> đèn số 3 bật
    } else {
        valid = false;
    }

    if (!valid) {
        Serial.println("[NODE A] Lệnh không hợp lệ: " + cmd);
        notifyAll("ERR:" + cmd);
        return;
    }

    digitalWrite(PIN_STATUS_LED, !digitalRead(PIN_STATUS_LED));   // Nháy đèn báo có lệnh
    Serial.printf("[NODE A] %s (từ %s) -> %s\n", cmd.c_str(), item.fromNodeS ? "Node S" : "điện thoại", stateBits().c_str());

    notifyAll("OK:" + cmd);                    // Báo lệnh đã chạy
    notifyAll("STATE:" + stateBits());         // Báo trạng thái mới
    saveState();

    // Lệnh từ điện thoại nối trực tiếp -> phát LOG cho Node S ghi nhật ký
    // (lệnh từ Node S thì Node S đã tự ghi, không cần phát lại)
    if (!item.fromNodeS) enqueueLog(cmd);
}

// ---------------------------------------------------------------- callback BLE
class ServerCallbacks : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* server, NimBLEConnInfo& info) override {
        Serial.printf("[NODE A] Có thiết bị kết nối (%u kết nối)\n", server->getConnectedCount());
        // Khoảng kết nối 7,5–15 ms (đơn vị 1,25 ms) -> lệnh tới gần như tức thì; timeout 4 s
        server->updateConnParams(info.getConnHandle(), 6, 12, 0, 400);
        NimBLEDevice::startAdvertising();      // Tiếp tục quảng bá để thiết bị thứ 2 nối được
    }
    void onDisconnect(NimBLEServer* server, NimBLEConnInfo& info, int reason) override {
        Serial.printf("[NODE A] Ngắt kết nối (mã %d)\n", reason);
        NimBLEDevice::startAdvertising();
    }
};

class ControlCallbacks : public NimBLECharacteristicCallbacks {
    // Chỉ tách lệnh và đưa vào hàng đợi -> callback BLE trả về ngay
    void onWrite(NimBLECharacteristic* chr, NimBLEConnInfo& info) override {
        std::string val = chr->getValue();
        if (val.empty()) return;
        String packet = String(val.c_str());
        packet.trim();

        CommandItem item;
        int sep = packet.indexOf('|');
        String cmd;
        if (sep != -1) {                       // Gói có ký từ Node S: kiểm tra chữ ký
            cmd = packet.substring(0, sep);
            String sig = packet.substring(sep + 1);
            if (!sig.equalsIgnoreCase(computeShortHMAC(cmd, SECRET_KEY))) {
                Serial.println("[NODE A] Sai chữ ký, bỏ lệnh!");
                return;
            }
            item.fromNodeS = true;
        } else {                               // Điện thoại nối trực tiếp
            cmd = packet;
            item.fromNodeS = false;
        }
        cmd.toUpperCase();
        strncpy(item.cmd, cmd.c_str(), sizeof(item.cmd) - 1);
        item.cmd[sizeof(item.cmd) - 1] = '\0';
        xQueueSend(cmdQueue, &item, 0);
    }
};

static ServerCallbacks serverCallbacks;
static ControlCallbacks controlCallbacks;

// ---------------------------------------------------------------- setup / loop
void setup() {
    Serial.begin(115200);
    pinMode(PIN_STATUS_LED, OUTPUT);
    digitalWrite(PIN_STATUS_LED, HIGH);

    // Khôi phục trạng thái đèn và số thứ tự log từ NVS
    prefs.begin("node_a", false);
    uint8_t bits = prefs.getUChar("state", 0);
    logCounter = prefs.getULong("logId", 0);
    for (int i = 0; i < 4; i++) {
        pinMode(LED_PINS[i], OUTPUT);
        setLed(i, bits & (1 << i));
    }

    cmdQueue = xQueueCreate(32, sizeof(CommandItem));
    logQueue = xQueueCreate(16, sizeof(LogItem));

    NimBLEDevice::init("NODE_A");
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    NimBLEDevice::setMTU(128);

    NimBLEServer* server = NimBLEDevice::createServer();
    server->setCallbacks(&serverCallbacks);
    server->advertiseOnDisconnect(true);

    NimBLEService* service = server->createService(SERVICE_UUID_A);
    pControlChar = service->createCharacteristic(
        CHAR_CONTROL_UUID_A,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::NOTIFY);
    pControlChar->setCallbacks(&controlCallbacks);
    pControlChar->setValue("READY");
    service->start();

    updateAdvertising("");
    Serial.printf("[NODE A] Sẵn sàng. Trạng thái đèn: %s\n", stateBits().c_str());
}

void loop() {
    // 1. Chờ lệnh tối đa 20 ms: có lệnh là chạy ngay (không còn delay cố định như v2)
    CommandItem item;
    if (xQueueReceive(cmdQueue, &item, pdMS_TO_TICKS(20)) == pdTRUE) {
        executeCommand(item);
        while (xQueueReceive(cmdQueue, &item, 0) == pdTRUE) executeCommand(item);   // Xử lý hết lệnh dồn
    }

    // 2. Phát quảng bá gói LOG, mỗi gói giữ ít nhất 400 ms để Node S kịp quét thấy
    static uint32_t lastLogAdv = 0;
    static bool advHasLog = false;
    uint32_t now = millis();
    if (now - lastLogAdv >= 400) {
        LogItem log;
        if (xQueueReceive(logQueue, &log, 0) == pdTRUE) {
            updateAdvertising(String(log.payload));
            lastLogAdv = now;
            advHasLog = true;
        } else if (advHasLog && now - lastLogAdv >= 3000) {
            updateAdvertising("");             // Hết log thì quay về gói quảng bá trống
            advHasLog = false;
        }
    }
}
