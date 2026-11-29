/*
 * ============================================================================
 *  NODE S - NÚT TRUNG TÂM (GATEWAY BLE <-> WI-FI)              (phiên bản v3)
 *  Board   : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x, Blynk, ArduinoJson 7.x, LittleFS (có sẵn)
 *  Thư mục : node_s.ino + wifiConfig.h + logSync.h (để chung một thư mục)
 * ----------------------------------------------------------------------------
 *  Chức năng:
 *   1. Quét BLE liên tục, bắt 3 loại gói quảng bá (đều có chữ ký HMAC):
 *        - Node A  "LOG:<id>:<lệnh>|<hmac>" : nhật ký điều khiển đèn
 *        - Node A  "ST:<4 bit>|<hmac>"      : trạng thái hiện tại 4 đèn
 *        - Node B  "MOTION:<id>|<hmac>"     : có chuyển động
 *   2. BLE Server cho điện thoại: nhận lệnh, gửi Notify:
 *        "ALERT:MOTION:<id>", "STATE:<4 bit>", "SYNC:<số log chờ gửi>"
 *   3. BLE Client: kết nối Node A để chuyển lệnh kèm chữ ký HMAC.
 *   4. Blynk Cloud: nhận lệnh V1..V4, đồng bộ trạng thái thật của đèn,
 *      kể cả ngay sau khi Blynk kết nối lại.
 *   5. Nhật ký lên Supabase qua logSync.h: mất Wi-Fi thì lưu tạm vào flash,
 *      có mạng lại thì tự đẩy bù, giữ đúng thời điểm xảy ra (NTP).
 * ============================================================================
 */

// ---- Thông tin Blynk: bắt buộc khai báo trước khi include thư viện Blynk ----
#define BLYNK_TEMPLATE_ID   "TMPL6toRR1F0P"
#define BLYNK_TEMPLATE_NAME "dieu khien thiet bi"
#define BLYNK_AUTH_TOKEN    "YOUR_BLYNK_AUTH_TOKEN"

#include <Arduino.h>
#include "wifiConfig.h"          // Quản lý Wi-Fi: đọc EEPROM, trang cấu hình, nút reset
#include <BlynkSimpleEsp32.h>
#include <NimBLEDevice.h>
#include <time.h>
#include "mbedtls/md.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "logSync.h"             // Ghi nhật ký Supabase có bộ đệm offline

// ============================== CẤU HÌNH ===================================
// GPIO2 (LED Wi-Fi) và GPIO0 (nút reset Wi-Fi) do wifiConfig.h quản lý
static const uint8_t PIN_SIGNAL_LED = 3;   // Nháy 1 s mỗi khi nhận gói BLE hợp lệ

static const char* SUPABASE_URL = "https://your-project-ref.supabase.co";
static const char* SUPABASE_KEY = "YOUR_SUPABASE_ANON_KEY";
static const char* SECRET_KEY   = "DOI_KHOA_BI_MAT_NAY";   // Khóa HMAC dùng chung 3 node

static const char* GATEWAY_NAME = "ESP32S3_NODE_S";   // Tên BLE của Node S (app tìm theo tên này)
static const char* NODE_A_NAME  = "NODE_A";

#define SERVICE_UUID_A        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"
#define CHAR_CONTROL_UUID_A   "beb5483e-36e1-4688-b7f5-ea07361b26a8"
#define SERVICE_UUID_S        "12345678-1234-5678-1234-56789abcdef0"
#define CHAR_GATEWAY_UUID_S   "12345678-1234-5678-1234-56789abcdef1"

static const uint8_t NODE_A_LED_PINS[] = {13, 12, 11, 3};   // Chân LED bên Node A (để ghi mô tả log)
static const uint8_t BLYNK_LED_VPINS[] = {V1, V2, V3, V4};  // Chân ảo Blynk tương ứng 4 LED
static const uint8_t LED_COUNT         = 4;

static const uint8_t  HMAC_HEX_LEN      = 8;       // Độ dài chữ ký (ký tự hex)
static const uint32_t NODE_A_SCAN_MS    = 3000;    // Quét tìm Node A tối đa 3 s
static const uint32_t NODE_A_CONNECT_MS = 5000;    // Chờ kết nối Node A tối đa 5 s
static const uint32_t BLYNK_RETRY_MS    = 10000;   // Mất Blynk thì 10 s thử lại 1 lần
static const uint32_t BLYNK_CONNECT_MS  = 5000;
static const uint32_t SYNC_REPORT_MS    = 5000;    // Chu kỳ báo số log chờ gửi cho điện thoại

