/*
 * ============================================================================
 *  NODE S - NÚT TRUNG TÂM (GATEWAY BLE <-> WI-FI)
 *  Board : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x, Blynk, ArduinoJson 7.x
 * ----------------------------------------------------------------------------
 *  Vai trò:
 *   1. Quét BLE liên tục để bắt:
 *        - Gói log của Node A     : "LOG:<id>:<lệnh>|<hmac>"
 *        - Gói chuyển động Node B : "MOTION:<id>|<hmac>"
 *   2. Làm BLE Server cho điện thoại: nhận lệnh (Write) và gửi cảnh báo
 *      chuyển động "ALERT:MOTION:<id>" (Notify).
 *   3. Làm BLE Client: kết nối Node A để gửi lệnh có chữ ký HMAC.
 *   4. Kết nối Blynk Cloud: nhận lệnh từ V1..V4, đồng bộ trạng thái LED.
 *   5. Ghi nhật ký hệ thống lên Supabase (bảng system_logs) bằng task nền.
 *
 *  Luồng xử lý: callback BLE chỉ phân tích + xác thực gói tin rồi đẩy vào
 *  hàng đợi; loop() xử lý sự kiện, Blynk và gửi lệnh; task nền gửi HTTPS.
 * ============================================================================
 */

// ---- Thông tin Blynk: bắt buộc khai báo trước khi include thư viện Blynk ----
#define BLYNK_TEMPLATE_ID   "TMPL6toRR1F0P"
#define BLYNK_TEMPLATE_NAME "dieu khien thiet bi"
#define BLYNK_AUTH_TOKEN    "YOUR_BLYNK_AUTH_TOKEN"

#include <Arduino.h>
#include "wifiConfig.h"          // WiFi, WebServer, EEPROM, ArduinoJson, Ticker
#include <BlynkSimpleEsp32.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <NimBLEDevice.h>
#include "mbedtls/md.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"

// ============================== CẤU HÌNH ===================================
// GPIO2 (LED Wi-Fi) và GPIO0 (nút reset Wi-Fi) do wifiConfig.h quản lý
static const uint8_t PIN_SIGNAL_LED = 3;   // Nháy 1 s mỗi khi nhận gói BLE hợp lệ

static const char* SUPABASE_URL = "https://your-project-ref.supabase.co";
static const char* SUPABASE_KEY = "YOUR_SUPABASE_ANON_KEY";
static const char* SECRET_KEY   = "DOI_KHOA_BI_MAT_NAY";   // Khóa HMAC dùng chung

static const char* GATEWAY_NAME = "ESP32S3_NODE_S";
static const char* NODE_A_NAME  = "NODE_A";

#define SERVICE_UUID_A        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_CONTROL_UUID_A   "beb5483e-36e1-4688-b7f5-ea07361b26a8"
#define SERVICE_UUID_S        "12345678-1234-5678-1234-56789abcdef0"
#define CHAR_GATEWAY_UUID_S   "12345678-1234-5678-1234-56789abcdef1"

// Lệnh tự động gửi Node A khi Node B báo có chuyển động (để "" nếu không dùng)
static const char* MOTION_AUTO_COMMAND = "LED1_ON";

// Bảng ánh xạ LED của Node A: chân GPIO (để ghi log) và chân ảo Blynk
static const uint8_t NODE_A_LED_PINS[]  = {13, 12, 11, 3};
static const uint8_t BLYNK_LED_VPINS[]  = {V1, V2, V3, V4};
static const uint8_t NODE_A_LED_COUNT   = sizeof(NODE_A_LED_PINS) / sizeof(NODE_A_LED_PINS[0]);

static const uint8_t  HMAC_HEX_LEN          = 8;
static const uint32_t NODE_A_SCAN_MS        = 3000;
static const uint32_t NODE_A_CONNECT_MS     = 5000;
static const uint32_t BLYNK_RETRY_MS        = 10000;
static const uint32_t BLYNK_CONNECT_MS      = 5000;

// ============================== KIỂU DỮ LIỆU ===============================
struct SupabaseLogItem {
    char nodeName[16];
    char eventType[24];
    char message[96];
};

struct BleCommandItem {
    char cmd[24];
};

enum GatewayEventType : uint8_t {
    EVENT_NODE_A_LOG,   // Node A vừa thực thi một lệnh
    EVENT_MOTION        // Node B phát hiện chuyển động
};

struct GatewayEvent {
    GatewayEventType type;
    uint32_t         id;
    char             cmd[24];
};

