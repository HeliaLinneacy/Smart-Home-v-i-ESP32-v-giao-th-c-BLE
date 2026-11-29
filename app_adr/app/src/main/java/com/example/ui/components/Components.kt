package com.example.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Khung thẻ dùng chung: tiêu đề + biểu tượng + nút phụ bên phải + nội dung. */
@Composable
fun SectionCard(
  title: String,
  modifier: Modifier = Modifier,
  icon: ImageVector? = null,
  action: (@Composable () -> Unit)? = null,
  content: @Composable ColumnScope.() -> Unit
) {
  Card(
    modifier = modifier.fillMaxWidth(),
    shape = RoundedCornerShape(20.dp),
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
  ) {
    Column(Modifier.padding(16.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
          IconBadge(icon, MaterialTheme.colorScheme.primary)
          Spacer(Modifier.width(10.dp))
        }
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        action?.invoke()
      }
      Spacer(Modifier.size(12.dp))
      content()
    }
  }
}

/** Biểu tượng nằm trong ô tròn nền nhạt cùng màu. */
@Composable
fun IconBadge(icon: ImageVector, tint: Color, size: Int = 36) {
  Box(
    modifier = Modifier
      .size(size.dp)
      .clip(CircleShape)
      .background(tint.copy(alpha = 0.14f)),
    contentAlignment = Alignment.Center
  ) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size((size * 0.55f).dp))
  }
}

/** Nhãn trạng thái nhỏ có chấm màu, ví dụ "● Đã kết nối". */
@Composable
fun StatusChip(text: String, color: Color, modifier: Modifier = Modifier) {
  Row(
    modifier = modifier
      .clip(RoundedCornerShape(50))
      .background(color.copy(alpha = 0.14f))
      .padding(horizontal = 10.dp, vertical = 4.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(6.dp)
  ) {
    Box(Modifier.size(8.dp).clip(CircleShape).background(color))
    Text(text, style = MaterialTheme.typography.labelLarge, color = color)
  }
}

/** Dòng "nhãn : giá trị" dùng trong các thẻ thông tin. */
@Composable
fun InfoRow(label: String, value: String, valueColor: Color = MaterialTheme.colorScheme.onSurface) {
  Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
    Text(label, style = MaterialTheme.typography.bodyMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
    Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor)
  }
}

/** Màn hình trống: biểu tượng + dòng giải thích. */
@Composable
fun EmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
  Column(
    modifier = modifier.fillMaxWidth().padding(vertical = 32.dp),
    horizontalAlignment = Alignment.CenterHorizontally
  ) {
    IconBadge(icon, MaterialTheme.colorScheme.onSurfaceVariant, size = 56)
    Spacer(Modifier.size(12.dp))
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

// ---------------------------------------------------------------- định dạng thời gian

/** "14:05:09" nếu là hôm nay, ngược lại "28/11 14:05". */
fun formatTime(ms: Long): String {
  if (ms <= 0L) return "--"
  val now = Calendar.getInstance()
  val t = Calendar.getInstance().apply { timeInMillis = ms }
  val sameDay = now.get(Calendar.YEAR) == t.get(Calendar.YEAR) &&
    now.get(Calendar.DAY_OF_YEAR) == t.get(Calendar.DAY_OF_YEAR)
  val pattern = if (sameDay) "HH:mm:ss" else "dd/MM HH:mm"
  return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(ms))
}

/** Thời gian tương đối: "vừa xong", "5 phút trước", ... */
fun timeAgo(ms: Long): String {
  if (ms <= 0L) return "chưa có"
  val diff = (System.currentTimeMillis() - ms) / 1000
  return when {
    diff < 10 -> "vừa xong"
    diff < 60 -> "$diff giây trước"
    diff < 3600 -> "${diff / 60} phút trước"
    diff < 86400 -> "${diff / 3600} giờ trước"
    else -> formatTime(ms)
  }
}
