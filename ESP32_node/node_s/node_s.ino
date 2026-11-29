/*
 * ============================================================================
 *  NODE S - NÚT TRUNG TÂM (GATEWAY BLE <-> WI-FI <-> SUPABASE)   (bản v4, dựa trên v2)
 *  Board   : ESP32-S3-WROOM-1 (N16R8)
 *  Thư viện: NimBLE-Arduino 2.x, ArduinoJson 7.x, LittleFS (có sẵn trong core)
 *  Thư mục : node_s.ino + wifiConfig.h + logSync.h (để chung một thư mục)
 *  Arduino IDE: Flash Size 16MB, Partition "8M with spiffs (3MB APP/1.5MB SPIFFS)",
 *               PSRAM "OPI PSRAM"
 * ----------------------------------------------------------------------------
 *  Chức năng:
 *   1. BLE Server cho điện thoại: nhận lệnh, NOTIFY "OK:<lệnh>", "STATE:<4 bit>",
 *      "ERR:<lệnh>", "ALERT:MOTION:<id>", "SYNC:<số log chờ gửi>".
 *   2. BLE Client: GIỮ KẾT NỐI THƯỜNG TRỰC tới Node A, ghi lệnh có ký HMAC
 *      (ghi không phản hồi) -> lệnh tới Node A trong vài chục ms.
 *   3. Quét BLE: bắt gói "LOG:" của Node A (lệnh từ điện thoại nối trực tiếp)
 *      và "MOTION:" của Node B (có chuyển động).
 *   4. Điều khiển qua Wi-Fi: đọc bảng device_states trên Supabase mỗi 0,7 s
 *      bằng 1 kết nối HTTPS dùng lại; đèn đổi ở chỗ khác thì ghi ngược lên bảng.
 *   5. Nhật ký system_logs (logSync.h): có thời điểm thật (NTP), mất Wi-Fi thì
 *      lưu tạm vào flash, có mạng lại tự đẩy bù.
 *
 *  Tối ưu so với v2:
 *   - v2 mỗi lệnh: dừng quét -> kết nối -> dò dịch vụ -> ghi -> ngắt  (1–3 s/lệnh)
 *     v4: kết nối 1 lần, giữ luôn, ghi thẳng                          (~20–50 ms/lệnh)
 *   - v2 hỏi Supabase 2,5 s/lần, mỗi lần bắt tay TLS mới (1–2 s), dùng chung
 *     luồng với ghi log nên bị chặn. v4: 0,7 s/lần, giữ kết nối, tách 2 luồng.
 *   - v2 log không có giờ xảy ra (Supabase tự lấy giờ nhận, theo UTC).
 *     v4 gửi kèm event_time lấy từ NTP.
 * ============================================================================
 */
#include <Arduino.h>
#include <WiFi.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <NimBLEDevice.h>
#include <ArduinoJson.h>
#include <Ticker.h>
#include <time.h>
#include "mbedtls/md.h"
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"
#include "wifiConfig.h"      // Cấu hình Wi-Fi qua trang web (giữ nguyên bản v2)
#include "logSync.h"         // Đẩy nhật ký lên Supabase, có bộ đệm khi mất mạng

// ============================== CẤU HÌNH ====================================
const char* SUPABASE_URL = "https://your-project-ref.supabase.co";
const char* SUPABASE_KEY = "YOUR_SUPABASE_ANON_KEY";
const char* SECRET_KEY   = "DOI_KHOA_BI_MAT_NAY";      // Khoá HMAC dùng chung 3 node

#define SERVICE_UUID_A      "4fafc201-1fb5-459e-8fcc-c5c9c331914b"   // Dịch vụ của Node A
#define CHAR_CONTROL_UUID_A "beb5483e-36e1-4688-b7f5-ea07361b26a8"
#define SERVICE_UUID_S      "12345678-1234-5678-1234-56789abcdef0"   // Dịch vụ Node S cho điện thoại
#define CHAR_GATEWAY_UUID_S "12345678-1234-5678-1234-56789abcdef1"

