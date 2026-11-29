/*
 * ============================================================================
 *  logSync.h - ĐỒNG BỘ NHẬT KÝ LÊN SUPABASE, CÓ BỘ ĐỆM KHI MẤT MẠNG
 * ----------------------------------------------------------------------------
 *  Cách hoạt động:
 *   1. loop() gọi logSync.add(...) -> bản ghi được đưa vào HÀNG ĐỢI RAM
 *      (không chờ mạng, không làm chậm BLE).
 *   2. Task nền lấy bản ghi từ hàng đợi và GHI NGAY VÀO FLASH (file
 *      /pending_logs.txt trên LittleFS). Nhờ vậy dù mất Wi-Fi hay mất điện,
 *      nhật ký vẫn còn.
 *   3. Khi có Wi-Fi, task đọc tối đa 10 bản ghi cũ nhất trong file, gửi
 *      một lần (HTTPS POST dạng mảng JSON) lên bảng system_logs. Gửi thành
 *      công thì xóa các dòng đó khỏi file; thất bại thì giữ lại và thử lại
 *      sau 5 s, 10 s, 20 s... (tối đa 60 s).
 *   4. Mỗi bản ghi mang theo thời điểm xảy ra thật (event_time) lấy từ đồng
 *      hồ NTP, nên khi gửi bù sau vài giờ, thời gian trên CSDL vẫn đúng.
 *   5. Nếu phân vùng flash không có LittleFS, tự chuyển sang đệm trong RAM
 *      (tối đa 200 bản ghi, mất khi tắt nguồn).
 *
 *  YÊU CẦU TRÊN SUPABASE (chạy 1 lần trong SQL Editor):
 *      alter table public.system_logs add column if not exists event_time timestamptz;
 *  Nếu chưa thêm cột, code tự phát hiện (lỗi 400) và gửi không kèm event_time.
 *
 *  Trong Arduino IDE (ESP32-S3 N16R8): Flash Size 16MB,
 *  Partition Scheme "8M with spiffs (3MB APP/1.5MB SPIFFS)".
 *
 *  Tối ưu v4: giữ 1 kết nối HTTPS dùng lại (keep-alive) thay vì bắt tay TLS mỗi lần
 *  (mỗi lần bắt tay mất 1–2 s) -> log lên CSDL gần như ngay lập tức.
 * ============================================================================
 */
#pragma once

#include <Arduino.h>
#include <WiFi.h>
#include <LittleFS.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <ArduinoJson.h>
#include <time.h>
#include <vector>
#include "freertos/FreeRTOS.h"
#include "freertos/queue.h"

// Một bản ghi nhật ký
struct LogRecord {
    char     node[12];       // Nút phát sinh: "NODE_A", "NODE_B"
    char     event[20];      // Loại sự kiện: "LED1_ON", "MOTION_DETECTED"...
    char     message[96];    // Mô tả tiếng Việt
    uint32_t epoch;          // Thời điểm xảy ra (giây Unix), 0 nếu lúc đó chưa có giờ NTP
    uint32_t uptimeMs;       // millis() lúc xảy ra, dùng để tính bù giờ khi có NTP sau
    uint32_t bootId;         // Mã ngẫu nhiên của lần khởi động, để biết uptimeMs còn dùng được không
};

class LogSync {
public:
    // Khởi động: gắn LittleFS, tạo hàng đợi và task nền
    void begin(const char* supabaseUrl, const char* supabaseKey) {
        url_    = String(supabaseUrl) + "/rest/v1/system_logs";
        apiKey_ = supabaseKey;
        bootId_ = esp_random();

        useFlash_ = LittleFS.begin(true);          // true = tự format nếu chưa có hệ thống file
        if (useFlash_) {
            backlogCount_ = countFileLines();
            Serial.printf("[SYNC] Bộ đệm flash sẵn sàng, còn %u bản ghi chưa gửi.\n", (unsigned)backlogCount_);
        } else {
            Serial.println("[SYNC] Không có LittleFS -> dùng bộ đệm RAM (mất khi tắt nguồn).");
        }

        queue_ = xQueueCreate(RAM_QUEUE_LEN, sizeof(LogRecord));
        xTaskCreatePinnedToCore(taskEntry, "LogSyncTask", 12288, this, 1, nullptr, 0);
    }

