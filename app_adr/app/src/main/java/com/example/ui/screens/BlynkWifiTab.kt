package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lan
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.theme.TerminalAmber
import com.example.ui.theme.TerminalCyan
import com.example.ui.theme.TerminalDarkCard
import com.example.ui.theme.TerminalMint
import com.example.ui.theme.TerminalRed
import com.example.viewmodel.MainViewModel
import com.example.wifi.BlynkConfig
import com.example.wifi.ConnectionMode
import com.example.wifi.LocalWifiConfig

@Composable
fun BlynkWifiTab(
  viewModel: MainViewModel,
  modifier: Modifier = Modifier
) {
  val context = LocalContext.current
  val connectionMode by viewModel.connectionMode.collectAsStateWithLifecycle()
  val blynkConfig by viewModel.blynkConfig.collectAsStateWithLifecycle()
  val localWifiConfig by viewModel.localWifiConfig.collectAsStateWithLifecycle()
  val blynkStatus by viewModel.blynkDeviceStatus.collectAsStateWithLifecycle()
  val cachedPins by viewModel.blynkCachedPins.collectAsStateWithLifecycle()
  val isPolling by viewModel.isBlynkPolling.collectAsStateWithLifecycle()

  var tokenInput by remember(blynkConfig.authToken) { mutableStateOf(blynkConfig.authToken) }
  var serverInput by remember(blynkConfig.serverHost) { mutableStateOf(blynkConfig.serverHost) }
  var showToken by remember { mutableStateOf(false) }
  var isCheckingConnection by remember { mutableStateOf(false) }
  var showPinSettings by remember { mutableStateOf(false) }
  var showCodeSample by remember { mutableStateOf(false) }

  // Virtual Pin local inputs
  var pinRelay1 by remember(blynkConfig.relay1Pin) { mutableStateOf(blynkConfig.relay1Pin) }
  var pinRelay2 by remember(blynkConfig.relay2Pin) { mutableStateOf(blynkConfig.relay2Pin) }
  var pinLed by remember(blynkConfig.ledPin) { mutableStateOf(blynkConfig.ledPin) }
  var pinBuzzer by remember(blynkConfig.buzzerPin) { mutableStateOf(blynkConfig.buzzerPin) }
  var pinPwm by remember(blynkConfig.pwmPin) { mutableStateOf(blynkConfig.pwmPin) }
  var pinTemp by remember(blynkConfig.tempPin) { mutableStateOf(blynkConfig.tempPin) }
  var pinHum by remember(blynkConfig.humidityPin) { mutableStateOf(blynkConfig.humidityPin) }
  var pinVolt by remember(blynkConfig.voltagePin) { mutableStateOf(blynkConfig.voltagePin) }

  // Quick Pin Test inputs
  var testPinInput by remember { mutableStateOf("V0") }
  var testValueInput by remember { mutableStateOf("1") }

  // Local WiFi inputs
  var localIpInput by remember(localWifiConfig.ipAddress) { mutableStateOf(localWifiConfig.ipAddress) }
  var localPortInput by remember(localWifiConfig.port) { mutableStateOf(localWifiConfig.port.toString()) }
  var localPingResult by remember { mutableStateOf<String?>(null) }

  fun copyToClipboard(label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "Đã sao chép $label vào bộ nhớ tạm", Toast.LENGTH_SHORT).show()
  }

  fun pasteFromClipboard(): String {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val clip = clipboard.primaryClip
    return if (clip != null && clip.itemCount > 0) {
      clip.getItemAt(0).text?.toString()?.trim() ?: ""
    } else ""
  }

  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(12.dp)
  ) {
    // 1. Connection Mode Selector
    Card(
      colors = CardDefaults.cardColors(containerColor = TerminalDarkCard),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Column(modifier = Modifier.padding(12.dp)) {
        Text(
          text = "CHẾ ĐỘ GIAO TIẾP VỚI ESP32",
          fontSize = 11.sp,
          fontWeight = FontWeight.Bold,
          color = TerminalCyan
        )
        Spacer(modifier = Modifier.height(8.dp))
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          FilterChip(
            selected = connectionMode == ConnectionMode.BLYNK_CLOUD,
            onClick = { viewModel.setConnectionMode(ConnectionMode.BLYNK_CLOUD) },
            leadingIcon = {
              Icon(
                Icons.Default.Cloud,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (connectionMode == ConnectionMode.BLYNK_CLOUD) TerminalMint else MaterialTheme.colorScheme.onSurfaceVariant
              )
            },
            label = { Text("WiFi Blynk Cloud", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = TerminalMint.copy(alpha = 0.2f),
              selectedLabelColor = TerminalMint
            )
          )

          FilterChip(
            selected = connectionMode == ConnectionMode.LOCAL_WIFI,
            onClick = { viewModel.setConnectionMode(ConnectionMode.LOCAL_WIFI) },
            leadingIcon = {
              Icon(
                Icons.Default.Lan,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = if (connectionMode == ConnectionMode.LOCAL_WIFI) TerminalCyan else MaterialTheme.colorScheme.onSurfaceVariant
              )
            },
            label = { Text("WiFi LAN Cục bộ", fontSize = 12.sp, fontWeight = FontWeight.Bold) },
            colors = FilterChipDefaults.filterChipColors(
              selectedContainerColor = TerminalCyan.copy(alpha = 0.2f),
              selectedLabelColor = TerminalCyan
            )
          )

          FilterChip(
            selected = connectionMode == ConnectionMode.BLUETOOTH,
            onClick = { viewModel.setConnectionMode(ConnectionMode.BLUETOOTH) },
            label = { Text("Bluetooth / BLE", fontSize = 12.sp) }
          )
        }
      }
    }

    // 2. Blynk Cloud Status Banner
    Card(
      colors = CardDefaults.cardColors(
        containerColor = when {
          blynkStatus.isConnected -> TerminalMint.copy(alpha = 0.15f)
          blynkStatus.errorMessage != null -> TerminalRed.copy(alpha = 0.15f)
          else -> TerminalAmber.copy(alpha = 0.12f)
        }
      ),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .padding(12.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
      ) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          modifier = Modifier.weight(1f)
        ) {
          Icon(
            imageVector = when {
              blynkStatus.isConnected -> Icons.Default.CloudDone
              blynkStatus.errorMessage != null -> Icons.Default.CloudOff
              else -> Icons.Default.Cloud
            },
            contentDescription = null,
            tint = when {
              blynkStatus.isConnected -> TerminalMint
              blynkStatus.errorMessage != null -> TerminalRed
              else -> TerminalAmber
            },
            modifier = Modifier.size(28.dp)
          )
          Spacer(modifier = Modifier.width(10.dp))
          Column {
            Text(
              text = when {
                blynkStatus.isConnected -> "ESP32 Đang Online (Blynk Cloud)"
                blynkConfig.authToken.isBlank() -> "Chưa nhập Auth Token Blynk"
                blynkStatus.errorMessage != null -> "ESP32 Chưa kết nối / Offline"
                else -> "Chưa kiểm tra trạng thái"
              },
              fontWeight = FontWeight.Bold,
              fontSize = 13.sp,
              color = when {
                blynkStatus.isConnected -> TerminalMint
                blynkStatus.errorMessage != null -> TerminalRed
                else -> TerminalAmber
              }
            )
            if (blynkStatus.isConnected) {
              Text(
                text = "Ping phản hồi: ${blynkStatus.pingMs}ms • Server: ${blynkConfig.serverHost}",
                fontSize = 11.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
              )
            } else if (blynkStatus.errorMessage != null) {
              Text(
                text = blynkStatus.errorMessage ?: "",
                fontSize = 10.sp,
                color = TerminalRed
              )
            }
          }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          IconButton(
            onClick = {
              viewModel.checkBlynkConnection()
              viewModel.syncBlynkTelemetry()
            },
            modifier = Modifier.testTag("blynk_refresh_status_button")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = "Refresh", tint = TerminalCyan)
          }
        }
      }
    }

    // 3. Blynk Credentials Form
    Card(
      colors = CardDefaults.cardColors(containerColor = TerminalDarkCard),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Text(
            text = "CẤU HÌNH BLYNK IOT",
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            color = TerminalCyan
          )
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tự động đồng bộ:", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.width(6.dp))
            Switch(
              checked = isPolling,
              onCheckedChange = { viewModel.toggleBlynkPolling() },
              colors = SwitchDefaults.colors(
                checkedThumbColor = TerminalMint,
                checkedTrackColor = TerminalMint.copy(alpha = 0.3f)
              ),
              modifier = Modifier.size(36.dp)
            )
          }
        }

        // Auth Token input
        OutlinedTextField(
          value = tokenInput,
          onValueChange = { tokenInput = it },
          label = { Text("Blynk Device Auth Token") },
          placeholder = { Text("Nhập token từ ứng dụng Blynk IoT hoặc Console") },
          singleLine = true,
          visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
          leadingIcon = { Icon(Icons.Default.Key, contentDescription = null, tint = TerminalAmber) },
          trailingIcon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
              IconButton(onClick = { showToken = !showToken }) {
                Icon(
                  if (showToken) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                  contentDescription = "Toggle token visibility"
                )
              }
              IconButton(onClick = { tokenInput = pasteFromClipboard() }) {
                Icon(Icons.Default.ContentPaste, contentDescription = "Dán từ clipboard", tint = TerminalCyan)
              }
            }
          },
          colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = TerminalCyan,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant
          ),
          modifier = Modifier
            .fillMaxWidth()
            .testTag("blynk_auth_token_input")
        )

        // Server selection presets
        Column {
          Text(
            text = "Máy chủ Blynk Cloud:",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
          )
          Spacer(modifier = Modifier.height(4.dp))
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
          ) {
            val servers = listOf(
              "sgp1.blynk.cloud" to "Singapore (Nhanh nhất VN)",
              "blynk.cloud" to "Global (Mặc định)",
              "fra1.blynk.cloud" to "Châu Âu",
              "ny3.blynk.cloud" to "Bắc Mỹ"
            )
            servers.forEach { (host, label) ->
              FilterChip(
                selected = serverInput == host,
                onClick = { serverInput = host },
                label = { Text(label, fontSize = 10.sp) },
                colors = FilterChipDefaults.filterChipColors(
                  selectedContainerColor = TerminalCyan.copy(alpha = 0.2f),
                  selectedLabelColor = TerminalCyan
                )
              )
            }
          }
        }

        // Save & Test Connection Buttons
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = {
              val newCfg = blynkConfig.copy(
                authToken = tokenInput.trim(),
                serverHost = serverInput.trim(),
                relay1Pin = pinRelay1.trim().uppercase(),
                relay2Pin = pinRelay2.trim().uppercase(),
                ledPin = pinLed.trim().uppercase(),
                buzzerPin = pinBuzzer.trim().uppercase(),
                pwmPin = pinPwm.trim().uppercase(),
                tempPin = pinTemp.trim().uppercase(),
                humidityPin = pinHum.trim().uppercase(),
                voltagePin = pinVolt.trim().uppercase()
              )
              viewModel.updateBlynkConfig(newCfg)
              viewModel.setConnectionMode(ConnectionMode.BLYNK_CLOUD)
              Toast.makeText(context, "Đã lưu cấu hình Blynk!", Toast.LENGTH_SHORT).show()
            },
            colors = ButtonDefaults.buttonColors(containerColor = TerminalCyan, contentColor = Color.Black),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier
              .weight(1f)
              .testTag("blynk_save_config_button")
          ) {
            Icon(Icons.Default.Save, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Lưu & Kích hoạt", fontSize = 12.sp, fontWeight = FontWeight.Bold)
          }

          OutlinedButton(
            onClick = {
              // Apply token first then test
              viewModel.updateBlynkConfig(blynkConfig.copy(authToken = tokenInput.trim(), serverHost = serverInput.trim()))
              viewModel.checkBlynkConnection()
            },
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.testTag("blynk_ping_test_button")
          ) {
            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text("Test Ping", fontSize = 12.sp)
          }
        }
      }
    }

    // 4. Virtual Pins Mapping Section (Expandable)
    Card(
      colors = CardDefaults.cardColors(containerColor = TerminalDarkCard),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Column(modifier = Modifier.padding(12.dp)) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { showPinSettings = !showPinSettings },
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Tune, contentDescription = null, tint = TerminalMint, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "GÁN CHÂN ẢO (VIRTUAL PINS BLYNK)",
              fontSize = 12.sp,
              fontWeight = FontWeight.Bold,
              color = TerminalMint
            )
          }
          Icon(
            if (showPinSettings) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = TerminalMint
          )
        }

        AnimatedVisibility(visible = showPinSettings) {
          Column(
            modifier = Modifier.padding(top = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
          ) {
            Text(
              text = "Cấu hình chân Virtual Pin (V0..V255) trong code ESP32 của bạn:",
              fontSize = 11.sp,
              color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = pinRelay1,
                onValueChange = { pinRelay1 = it },
                label = { Text("Relay 1", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = pinRelay2,
                onValueChange = { pinRelay2 = it },
                label = { Text("Relay 2", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = pinLed,
                onValueChange = { pinLed = it },
                label = { Text("Đèn LED", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = pinBuzzer,
                onValueChange = { pinBuzzer = it },
                label = { Text("Còi Buzzer", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = pinPwm,
                onValueChange = { pinPwm = it },
                label = { Text("PWM Tốc độ", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = pinTemp,
                onValueChange = { pinTemp = it },
                label = { Text("Nhiệt độ", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              OutlinedTextField(
                value = pinHum,
                onValueChange = { pinHum = it },
                label = { Text("Độ ẩm", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              OutlinedTextField(
                value = pinVolt,
                onValueChange = { pinVolt = it },
                label = { Text("Điện áp", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
            }

            // Quick Pin Action
            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))
            Text("Kiểm tra gửi / đọc giá trị chân bất kỳ:", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = TerminalCyan)
            Row(
              modifier = Modifier.fillMaxWidth(),
              horizontalArrangement = Arrangement.spacedBy(6.dp),
              verticalAlignment = Alignment.CenterVertically
            ) {
              OutlinedTextField(
                value = testPinInput,
                onValueChange = { testPinInput = it },
                label = { Text("Chân (V0)", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.width(90.dp)
              )
              OutlinedTextField(
                value = testValueInput,
                onValueChange = { testValueInput = it },
                label = { Text("Giá trị", fontSize = 10.sp) },
                singleLine = true,
                modifier = Modifier.weight(1f)
              )
              Button(
                onClick = { viewModel.writeBlynkPin(testPinInput, testValueInput) },
                colors = ButtonDefaults.buttonColors(containerColor = TerminalMint, contentColor = Color.Black),
                shape = RoundedCornerShape(6.dp)
              ) {
                Text("Ghi", fontSize = 11.sp)
              }
              OutlinedButton(
                onClick = { viewModel.readBlynkPin(testPinInput) },
                shape = RoundedCornerShape(6.dp)
              ) {
                Text("Đọc", fontSize = 11.sp)
              }
            }

            // Display cached pin values
            if (cachedPins.isNotEmpty()) {
              Spacer(modifier = Modifier.height(4.dp))
              Text("Giá trị các chân hiện tại:", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
              Row(
                modifier = Modifier
                  .fillMaxWidth()
                  .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
              ) {
                cachedPins.forEach { (pin, value) ->
                  Box(
                    modifier = Modifier
                      .background(TerminalCyan.copy(alpha = 0.15f), RoundedCornerShape(6.dp))
                      .padding(horizontal = 8.dp, vertical = 4.dp)
                  ) {
                    Text("$pin: $value", fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = TerminalCyan)
                  }
                }
              }
            }
          }
        }
      }
    }

    // 5. Sample ESP32 Arduino Code Section (Expandable)
    Card(
      colors = CardDefaults.cardColors(containerColor = TerminalDarkCard),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Column(modifier = Modifier.padding(12.dp)) {
        Row(
          modifier = Modifier
            .fillMaxWidth()
            .clickable { showCodeSample = !showCodeSample },
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Code, contentDescription = null, tint = TerminalAmber, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "CODE MẪU ESP32 NẠP BLYNK",
              fontSize = 12.sp,
              fontWeight = FontWeight.Bold,
              color = TerminalAmber
            )
          }
          Icon(
            if (showCodeSample) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
            contentDescription = null,
            tint = TerminalAmber
          )
        }

        AnimatedVisibility(visible = showCodeSample) {
          Column(modifier = Modifier.padding(top = 10.dp)) {
            val sampleCode = """
// Code mẫu ESP32 điều khiển qua WiFi với Blynk Cloud IoT
#define BLYNK_TEMPLATE_ID "TMPLxxxxxx"
#define BLYNK_TEMPLATE_NAME "ESP32 Controller"
#define BLYNK_AUTH_TOKEN "${tokenInput.ifBlank { "YOUR_BLYNK_AUTH_TOKEN" }}"

#include <WiFi.h>
#include <WiFiClient.h>
#include <BlynkSimpleEsp32.h>

char ssid[] = "YOUR_WIFI_SSID";
char pass[] = "YOUR_WIFI_PASSWORD";

#define RELAY1_PIN 18
#define RELAY2_PIN 19
#define LED_PIN 2

BlynkTimer timer;

// V0: Điều khiển Relay 1
BLYNK_WRITE(V0) {
  int value = param.asInt();
  digitalWrite(RELAY1_PIN, value ? HIGH : LOW);
}

// V1: Điều khiển Relay 2
BLYNK_WRITE(V1) {
  int value = param.asInt();
  digitalWrite(RELAY2_PIN, value ? HIGH : LOW);
}

// V2: Điều khiển Đèn LED
BLYNK_WRITE(V2) {
  int value = param.asInt();
  digitalWrite(LED_PIN, value ? HIGH : LOW);
}

// Gửi dữ liệu cảm biến định kỳ lên Blynk Cloud (V5: Nhiệt độ, V6: Độ ẩm)
void sendSensorData() {
  float temp = 28.5 + random(-10, 10) / 10.0;
  float hum = 65.0 + random(-20, 20) / 10.0;
  Blynk.virtualWrite(V5, temp);
  Blynk.virtualWrite(V6, hum);
  Blynk.virtualWrite(V7, 3.30);
}

void setup() {
  Serial.begin(115200);
  pinMode(RELAY1_PIN, OUTPUT);
  pinMode(RELAY2_PIN, OUTPUT);
  pinMode(LED_PIN, OUTPUT);

  Blynk.begin(BLYNK_AUTH_TOKEN, ssid, pass, "${serverInput.ifBlank { "blynk.cloud" }}", 80);
  timer.setInterval(3000L, sendSensorData);
}

void loop() {
  Blynk.run();
  timer.run();
}
            """.trimIndent()

            Box(
              modifier = Modifier
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
                .padding(8.dp)
            ) {
              Text(
                text = sampleCode,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                color = Color.LightGray
              )
            }

            Spacer(modifier = Modifier.height(8.dp))
            Button(
              onClick = { copyToClipboard("Code ESP32 Blynk", sampleCode) },
              colors = ButtonDefaults.buttonColors(containerColor = TerminalAmber, contentColor = Color.Black),
              shape = RoundedCornerShape(8.dp),
              modifier = Modifier.fillMaxWidth()
            ) {
              Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
              Spacer(modifier = Modifier.width(6.dp))
              Text("Sao chép code Arduino C++", fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
          }
        }
      }
    }

    // 6. Direct Local WiFi (LAN HTTP Web Server) Section
    Card(
      colors = CardDefaults.cardColors(containerColor = TerminalDarkCard),
      shape = RoundedCornerShape(10.dp),
      modifier = Modifier.fillMaxWidth()
    ) {
      Column(
        modifier = Modifier.padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
      ) {
        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.SpaceBetween,
          verticalAlignment = Alignment.CenterVertically
        ) {
          Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Wifi, contentDescription = null, tint = TerminalCyan, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(
              text = "WIFI LAN CỤC BỘ (ESP32 WEB SERVER)",
              fontSize = 12.sp,
              fontWeight = FontWeight.Bold,
              color = TerminalCyan
            )
          }
          if (connectionMode == ConnectionMode.LOCAL_WIFI) {
            Box(
              modifier = Modifier
                .background(TerminalCyan.copy(alpha = 0.2f), RoundedCornerShape(4.dp))
                .padding(horizontal = 6.dp, vertical = 2.dp)
            ) {
              Text("ĐANG DÙNG", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = TerminalCyan)
            }
          }
        }

        Text(
          text = "Điều khiển ESP32 trực tiếp qua mạng WiFi nội bộ không qua Cloud:",
          fontSize = 11.sp,
          color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          OutlinedTextField(
            value = localIpInput,
            onValueChange = { localIpInput = it },
            label = { Text("Địa chỉ IP ESP32") },
            placeholder = { Text("192.168.1.150") },
            singleLine = true,
            modifier = Modifier.weight(2f)
          )
          OutlinedTextField(
            value = localPortInput,
            onValueChange = { localPortInput = it },
            label = { Text("Cổng Port") },
            placeholder = { Text("80") },
            singleLine = true,
            modifier = Modifier.weight(1f)
          )
        }

        Row(
          modifier = Modifier.fillMaxWidth(),
          horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
          Button(
            onClick = {
              val portInt = localPortInput.toIntOrNull() ?: 80
              viewModel.updateLocalWifiConfig(
                localWifiConfig.copy(ipAddress = localIpInput.trim(), port = portInt)
              )
              viewModel.setConnectionMode(ConnectionMode.LOCAL_WIFI)
              Toast.makeText(context, "Đã kích hoạt chế độ WiFi LAN!", Toast.LENGTH_SHORT).show()
            },
            colors = ButtonDefaults.buttonColors(containerColor = TerminalCyan, contentColor = Color.Black),
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.weight(1f)
          ) {
            Text("Kích hoạt WiFi LAN", fontSize = 11.sp, fontWeight = FontWeight.Bold)
          }

          OutlinedButton(
            onClick = {
              viewModel.testLocalPing()
            },
            shape = RoundedCornerShape(8.dp)
          ) {
            Text("Ping IP", fontSize = 11.sp)
          }
        }
      }
    }
  }
}
