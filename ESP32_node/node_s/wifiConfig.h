/*
 * ============================================================================
 *  wifiConfig.h - QUẢN LÝ KẾT NỐI WI-FI CHO NODE S
 * ----------------------------------------------------------------------------
 *  - Đọc SSID/Password đã lưu trong EEPROM (SSID: ô 0..31, Password: ô 32..95).
 *  - Đã có SSID  -> chạy chế độ STA, tự kết nối lại khi mất Wi-Fi.
 *  - Chưa có SSID -> quét sẵn danh sách Wi-Fi, phát AP "ESP32-XXXX" và mở
 *    trang web cấu hình tại http://192.168.4.1
 *  - Giữ nút BOOT (GPIO0) 5 giây -> xóa cấu hình Wi-Fi và khởi động lại.
 *  - LED GPIO2 báo trạng thái:
 *        nháy 50 ms  : đang ở chế độ cấu hình (AP)
 *        nháy 3 s    : đã kết nối Wi-Fi
 *        nháy 300 ms : đang kết nối / mất Wi-Fi
 *        nháy 1 s    : đang giữ nút reset (< 5 s)
 * ============================================================================
 */
#pragma once

#include <EEPROM.h>
#include <ArduinoJson.h>
#include <WiFi.h>
#include <WebServer.h>
#include <Ticker.h>

// ============================== CẤU HÌNH ===================================
static const uint8_t  WIFI_LED_PIN       = 2;
static const uint8_t  WIFI_RESET_BTN_PIN = 0;
static const uint32_t WIFI_RESET_HOLD_MS = 5000;

static const int EEPROM_SIZE      = 100;
static const int EEPROM_ADDR_SSID = 0;    // 32 byte
static const int EEPROM_ADDR_PASS = 32;   // 64 byte

enum class WifiState : uint8_t {
    Portal,      // Đang phát AP cấu hình
    Connected,   // Đã có IP
    Lost         // Đang kết nối hoặc mất kết nối
};

// ============================== BIẾN NỘI BỘ ================================
static WebServer webServer(80);
static Ticker    statusBlinker;

static String    wifiSsid;
static String    wifiPassword;
static String    cachedWifiList = "[]";   // Danh sách Wi-Fi quét trước khi bật AP
static WifiState wifiState      = WifiState::Lost;

static uint32_t  buttonPressStart = 0;
static uint32_t  lastBlinkMs      = 0;
static bool      resetWarned      = false;

// ============================== TRANG WEB CẤU HÌNH =========================
static const char CONFIG_PAGE_HTML[] PROGMEM = R"html(
<!DOCTYPE html>
<html>
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <title>SETTING WIFI INFORMATION</title>
  <style>
    body{display:flex;justify-content:center;align-items:center;font-family:sans-serif;}
    button{width:135px;height:40px;margin-top:10px;border-radius:5px;cursor:pointer;}
    label{font-size:22px;}
    input{margin-bottom:10px;width:275px;height:30px;font-size:17px;}
    select{margin-bottom:10px;width:280px;height:30px;font-size:17px;}
  </style>
</head>
<body>
  <div>
    <h3 style="text-align:center;">SETTING WIFI INFORMATION</h3>
    <p id="info" style="text-align:center;">Scanning wifi network...!</p>
    <label>Wifi name:</label><br>
    <select id="ssid"><option value="">Choose wifi name!</option></select><br>
    <label>Password:</label><br>
    <input id="password" type="text"><br>
    <button onclick="saveWifi()" style="background-color:cyan;margin-right:10px">SAVE</button>
    <button onclick="reStart()" style="background-color:pink;">RESTART</button>
  </div>
  <script>
    function request(url, onDone){
      var x = new XMLHttpRequest();
      x.onreadystatechange = function(){ if(x.readyState==4 && x.status==200) onDone(x.responseText); };
      x.open("GET", url, true); x.send();
    }
    window.onload = function(){
      request("/scanWifi", function(data){
        document.getElementById("info").innerHTML = "WiFi scan completed!";
        var list = JSON.parse(data), select = document.getElementById("ssid");
        select.length = 1;
        for (var i = 0; i < list.length; ++i) select[select.length] = new Option(list[i], list[i]);
      });
    };
    function saveWifi(){
      var ssid = document.getElementById("ssid").value;
      var pass = document.getElementById("password").value;
      if (ssid === "") { alert("Vui lòng chọn tên Wi-Fi!"); return; }
      request("/saveWifi?ssid=" + encodeURIComponent(ssid) + "&pass=" + encodeURIComponent(pass), function(t){ alert(t); });
    }
    function reStart(){ request("/reStart", function(t){ alert(t); }); }
  </script>
</body>
</html>
)html";

// ============================== LED TRẠNG THÁI =============================
static void blinkStatusLed(uint32_t periodMs) {
    if (millis() - lastBlinkMs > periodMs) {
        digitalWrite(WIFI_LED_PIN, !digitalRead(WIFI_LED_PIN));
        lastBlinkMs = millis();
    }
}

// Được Ticker gọi mỗi 50 ms
static void updateStatusLed() {
    if (digitalRead(WIFI_RESET_BTN_PIN) == LOW) {
        blinkStatusLed(millis() - buttonPressStart < WIFI_RESET_HOLD_MS ? 1000 : 50);
        return;
    }
    switch (wifiState) {
        case WifiState::Portal:    blinkStatusLed(50);   break;
        case WifiState::Connected: blinkStatusLed(3000); break;
        case WifiState::Lost:      blinkStatusLed(300);  break;
    }
}

