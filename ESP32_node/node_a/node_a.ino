/*
 * ============================================================================
 *  NODE A - NÚT ĐIỀU KHIỂN 4 ĐÈN LED                          (phiên bản v3)
 *  Board   : ESP32-S3-WROOM-1
 *  Thư viện: NimBLE-Arduino 2.x, Preferences (có sẵn trong gói esp32)
 * ----------------------------------------------------------------------------
 *  Chức năng:
 *   1. BLE GATT Server "NODE_A": nhận lệnh qua characteristic CONTROL
 *        - Điện thoại kết nối trực tiếp gửi lệnh thuần   : "LED1_ON"
 *        - Node S chuyển tiếp lệnh kèm chữ ký HMAC       : "LED1_ON|a1b2c3d4"
 *   2. Bật/tắt LED, phản hồi qua Notify: "OK:<lệnh>" rồi "STATE:<4 bit>"
 *   3. Quảng bá (advertising) cho Node S nghe:
 *        - "LOG:<id>:<lệnh>|<hmac>" : nhật ký mỗi lần thực thi lệnh
 *        - "ST:<4 bit>|<hmac>"      : trạng thái hiện tại của 4 LED
 *   4. Lưu trạng thái LED và bộ đếm log vào bộ nhớ NVS (flash) để khi mất
 *      điện, bật lại vẫn giữ nguyên trạng thái đèn.
 *
 *  Lệnh hợp lệ: LED1_ON..LED4_ON, LED1_OFF..LED4_OFF, ALL_ON, ALL_OFF, STATUS
 * ============================================================================
 */

#include <Arduino.h>
#include <NimBLEDevice.h>
#include <Preferences.h>          // Lưu dữ liệu vào NVS (flash), không mất khi tắt nguồn
#include "mbedtls/md.h"           // Thư viện mã hóa có sẵn, dùng để tính HMAC-SHA256
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"

// ============================== CẤU HÌNH ===================================
static const uint8_t LED_PINS[]     = {13, 12, 11, 3};   // Chân GPIO của LED1..LED4
static const uint8_t LED_COUNT      = sizeof(LED_PINS) / sizeof(LED_PINS[0]);
static const uint8_t PIN_STATUS_LED = 2;                 // LED báo Node A đã sẵn sàng

static const char* DEVICE_NAME = "NODE_A";               // Tên BLE, Node S và app tìm theo tên này
static const char* SECRET_KEY  = "DOI_KHOA_BI_MAT_NAY";   // Khóa HMAC dùng chung 3 node

#define SERVICE_UUID_A        "4fafc201-1fb5-459e-8fcc-c5c9c331914b"   // Service điều khiển
#define CHAR_CONTROL_UUID_A   "beb5483e-36e1-4688-b7f5-ea07361b26a8"   // Characteristic nhận lệnh

static const uint32_t LOG_ADV_MIN_GAP_MS = 400;    // Mỗi gói LOG phát cách nhau tối thiểu 400 ms
static const uint32_t LOG_HOLD_MS        = 2000;   // Giữ gói LOG 2 s rồi mới chuyển sang gói ST
static const uint8_t  QUEUE_LENGTH       = 20;     // Số lệnh/log tối đa chờ trong hàng đợi

// ============================== KIỂU DỮ LIỆU ===============================
struct CommandItem {              // Một lệnh nhận được từ BLE
    char cmd[24];                 // Nội dung lệnh, ví dụ "LED1_ON"
    bool fromGateway;             // true: Node S gửi, false: điện thoại gửi trực tiếp
};

struct LogItem {                  // Một gói log chờ quảng bá
    char payload[30];             // "LOG:<id>:<lệnh>|<hmac8>" (tối đa 26 byte)
};

// ============================== BIẾN TOÀN CỤC ==============================
static NimBLECharacteristic* pControlChar = nullptr;   // Characteristic CONTROL
static QueueHandle_t cmdQueue = nullptr;   // Hàng đợi lệnh: callback BLE -> loop()
static QueueHandle_t logQueue = nullptr;   // Hàng đợi log chờ quảng bá
static Preferences   nvs;                  // Vùng nhớ NVS "node_a"