// ============================== KIỂU DỮ LIỆU ===============================
struct BleCommandItem {          // Lệnh chờ gửi sang Node A
    char cmd[24];
};

enum GatewayEventType : uint8_t {
    EVENT_NODE_A_LOG,            // Node A vừa thực thi một lệnh
    EVENT_NODE_A_STATE,          // Node A báo trạng thái 4 đèn
    EVENT_MOTION                 // Node B phát hiện chuyển động
};

struct GatewayEvent {            // Sự kiện do callback quét BLE gửi cho loop()
    GatewayEventType type;
    uint32_t         id;         // Mã log / mã chuyển động
    char             text[24];   // Tên lệnh hoặc chuỗi trạng thái "1010"
};

// ============================== BIẾN TOÀN CỤC ==============================
static NimBLECharacteristic* pGatewayChar = nullptr;   // Kênh BLE với điện thoại
static NimBLEClient*         pClientA     = nullptr;   // Client dùng để kết nối Node A
static NimBLEAddress  nodeAAddress;                    // Địa chỉ Node A (lấy từ gói quảng bá)
static volatile bool  hasFoundNodeA = false;

static QueueHandle_t eventQueue  = nullptr;   // Callback quét BLE  -> loop()
static QueueHandle_t bleCmdQueue = nullptr;   // Blynk / điện thoại -> Node A
static LogSync       logSync;                 // Bộ ghi nhật ký có đệm offline

static Ticker   signalLedTicker;
static bool     blynkWasConnected = false;
static uint32_t lastBlynkRetryMs  = 0;
static int8_t   ledState[LED_COUNT] = {-1, -1, -1, -1};   // -1 = chưa biết, 0 = tắt, 1 = bật
static volatile bool phoneAskedStatus = false;            // Điện thoại vừa gửi "STATUS"
static uint32_t lastSyncReportMs = 0;
static uint32_t lastReportedPending = UINT32_MAX;

// ============================== TIỆN ÍCH ===================================
static void turnOffSignalLed() { digitalWrite(PIN_SIGNAL_LED, LOW); }

// Nháy LED tín hiệu 1 s (dùng Ticker nên không chặn chương trình)
static void flashSignalLed() {
    digitalWrite(PIN_SIGNAL_LED, HIGH);
    signalLedTicker.once(1.0, turnOffSignalLed);
}

// Chép chuỗi an toàn vào mảng char có kích thước cố định
static void copyText(char* dst, size_t size, const char* src) {
    strncpy(dst, src, size - 1);
    dst[size - 1] = '\0';
}

// Tách lệnh "LEDn_ON/OFF" thành chỉ số LED (0..3) và trạng thái bật/tắt
static bool parseLedCommand(const String& cmd, int& index, bool& isOn) {
    if (!cmd.startsWith("LED") || cmd.length() < 7 || cmd.charAt(4) != '_') return false;
    index = cmd.charAt(3) - '1';
    String action = cmd.substring(5);
    if (index < 0 || index >= LED_COUNT || (action != "ON" && action != "OFF")) return false;
    isOn = (action == "ON");
    return true;
}

// Chuỗi trạng thái 4 đèn để gửi cho điện thoại, '?' là chưa biết. Ví dụ "10?1"
static String ledStateString() {
    String s;
    for (uint8_t i = 0; i < LED_COUNT; i++) s += ledState[i] < 0 ? '?' : (ledState[i] ? '1' : '0');
    return s;
}

// Gửi Notify tới điện thoại đang kết nối Node S
static void notifyPhone(const String& text) {
    if (!pGatewayChar) return;
    pGatewayChar->setValue(text.c_str());
    pGatewayChar->notify();
}

static void applyCommandToState(const String& cmd);   // Khai báo trước (định nghĩa ở phần XỬ LÝ SỰ KIỆN)

// ============================== HMAC =======================================
// Tính HMAC-SHA256 rút gọn 8 ký tự hex (giống hệt Node A, Node B)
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
// Hợp lệ thì trả về true và phần thông điệp (không gồm chữ ký) trong msgOut.
static bool extractSignedMessage(const String& raw, const char* prefix, String& msgOut) {
    int pos = raw.indexOf(prefix);
    if (pos < 0) return false;
    String packet = raw.substring(pos);
    int sep = packet.indexOf('|');
    if (sep < 0 || (int)packet.length() < sep + 1 + HMAC_HEX_LEN) return false;
    String msg = packet.substring(0, sep);
    String sig = packet.substring(sep + 1, sep + 1 + HMAC_HEX_LEN);
    if (!sig.equalsIgnoreCase(computeShortHMAC(msg))) return false;   // Sai chữ ký -> gói giả
    msgOut = msg;
    return true;
}

