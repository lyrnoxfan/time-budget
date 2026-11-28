package dev.screentime

import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import androidx.room.*
import androidx.work.*
import dev.screentime.core.*
import org.json.JSONArray
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.TimeUnit

@Entity(primaryKeys = ["day", "hour", "pkg"])
data class Slice(val day: String, val hour: Int, val pkg: String, val ms: Long, val entries: Int)
@Entity
data class Cursor(@PrimaryKey val id: Int = 1, val at: Long, val boot: Int, val elapsed: Long, val zone: String, val resumed: String, val screen: Boolean?, val unlocked: Boolean?)
@Entity(indices=[Index(value=["at"])])
data class LimitRecord(@PrimaryKey val id:String,val at:Long,val pkg:String,val reason:String)
@Dao interface UsageDao {
    @Insert suspend fun addLimit(record:LimitRecord)
    @Query("SELECT * FROM LimitRecord ORDER BY at LIMIT 50") suspend fun pendingLimits():List<LimitRecord>
    @Query("DELETE FROM LimitRecord WHERE id IN (:ids)") suspend fun deleteLimits(ids:List<String>)
    @Query("DELETE FROM LimitRecord WHERE at < :before") suspend fun expireLimits(before:Long)
    @Query("SELECT * FROM Cursor WHERE id = 1") suspend fun cursor(): Cursor?
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveCursor(row: Cursor)
    @Insert(onConflict = OnConflictStrategy.IGNORE) suspend fun seed(row: Slice): Long
    @Query("UPDATE Slice SET ms=ms+:ms, entries=entries+:entries WHERE day=:day AND hour=:hour AND pkg=:pkg")
    suspend fun add(day: String, hour: Int, pkg: String, ms: Long, entries: Int)
    @Query("SELECT * FROM Slice WHERE day BETWEEN :first AND :last ORDER BY day, hour, pkg")
    suspend fun read(first: String, last: String): List<Slice>
    @Query("SELECT MIN(day) FROM Slice") suspend fun oldestDay(): String?
}
@Database(entities = [Slice::class, Cursor::class, LimitRecord::class], version = 1, exportSchema = true)
abstract class UsageDb : RoomDatabase() { abstract fun usage(): UsageDao }