#define PIN_SIGNAL_LED   3          // Đèn báo nhận tín hiệu BLE (giữ như v2)
#define LED_COUNT        4
#define CLOUD_POLL_MS    700        // Chu kỳ đọc lệnh từ Supabase
#define HEARTBEAT_MS     30000      // Chu kỳ báo "Node S còn sống" (cột last_seen)
#define NODE_A_RETRY_MS  3000       // Thử kết nối lại Node A sau mỗi 3 s nếu mất

// Nguồn của một lệnh điều khiển đèn
enum CmdSource : uint8_t { SRC_PHONE_BLE = 0, SRC_CLOUD = 1 };

struct CmdItem {                    // Lệnh chờ gửi sang Node A
    char cmd[24];
    CmdSource source;
};

// ============================== BIẾN TOÀN CỤC ===============================
NimBLECharacteristic* pPhoneChar = nullptr;           // Characteristic giao tiếp với điện thoại
NimBLEClient* pClientA = nullptr;                     // Client nối tới Node A
NimBLERemoteCharacteristic* pNodeAChar = nullptr;     // Characteristic điều khiển của Node A (đã nối)
NimBLEAddress nodeAAddress;
volatile bool hasNodeAAddress = false;                // Đã quét thấy Node A chưa

QueueHandle_t cmdQueue;                               // Lệnh -> Node A
Ticker signalTicker;
LogSync logSync;

// Trạng thái đèn: 1 = bật, 0 = tắt, -1 = chưa biết
volatile int8_t ledState[LED_COUNT] = {-1, -1, -1, -1};
volatile bool cloudPushPending = false;               // Cần ghi trạng thái đèn lên bảng device_states
volatile bool phoneStateDirty = false;                // Cần báo STATE mới cho điện thoại

volatile uint32_t pendingMotionId = 0;                // Chuyển động mới chờ xử lý trong loop()
uint32_t lastMotionId = 0;
uint32_t lastNodeALogId = 0;

// ============================== TIỆN ÍCH ====================================
// HMAC-SHA256 rút gọn 8 ký tự hex (giống Node A, Node B)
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

// Kiểm tra gói "<nội dung>|<8 hex>" có chữ ký đúng không; đúng thì trả nội dung qua msgOut
bool verifySigned(const String& packet, String& msgOut) {
    int sep = packet.indexOf('|');
    if (sep < 0 || (int)packet.length() < sep + 9) return false;
    msgOut = packet.substring(0, sep);
    return packet.substring(sep + 1, sep + 9).equalsIgnoreCase(computeShortHMAC(msgOut, SECRET_KEY));
}

// Nháy đèn báo tín hiệu 0,3 s
void flashSignalLed() {
    digitalWrite(PIN_SIGNAL_LED, HIGH);
    signalTicker.once_ms(300, [] { digitalWrite(PIN_SIGNAL_LED, LOW); });
}

// Chuỗi trạng thái 4 đèn cho điện thoại: '1' bật, '0' tắt, '?' chưa biết
String ledStateString() {
    String s;
    for (int i = 0; i < LED_COUNT; i++) s += ledState[i] < 0 ? '?' : (ledState[i] ? '1' : '0');
    return s;
}

// Gửi 1 dòng NOTIFY cho điện thoại (nếu đang nối)
void notifyPhone(const String& text) {
    if (!pPhoneChar) return;
    pPhoneChar->setValue((const uint8_t*)text.c_str(), text.length());
    pPhoneChar->notify();
}

// Tách lệnh "LEDn_ON/OFF": trả về chỉ số đèn 0..3 và bật/tắt
bool parseLedCommand(const String& cmd, int& index, bool& on) {
    if (cmd.length() < 7 || !cmd.startsWith("LED") || cmd[3] < '1' || cmd[3] > '4') return false;
    if (cmd.endsWith("_ON")) on = true;
    else if (cmd.endsWith("_OFF")) on = false;
    else return false;
    index = cmd[3] - '1';
    return true;
}

bool isValidLedCommand(const String& cmd) {
    int i; bool on;
    return cmd == "ALL_ON" || cmd == "ALL_OFF" || parseLedCommand(cmd, i, on);
}