// ============================== WI-FI ======================================
static void onWifiEvent(WiFiEvent_t event) {
    switch (event) {
        case ARDUINO_EVENT_WIFI_STA_GOT_IP:
            Serial.println("[WIFI] Đã kết nối, IP: " + WiFi.localIP().toString());
            wifiState = WifiState::Connected;
            break;
        case ARDUINO_EVENT_WIFI_STA_DISCONNECTED:
            Serial.println("[WIFI] Mất kết nối, đang thử lại...");
            wifiState = WifiState::Lost;
            WiFi.begin(wifiSsid.c_str(), wifiPassword.c_str());
            break;
        default:
            break;
    }
}

// Quét trước danh sách Wi-Fi và lưu vào RAM. Nếu quét sau khi đã bật AP,
// điện thoại đang mở trang cấu hình sẽ bị rớt kết nối.
static void preScanWifiNetworks() {
    Serial.println("[WIFI] Quét danh sách Wi-Fi trước khi bật AP...");
    WiFi.mode(WIFI_STA);
    WiFi.disconnect();
    delay(100);

    int count = WiFi.scanNetworks(false, false);
    JsonDocument doc;
    for (int i = 0; i < count; ++i) {
        String name = WiFi.SSID(i);
        if (name.length() > 0) doc.add(name);
    }
    cachedWifiList = "";
    serializeJson(doc, cachedWifiList);
    WiFi.scanDelete();
    Serial.println("[WIFI] Danh sách: " + cachedWifiList);
}

static void startStationMode() {
    Serial.println("[WIFI] Đang kết nối tới: " + wifiSsid);
    wifiState = WifiState::Lost;
    WiFi.mode(WIFI_STA);
    WiFi.onEvent(onWifiEvent);
    WiFi.begin(wifiSsid.c_str(), wifiPassword.c_str());
}

static void startConfigPortal() {
    preScanWifiNetworks();

    WiFi.mode(WIFI_AP);
    uint8_t mac[6];
    WiFi.softAPmacAddress(mac);
    String apName = "ESP32-" + String(mac[4], HEX) + String(mac[5], HEX);
    apName.toUpperCase();
    WiFi.softAP(apName.c_str());

    Serial.println("[WIFI] Đã phát AP: " + apName);
    Serial.println("[WIFI] Trang cấu hình: http://" + WiFi.softAPIP().toString());
    wifiState = WifiState::Portal;
}

// ============================== WEB SERVER =================================
static void setupWebServer() {
    webServer.on("/", [] {
        webServer.send(200, "text/html", CONFIG_PAGE_HTML);
    });
    webServer.on("/scanWifi", [] {
        webServer.send(200, "application/json", cachedWifiList);
    });
    webServer.on("/saveWifi", [] {
        String ssid = webServer.arg("ssid");
        String pass = webServer.arg("pass");
        EEPROM.writeString(EEPROM_ADDR_SSID, ssid);
        EEPROM.writeString(EEPROM_ADDR_PASS, pass);
        EEPROM.commit();
        Serial.println("[WIFI] Đã lưu SSID: " + ssid);
        webServer.send(200, "text/plain", "Wifi has been saved!");
    });
    webServer.on("/reStart", [] {
        webServer.send(200, "text/plain", "Esp32 is restarting!");
        delay(2000);
        ESP.restart();
    });
    webServer.begin();
}

// ============================== NÚT RESET ==================================
static void eraseWifiAndRestart() {
    for (int i = 0; i < EEPROM_SIZE; i++) EEPROM.write(i, 0);
    EEPROM.commit();
    Serial.println("[WIFI] Đã xóa cấu hình Wi-Fi, khởi động lại...");
    delay(2000);
    ESP.restart();
}

// Không chặn vòng lặp: chỉ ghi nhận thời điểm bắt đầu nhấn.
static void checkResetButton() {
    if (digitalRead(WIFI_RESET_BTN_PIN) == HIGH) {
        buttonPressStart = millis();
        resetWarned = false;
        return;
    }
    if (!resetWarned) {
        Serial.println("[WIFI] Giữ nút 5 giây để xóa cấu hình Wi-Fi...");
        resetWarned = true;
    }
    if (millis() - buttonPressStart >= WIFI_RESET_HOLD_MS) {
        eraseWifiAndRestart();
    }
}

// ============================== LỚP GIAO TIẾP ==============================
class WifiConfig {
public:
    void begin() {
        pinMode(WIFI_LED_PIN, OUTPUT);
        pinMode(WIFI_RESET_BTN_PIN, INPUT_PULLUP);
        statusBlinker.attach_ms(50, updateStatusLed);

        loadCredentials();
        if (wifiSsid.length() > 0) {
            startStationMode();
        } else {
            startConfigPortal();
            setupWebServer();
        }
    }

    void run() {
        checkResetButton();
        if (isPortalMode()) webServer.handleClient();
    }

    bool isPortalMode() const { return wifiState == WifiState::Portal; }
    bool isConnected()  const { return WiFi.status() == WL_CONNECTED; }

private:
    void loadCredentials() {
        EEPROM.begin(EEPROM_SIZE);
        char ssid[32], pass[64];
        EEPROM.readString(EEPROM_ADDR_SSID, ssid, sizeof(ssid));
        EEPROM.readString(EEPROM_ADDR_PASS, pass, sizeof(pass));

        if ((uint8_t)ssid[0] == 0xFF) {   // EEPROM chưa từng được ghi
            wifiSsid = "";
            wifiPassword = "";
        } else {
            wifiSsid = String(ssid);
            wifiPassword = String(pass);
        }
    }
};

static WifiConfig wifiConfig;