// ============================== BIẾN TOÀN CỤC ==============================
static NimBLECharacteristic* pGatewayChar = nullptr;   // Kênh BLE với điện thoại
static NimBLEClient*         pClientA     = nullptr;   // Client kết nối Node A

static NimBLEAddress  nodeAAddress;
static volatile bool  hasFoundNodeA = false;

static QueueHandle_t eventQueue    = nullptr;   // Callback quét BLE -> loop()
static QueueHandle_t bleCmdQueue   = nullptr;   // Blynk / điện thoại -> Node A
static QueueHandle_t supabaseQueue = nullptr;   // loop() -> task Supabase

static Ticker   signalLedTicker;
static bool     blynkWasConnected = false;
static uint32_t lastBlynkRetryMs  = 0;

// ============================== TIỆN ÍCH ===================================
static void turnOffSignalLed() { digitalWrite(PIN_SIGNAL_LED, LOW); }

static void flashSignalLed() {
    digitalWrite(PIN_SIGNAL_LED, HIGH);
    signalLedTicker.once(1.0, turnOffSignalLed);
}

static void copyText(char* dst, size_t size, const char* src) {
    strncpy(dst, src, size - 1);
    dst[size - 1] = '\0';
}

// Phân tích lệnh "LEDn_ON"/"LEDn_OFF" -> chỉ số LED (0..3) và trạng thái
static bool parseLedCommand(const String& cmd, int& index, bool& isOn) {
    if (!cmd.startsWith("LED") || cmd.length() < 7 || cmd.charAt(4) != '_') return false;
    index = cmd.charAt(3) - '1';
    String action = cmd.substring(5);
    if (index < 0 || index >= NODE_A_LED_COUNT) return false;
    if (action != "ON" && action != "OFF") return false;
    isOn = (action == "ON");
    return true;
}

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

// Tìm gói "<prefix>...|<hmac8>" trong dữ liệu quảng bá và kiểm tra chữ ký.
// Thành công: trả về true và phần thông điệp (không gồm chữ ký) trong msgOut.
static bool extractSignedMessage(const String& raw, const char* prefix, String& msgOut) {
    int pos = raw.indexOf(prefix);
    if (pos < 0) return false;

    String packet = raw.substring(pos);
    int sep = packet.indexOf('|');
    if (sep < 0 || (int)packet.length() < sep + 1 + HMAC_HEX_LEN) return false;

    String msg = packet.substring(0, sep);
    String sig = packet.substring(sep + 1, sep + 1 + HMAC_HEX_LEN);
    if (!sig.equalsIgnoreCase(computeShortHMAC(msg))) return false;

    msgOut = msg;
    return true;
}

// ============================== HÀNG ĐỢI ===================================
void enqueueBleCommand(const String& cmd) {
    if (!bleCmdQueue || cmd.length() == 0) return;
    BleCommandItem item;
    copyText(item.cmd, sizeof(item.cmd), cmd.c_str());
    xQueueSend(bleCmdQueue, &item, 0);
}

void enqueueSupabaseLog(const char* nodeName, const String& eventType, const String& message) {
    if (!supabaseQueue) return;
    SupabaseLogItem item;
    copyText(item.nodeName,  sizeof(item.nodeName),  nodeName);
    copyText(item.eventType, sizeof(item.eventType), eventType.c_str());
    copyText(item.message,   sizeof(item.message),   message.c_str());
    xQueueSend(supabaseQueue, &item, 0);
}

static void postGatewayEvent(GatewayEventType type, uint32_t id, const String& cmd = "") {
    GatewayEvent ev;
    ev.type = type;
    ev.id   = id;
    copyText(ev.cmd, sizeof(ev.cmd), cmd.c_str());
    xQueueSend(eventQueue, &ev, 0);
}

// ============================== BLYNK ======================================
static void onBlynkLedSwitch(uint8_t ledNumber, int value) {
    String cmd = "LED" + String(ledNumber) + (value ? "_ON" : "_OFF");
    Serial.println("[BLYNK] V" + String(ledNumber) + " -> " + cmd);
    enqueueBleCommand(cmd);
}

BLYNK_CONNECTED() {
    Serial.println("[BLYNK] Đã đồng bộ với Blynk Cloud.");
}

BLYNK_WRITE(V1) { onBlynkLedSwitch(1, param.asInt()); }
BLYNK_WRITE(V2) { onBlynkLedSwitch(2, param.asInt()); }
BLYNK_WRITE(V3) { onBlynkLedSwitch(3, param.asInt()); }
BLYNK_WRITE(V4) { onBlynkLedSwitch(4, param.asInt()); }