// Cập nhật bộ nhớ trạng thái theo một lệnh; trả về true nếu có đèn đổi trạng thái
bool applyCommandToState(const String& cmd) {
    bool changed = false;
    auto set = [&](int i, bool on) {
        int8_t v = on ? 1 : 0;
        if (ledState[i] != v) { ledState[i] = v; changed = true; }
    };
    if (cmd == "ALL_ON" || cmd == "ALL_OFF") {
        for (int i = 0; i < LED_COUNT; i++) set(i, cmd == "ALL_ON");
    } else {
        int i; bool on;
        if (parseLedCommand(cmd, i, on)) set(i, on);
    }
    return changed;
}

// Đưa lệnh vào hàng đợi gửi Node A
void enqueueCommand(const String& cmd, CmdSource source) {
    CmdItem item;
    strncpy(item.cmd, cmd.c_str(), sizeof(item.cmd) - 1);
    item.cmd[sizeof(item.cmd) - 1] = '\0';
    item.source = source;
    if (xQueueSend(cmdQueue, &item, 0) != pdTRUE) notifyPhone("ERR:" + cmd);   // Hàng đợi đầy
}

// ============================== NODE A (BLE CLIENT) =========================
// Nhận NOTIFY từ Node A: "STATE:1010" -> cập nhật trạng thái (kể cả khi điện thoại nối thẳng Node A)
void onNodeANotify(NimBLERemoteCharacteristic* chr, uint8_t* data, size_t len, bool isNotify) {
    String text = String((const char*)data, len);
    if (!text.startsWith("STATE:") || text.length() < 6 + LED_COUNT) return;
    bool changed = false;
    for (int i = 0; i < LED_COUNT; i++) {
        int8_t v = text[6 + i] == '1' ? 1 : 0;
        if (ledState[i] != v) { ledState[i] = v; changed = true; }
    }
    if (changed) { cloudPushPending = true; phoneStateDirty = true; }
}

class NodeAClientCallbacks : public NimBLEClientCallbacks {
    void onDisconnect(NimBLEClient* client, int reason) override {
        Serial.printf("[NODE S] Mất kết nối Node A (mã %d), sẽ nối lại.\n", reason);
        pNodeAChar = nullptr;
    }
};
static NodeAClientCallbacks nodeAClientCallbacks;

// Kết nối tới Node A (chặn tối đa ~3 s). Thành công thì đăng ký NOTIFY và hỏi trạng thái.
bool connectNodeA() {
    if (!hasNodeAAddress) return false;
    NimBLEScan* scan = NimBLEDevice::getScan();
    scan->stop();                                          // Dừng quét để kết nối nhanh, ổn định

    bool ok = false;
    pClientA->setConnectTimeout(3000);
    if (pClientA->connect(nodeAAddress)) {
        NimBLERemoteService* svc = pClientA->getService(SERVICE_UUID_A);
        NimBLERemoteCharacteristic* chr = svc ? svc->getCharacteristic(CHAR_CONTROL_UUID_A) : nullptr;
        if (chr) {
            if (chr->canNotify()) chr->subscribe(true, onNodeANotify);
            pNodeAChar = chr;
            String status = "STATUS";
            String signedPacket = status + "|" + computeShortHMAC(status, SECRET_KEY);
            chr->writeValue((const uint8_t*)signedPacket.c_str(), signedPacket.length(), false);
            ok = true;
            Serial.println("[NODE S] Đã kết nối thường trực tới Node A.");
        } else {
            pClientA->disconnect();
        }
    } else {
        Serial.println("[NODE S] Kết nối Node A thất bại.");
    }
    scan->start(0, false, false);                          // Quét lại (Node B, gói LOG)
    return ok;
}

bool nodeALinked() { return pNodeAChar != nullptr && pClientA->isConnected(); }

// Gửi 1 lệnh có ký sang Node A qua kết nối thường trực (ghi không phản hồi -> rất nhanh)
bool writeToNodeA(const String& cmd) {
    if (!nodeALinked()) return false;
    String packet = cmd + "|" + computeShortHMAC(cmd, SECRET_KEY);
    return pNodeAChar->writeValue((const uint8_t*)packet.c_str(), packet.length(), false);
}

