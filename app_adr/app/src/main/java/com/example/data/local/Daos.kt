package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** Truy vấn bảng sự kiện cục bộ (local_events). */
@Dao
interface LocalEventDao {
  @Query("SELECT * FROM local_events ORDER BY timestamp DESC LIMIT :limit")
  fun observeRecent(limit: Int = 300): Flow<List<LocalEvent>>

  @Query("SELECT * FROM local_events WHERE type = 'MOTION' ORDER BY timestamp DESC LIMIT :limit")
  fun observeMotions(limit: Int = 200): Flow<List<LocalEvent>>

  @Insert
  suspend fun insert(event: LocalEvent): Long

  @Query("DELETE FROM local_events WHERE type = 'MOTION'")
  suspend fun clearMotions()

  @Query("DELETE FROM local_events")
  suspend fun clearAll()
}

/** Truy vấn bảng nhật ký đám mây đã lưu tạm (cloud_logs). */
@Dao
interface CloudLogDao {
  @Query("SELECT * FROM cloud_logs ORDER BY id DESC LIMIT :limit")
  fun observeRecent(limit: Int = 300): Flow<List<CloudLog>>

  /** Thêm mới hoặc ghi đè theo id: đồng bộ lại nhiều lần cũng không bị trùng. */
  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun upsertAll(logs: List<CloudLog>)

  @Query("SELECT COUNT(*) FROM cloud_logs")
  suspend fun count(): Int

  /** Chỉ giữ :keep bản ghi mới nhất để cache không phình to. */
  @Query("DELETE FROM cloud_logs WHERE id NOT IN (SELECT id FROM cloud_logs ORDER BY id DESC LIMIT :keep)")
  suspend fun trim(keep: Int = 500)

  @Query("DELETE FROM cloud_logs")
  suspend fun clearAll()
}
