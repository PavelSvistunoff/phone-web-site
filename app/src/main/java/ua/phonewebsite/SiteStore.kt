package ua.phonewebsite

import android.content.Context
import androidx.room.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate

@Entity
data class SiteDocument(@PrimaryKey val name: String, val value: String)

@Entity(primaryKeys = ["day", "path", "status"])
data class Metric(val day: String, val path: String, val status: Int, val count: Long)

@Dao
interface SiteDao {
    @Query("SELECT value FROM SiteDocument WHERE name = :name")
    fun read(name: String): String?

    @Upsert
    fun save(document: SiteDocument)

    @Query("INSERT INTO Metric (day, path, status, count) VALUES (:day, :path, :status, 1) ON CONFLICT(day, path, status) DO UPDATE SET count = count + 1")
    fun record(day: String, path: String, status: Int)

    @Query("SELECT * FROM Metric ORDER BY day")
    fun observeMetrics(): Flow<List<Metric>>

    @Query("SELECT COALESCE(SUM(count), 0) FROM Metric WHERE status = 200")
    fun totalViews(): Long
}

@Database(entities = [SiteDocument::class, Metric::class], version = 1, exportSchema = false)
abstract class SiteDatabase : RoomDatabase() {
    abstract fun dao(): SiteDao
}

class SiteStore private constructor(context: Context) {
    private val dao = Room.databaseBuilder(context, SiteDatabase::class.java, "site.db").build().dao()
    val media = File(context.filesDir, "media").apply { mkdirs() }
    val builds = File(context.filesDir, "builds").apply { mkdirs() }

    private val draftWrites = Channel<Draft>(Channel.CONFLATED)
    private val saveError = MutableStateFlow(false)
    val draftSaveFailed = saveError.asStateFlow()
    val metrics = dao.observeMetrics()

    private val draftLock = Any()
    private var latestDraft: Draft? = null

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (draft in draftWrites) {
                saveError.value = runCatching {
                    dao.save(SiteDocument("draft", Json.encodeToString(draft)))
                }.isFailure
            }
        }
    }

    fun draft(): Draft = synchronized(draftLock) {
        latestDraft ?: (dao.read("draft")?.let { Json.decodeFromString<Draft>(it) }
            ?: Draft()).also { latestDraft = it }
    }

    fun saveDraft(draft: Draft) {
        synchronized(draftLock) {
            latestDraft = draft
            draftWrites.trySend(draft)
        }
    }
    fun publication(): Publication = dao.read("publication")?.let { Json.decodeFromString<Publication>(it) } ?: Publication()
    fun totalViews() = dao.totalViews()
    fun record(path: String, status: Int) = dao.record(LocalDate.now().toString(), path, status)

    @Synchronized
    fun publish(draft: Draft) = buildPublication(draft, builds, media, publication(), ::savePublication)

    @Synchronized
    fun restore() = savePublication(previousPublication(publication()))

    private fun savePublication(value: Publication) = dao.save(SiteDocument("publication", Json.encodeToString(value)))

    companion object {
        @Volatile private var instance: SiteStore? = null
        fun get(context: Context): SiteStore = instance ?: synchronized(this) {
            instance ?: SiteStore(context.applicationContext).also { instance = it }
        }
    }
}
