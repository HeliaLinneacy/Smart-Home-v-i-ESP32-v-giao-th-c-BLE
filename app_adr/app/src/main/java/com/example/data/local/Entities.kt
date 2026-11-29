package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Sự kiện nhận trực tiếp qua BLE và lưu trên điện thoại (dùng được cả khi không có mạng).
 * type: "MOTION" (cảnh báo chuyển động), "COMMAND" (lệnh đã gửi), "ACK" (thiết bị xác nhận),
 *       "ERROR" (lệnh lỗi / không tới được thiết bị)
 */
@Entity(tableName = "local_events")
data class LocalEvent(
  @PrimaryKey(autoGenerate = true) val id: Long = 0L,
  val timestamp: Long = System.currentTimeMillis(),   // Thời điểm điện thoại nhận được
  val type: String,
  val message: String,
  val refId: Long = 0L,                               // Mã sự kiện (ví dụ mã chuyển động #12)
  val source: String = ""                             // Thiết bị gửi: NODE_A, ESP32S3_NODE_S, Blynk
)

/**
 * Bản sao (cache) của bảng system_logs trên Supabase.
 * Lưu lại trong máy để khi mất mạng vẫn xem được nhật ký lần đồng bộ gần nhất.
 */
@Entity(tableName = "cloud_logs")
data class CloudLog(
  @PrimaryKey val id: Long,          // Trùng với cột id trên Supabase nên không bị ghi trùng
  val createdAt: Long,               // Thời điểm máy chủ nhận bản ghi (epoch ms)
  val eventTime: Long?,              // Thời điểm xảy ra thật do Node S gửi (có thể null)
  val nodeName: String,
  val eventType: String,
  val message: String
) {
  /** Thời gian hiển thị: ưu tiên thời điểm xảy ra thật, không có thì lấy thời điểm ghi. */
  val displayTime: Long get() = eventTime ?: createdAt
}
