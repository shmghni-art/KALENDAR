package com.kalendarp.app.data.calendar

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "calendar_events")
data class CalendarEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val dateIso: String, // YYYY-MM-DD
    val title: String,
    val timeLabel: String,
    val notes: String = ""
)

@Dao
interface CalendarEventDao {
    @Query("SELECT * FROM calendar_events ORDER BY dateIso ASC, timeLabel ASC")
    fun observeAllEvents(): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_events WHERE dateIso = :dateIso ORDER BY timeLabel ASC")
    fun observeEventsForDate(dateIso: String): Flow<List<CalendarEventEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEvent(event: CalendarEventEntity): Long

    @Delete
    suspend fun deleteEvent(event: CalendarEventEntity)
}

/**
 * Isolated Room database exclusively for normal public calendar entries.
 * Never shares tables or database files with Private Space.
 */
@Database(entities = [CalendarEventEntity::class], version = 1, exportSchema = false)
abstract class PublicCalendarDatabase : RoomDatabase() {
    abstract fun calendarEventDao(): CalendarEventDao

    companion object {
        private const val DB_NAME = "public_calendar.db"

        fun create(context: Context): PublicCalendarDatabase {
            return Room.databaseBuilder(
                context.applicationContext,
                PublicCalendarDatabase::class.java,
                DB_NAME
            ).build()
        }
    }
}