// Task giữ kết nối Node A và gửi lệnh trong hàng đợi (chạy riêng để loop() không bị chặn)
void nodeALinkTask(void*) {
    uint32_t lastAttempt = 0;
    for (;;) {
        // 1. Chưa nối thì thử nối lại (cách nhau 3 s)
        if (!nodeALinked() && hasNodeAAddress && millis() - lastAttempt >= NODE_A_RETRY_MS) {
            lastAttempt = millis();
            connectNodeA();
        }

        // 2. Gửi lệnh
        CmdItem item;
        if (xQueueReceive(cmdQueue, &item, pdMS_TO_TICKS(50)) != pdTRUE) continue;
        String cmd = String(item.cmd);

        bool ok = writeToNodeA(cmd);
        if (!ok && hasNodeAAddress) {                      // Mất kết nối: nối lại ngay rồi gửi lại 1 lần
            lastAttempt = millis();
            if (connectNodeA()) ok = writeToNodeA(cmd);
        }

        if (ok) {
            bool changed = applyCommandToState(cmd);
            notifyPhone("OK:" + cmd);
            notifyPhone("STATE:" + ledStateString());
            // Lệnh từ điện thoại (BLE) làm đèn đổi -> ghi lên bảng để app/Supabase thấy đúng
            if (changed && item.source != SRC_CLOUD) cloudPushPending = true;
            logSync.add("NODE_A", cmd, item.source == SRC_CLOUD
                        ? "Lệnh từ Supabase (Wi-Fi) qua Node S"
                        : "Lệnh từ điện thoại qua Node S (BLE)");
            flashSignalLed();
        } else {
            Serial.println("[NODE S] Không gửi được lệnh tới Node A: " + cmd);
            notifyPhone("ERR:" + cmd);
            if (item.source == SRC_CLOUD) cloudPushPending = true;   // Trả bảng về trạng thái thật
        }
    }
}

// ============================== SUPABASE: ĐIỀU KHIỂN QUA WI-FI ===============
// Thêm header xác thực Supabase cho 1 request
// returnRows = true: yêu cầu trả về các dòng bị sửa (để biết lệnh PATCH có thật sự ghi được không)
void addSupabaseHeaders(HTTPClient& http, bool returnRows = false) {
    http.addHeader("apikey", SUPABASE_KEY);
    http.addHeader("Authorization", String("Bearer ") + SUPABASE_KEY);
    http.addHeader("Content-Type", "application/json");
    http.addHeader("Prefer", returnRows ? "return=representation" : "return=minimal");
}

// Giờ UTC hiện tại dạng ISO 8601 (rỗng nếu chưa có NTP)
String isoNowUtc() {
    time_t now = time(nullptr);
    if (now < 1700000000) return "";
    struct tm t; char buf[25];
    gmtime_r(&now, &t);
    strftime(buf, sizeof(buf), "%Y-%m-%dT%H:%M:%SZ", &t);
    return String(buf);
}

/*
 * Task điều khiển qua Wi-Fi (bảng device_states, dòng id = 1):
 *  - Mỗi 0,7 s GET led1..led4. Cột nào khác giá trị lần trước -> app vừa đổi -> gửi lệnh tới Node A.
 *  - Khi đèn đổi do nguồn khác (BLE) -> PATCH bảng cho khớp trạng thái thật.
 *  - Ngay khi có Wi-Fi và sau đó mỗi 30 s: PATCH last_seen = "now" để app biết Node S trực tuyến.
 *    Giá trị "now" do PostgreSQL tự đổi thành giờ hiện tại của máy chủ -> không phụ thuộc NTP.
 *  Dùng 1 kết nối HTTPS giữ mở (setReuse) nên mỗi request chỉ ~100–300 ms.
 */