static bool     ledOn[4]      = {false, false, false, false};   // Trạng thái hiện tại của 4 LED
static uint32_t logCounter    = 0;    // Mã log tăng dần (lưu NVS nên không bị lặp sau khi reset)
static uint32_t lastLogAdvMs  = 0;    // Thời điểm đưa gói LOG gần nhất lên quảng bá
static String   currentAdv;           // Nội dung Manufacturer Data đang quảng bá

// ============================== HMAC =======================================
// Tính HMAC-SHA256 của message bằng SECRET_KEY, lấy 4 byte đầu đổi ra 8 ký tự hex.
// Dùng để ký gói gửi đi và kiểm tra gói nhận được có đúng từ node trong hệ thống.
String computeShortHMAC(const String& message) {
    uint8_t hmac[32];
    mbedtls_md_context_t ctx;
    mbedtls_md_init(&ctx);
    mbedtls_md_setup(&ctx, mbedtls_md_info_from_type(MBEDTLS_MD_SHA256), 1);   // 1 = chế độ HMAC
    mbedtls_md_hmac_starts(&ctx, (const unsigned char*)SECRET_KEY, strlen(SECRET_KEY));
    mbedtls_md_hmac_update(&ctx, (const unsigned char*)message.c_str(), message.length());
    mbedtls_md_hmac_finish(&ctx, hmac);
    mbedtls_md_free(&ctx);

    char hex[9];
    for (int i = 0; i < 4; i++) sprintf(hex + i * 2, "%02x", hmac[i]);   // 4 byte -> 8 ký tự
    hex[8] = '\0';
    return String(hex);
}

// Ghép thông điệp với chữ ký: "msg" -> "msg|a1b2c3d4"
String signMessage(const String& msg) {
    return msg + "|" + computeShortHMAC(msg);
}

// ============================== TRẠNG THÁI LED =============================
// Trả về chuỗi 4 ký tự 0/1, ví dụ "1010" = LED1 bật, LED2 tắt, LED3 bật, LED4 tắt
String stateBits() {
    String s;
    for (uint8_t i = 0; i < LED_COUNT; i++) s += ledOn[i] ? '1' : '0';
    return s;
}

// Ghi trạng thái ra chân GPIO và lưu vào NVS để giữ qua lần mất điện sau
void applyAndSaveStates() {
    for (uint8_t i = 0; i < LED_COUNT; i++) digitalWrite(LED_PINS[i], ledOn[i] ? HIGH : LOW);
    nvs.putString("state", stateBits());
}

// Đọc trạng thái LED và bộ đếm log đã lưu từ lần chạy trước
void loadSavedStates() {
    String saved = nvs.getString("state", "0000");
    for (uint8_t i = 0; i < LED_COUNT && i < saved.length(); i++) ledOn[i] = (saved.charAt(i) == '1');
    logCounter = nvs.getUInt("logId", 0);
}

// Phân tích và thực hiện lệnh LED. Trả về false nếu lệnh không hợp lệ.
bool applyLedCommand(const String& cmd) {
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {                  // Bật/tắt cả 4 LED
        for (uint8_t i = 0; i < LED_COUNT; i++) ledOn[i] = (cmd == "ALL_ON");
        applyAndSaveStates();
        return true;
    }
    // Dạng "LEDn_ON" / "LEDn_OFF": ký tự thứ 4 là số LED, phần sau "_" là ON/OFF
    if (cmd.startsWith("LED") && cmd.length() >= 7 && cmd.charAt(4) == '_') {
        int    index  = cmd.charAt(3) - '1';                    // '1' -> 0, '4' -> 3
        String action = cmd.substring(5);
        if (index >= 0 && index < LED_COUNT && (action == "ON" || action == "OFF")) {
            ledOn[index] = (action == "ON");
            applyAndSaveStates();
            return true;
        }
    }
    return false;
}

