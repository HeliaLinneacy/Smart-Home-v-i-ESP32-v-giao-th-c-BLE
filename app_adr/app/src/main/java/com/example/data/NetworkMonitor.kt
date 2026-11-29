package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Theo dõi điện thoại có Internet hay không.
 * Khi có mạng trở lại, ViewModel dựa vào đây để tự đồng bộ nhật ký.
 */
class NetworkMonitor(context: Context) {
  private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
  private val _isOnline = MutableStateFlow(checkNow())
  val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

  private val callback = object : ConnectivityManager.NetworkCallback() {
    override fun onAvailable(network: Network) { _isOnline.value = true }
    override fun onLost(network: Network) { _isOnline.value = checkNow() }
  }

  init {
    try { cm.registerDefaultNetworkCallback(callback) } catch (_: Exception) {}
  }

  /** Kiểm tra ngay mạng hiện tại có khả năng ra Internet không. */
  private fun checkNow(): Boolean {
    val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
  }

  fun release() {
    try { cm.unregisterNetworkCallback(callback) } catch (_: Exception) {}
  }
}