void cloudControlTask(void*) {
    WiFiClientSecure client;
    client.setInsecure();
    HTTPClient http;
    http.setReuse(true);

    const String baseUrl = String(SUPABASE_URL) + "/rest/v1/device_states?id=eq.1";
    int8_t cloud[LED_COUNT] = {-1, -1, -1, -1};      // Giá trị trên bảng ở lần đọc trước
    bool haveBaseline = false;
    bool heartbeatSupported = true;
    uint32_t lastHeartbeat = 0;

    for (;;) {
        if (WiFi.status() != WL_CONNECTED) {
            haveBaseline = false;                       // Có mạng lại thì đọc mốc mới
            vTaskDelay(pdMS_TO_TICKS(500));
            continue;
        }

        // 1. Ghi trạng thái thật của đèn lên bảng (khi đèn đổi do BLE, hoặc lúc khởi động)
        if (cloudPushPending && haveBaseline) {
            JsonDocument doc;
            bool any = false;
            for (int i = 0; i < LED_COUNT; i++) {
                if (ledState[i] >= 0) { doc["led" + String(i + 1)] = ledState[i] == 1; any = true; }
            }
            if (any) {
                String body; serializeJson(doc, body);
                if (http.begin(client, baseUrl)) {
                    addSupabaseHeaders(http);
                    int code = http.PATCH(body);
                    http.end();
                    if (code >= 200 && code < 300) {
                        for (int i = 0; i < LED_COUNT; i++) if (ledState[i] >= 0) cloud[i] = ledState[i];
                        cloudPushPending = false;
                    } else if (code < 0) client.stop();
                }
            } else {
                cloudPushPending = false;
            }
        }

        // 2. Đọc lệnh từ bảng
        if (http.begin(client, baseUrl + "&select=led1,led2,led3,led4")) {
            addSupabaseHeaders(http);
            int code = http.GET();
            if (code == 200) {
                JsonDocument doc;
                if (!deserializeJson(doc, http.getString()) && doc.size() > 0) {
                    for (int i = 0; i < LED_COUNT; i++) {
                        JsonVariant v = doc[0]["led" + String(i + 1)];
                        if (v.isNull()) continue;
                        int8_t remote = v.as<bool>() ? 1 : 0;
                        if (!haveBaseline) { cloud[i] = remote; continue; }   // Lần đầu: chỉ lấy mốc
                        if (remote != cloud[i]) {
                            cloud[i] = remote;
                            if (ledState[i] != remote) {
                                String cmd = "LED" + String(i + 1) + (remote ? "_ON" : "_OFF");
                                Serial.println("[CLOUD] Lệnh từ Supabase: " + cmd);
                                enqueueCommand(cmd, SRC_CLOUD);
                            }
                        }
                    }
                    if (!haveBaseline) {
                        haveBaseline = true;
                        cloudPushPending = true;        // Đồng bộ trạng thái thật của Node A lên bảng
                    }
                }
            } else if (code < 0) {
                client.stop();                          // Lỗi kết nối: lần sau mở lại
            }
            http.end();
        }

        // 3. Báo Node S còn sống: gửi ngay lần đầu có mạng, sau đó mỗi 30 s
        if (heartbeatSupported && (lastHeartbeat == 0 || millis() - lastHeartbeat >= HEARTBEAT_MS)) {
            if (http.begin(client, baseUrl)) {
                lastHeartbeat = millis();
                if (lastHeartbeat == 0) lastHeartbeat = 1;
                addSupabaseHeaders(http, true);
                // "now": PostgreSQL tự điền giờ hiện tại của máy chủ (không cần đồng hồ NTP trên ESP32)
                int code = http.PATCH("{\"last_seen\":\"now\"}");
                String body = (code > 0) ? http.getString() : "";
                http.end();
                // Dự phòng: nếu máy chủ không nhận "now" thì gửi giờ NTP dạng ISO
                String iso = isoNowUtc();
                if (code == 400 && iso.length() && http.begin(client, baseUrl)) {
                    addSupabaseHeaders(http, true);
                    code = http.PATCH("{\"last_seen\":\"" + iso + "\"}");
                    body = (code > 0) ? http.getString() : "";
                    http.end();
                }
                if (code == 400) {
                    heartbeatSupported = false;
                    Serial.println("[CLOUD] Bảng device_states chưa có cột last_seen -> chạy file setup_v4.sql.");
                } else if (code >= 200 && code < 300 && body.startsWith("[]")) {
                    // Supabase trả 200 nhưng không sửa dòng nào: thiếu dòng id=1 hoặc thiếu quyền UPDATE (RLS)
                    Serial.println("[CLOUD] Ghi last_seen KHÔNG có tác dụng: thiếu dòng id=1 hoặc quyền UPDATE -> chạy setup_v4.sql.");
                } else if (code >= 200 && code < 300) {
                    Serial.println("[CLOUD] Heartbeat OK (last_seen).");
                } else if (code < 0) {
                    client.stop();
                }
            }
        }

        vTaskDelay(pdMS_TO_TICKS(CLOUD_POLL_MS));
    }
}