// Cập nhật trạng thái thật của Node A lên giao diện Blynk
static void syncStateToBlynk(const String& cmd) {
    if (!Blynk.connected()) return;

    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        int value = (cmd == "ALL_ON") ? 1 : 0;
        for (uint8_t i = 0; i < NODE_A_LED_COUNT; i++) Blynk.virtualWrite(BLYNK_LED_VPINS[i], value);
        return;
    }
    int index;
    bool isOn;
    if (parseLedCommand(cmd, index, isOn)) {
        Blynk.virtualWrite(BLYNK_LED_VPINS[index], isOn ? 1 : 0);
    }
}

// Kết nối lại Blynk mỗi 10 s nếu bị mất (không chặn BLE)
static void maintainBlynk() {
    if (!wifiConfig.isConnected()) {
        blynkWasConnected = false;
        return;
    }
    if (Blynk.connected()) {
        Blynk.run();
        return;
    }
    if (blynkWasConnected) {
        Serial.println("[BLYNK] Mất kết nối Blynk Cloud.");
        blynkWasConnected = false;
    }
    if (lastBlynkRetryMs == 0 || millis() - lastBlynkRetryMs > BLYNK_RETRY_MS) {
        lastBlynkRetryMs = millis();
        Serial.println("[BLYNK] Đang kết nối Blynk Cloud...");
        blynkWasConnected = Blynk.connect(BLYNK_CONNECT_MS);
        Serial.println(blynkWasConnected ? "[BLYNK] Kết nối thành công!" : "[BLYNK] Kết nối thất bại, thử lại sau.");
    }
}

// ============================== SUPABASE ===================================
static String describeNodeACommand(const String& cmd, uint32_t logId) {
    String suffix = " [#" + String(logId) + "]";
    if (cmd == "ALL_ON")  return "Điều khiển BẬT tất cả LED" + suffix;
    if (cmd == "ALL_OFF") return "Điều khiển TẮT tất cả LED" + suffix;

    int index;
    bool isOn;
    if (parseLedCommand(cmd, index, isOn)) {
        return String("Điều khiển ") + (isOn ? "BẬT" : "TẮT") + " LED " + String(index + 1) +
               " (Chân " + String(NODE_A_LED_PINS[index]) + ")" + suffix;
    }
    return "Điều khiển Node A: " + cmd + suffix;
}

// Gửi một bản ghi lên bảng system_logs qua Supabase REST API
static void pushLogToSupabase(const SupabaseLogItem& item) {
    if (WiFi.status() != WL_CONNECTED) {
        Serial.println("[SUPABASE] Bỏ qua: Wi-Fi chưa kết nối.");
        return;
    }

    WiFiClientSecure client;
    client.setInsecure();   // Bỏ qua kiểm tra chứng chỉ (mô hình thử nghiệm)
    client.setTimeout(10);

    HTTPClient https;
    String endpoint = String(SUPABASE_URL) + "/rest/v1/system_logs";
    if (!https.begin(client, endpoint)) {
        Serial.println("[SUPABASE] Không khởi tạo được kết nối HTTPS.");
        return;
    }

    https.setTimeout(8000);
    https.addHeader("Content-Type", "application/json");
    https.addHeader("apikey", SUPABASE_KEY);
    https.addHeader("Authorization", String("Bearer ") + SUPABASE_KEY);
    https.addHeader("Prefer", "return=minimal");

    JsonDocument doc;
    doc["node_name"]  = item.nodeName;
    doc["event_type"] = item.eventType;
    doc["message"]    = item.message;
    String payload;
    serializeJson(doc, payload);

    int code = https.POST(payload);
    if (code == 200 || code == 201 || code == 204) {
        Serial.printf("[SUPABASE] Đã lưu log (%s - %s)\n", item.nodeName, item.eventType);
    } else if (code > 0) {
        Serial.printf("[SUPABASE] Lỗi HTTP %d: %s\n", code, https.getString().c_str());
    } else {
        Serial.printf("[SUPABASE] Lỗi kết nối (%d): %s\n", code, https.errorToString(code).c_str());
    }
    https.end();
}

// Task nền: gửi HTTPS mất vài trăm ms nên tách khỏi loop() để BLE/Blynk không bị chặn
static void supabaseWorkerTask(void* parameter) {
    SupabaseLogItem item;
    for (;;) {
        if (xQueueReceive(supabaseQueue, &item, portMAX_DELAY) == pdTRUE) {
            pushLogToSupabase(item);
            vTaskDelay(pdMS_TO_TICKS(50));
        }
    }
}

