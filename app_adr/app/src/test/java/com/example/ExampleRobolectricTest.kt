package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Kiểm thử chạy trên Robolectric: đọc tài nguyên của app. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {
  @Test
  fun `ten app dung`() {
    val context = ApplicationProvider.getApplicationContext<Context>()
    assertEquals("BLE IoT Controller", context.getString(R.string.app_name))
  }
}