// ============================== QUÉT BLE ====================================
// Gói LOG của Node A (lệnh từ điện thoại nối thẳng Node A) -> ghi nhật ký
void handleNodeALog(const String& msg) {
    int c1 = msg.indexOf(':'), c2 = msg.indexOf(':', c1 + 1);
    if (c1 < 0 || c2 < 0) return;
    uint32_t logId = msg.substring(c1 + 1, c2).toInt();
    if (logId == lastNodeALogId) return;               // Gói lặp lại (Node A phát nhiều lần)
    lastNodeALogId = logId;
    String cmd = msg.substring(c2 + 1);
    Serial.printf("[NODE S] LOG Node A #%u: %s\n", logId, cmd.c_str());
    if (applyCommandToState(cmd)) { cloudPushPending = true; phoneStateDirty = true; }
    logSync.add("NODE_A", cmd, "Lệnh từ điện thoại nối trực tiếp Node A");
    flashSignalLed();
}

class ScanCallbacks : public NimBLEScanCallbacks {
    void onResult(const NimBLEAdvertisedDevice* dev) override {
        // Nhận ra Node A: theo tên hoặc UUID dịch vụ -> nhớ địa chỉ để kết nối
        std::string name = dev->getName();
        if (name == "NODE_A" || name == "ESP32S3_NODE_A" || dev->isAdvertisingService(NimBLEUUID(SERVICE_UUID_A))) {
            if (!hasNodeAAddress || !(nodeAAddress == dev->getAddress())) {
                nodeAAddress = dev->getAddress();
                hasNodeAAddress = true;
            }
        }
        if (!dev->haveManufacturerData()) return;

        std::string raw = dev->getManufacturerData();
        String data = String(raw.data(), raw.length());
        String msg;

        int p = data.indexOf("LOG:");
        if (p >= 0 && verifySigned(data.substring(p), msg)) { handleNodeALog(msg); return; }

        p = data.indexOf("MOTION:");
        if (p >= 0 && verifySigned(data.substring(p), msg)) {
            uint32_t id = msg.substring(7).toInt();
            if (id != lastMotionId) { lastMotionId = id; pendingMotionId = id; }
        }
    }
};
static ScanCallbacks scanCallbacks;

// ============================== BLE SERVER (ĐIỆN THOẠI) ======================
class PhoneServerCallbacks : public NimBLEServerCallbacks {
    void onConnect(NimBLEServer* server, NimBLEConnInfo& info) override {
        Serial.println("[NODE S] Điện thoại đã kết nối.");
        server->updateConnParams(info.getConnHandle(), 6, 12, 0, 400);   // 7,5–15 ms: phản hồi nhanh
        NimBLEDevice::startAdvertising();
    }
    void onDisconnect(NimBLEServer* server, NimBLEConnInfo& info, int reason) override {
        Serial.println("[NODE S] Điện thoại ngắt kết nối.");
        NimBLEDevice::startAdvertising();
    }
};

class PhoneCommandCallbacks : public NimBLECharacteristicCallbacks {
    void onWrite(NimBLECharacteristic* chr, NimBLEConnInfo& info) override {
        String cmd = String(chr->getValue().c_str());
        cmd.trim();
        cmd.toUpperCase();
        if (cmd.isEmpty()) return;
        if (cmd == "STATUS") {                          // Trả lời ngay từ bộ nhớ
            notifyPhone("STATE:" + ledStateString());
            notifyPhone("SYNC:" + String(logSync.pending()));
            notifyPhone(String("WIFI:") + (WiFi.status() == WL_CONNECTED ? "1" : "0"));
            return;
        }
        if (!isValidLedCommand(cmd)) { notifyPhone("ERR:" + cmd); return; }
        enqueueCommand(cmd, SRC_PHONE_BLE);
    }
};
static PhoneServerCallbacks phoneServerCallbacks;
static PhoneCommandCallbacks phoneCommandCallbacks;