// ============================== BLE CLIENT -> NODE A =======================
static bool isNodeA(const NimBLEAdvertisedDevice* dev) {
    String name = String(dev->getName().c_str());
    return name == NODE_A_NAME || name == "ESP32S3_NODE_A" ||
           dev->isAdvertisingService(NimBLEUUID(SERVICE_UUID_A));
}

// Quét chủ động tối đa 3 s để tìm địa chỉ Node A (khi chưa biết)
static bool locateNodeA(NimBLEScan* pScan) {
    if (hasFoundNodeA) return true;

    Serial.println("[NODE S] Đang quét tìm Node A...");
    NimBLEScanResults results = pScan->getResults(NODE_A_SCAN_MS, false);
    for (int i = 0; i < results.getCount(); i++) {
        const NimBLEAdvertisedDevice* dev = results.getDevice(i);
        if (isNodeA(dev)) {
            nodeAAddress  = dev->getAddress();
            hasFoundNodeA = true;
            break;
        }
    }
    pScan->clearResults();
    return hasFoundNodeA;
}

// Kết nối Node A, ghi lệnh "<lệnh>|<hmac>" vào characteristic CONTROL rồi ngắt.
static bool writeSignedCommand(const String& command) {
    pClientA->setConnectTimeout(NODE_A_CONNECT_MS);
    if (!pClientA->connect(nodeAAddress)) {
        hasFoundNodeA = false;   // Địa chỉ có thể đã cũ -> lần sau quét lại
        return false;
    }

    bool success = false;
    NimBLERemoteService* pSvc = pClientA->getService(SERVICE_UUID_A);
    NimBLERemoteCharacteristic* pChr = pSvc ? pSvc->getCharacteristic(CHAR_CONTROL_UUID_A) : nullptr;
    if (pChr) {
        String packet = command + "|" + computeShortHMAC(command);
        success = pChr->writeValue(packet.c_str(), packet.length(), false);
    }
    pClientA->disconnect();
    return success;
}

bool sendCommandToNodeA(const String& command) {
    NimBLEScan* pScan = NimBLEDevice::getScan();
    pScan->stop();   // Tạm dừng quét nền để dành sóng cho kết nối

    bool success = false;
    if (!locateNodeA(pScan)) {
        Serial.println("[NODE S] Không tìm thấy Node A!");
    } else if (pClientA) {
        success = writeSignedCommand(command);
        Serial.println(success ? "[NODE S -> NODE A] Đã gửi lệnh: " + command
                               : "[NODE S -> NODE A] Gửi lệnh thất bại: " + command);
    }

    pScan->start(0, false, false);   // Quét nền trở lại
    return success;
}

// ============================== CALLBACK BLE ===============================
// Chạy trong task NimBLE: chỉ phân tích, xác thực, lọc trùng rồi đẩy sự kiện.
class GatewayScanCallbacks : public NimBLEScanCallbacks {
    uint32_t lastNodeALogId = 0;
    uint32_t lastMotionId   = 0;

    void onResult(const NimBLEAdvertisedDevice* dev) override {
        if (isNodeA(dev)) {
            nodeAAddress  = dev->getAddress();
            hasFoundNodeA = true;
        }
        if (!dev->haveManufacturerData()) return;

        std::string data = dev->getManufacturerData();
        String raw = String(data.data(), data.length());
        String msg;

        // Gói log Node A: "LOG:<id>:<lệnh>"
        if (extractSignedMessage(raw, "LOG:", msg)) {
            int colon1 = msg.indexOf(':');
            int colon2 = msg.indexOf(':', colon1 + 1);
            if (colon2 > colon1) {
                uint32_t logId = msg.substring(colon1 + 1, colon2).toInt();
                if (logId != lastNodeALogId) {
                    lastNodeALogId = logId;
                    postGatewayEvent(EVENT_NODE_A_LOG, logId, msg.substring(colon2 + 1));
                }
            }
        }

        // Gói chuyển động Node B: "MOTION:<id>"
        if (extractSignedMessage(raw, "MOTION:", msg)) {
            uint32_t motionId = msg.substring(7).toInt();
            if (motionId != lastMotionId) {
                lastMotionId = motionId;
                postGatewayEvent(EVENT_MOTION, motionId);
            }
        }
    }
};

// Điện thoại ghi lệnh vào characteristic của Node S -> chuyển tiếp sang Node A
class PhoneCommandCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& connInfo) override {
        String cmd = String(pChar->getValue().c_str());
        cmd.trim();
        cmd.toUpperCase();
        if (cmd.length() > 0) {
            Serial.println("[PHONE -> NODE S] Nhận lệnh: " + cmd);
            enqueueBleCommand(cmd);
        }
    }
};

