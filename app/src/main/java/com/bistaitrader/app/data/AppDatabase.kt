package com.bistaitrader.app.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.bistaitrader.core.data.BarStore
import com.bistaitrader.core.model.Candle
import com.bistaitrader.core.model.Timeframe
import kotlinx.coroutines.flow.Flow

/** Closed bars only (the forming bar is never written). Keyed by source so sources never mix. */
@Entity(tableName = "bars", primaryKeys = ["source", "symbol", "timeframe", "time"])
data class BarEntity(
    val source: String, val symbol: String, val timeframe: String, val time: Long,
    val open: Double, val high: Double, val low: Double, val close: Double, val volume: Double,
)

/** Single-row JSON documents: portfolio state, bot memory. */
@Entity(tableName = "documents")
data class DocumentEntity(@PrimaryKey val key: String, val json: String, val updatedAt: Long)

@Entity(tableName = "reports", primaryKeys = ["symbol", "timeframe"])
data class ReportEntity(val symbol: String, val timeframe: String, val json: String, val createdAt: Long, @ColumnInfo(defaultValue = "") val note: String = "")

@Entity(tableName = "signal_events")
data class SignalEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val symbol: String, val timeframe: String, val signal: String, val strategy: String,
    val price: Double, val reasons: String, val barTime: Long, val createdAt: Long,
)

/** Added in schema version 2: log of data-source changes/failures shown in Settings. */
@Entity(tableName = "source_events")
data class SourceEventEntity(@PrimaryKey(autoGenerate = true) val id: Long = 0, val text: String, val createdAt: Long)

@Dao
interface BarDao {
    @Query("SELECT MAX(time) FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf") suspend fun lastTime(s: String, sym: String, tf: String): Long?
    @Query("SELECT MIN(time) FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf") suspend fun firstTime(s: String, sym: String, tf: String): Long?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun upsert(rows: List<BarEntity>)
    @Query("SELECT * FROM (SELECT * FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf ORDER BY time DESC LIMIT :limit) ORDER BY time ASC")
    suspend fun latest(s: String, sym: String, tf: String, limit: Int): List<BarEntity>
    @Query("DELETE FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf AND time NOT IN (SELECT time FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf ORDER BY time DESC LIMIT :keep)")
    suspend fun trim(s: String, sym: String, tf: String, keep: Int)
    @Query("DELETE FROM bars WHERE source = :s AND symbol = :sym AND timeframe = :tf") suspend fun clear(s: String, sym: String, tf: String)
    @Query("SELECT COUNT(*) FROM bars") suspend fun count(): Int
}

@Dao
interface DocumentDao {
    @Query("SELECT * FROM documents WHERE `key` = :key") suspend fun get(key: String): DocumentEntity?
    @Query("SELECT * FROM documents WHERE `key` = :key") fun observe(key: String): Flow<DocumentEntity?>
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(doc: DocumentEntity)
}

@Dao
interface ReportDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun put(r: ReportEntity)
    @Query("SELECT * FROM reports WHERE symbol = :symbol AND timeframe = :tf") suspend fun get(symbol: String, tf: String): ReportEntity?
    @Query("SELECT * FROM reports") fun observeAll(): Flow<List<ReportEntity>>
    @Query("SELECT * FROM reports") suspend fun all(): List<ReportEntity>
}

@Dao
interface EventDao {
    @Insert suspend fun addSignal(e: SignalEventEntity)
    @Query("SELECT * FROM signal_events ORDER BY createdAt DESC LIMIT :limit") fun observeSignals(limit: Int): Flow<List<SignalEventEntity>>
    @Insert suspend fun addSource(e: SourceEventEntity)
    @Query("SELECT * FROM source_events ORDER BY createdAt DESC LIMIT :limit") fun observeSource(limit: Int): Flow<List<SourceEventEntity>>
}

@Database(
    entities = [BarEntity::class, DocumentEntity::class, ReportEntity::class, SignalEventEntity::class, SourceEventEntity::class],
    version = 2,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun bars(): BarDao
    abstract fun documents(): DocumentDao
    abstract fun reports(): ReportDao
    abstract fun events(): EventDao

    companion object {
        const val NAME = "bist_ai_trader.db"

        /** v1 → v2: adds the source-event log and a note column on reports; user data is kept. */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `source_events` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `text` TEXT NOT NULL, `createdAt` INTEGER NOT NULL)")
                db.execSQL("ALTER TABLE `reports` ADD COLUMN `note` TEXT NOT NULL DEFAULT ''")
            }
        }

        fun build(context: Context, inMemory: Boolean = false): AppDatabase =
            (if (inMemory) Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries()
            else Room.databaseBuilder(context, AppDatabase::class.java, NAME))
                // No destructive fallback: a missing migration must fail loudly instead of wiping the portfolio.
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}

class RoomBarStore(private val dao: BarDao) : BarStore {
    override suspend fun lastTime(source: String, symbol: String, tf: Timeframe) = dao.lastTime(source, symbol, tf.code)
    override suspend fun firstTime(source: String, symbol: String, tf: Timeframe) = dao.firstTime(source, symbol, tf.code)
    override suspend fun upsert(source: String, symbol: String, tf: Timeframe, bars: List<Candle>) =
        dao.upsert(bars.map { BarEntity(source, symbol, tf.code, it.time, it.open, it.high, it.low, it.close, it.volume) })
    override suspend fun latest(source: String, symbol: String, tf: Timeframe, limit: Int) =
        dao.latest(source, symbol, tf.code, limit).map { Candle(it.time, it.open, it.high, it.low, it.close, it.volume) }
    override suspend fun trim(source: String, symbol: String, tf: Timeframe, keep: Int) = dao.trim(source, symbol, tf.code, keep)
    override suspend fun clear(source: String, symbol: String, tf: Timeframe) = dao.clear(source, symbol, tf.code)
}