// ============================== SETUP / LOOP ================================
void setup() {
    Serial.begin(115200);
    pinMode(PIN_SIGNAL_LED, OUTPUT);
    digitalWrite(PIN_SIGNAL_LED, LOW);

    cmdQueue = xQueueCreate(32, sizeof(CmdItem));

    // 1. Wi-Fi (trang cấu hình của v2) + đồng hồ NTP giờ Việt Nam
    wifiConfig.begin();
    configTzTime("ICT-7", "pool.ntp.org", "time.google.com");

    // 2. Nhật ký Supabase (bộ đệm flash) + task điều khiển qua Wi-Fi
    logSync.begin(SUPABASE_URL, SUPABASE_KEY);
    xTaskCreatePinnedToCore(cloudControlTask, "CloudCtrl", 12288, nullptr, 1, nullptr, 0);

    // 3. BLE
    NimBLEDevice::init("ESP32S3_NODE_S");
    NimBLEDevice::setPower(ESP_PWR_LVL_P9);
    NimBLEDevice::setMTU(128);

    pClientA = NimBLEDevice::createClient();
    pClientA->setClientCallbacks(&nodeAClientCallbacks, false);
    pClientA->setConnectionParams(6, 12, 0, 400);      // Khoảng kết nối 7,5–15 ms tới Node A

    NimBLEServer* server = NimBLEDevice::createServer();
    server->setCallbacks(&phoneServerCallbacks);
    server->advertiseOnDisconnect(true);
    NimBLEService* service = server->createService(SERVICE_UUID_S);
    pPhoneChar = service->createCharacteristic(
        CHAR_GATEWAY_UUID_S,
        NIMBLE_PROPERTY::READ | NIMBLE_PROPERTY::WRITE | NIMBLE_PROPERTY::WRITE_NR | NIMBLE_PROPERTY::NOTIFY);
    pPhoneChar->setCallbacks(&phoneCommandCallbacks);
    service->start();

    NimBLEAdvertising* adv = NimBLEDevice::getAdvertising();
    adv->addServiceUUID(SERVICE_UUID_S);
    adv->enableScanResponse(true);
    adv->setName("ESP32S3_NODE_S");
    adv->start();

    // Quét: cửa sổ 30 ms / chu kỳ 100 ms -> chừa sóng cho Wi-Fi (ESP32 dùng chung ăng-ten)
    NimBLEScan* scan = NimBLEDevice::getScan();
    scan->setScanCallbacks(&scanCallbacks, true);
    scan->setInterval(160);
    scan->setWindow(48);
    scan->setActiveScan(true);                          // Lấy cả gói Scan Response (tên Node A)
    scan->start(0, false, false);

    // 4. Task giữ kết nối + gửi lệnh tới Node A
    xTaskCreatePinnedToCore(nodeALinkTask, "NodeALink", 6144, nullptr, 2, nullptr, 1);

    Serial.println("[NODE S] Khởi động xong (v4).");
}

void loop() {
    wifiConfig.run();                                   // Nút reset Wi-Fi + trang cấu hình (v2)

    // Có chuyển động từ Node B
    uint32_t motionId = pendingMotionId;
    if (motionId) {
        pendingMotionId = 0;
        Serial.printf("[NODE S] Chuyển động từ Node B #%u\n", motionId);
        flashSignalLed();
        notifyPhone("ALERT:MOTION:" + String(motionId));
        logSync.add("NODE_B", "MOTION_DETECTED", "PIR phát hiện chuyển động #" + String(motionId));
    }

    // Trạng thái đèn đổi do Node A báo -> báo điện thoại
    if (phoneStateDirty) {
        phoneStateDirty = false;
        notifyPhone("STATE:" + ledStateString());
    }

    // Wi-Fi của Node S đổi trạng thái -> báo điện thoại (app hiện "Node S qua Internet")
    static int lastWifi = -1;
    int wifiNow = WiFi.status() == WL_CONNECTED ? 1 : 0;
    if (wifiNow != lastWifi) {
        lastWifi = wifiNow;
        notifyPhone("WIFI:" + String(wifiNow));
    }

    // Báo số log còn chờ đẩy lên Supabase (chỉ khi thay đổi, tối đa 5 s/lần)
    static uint32_t lastSyncReport = 0, lastPending = UINT32_MAX;
    if (millis() - lastSyncReport >= 5000) {
        lastSyncReport = millis();
        uint32_t p = logSync.pending();
        if (p != lastPending) { lastPending = p; notifyPhone("SYNC:" + String(p)); }
    }

    delay(10);
}