// ============================== HÀNG ĐỢI ===================================
// Đưa lệnh vào hàng đợi để loop() gửi sang Node A
void enqueueBleCommand(const String& cmd) {
    if (!bleCmdQueue || cmd.length() == 0) return;
    BleCommandItem item;
    copyText(item.cmd, sizeof(item.cmd), cmd.c_str());
    xQueueSend(bleCmdQueue, &item, 0);
}

// Gửi một sự kiện từ callback quét BLE sang loop()
static void postGatewayEvent(GatewayEventType type, uint32_t id, const String& text = "") {
    GatewayEvent ev;
    ev.type = type;
    ev.id   = id;
    copyText(ev.text, sizeof(ev.text), text.c_str());
    xQueueSend(eventQueue, &ev, 0);
}

// ============================== BLYNK ======================================
// Người dùng gạt công tắc Vn trên app Blynk -> tạo lệnh LEDn_ON/OFF gửi Node A
static void onBlynkLedSwitch(uint8_t ledNumber, int value) {
    String cmd = "LED" + String(ledNumber) + (value ? "_ON" : "_OFF");
    Serial.println("[BLYNK] V" + String(ledNumber) + " -> " + cmd);
    enqueueBleCommand(cmd);
}

BLYNK_WRITE(V1) { onBlynkLedSwitch(1, param.asInt()); }
BLYNK_WRITE(V2) { onBlynkLedSwitch(2, param.asInt()); }
BLYNK_WRITE(V3) { onBlynkLedSwitch(3, param.asInt()); }
BLYNK_WRITE(V4) { onBlynkLedSwitch(4, param.asInt()); }

// Ghi trạng thái thật của các đèn đã biết lên Blynk
static void pushStatesToBlynk() {
    if (!Blynk.connected()) return;
    for (uint8_t i = 0; i < LED_COUNT; i++) {
        if (ledState[i] >= 0) Blynk.virtualWrite(BLYNK_LED_VPINS[i], ledState[i]);
    }
}

// Mỗi khi Blynk vừa kết nối (hoặc kết nối lại sau khi mất mạng): đồng bộ ngay
// trạng thái thật để công tắc trên app Blynk khớp với đèn.
BLYNK_CONNECTED() {
    Serial.println("[BLYNK] Đã kết nối, đồng bộ trạng thái đèn: " + ledStateString());
    pushStatesToBlynk();
}

// Giữ kết nối Blynk: có mạng thì chạy Blynk.run(), mất thì 10 s thử lại một lần
static void maintainBlynk() {
    if (!wifiConfig.isConnected()) { blynkWasConnected = false; return; }
    if (Blynk.connected()) { Blynk.run(); return; }
    if (blynkWasConnected) {
        Serial.println("[BLYNK] Mất kết nối Blynk Cloud.");
        blynkWasConnected = false;
    }
    if (lastBlynkRetryMs == 0 || millis() - lastBlynkRetryMs > BLYNK_RETRY_MS) {
        lastBlynkRetryMs = millis();
        Serial.println("[BLYNK] Đang kết nối Blynk Cloud...");
        blynkWasConnected = Blynk.connect(BLYNK_CONNECT_MS);
    }
}

// ============================== MÔ TẢ NHẬT KÝ ==============================
// Tạo câu mô tả tiếng Việt cho bản ghi điều khiển, ví dụ "Điều khiển BẬT LED 1 (Chân 13) [#7]"
static String describeNodeACommand(const String& cmd, uint32_t logId) {
    String suffix = " [#" + String(logId) + "]";
    if (cmd == "ALL_ON")  return "Điều khiển BẬT tất cả LED" + suffix;
    if (cmd == "ALL_OFF") return "Điều khiển TẮT tất cả LED" + suffix;
    int index; bool isOn;
    if (parseLedCommand(cmd, index, isOn)) {
        return String("Điều khiển ") + (isOn ? "BẬT" : "TẮT") + " LED " + String(index + 1) +
               " (Chân " + String(NODE_A_LED_PINS[index]) + ")" + suffix;
    }
    return "Điều khiển Node A: " + cmd + suffix;
}

