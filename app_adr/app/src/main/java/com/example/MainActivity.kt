package com.example

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.screens.AlertsScreen
import com.example.ui.screens.ConnectSheet
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.LogsScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.theme.MyApplicationTheme
import com.example.viewmodel.MainViewModel

/** Các tab ở thanh điều hướng dưới cùng */
private enum class AppTab(val label: String, val icon: ImageVector) {
  HOME("Trang chủ", Icons.Filled.Home),
  ALERTS("Cảnh báo", Icons.Filled.NotificationsActive),
  LOGS("Nhật ký", Icons.Filled.ListAlt),
  SETTINGS("Cài đặt", Icons.Filled.Settings)
}

/**
 * Activity duy nhất của app: dựng giao diện Compose.
 * Kế thừa FragmentActivity (thay vì ComponentActivity) vì BiometricPrompt cần FragmentActivity.
 */
class MainActivity : FragmentActivity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    setContent { MyApplicationTheme { AppRoot() } }
  }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(vm: MainViewModel = viewModel()) {
  var tab by rememberSaveable { mutableIntStateOf(0) }
  var showConnect by remember { mutableStateOf(false) }
  val snackbar = remember { SnackbarHostState() }
  val alerts by vm.motionAlerts.collectAsStateWithLifecycle()
  val todayAlerts = vm.countToday(alerts)

  // Thông báo ngắn từ ViewModel (lệnh lỗi, mất kết nối, đồng bộ xong, ...)
  LaunchedEffect(Unit) { vm.messages.collect { snackbar.showSnackbar(it) } }

  // Android 13+: xin quyền hiển thị thông báo để báo chuyển động
  val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
  LaunchedEffect(Unit) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
      notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
  }

  Scaffold(
    snackbarHost = { SnackbarHost(snackbar) },
    bottomBar = {
      NavigationBar {
        AppTab.entries.forEachIndexed { i, t ->
          NavigationBarItem(
            selected = tab == i,
            onClick = { tab = i },
            icon = {
              // Tab Cảnh báo có huy hiệu số lần chuyển động hôm nay
              if (t == AppTab.ALERTS && todayAlerts > 0) {
                BadgedBox(badge = { Badge { Text(if (todayAlerts > 99) "99+" else todayAlerts.toString()) } }) {
                  Icon(t.icon, contentDescription = t.label)
                }
              } else {
                Icon(t.icon, contentDescription = t.label)
              }
            },
            label = { Text(t.label) }
          )
        }
      }
    },
    containerColor = MaterialTheme.colorScheme.background
  ) { padding ->
    Box(Modifier.fillMaxSize().padding(padding)) {
      Crossfade(targetState = tab, label = "tab") { current ->
        when (AppTab.entries[current]) {
          AppTab.HOME -> HomeScreen(vm, onOpenConnect = { showConnect = true })
          AppTab.ALERTS -> AlertsScreen(vm)
          AppTab.LOGS -> LogsScreen(vm)
          AppTab.SETTINGS -> SettingsScreen(vm)
        }
      }
    }
  }

  // Bảng chọn thiết bị BLE
  if (showConnect) ConnectSheet(vm, onDismiss = { showConnect = false })
}
