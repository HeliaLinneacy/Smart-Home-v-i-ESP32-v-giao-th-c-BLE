package com.example

import com.example.viewmodel.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Kiểm thử các hàm tiện ích thuần Kotlin (không cần thiết bị). */
class ExampleUnitTest {
  @Test
  fun parseRefId_layDungMaSauDauThang() {
    assertEquals(12L, MainViewModel.parseRefId("PIR phát hiện chuyển động #12"))
    assertEquals(7L, MainViewModel.parseRefId("Điều khiển BẬT LED 1 (Chân 13) [#7]"))
    assertEquals(0L, MainViewModel.parseRefId("không có mã"))
  }

  @Test
  fun isProjectNode_nhanDungNodeCuaDeTai() {
    assertTrue(MainViewModel.isProjectNode("ESP32S3_NODE_S"))
    assertTrue(MainViewModel.isProjectNode("node_a"))
    assertFalse(MainViewModel.isProjectNode("Mi Band 7"))
  }

  @Test
  fun ledGpio_khopVoiNodeA() {
    assertEquals(listOf(13, 12, 11, 3), MainViewModel.LED_GPIOS)
  }
}

/** Kiểm thử bộ phát hiện đến gần. */
class ProximityDetectorTest {
  @Test
  fun denGan_chiBatMotLan_roiXaMoiKichHoatLai() {
    val d = com.example.proximity.ProximityDetector(nearThreshold = -65, awayMs = 30_000, cooldownMs = 0)
    var t = 0L
    // Ở xa
    repeat(5) { assertFalse(d.onRssi(-85, t)); t += 1500 }
    // Đến gần: cần vài mẫu liên tiếp mới kích hoạt, và chỉ kích hoạt 1 lần
    var fired = 0
    repeat(10) { if (d.onRssi(-55, t)) fired++; t += 1500 }
    assertEquals(1, fired)
    // Rời xa 40 s rồi quay lại -> kích hoạt thêm 1 lần
    repeat(30) { d.onLost(t); t += 1500 }
    repeat(10) { if (d.onRssi(-55, t)) fired++; t += 1500 }
    assertEquals(2, fired)
  }

  @Test
  fun nhieuThoangQua_khongKichHoat() {
    val d = com.example.proximity.ProximityDetector(nearThreshold = -65)
    var t = 0L
    repeat(5) { d.onRssi(-85, t); t += 1500 }
    // Một mẫu mạnh đột ngột (nhiễu) không đủ để bật đèn
    assertFalse(d.onRssi(-50, t))
  }
}