// ============================== BLE CLIENT -> NODE A =======================
// Nhận diện Node A theo tên hoặc UUID dịch vụ trong gói quảng bá
static bool isNodeA(const NimBLEAdvertisedDevice* dev) {
    String name = String(dev->getName().c_str());
    return name == NODE_A_NAME || dev->isAdvertisingService(NimBLEUUID(SERVICE_UUID_A));
}

// Chưa biết địa chỉ Node A thì quét chủ động tối đa 3 s để tìm
static bool locateNodeA(NimBLEScan* pScan) {
    if (hasFoundNodeA) return true;
    Serial.println("[NODE S] Đang quét tìm Node A...");
    NimBLEScanResults results = pScan->getResults(NODE_A_SCAN_MS, false);
    for (int i = 0; i < results.getCount(); i++) {
        const NimBLEAdvertisedDevice* dev = results.getDevice(i);
        if (isNodeA(dev)) { nodeAAddress = dev->getAddress(); hasFoundNodeA = true; break; }
    }
    pScan->clearResults();
    return hasFoundNodeA;
}

// Kết nối Node A, ghi "<lệnh>|<hmac>" vào characteristic CONTROL rồi ngắt kết nối
static bool writeSignedCommand(const String& command) {
    pClientA->setConnectTimeout(NODE_A_CONNECT_MS);
    if (!pClientA->connect(nodeAAddress)) {
        hasFoundNodeA = false;                     // Địa chỉ có thể đã đổi -> lần sau quét lại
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

// Gửi một lệnh sang Node A: tạm dừng quét nền, tìm Node A, ghi lệnh, quét lại
bool sendCommandToNodeA(const String& command) {
    NimBLEScan* pScan = NimBLEDevice::getScan();
    pScan->stop();
    bool success = false;
    if (!locateNodeA(pScan)) {
        Serial.println("[NODE S] Không tìm thấy Node A!");
    } else if (pClientA) {
        success = writeSignedCommand(command);
        Serial.println(success ? "[NODE S -> NODE A] Đã gửi: " + command
                               : "[NODE S -> NODE A] Gửi thất bại: " + command);
    }
    if (success) {
        // Ghi lệnh thành công -> cập nhật trạng thái và báo điện thoại NGAY,
        // không phải chờ gói quảng bá LOG/ST của Node A (nhanh hơn ~1–2 s)
        applyCommandToState(command);
        notifyPhone("OK:" + command);
        notifyPhone("STATE:" + ledStateString());
    } else {
        notifyPhone("ERR:" + command);              // Báo điện thoại lệnh không tới được Node A
    }
    pScan->start(0, false, false);
    return success;
}

// ============================== CALLBACK BLE ===============================
// Chạy trong task NimBLE mỗi khi nhận một gói quảng bá: chỉ phân tích, xác thực,
// lọc trùng rồi đẩy sự kiện vào hàng đợi, không xử lý nặng ở đây.
class GatewayScanCallbacks : public NimBLEScanCallbacks {
    uint32_t lastNodeALogId = 0;    // Mã log Node A đã xử lý gần nhất (lọc gói lặp)
    uint32_t lastMotionId   = 0;    // Mã chuyển động đã xử lý gần nhất
    String   lastStateBits;         // Trạng thái 4 đèn đã báo gần nhất

    void onResult(const NimBLEAdvertisedDevice* dev) override {
        if (isNodeA(dev)) { nodeAAddress = dev->getAddress(); hasFoundNodeA = true; }
        if (!dev->haveManufacturerData()) return;

        std::string data = dev->getManufacturerData();
        String raw = String(data.data(), data.length());
        String msg;

        if (extractSignedMessage(raw, "LOG:", msg)) {               // Nhật ký Node A
            int c1 = msg.indexOf(':'), c2 = msg.indexOf(':', c1 + 1);
            if (c2 > c1) {
                uint32_t logId = msg.substring(c1 + 1, c2).toInt();
                if (logId != lastNodeALogId) {
                    lastNodeALogId = logId;
                    postGatewayEvent(EVENT_NODE_A_LOG, logId, msg.substring(c2 + 1));
                }
            }
        } else if (extractSignedMessage(raw, "MOTION:", msg)) {     // Chuyển động Node B
            uint32_t motionId = msg.substring(7).toInt();
            if (motionId != lastMotionId) {
                lastMotionId = motionId;
                postGatewayEvent(EVENT_MOTION, motionId);
            }
        } else if (extractSignedMessage(raw, "ST:", msg)) {         // Trạng thái đèn Node A
            String bits = msg.substring(3);
            if (bits.length() == LED_COUNT && bits != lastStateBits) {
                lastStateBits = bits;
                postGatewayEvent(EVENT_NODE_A_STATE, 0, bits);
            }
        }
    }
};

// Điện thoại ghi lệnh vào characteristic của Node S
class PhoneCommandCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& connInfo) override {
        String cmd = String(pChar->getValue().c_str());
        cmd.trim();
        cmd.toUpperCase();
        if (cmd.length() == 0) return;
        Serial.println("[PHONE -> NODE S] " + cmd);
        if (cmd == "STATUS") phoneAskedStatus = true;   // Node S tự trả lời, không gửi Node A
        else enqueueBleCommand(cmd);                     // Các lệnh LED chuyển tiếp sang Node A
    }
};

