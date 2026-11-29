package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

/**
 * CSDL SQLite cục bộ (Room) trên điện thoại.
 * Phiên bản 3: thay toàn bộ bảng cũ của app mẫu bằng 2 bảng của đồ án.
 * fallbackToDestructiveMigration: khi đổi phiên bản thì xóa dữ liệu cũ và tạo lại.
 */
@Database(
  entities = [LocalEvent::class, CloudLog::class],
  version = 3,
  exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
  abstract fun localEventDao(): LocalEventDao
  abstract fun cloudLogDao(): CloudLogDao

  companion object {
    @Volatile
    private var INSTANCE: AppDatabase? = null

    /** Trả về đối tượng CSDL duy nhất cho cả app (singleton). */
    fun getDatabase(context: Context): AppDatabase {
      return INSTANCE ?: synchronized(this) {
        INSTANCE ?: Room.databaseBuilder(
          context.applicationContext,
          AppDatabase::class.java,
          "iot_ble_controller.db"
        )
          .fallbackToDestructiveMigration()
          .build()
          .also { INSTANCE = it }
      }
    }
  }
}