static GatewayScanCallbacks  scanCallbacks;
static PhoneCommandCallbacks phoneCallbacks;

// ============================== XỬ LÝ SỰ KIỆN ==============================
static void handleNodeALog(uint32_t logId, const String& cmd) {
    Serial.printf("\n[NODE S] ===> LOG TỪ NODE A (#%u): %s\n", logId, cmd.c_str());
    flashSignalLed();
    syncStateToBlynk(cmd);
    enqueueSupabaseLog("NODE_A", cmd, describeNodeACommand(cmd, logId));
}

static void handleMotion(uint32_t motionId) {
    Serial.printf("\n[NODE S] ===> CHUYỂN ĐỘNG TỪ NODE B (#%u)\n", motionId);
    flashSignalLed();

    // Cảnh báo tới điện thoại đang kết nối BLE với Node S
    if (pGatewayChar) {
        String alert = "ALERT:MOTION:" + String(motionId);
        pGatewayChar->setValue(alert.c_str());
        pGatewayChar->notify();
    }

    enqueueSupabaseLog("NODE_S", "MOTION_DETECTED", "PIR phát hiện chuyển động #" + String(motionId));
    enqueueBleCommand(MOTION_AUTO_COMMAND);
}

static void processGatewayEvents() {
    GatewayEvent ev;
    while (xQueueReceive(eventQueue, &ev, 0) == pdTRUE) {
        if (ev.type == EVENT_NODE_A_LOG) handleNodeALog(ev.id, String(ev.cmd));
        else                             handleMotion(ev.id);
    }
}

// Mỗi vòng lặp gửi tối đa một lệnh để không chặn Blynk quá lâu
static void processBleCommands() {
    BleCommandItem item;
    if (xQueueReceive(bleCmdQueue, &item, 0) == pdTRUE) {
        sendCommandToNodeA(String(item.cmd));
    }
}

// ============================== KHỞI TẠO ===================================
static void setupBleGateway() {
    NimBLEDevice::init(GATEWAY_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    pClientA = NimBLEDevice::createClient();

    // Server cho điện thoại
    NimBLEServer*  pServer  = NimBLEDevice::createServer();
    NimBLEService* pService = pServer->createService(SERVICE_UUID_S);
    pGatewayChar = pService->createCharacteristic(
        CHAR_GATEWAY_UUID_S,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::NOTIFY
    );
    pGatewayChar->setCallbacks(&phoneCallbacks);
    pService->start();

    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->addServiceUUID(SERVICE_UUID_S);
    pAdvertising->enableScanResponse(true);
    pAdvertising->setName(GATEWAY_NAME);
    pAdvertising->start();

    // Quét nền liên tục: interval 50 ms, window 31.25 ms, quét chủ động
    NimBLEScan* pScan = NimBLEDevice::getScan();
    pScan->setScanCallbacks(&scanCallbacks, true);   // true: nhận cả gói trùng
    pScan->setInterval(80);
    pScan->setWindow(50);
    pScan->setActiveScan(true);
    pScan->start(0, false, false);
}

void setup() {
    Serial.begin(115200);
    pinMode(PIN_SIGNAL_LED, OUTPUT);
    digitalWrite(PIN_SIGNAL_LED, LOW);

    eventQueue    = xQueueCreate(20, sizeof(GatewayEvent));
    bleCmdQueue   = xQueueCreate(20, sizeof(BleCommandItem));
    supabaseQueue = xQueueCreate(30, sizeof(SupabaseLogItem));
    xTaskCreatePinnedToCore(supabaseWorkerTask, "SupabaseTask", 8192, NULL, 1, NULL, 0);

    // Wi-Fi: đọc EEPROM hoặc phát AP cấu hình
    wifiConfig.begin();
    if (!wifiConfig.isPortalMode()) {
        WiFi.setSleep(true);   // Bắt buộc bật modem-sleep khi chạy song song Wi-Fi và BLE
    }
    Blynk.config(BLYNK_AUTH_TOKEN, "blynk.cloud", 80);

    setupBleGateway();
    Serial.println("[NODE S] Khởi tạo hoàn tất: Wi-Fi/Blynk + BLE gateway đang chạy.");
}

// ============================== VÒNG LẶP ===================================
void loop() {
    wifiConfig.run();        // Nút reset Wi-Fi + web cấu hình
    maintainBlynk();         // Giữ kết nối Blynk Cloud
    processGatewayEvents();  // Log Node A, chuyển động Node B
    processBleCommands();    // Gửi lệnh sang Node A
    delay(20);
}