static GatewayScanCallbacks  scanCallbacks;
static PhoneCommandCallbacks phoneCallbacks;

// ============================== XỬ LÝ SỰ KIỆN ==============================
// Cập nhật bộ nhớ trạng thái đèn; có thay đổi thì báo điện thoại và Blynk
static void updateLedState(uint8_t index, bool isOn) {
    if (index >= LED_COUNT) return;
    int8_t v = isOn ? 1 : 0;
    if (ledState[index] == v) return;
    ledState[index] = v;
    if (Blynk.connected()) Blynk.virtualWrite(BLYNK_LED_VPINS[index], v);
}

// Áp dụng một lệnh (ALL_ON/ALL_OFF/LEDn_ON/OFF) vào bộ nhớ trạng thái đèn
static void applyCommandToState(const String& cmd) {
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        for (uint8_t i = 0; i < LED_COUNT; i++) updateLedState(i, cmd == "ALL_ON");
    } else {
        int index; bool isOn;
        if (parseLedCommand(cmd, index, isOn)) updateLedState(index, isOn);
    }
}

// Node A vừa thực thi lệnh: nháy LED, cập nhật trạng thái, ghi nhật ký
static void handleNodeALog(uint32_t logId, const String& cmd) {
    Serial.printf("\n[NODE S] LOG Node A #%u: %s\n", logId, cmd.c_str());
    flashSignalLed();
    applyCommandToState(cmd);
    notifyPhone("STATE:" + ledStateString());
    logSync.add("NODE_A", cmd, describeNodeACommand(cmd, logId));
}

// Node A báo trạng thái 4 đèn (gói ST): đồng bộ bộ nhớ, Blynk và điện thoại
static void handleNodeAState(const String& bits) {
    for (uint8_t i = 0; i < LED_COUNT; i++) updateLedState(i, bits.charAt(i) == '1');
    notifyPhone("STATE:" + ledStateString());
}

// Node B phát hiện chuyển động: nháy LED, cảnh báo điện thoại, ghi nhật ký
static void handleMotion(uint32_t motionId) {
    Serial.printf("\n[NODE S] CHUYỂN ĐỘNG từ Node B #%u\n", motionId);
    flashSignalLed();
    notifyPhone("ALERT:MOTION:" + String(motionId));
    logSync.add("NODE_B", "MOTION_DETECTED", "PIR phát hiện chuyển động #" + String(motionId));
}

// Lấy toàn bộ sự kiện đang chờ trong hàng đợi và xử lý
static void processGatewayEvents() {
    GatewayEvent ev;
    while (xQueueReceive(eventQueue, &ev, 0) == pdTRUE) {
        switch (ev.type) {
            case EVENT_NODE_A_LOG:   handleNodeALog(ev.id, String(ev.text)); break;
            case EVENT_NODE_A_STATE: handleNodeAState(String(ev.text));      break;
            case EVENT_MOTION:       handleMotion(ev.id);                    break;
        }
    }
}

