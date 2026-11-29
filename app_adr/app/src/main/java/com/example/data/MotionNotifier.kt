package com.example.data

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

/** Hiện thông báo hệ thống (có rung) khi Node S báo có chuyển động. */
class MotionNotifier(private val context: Context) {
  private val channelId = "motion_alerts"

  init {
    // Android 8+ bắt buộc tạo kênh thông báo trước khi hiện thông báo
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
      val channel = NotificationChannel(
        channelId, "Cảnh báo chuyển động", NotificationManager.IMPORTANCE_HIGH
      ).apply { description = "Thông báo khi cảm biến PIR (Node B) phát hiện chuyển động" }
      context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(channel)
    }
  }

  /** Hiện thông báo; không có quyền thông báo (Android 13+) thì bỏ qua. */
  @SuppressLint("MissingPermission")
  fun show(motionId: Long, timeText: String) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
      ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
      PackageManager.PERMISSION_GRANTED
    ) return

    val notification = NotificationCompat.Builder(context, channelId)
      .setSmallIcon(android.R.drawable.ic_dialog_alert)
      .setContentTitle("Phát hiện chuyển động")
      .setContentText("Cảm biến PIR báo chuyển động #$motionId lúc $timeText")
      .setPriority(NotificationCompat.PRIORITY_HIGH)
      .setAutoCancel(true)
      .build()
    try {
      NotificationManagerCompat.from(context).notify(motionId.toInt(), notification)
    } catch (_: SecurityException) {
    }
  }
}
