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