// Lấy lệnh trong hàng đợi và gửi sang Node A.
// Gộp lệnh: "Bật/Tắt tất cả" từ Blynk đến thành 4 lệnh LED1..LED4 rời nhau. Nếu đúng
// 4 đèn cùng bật (hoặc cùng tắt) thì gửi 1 lệnh ALL_ON/ALL_OFF, tức là chỉ kết nối Node A
// 1 lần thay vì 4 lần (nhanh hơn khoảng 3–4 s).
static void processBleCommands() {
    const int MAX_BATCH = 8;
    String cmds[MAX_BATCH];
    int n = 0;
    BleCommandItem item;
    if (xQueueReceive(bleCmdQueue, &item, 0) != pdTRUE) return;
    cmds[n++] = String(item.cmd);
    // Chờ thêm tối đa 30 ms để gom các lệnh đến gần như cùng lúc
    while (n < MAX_BATCH && xQueueReceive(bleCmdQueue, &item, pdMS_TO_TICKS(30)) == pdTRUE) {
        cmds[n++] = String(item.cmd);
    }

    if (n == LED_COUNT) {
        bool seen[LED_COUNT] = {false, false, false, false};
        bool firstOn = false, mergeable = true;
        for (int i = 0; i < n && mergeable; i++) {
            int index; bool isOn;
            if (!parseLedCommand(cmds[i], index, isOn) || seen[index] || (i > 0 && isOn != firstOn)) {
                mergeable = false;
            } else {
                seen[index] = true;
                if (i == 0) firstOn = isOn;
            }
        }
        if (mergeable) {
            sendCommandToNodeA(firstOn ? "ALL_ON" : "ALL_OFF");
            return;
        }
    }
    for (int i = 0; i < n; i++) sendCommandToNodeA(cmds[i]);   // Không gộp được: gửi lần lượt
}

// Trả lời lệnh STATUS và định kỳ báo số nhật ký đang chờ đẩy lên CSDL
static void reportToPhone() {
    uint32_t pending = logSync.pending();
    if (phoneAskedStatus) {
        phoneAskedStatus = false;
        notifyPhone("STATE:" + ledStateString());
        notifyPhone("SYNC:" + String(pending));
        lastReportedPending = pending;
    }
    if (millis() - lastSyncReportMs >= SYNC_REPORT_MS) {
        lastSyncReportMs = millis();
        if (pending != lastReportedPending) {      // Chỉ báo khi số lượng thay đổi
            lastReportedPending = pending;
            notifyPhone("SYNC:" + String(pending));
        }
    }
}

// ============================== KHỞI TẠO ===================================
// Khởi tạo BLE với 3 vai trò: Server (điện thoại), Client (Node A), Scanner (nghe gói)
static void setupBleGateway() {
    NimBLEDevice::init(GATEWAY_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    pClientA = NimBLEDevice::createClient();

    // Server cho điện thoại: 1 characteristic vừa nhận lệnh (WRITE) vừa gửi Notify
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

    // Quét nền liên tục: chu kỳ 50 ms, cửa sổ nghe 31,25 ms (62,5% thời gian), quét chủ động
    NimBLEScan* pScan = NimBLEDevice::getScan();
    pScan->setScanCallbacks(&scanCallbacks, true);   // true: nhận cả gói lặp lại
    pScan->setInterval(80);
    pScan->setWindow(50);
    pScan->setActiveScan(true);
    pScan->start(0, false, false);                   // 0 = quét mãi
}

void setup() {
    Serial.begin(115200);
    pinMode(PIN_SIGNAL_LED, OUTPUT);
    digitalWrite(PIN_SIGNAL_LED, LOW);

    eventQueue  = xQueueCreate(20, sizeof(GatewayEvent));
    bleCmdQueue = xQueueCreate(20, sizeof(BleCommandItem));

    wifiConfig.begin();                              // Kết nối Wi-Fi đã lưu hoặc phát AP cấu hình
    if (!wifiConfig.isPortalMode()) {
        WiFi.setSleep(true);                         // Bắt buộc khi chạy Wi-Fi và BLE cùng lúc
    }
    configTzTime("ICT-7", "pool.ntp.org", "time.google.com");   // Lấy giờ Việt Nam qua NTP
    logSync.begin(SUPABASE_URL, SUPABASE_KEY);       // Bật bộ đồng bộ nhật ký có đệm offline
    Blynk.config(BLYNK_AUTH_TOKEN, "blynk.cloud", 80);

    setupBleGateway();
    Serial.println("[NODE S] Khởi tạo xong: Wi-Fi/Blynk + BLE gateway + đồng bộ nhật ký.");
}

// ============================== VÒNG LẶP ===================================
void loop() {
    wifiConfig.run();        // Nút reset Wi-Fi + trang cấu hình
    maintainBlynk();         // Giữ kết nối Blynk Cloud
    processGatewayEvents();  // Xử lý LOG / ST / MOTION nhận qua BLE
    processBleCommands();    // Gửi lệnh đang chờ sang Node A
    reportToPhone();         // Trả lời STATUS, báo số log chờ đồng bộ
    delay(20);
}