    // Thêm một bản ghi (gọi từ loop). Không chờ mạng, trả về ngay.
    void add(const char* node, const String& event, const String& message) {
        if (!queue_) return;
        LogRecord r;
        copyClean(r.node, sizeof(r.node), node);
        copyClean(r.event, sizeof(r.event), event.c_str());
        copyClean(r.message, sizeof(r.message), message.c_str());
        r.epoch    = timeIsValid() ? (uint32_t)time(nullptr) : 0;
        r.uptimeMs = millis();
        r.bootId   = bootId_;
        if (xQueueSend(queue_, &r, 0) != pdTRUE) {
            dropped_++;
            Serial.println("[SYNC] Hàng đợi RAM đầy, bỏ bớt 1 bản ghi!");
        }
    }

    // Số bản ghi chưa lên được CSDL (đang chờ trong RAM + trong bộ đệm)
    uint32_t pending() const {
        return backlogCount_ + (queue_ ? uxQueueMessagesWaiting(queue_) : 0);
    }

    bool usingFlash() const { return useFlash_; }

private:
    static const uint8_t  RAM_QUEUE_LEN   = 30;     // Hàng đợi RAM giữa loop() và task
    static const uint32_t MAX_BACKLOG     = 1000;   // Tối đa số bản ghi giữ trong flash
    static const uint32_t MAX_RAM_BACKLOG = 200;    // Tối đa khi phải đệm trong RAM
    static const uint8_t  BATCH_SIZE      = 10;     // Số bản ghi gửi trong 1 lần POST
    static constexpr const char* FILE_PATH = "/pending_logs.txt";
    static constexpr const char* TMP_PATH  = "/pending_logs.tmp";

    String   url_, apiKey_;
    uint32_t bootId_ = 0;
    bool     useFlash_ = false;
    bool     serverHasEventTime_ = true;    // Bảng đã có cột event_time chưa (tự phát hiện)
    QueueHandle_t queue_ = nullptr;
    volatile uint32_t backlogCount_ = 0;    // Số dòng đang nằm trong bộ đệm
    volatile uint32_t dropped_ = 0;         // Số bản ghi phải bỏ do đầy
    std::vector<LogRecord> ram_;            // Bộ đệm RAM dự phòng khi không có LittleFS
    uint32_t retryDelayMs_ = 0;             // Thời gian chờ trước lần thử gửi tiếp theo
    uint32_t lastAttemptMs_ = 0;
    WiFiClientSecure client_;               // Kết nối TLS dùng lại giữa các lần gửi
    HTTPClient https_;

    // ---------------------------------------------------------------- tiện ích
    // Chép chuỗi và thay tab/xuống dòng bằng khoảng trắng (vì file dùng tab làm dấu phân cách)
    static void copyClean(char* dst, size_t size, const char* src) {
        size_t i = 0;
        for (; i < size - 1 && src[i]; i++) {
            char c = src[i];
            dst[i] = (c == '\t' || c == '\n' || c == '\r') ? ' ' : c;
        }
        dst[i] = '\0';
    }

    // Đồng hồ đã đồng bộ NTP chưa (sau năm 2023 mới coi là hợp lệ)
    static bool timeIsValid() { return time(nullptr) > 1700000000; }

    // Tính thời điểm thật của bản ghi; trả về 0 nếu không xác định được
    uint32_t resolveEpoch(const LogRecord& r) const {
        if (r.epoch) return r.epoch;
        // Ghi lúc chưa có NTP nhưng vẫn cùng lần khởi động: lấy giờ hiện tại trừ đi thời gian đã trôi qua
        if (r.bootId == bootId_ && timeIsValid()) {
            return (uint32_t)time(nullptr) - (millis() - r.uptimeMs) / 1000;
        }
        return 0;
    }

    // ---------------------------------------------------------------- bộ đệm flash/RAM
    uint32_t countFileLines() {
        File f = LittleFS.open(FILE_PATH, "r");
        if (!f) return 0;
        uint32_t n = 0;
        while (f.available()) { f.readStringUntil('\n'); n++; }
        f.close();
        return n;
    }

