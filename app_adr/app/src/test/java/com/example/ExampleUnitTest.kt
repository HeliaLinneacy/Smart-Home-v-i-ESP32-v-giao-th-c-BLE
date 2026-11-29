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

/** Kiểm thử logic quét khuôn mặt (không cần camera). */
class FaceSessionTest {
  private fun v(vararg x: Float) = com.example.face.FaceMath.l2Normalize(x)
  private fun obs(eye: Float, emb: FloatArray) =
    com.example.face.FaceObservation(faceCount = 1, bigEnough = true, frontal = true, leftEyeOpen = eye, rightEyeOpen = eye, embedding = emb)

  @Test
  fun xacThuc_phaiChopMat_vaKhopNhieuKhung() {
    val me = v(1f, 0.1f, 0f)
    val s = com.example.face.FaceSession(com.example.face.FaceMode.VERIFY, listOf(me), threshold = 0.6f)
    var t = 1000L
    // Khớp mặt nhưng chưa chớp mắt -> chưa được (chống dùng ảnh chụp)
    repeat(5) { assertFalse(s.onObservation(obs(0.9f, me), t).done); t += 100 }
    s.onObservation(obs(0.1f, me), t); t += 100            // Nhắm mắt
    var ok = false
    repeat(3) { if (s.onObservation(obs(0.9f, me), t).success) ok = true; t += 100 }   // Mở lại
    assertTrue(ok)
  }

  @Test
  fun nguoiKhac_khongXacThucDuoc() {
    val me = v(1f, 0f, 0f)
    val other = v(0f, 1f, 0f)
    val s = com.example.face.FaceSession(com.example.face.FaceMode.VERIFY, listOf(me), threshold = 0.6f)
    var t = 1000L
    var ok = false
    listOf(0.9f, 0.1f, 0.9f, 0.9f, 0.9f, 0.9f).forEach { eye ->
      if (s.onObservation(obs(eye, other), t).success) ok = true; t += 100
    }
    assertFalse(ok)
  }

  @Test
  fun dangKy_lay5Mau() {
    val me = v(1f, 0.2f, 0.1f)
    val s = com.example.face.FaceSession(com.example.face.FaceMode.ENROLL, samplesNeeded = 5)
    var t = 1000L
    var done = false
    repeat(10) { if (s.onObservation(obs(0.9f, me), t).done) done = true; t += 400 }
    assertTrue(done)
    assertEquals(5, s.samples.size)
  }
}