// ============================== QUẢNG BÁ BLE ===============================
// Cập nhật gói quảng bá. Gói chính chứa Flags + Manufacturer Data (LOG hoặc ST),
// còn tên và UUID dịch vụ đặt ở Scan Response để không chiếm chỗ (giới hạn 31 byte).
void setAdvertisingPayload(const String& payload) {
    if (payload == currentAdv) return;             // Không đổi thì không cập nhật lại
    currentAdv = payload;

    NimBLEAdvertisementData advData;
    advData.setFlags(0x06);                        // Chế độ quảng bá chung, chỉ BLE
    advData.setManufacturerData(std::string(payload.c_str()));

    NimBLEAdvertisementData scanRespData;
    scanRespData.setName(DEVICE_NAME);
    scanRespData.addServiceUUID(NimBLEUUID(SERVICE_UUID_A));

    NimBLEAdvertising* pAdvertising = NimBLEDevice::getAdvertising();
    pAdvertising->setAdvertisementData(advData);
    pAdvertising->setScanResponseData(scanRespData);
    if (!pAdvertising->isAdvertising()) pAdvertising->start();
}

// Tạo gói LOG có chữ ký, tăng và lưu bộ đếm, rồi đưa vào hàng đợi quảng bá
void enqueueLog(const String& cmd) {
    logCounter++;
    nvs.putUInt("logId", logCounter);
    String packet = signMessage("LOG:" + String(logCounter) + ":" + cmd);

    LogItem item;
    strncpy(item.payload, packet.c_str(), sizeof(item.payload) - 1);
    item.payload[sizeof(item.payload) - 1] = '\0';
    xQueueSend(logQueue, &item, 0);
}

// ============================== XỬ LÝ LỆNH =================================
// Gửi Notify tới thiết bị đang kết nối (điện thoại / Node S)
void notifyText(const String& text) {
    pControlChar->setValue(text.c_str());
    pControlChar->notify();
}

// Thực thi một lệnh lấy từ hàng đợi
void executeCommand(const CommandItem& item) {
    String cmd(item.cmd);

    if (cmd == "STATUS") {                         // Điện thoại hỏi trạng thái 4 LED
        notifyText("STATE:" + stateBits());
        return;
    }
    if (!applyLedCommand(cmd)) {
        Serial.println("[NODE A] Lệnh không hợp lệ: " + cmd);
        notifyText("ERR:" + cmd);
        return;
    }

    Serial.printf("[NODE A] Đã thực thi %s (nguồn: %s) -> %s\n",
                  cmd.c_str(), item.fromGateway ? "NODE S" : "ĐIỆN THOẠI", stateBits().c_str());
    notifyText("OK:" + cmd);                       // Xác nhận lệnh đã chạy
    notifyText("STATE:" + stateBits());            // Gửi luôn trạng thái mới để app cập nhật
    enqueueLog(cmd);                               // Ghi nhật ký cho Node S
}

// ============================== CALLBACK BLE ===============================
class ServerCallbacks : public NimBLEServerCallbacks {
    // Có thiết bị kết nối: đặt khoảng kết nối 15-30 ms, timeout 6 s để lệnh đi nhanh
    void onConnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo) override {
        Serial.println("[NODE A] Có thiết bị kết nối.");
        pServer->updateConnParams(connInfo.getConnHandle(), 12, 24, 0, 600);
        NimBLEDevice::startAdvertising();          // Vẫn quảng bá để Node S nhận LOG/ST
    }
    // Mất kết nối: quảng bá lại để điện thoại kết nối lại được
    void onDisconnect(NimBLEServer* pServer, NimBLEConnInfo& connInfo, int reason) override {
        Serial.printf("[NODE A] Ngắt kết nối (mã %d).\n", reason);
        NimBLEDevice::startAdvertising();
    }
};

// Callback khi có dữ liệu ghi vào CONTROL. Chạy trong task NimBLE nên chỉ kiểm tra
// gói rồi đẩy vào hàng đợi, không xử lý nặng ở đây để BLE không bị nghẽn.
class ControlCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* pChar, NimBLEConnInfo& connInfo) override {
        std::string raw = pChar->getValue();
        String packet = String(raw.c_str());
        packet.trim();                             // Bỏ \r\n do app gửi kèm
        if (packet.length() == 0) return;