    // Thêm bản ghi vào cuối bộ đệm (đầy thì bỏ bản ghi cũ nhất)
    void backlogAppend(const LogRecord& r) {
        uint32_t limit = useFlash_ ? MAX_BACKLOG : MAX_RAM_BACKLOG;
        if (backlogCount_ >= limit) { backlogDrop(1); dropped_++; }

        if (useFlash_) {
            File f = LittleFS.open(FILE_PATH, "a");
            if (!f) { Serial.println("[SYNC] Lỗi mở file bộ đệm!"); return; }
            // Mỗi dòng: epoch \t uptime \t bootId \t node \t event \t message
            f.printf("%u\t%u\t%u\t%s\t%s\t%s\n", (unsigned)r.epoch, (unsigned)r.uptimeMs,
                     (unsigned)r.bootId, r.node, r.event, r.message);
            f.close();
        } else {
            ram_.push_back(r);
        }
        backlogCount_ = backlogCount_ + 1;
    }

    // Tách một dòng trong file thành LogRecord
    static bool parseLine(const String& line, LogRecord& r) {
        int p[5], start = 0;
        for (int i = 0; i < 5; i++) {
            p[i] = line.indexOf('\t', start);
            if (p[i] < 0) return false;
            start = p[i] + 1;
        }
        r.epoch    = (uint32_t)strtoul(line.substring(0, p[0]).c_str(), nullptr, 10);
        r.uptimeMs = (uint32_t)strtoul(line.substring(p[0] + 1, p[1]).c_str(), nullptr, 10);
        r.bootId   = (uint32_t)strtoul(line.substring(p[1] + 1, p[2]).c_str(), nullptr, 10);
        copyClean(r.node, sizeof(r.node), line.substring(p[2] + 1, p[3]).c_str());
        copyClean(r.event, sizeof(r.event), line.substring(p[3] + 1, p[4]).c_str());
        copyClean(r.message, sizeof(r.message), line.substring(p[4] + 1).c_str());
        return true;
    }

    // Lấy tối đa maxCount bản ghi cũ nhất (không xóa). Trả về số dòng đã đọc
    // (kể cả dòng hỏng) để backlogDrop xóa đúng số dòng.
    uint32_t backlogPeek(std::vector<LogRecord>& out, uint8_t maxCount) {
        out.clear();
        if (!useFlash_) {
            for (size_t i = 0; i < ram_.size() && i < maxCount; i++) out.push_back(ram_[i]);
            return out.size();
        }
        File f = LittleFS.open(FILE_PATH, "r");
        if (!f) return 0;
        uint32_t lines = 0;
        while (f.available() && lines < maxCount) {
            String line = f.readStringUntil('\n');
            lines++;
            LogRecord r;
            if (parseLine(line, r)) out.push_back(r);
        }
        f.close();
        return lines;
    }

    // Xóa n bản ghi cũ nhất khỏi bộ đệm (chép phần còn lại sang file tạm rồi đổi tên)
    void backlogDrop(uint32_t n) {
        if (n == 0) return;
        if (!useFlash_) {
            size_t k = n < ram_.size() ? n : ram_.size();
            ram_.erase(ram_.begin(), ram_.begin() + k);
            backlogCount_ = ram_.size();
            return;
        }
        File src = LittleFS.open(FILE_PATH, "r");
        if (!src) { backlogCount_ = 0; return; }
        File dst = LittleFS.open(TMP_PATH, "w");
        uint32_t idx = 0, kept = 0;
        while (src.available()) {
            String line = src.readStringUntil('\n');
            if (idx++ < n) continue;                // Bỏ qua n dòng đầu
            dst.print(line); dst.print('\n');
            kept++;
        }
        src.close(); dst.close();
        LittleFS.remove(FILE_PATH);
        if (kept > 0) LittleFS.rename(TMP_PATH, FILE_PATH);
        else LittleFS.remove(TMP_PATH);
        backlogCount_ = kept;
    }