class UsageRepository(private val context: Context, private val db: UsageDb) {
    // Protected by Room's serialized transactions. A pending sample is not usage data.
    private var keyguardSample: Event? = null
    private var screenSample: Event? = null
    fun permitted(): Boolean = context.getSystemService(AppOpsManager::class.java)
        .unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
    suspend fun collect(): Boolean = db.withTransaction {
        val dao = db.usage()
        val end = System.currentTimeMillis() - 3_000
        val elapsed = SystemClock.elapsedRealtime()
        val zone = ZoneId.systemDefault()
        val boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
        val old = dao.cursor()
        fun encode(s: State) = Cursor(1, s.at, boot, elapsed, zone.id,
            JSONArray().apply { s.resumed.forEach { put(JSONArray().put(it.first).put(it.second)) } }.toString(), s.screen, s.unlocked)
        if (!permitted()) {
            // A permission gap is not evidence of zero usage. Keep the last successful
            // watermark so still-retained UsageEvents can be collected after access returns.
            keyguardSample = null
            screenSample = null
            return@withTransaction false
        }
        if (!context.getSystemService(UserManager::class.java).isUserUnlocked) {
            keyguardSample = null
            screenSample = null
            return@withTransaction false
        }
        // Retain the old watermark on a backwards clock jump to avoid replaying committed events.
        if (old != null && end <= old.at) {
            keyguardSample = null
            screenSample = null
            if (old.screen != null || old.unlocked != null || old.resumed != "[]") dao.saveCursor(encode(State(old.at)))
            return@withTransaction false
        }
        val maxLookback = TimeUnit.HOURS.toMillis(24)
        val sameBoot = old != null && boot >= 0 && old.boot == boot && old.elapsed <= elapsed
        val jump = old != null && sameBoot && wallClockJump(old.at, old.elapsed, end, elapsed)
        val start = when {
            jump -> end
            old == null -> maxOf(end - elapsed + 3_000, end - maxLookback)
            old.boot != boot || old.elapsed > elapsed -> maxOf(old.at, end - elapsed + 3_000, end - maxLookback)
            else -> maxOf(old.at, end - maxLookback)
        }.coerceAtMost(end)
        val continuous = old != null && sameBoot && old.at == start && !jump
        val initial = if (!continuous || old == null) State(start) else State(start, JSONArray(old.resumed).let { a ->
            (0 until a.length()).map { a.getJSONArray(it).let { row -> row.getString(0) to row.getString(1) } }.toSet()
        }, old.screen, old.unlocked)
        if (jump) {
            keyguardSample = null
            screenSample = null
            dao.saveCursor(encode(State(end)))
            return@withTransaction false
        }
        val stream = context.getSystemService(UsageStatsManager::class.java).queryEvents(start, end) ?: return@withTransaction false
        val input = mutableListOf<Event>()
        val event = UsageEvents.Event()
        while (stream.hasNextEvent() && stream.getNextEvent(event)) {
            val signal = when (event.eventType) {
                UsageEvents.Event.ACTIVITY_RESUMED -> Signal.RESUME
                UsageEvents.Event.ACTIVITY_PAUSED -> Signal.PAUSE
                UsageEvents.Event.ACTIVITY_STOPPED -> Signal.STOP
                UsageEvents.Event.SCREEN_INTERACTIVE -> Signal.SCREEN_ON
                UsageEvents.Event.SCREEN_NON_INTERACTIVE -> Signal.SCREEN_OFF
                UsageEvents.Event.KEYGUARD_SHOWN -> Signal.LOCK
                UsageEvents.Event.KEYGUARD_HIDDEN -> Signal.UNLOCK
                UsageEvents.Event.DEVICE_SHUTDOWN, UsageEvents.Event.DEVICE_STARTUP -> Signal.RESET
                else -> continue
            }
            input += Event(event.timeStamp, signal, event.packageName.orEmpty(), event.className.orEmpty())
        }
        if (!permitted()) {
            // Access can be revoked while the event stream is being read. Preserve the
            // last successful watermark so the still-retained interval is collected after
            // access returns instead of being silently skipped.
            keyguardSample = null
            screenSample = null
            return@withTransaction false
        }
        // A device without a visible keyguard can omit KEYGUARD_HIDDEN entirely.
        // Wait until a live sample is behind the event watermark; never backfill
        // elapsed time before a known state, or use a sample from a discontinuity.
        val sample = keyguardSample?.takeIf { continuous && it.at >= start }
        if (sample != null && sample.at < end && initial.unlocked == null) input += sample
        val observedScreen = screenSample?.takeIf { continuous && it.at >= start }
        if (observedScreen != null && observedScreen.at < end && initial.screen == null) input += observedScreen
        val projection = Usage.project(initial, end, zone, input)
        val nextScreenSample = if (projection.state.screen != null) null
            else observedScreen?.takeIf { it.at >= end } ?: runCatching {
                if (context.getSystemService(PowerManager::class.java).isInteractive)
                    Event(System.currentTimeMillis(), Signal.SCREEN_SAMPLE_ON) else null
            }.getOrNull()
        val nextSample = if (projection.state.unlocked != null) null
            else sample?.takeIf { it.at >= end } ?: runCatching {
                val keyguard = context.getSystemService(KeyguardManager::class.java)
                // Don't persist a negative sample: a device with missing events still
                // needs another chance to establish a genuinely unlocked state.
                if (keyguard.isKeyguardLocked) null else Event(System.currentTimeMillis(), Signal.KEYGUARD_SAMPLE_UNLOCKED)
            }.getOrNull()
        for ((k,v) in projection.buckets) {
            if (dao.seed(Slice(k.day, k.hour, k.pkg, v.ms, v.entries)) == -1L) dao.add(k.day,k.hour,k.pkg,v.ms,v.entries)
        }
        dao.saveCursor(encode(projection.state))
        keyguardSample = nextSample
        screenSample = nextScreenSample
        true
    }
    suspend fun read(first: LocalDate, last: LocalDate) = db.usage().read(first.toString(), last.toString())
}

class TimeApp : android.app.Application() {
    val db by lazy { Room.databaseBuilder(this, UsageDb::class.java, "time.db").build() }
    val usage by lazy { UsageRepository(this, db) }
    override fun onCreate() {
        super.onCreate()
        if (DeviceSync(this).paired()) { enableFirebase(this); startSync(this) }
        WorkManager.getInstance(this).enqueueUniquePeriodicWork("usage-snapshot", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<SnapshotWorker>(15, TimeUnit.MINUTES).build())
    }
}
class SnapshotWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        (applicationContext as TimeApp).usage.collect(); Result.success()
    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
      catch (e: SecurityException) { Result.success() }
      catch (e: Exception) { Result.retry() }
}