        CommandItem item;
        item.fromGateway = false;

        int sep = packet.indexOf('|');
        if (sep >= 0) {                            // Có dấu "|" => lệnh từ Node S, phải đúng HMAC
            String cmd = packet.substring(0, sep);
            if (!packet.substring(sep + 1).equalsIgnoreCase(computeShortHMAC(cmd))) {
                Serial.println("[NODE A] Sai chữ ký HMAC, bỏ qua: " + packet);
                return;
            }
            packet = cmd;
            item.fromGateway = true;
        }

        packet.toUpperCase();                      // Chấp nhận cả chữ thường: "led1_on"
        strncpy(item.cmd, packet.c_str(), sizeof(item.cmd) - 1);
        item.cmd[sizeof(item.cmd) - 1] = '\0';
        xQueueSend(cmdQueue, &item, 0);
    }
};

static ServerCallbacks  serverCallbacks;
static ControlCallbacks controlCallbacks;

// ============================== KHỞI TẠO ===================================
// Cấu hình chân LED là ngõ ra và khôi phục trạng thái đã lưu
void setupGpio() {
    for (uint8_t i = 0; i < LED_COUNT; i++) pinMode(LED_PINS[i], OUTPUT);
    pinMode(PIN_STATUS_LED, OUTPUT);
    applyAndSaveStates();
}

// Khởi tạo BLE: tạo Server, Service, Characteristic CONTROL và bắt đầu quảng bá
void setupBle() {
    NimBLEDevice::init(DEVICE_NAME);
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);        // Công suất phát tối đa (+9 dBm)

    NimBLEServer* pServer = NimBLEDevice::createServer();
    pServer->setCallbacks(&serverCallbacks);

    NimBLEService* pService = pServer->createService(SERVICE_UUID_A);
    pControlChar = pService->createCharacteristic(
        CHAR_CONTROL_UUID_A,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE |
        NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::NOTIFY
    );
    pControlChar->setCallbacks(&controlCallbacks);
    pControlChar->setValue(("STATE:" + stateBits()).c_str());
    pService->start();

    setAdvertisingPayload(signMessage("ST:" + stateBits()));   // Quảng bá trạng thái ngay khi khởi động
}

void setup() {
    Serial.begin(115200);
    nvs.begin("node_a", false);                    // Mở vùng NVS (false = đọc/ghi)
    loadSavedStates();
    setupGpio();

    cmdQueue = xQueueCreate(QUEUE_LENGTH, sizeof(CommandItem));
    logQueue = xQueueCreate(QUEUE_LENGTH, sizeof(LogItem));

    setupBle();
    digitalWrite(PIN_STATUS_LED, HIGH);
    Serial.printf("[NODE A] Sẵn sàng. Trạng thái LED: %s\n", stateBits().c_str());
}

// ============================== VÒNG LẶP ===================================
void loop() {
    // 1. Thực thi lần lượt các lệnh trong hàng đợi (đúng thứ tự nhận)
    CommandItem cmd;
    while (xQueueReceive(cmdQueue, &cmd, 0) == pdTRUE) executeCommand(cmd);

    // 2. Quảng bá: ưu tiên gói LOG (cách nhau >= 400 ms); khi hết log và đã giữ
    //    gói LOG cuối đủ 2 s thì chuyển sang gói ST (trạng thái 4 LED).
    uint32_t now = millis();
    if (now - lastLogAdvMs >= LOG_ADV_MIN_GAP_MS) {
        LogItem log;
        if (xQueueReceive(logQueue, &log, 0) == pdTRUE) {
            lastLogAdvMs = now;
            setAdvertisingPayload(String(log.payload));
        } else if (now - lastLogAdvMs >= LOG_HOLD_MS) {
            setAdvertisingPayload(signMessage("ST:" + stateBits()));
        }
    }

    delay(5);
}