    // ---------------------------------------------------------------- gửi lên Supabase
    // Gửi một lô bản ghi dạng mảng JSON. Trả về mã HTTP (âm nếu lỗi kết nối).
    int postBatch(const std::vector<LogRecord>& batch, bool withEventTime) {
        JsonDocument doc;
        JsonArray arr = doc.to<JsonArray>();
        for (const LogRecord& r : batch) {
            JsonObject o = arr.add<JsonObject>();
            o["node_name"]  = r.node;
            o["event_type"] = r.event;
            o["message"]    = r.message;
            uint32_t ep = resolveEpoch(r);
            if (withEventTime && ep) {
                time_t t = ep; struct tm tmv; char iso[25];
                gmtime_r(&t, &tmv);
                strftime(iso, sizeof(iso), "%Y-%m-%dT%H:%M:%SZ", &tmv);   // Giờ UTC dạng ISO 8601
                o["event_time"] = iso;
            }
        }
        String payload;
        serializeJson(doc, payload);

        // Dùng lại kết nối HTTPS cũ (setReuse) -> không phải bắt tay TLS lại
        if (!https_.begin(client_, url_)) return -1;
        https_.setTimeout(8000);
        https_.addHeader("Content-Type", "application/json");
        https_.addHeader("apikey", apiKey_);
        https_.addHeader("Authorization", "Bearer " + apiKey_);
        https_.addHeader("Prefer", "return=minimal");
        int code = https_.POST(payload);
        if (code >= 400) Serial.printf("[SYNC] HTTP %d: %s\n", code, https_.getString().c_str());
        https_.end();                               // Với setReuse(true): giữ kết nối mở cho lần sau
        if (code < 0) client_.stop();               // Lỗi kết nối: đóng hẳn, lần sau mở lại
        return code;
    }

    // Thử gửi một lô từ bộ đệm và cập nhật bộ đệm theo kết quả
    void flushOnce() {
        std::vector<LogRecord> batch;
        uint32_t lines = backlogPeek(batch, BATCH_SIZE);
        if (lines == 0) return;
        if (batch.empty()) { backlogDrop(lines); return; }      // Toàn dòng hỏng thì bỏ

        int code = postBatch(batch, serverHasEventTime_);
        if (code == 400 && serverHasEventTime_) {               // Có thể bảng chưa có cột event_time
            int retry = postBatch(batch, false);
            if (retry >= 200 && retry < 300) {
                serverHasEventTime_ = false;
                Serial.println("[SYNC] Bảng chưa có cột event_time -> gửi không kèm thời gian.");
            }
            code = retry;
        }

        if (code >= 200 && code < 300) {                        // Thành công: xóa khỏi bộ đệm
            backlogDrop(lines);
            retryDelayMs_ = 0;
            Serial.printf("[SYNC] Đã đẩy %u bản ghi lên Supabase, còn %u.\n",
                          (unsigned)batch.size(), (unsigned)backlogCount_);
        } else if (code == 400) {                               // Dữ liệu lỗi, gửi lại cũng vô ích
            Serial.println("[SYNC] Lô dữ liệu bị từ chối (400), bỏ qua lô này.");
            backlogDrop(lines);
        } else {                                                // Mất mạng / lỗi máy chủ: thử lại sau
            retryDelayMs_ = retryDelayMs_ == 0 ? 5000 : (retryDelayMs_ >= 30000 ? 60000 : retryDelayMs_ * 2);
            Serial.printf("[SYNC] Gửi thất bại (%d), thử lại sau %u s.\n", code, (unsigned)(retryDelayMs_ / 1000));
        }
    }

    // Vòng lặp của task nền
    void run() {
        client_.setInsecure();                      // Bỏ kiểm tra chứng chỉ (mô hình thử nghiệm)
        https_.setReuse(true);                      // Giữ kết nối keep-alive
        LogRecord r;
        for (;;) {
            // 1. Chuyển mọi bản ghi mới từ hàng đợi RAM vào bộ đệm flash
            if (xQueueReceive(queue_, &r, pdMS_TO_TICKS(500)) == pdTRUE) {
                backlogAppend(r);
                while (xQueueReceive(queue_, &r, 0) == pdTRUE) backlogAppend(r);
            }
            // 2. Có Wi-Fi và còn bản ghi chờ thì gửi (tôn trọng thời gian chờ khi lỗi)
            if (backlogCount_ > 0 && WiFi.status() == WL_CONNECTED &&
                millis() - lastAttemptMs_ >= retryDelayMs_) {
                lastAttemptMs_ = millis();
                flushOnce();
            }
            // Mất Wi-Fi thì lần có mạng tiếp theo gửi ngay, không chờ backoff cũ
            if (WiFi.status() != WL_CONNECTED) retryDelayMs_ = 0;
        }
    }

    static void taskEntry(void* arg) { static_cast<LogSync*>(arg)->run(); }
};
