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
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.util.UUID

@Serializable
data class Draft(
    val pages: List<Page> = listOf(Page("Головна", "", listOf(Block(Kind.Heading, "Мій сайт")))),
    val design: Design = Design.Minimal,
    val styles: Map<Design, Style> = emptyMap(),
    val counter: Boolean = false,
)

@Serializable
data class Page(val title: String, val slug: String, val blocks: List<Block> = emptyList(), val id: String = UUID.randomUUID().toString())

@Serializable
data class Block(val kind: Kind, val text: String = "", val url: String = "", val images: List<String> = emptyList())

@Serializable
enum class Kind(val label: String) {
    Heading("Заголовок"), Text("Текст"), Photo("Фото"), Gallery("Галерея"), Link("Посилання"), Contacts("Контакти")
}

@Serializable
data class Style(val accent: String = "", val font: String = "")

@Serializable
enum class Design(val label: String, val accent: String, val font: String) {
    Minimal("Мінімалістичний", "#315f50", "system-ui"),
    Card("Візитка", "#805123", "Georgia"),
    Portfolio("Портфоліо", "#4937a0", "system-ui"),
    Event("Подія", "#a02451", "Georgia")
}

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

@Serializable
data class Publication(
    val active: String = "",
    val previous: String = "",
    val routes: Map<String, String> = emptyMap(),
    val previousRoutes: Map<String, String> = emptyMap(),
)

class SiteStore private constructor(context: Context) {
    private val dao = Room.databaseBuilder(context, SiteDatabase::class.java, "site.db").build().dao()
    val media = File(context.filesDir, "media").apply { mkdirs() }
    val builds = File(context.filesDir, "builds").apply { mkdirs() }

    private val draftWrites = Channel<Draft>(Channel.CONFLATED)
    private val saveError = MutableStateFlow(false)
    val draftSaveFailed = saveError.asStateFlow()
    val metrics = dao.observeMetrics()

    @Volatile private var latestDraft: Draft? = null

    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            for (draft in draftWrites) {
                saveError.value = runCatching {
                    dao.save(SiteDocument("draft", Json.encodeToString(draft)))
                }.isFailure
            }
        }
    }

    fun draft(): Draft = latestDraft ?: dao.read("draft")?.let { Json.decodeFromString<Draft>(it) } ?: Draft()

    fun saveDraft(draft: Draft) {
        latestDraft = draft
        draftWrites.trySend(draft)
    }
    fun publication(): Publication = dao.read("publication")?.let { Json.decodeFromString<Publication>(it) } ?: Publication()
    fun totalViews() = dao.totalViews()
    fun record(path: String, status: Int) = dao.record(LocalDate.now().toString(), path, status)

    @Synchronized
    fun publish(draft: Draft) {
        val routes = draft.pages.associate { "/${it.slug}" to it.id }
        require(routes.size == draft.pages.size && "/" in routes) { "Вкажіть унікальні адреси й головну сторінку" }
        require(draft.pages.all { it.slug.matches(Regex("[a-z0-9-]*")) }) { "Адреси можуть містити латиницю, цифри й дефіс" }
        val version = UUID.randomUUID().toString()
        val output = File(builds, version)
        check(output.mkdir())
        val previous = publication()
        try {
            File(output, "site.css").writeText(SiteHtml.css(draft))
            draft.pages.flatMap { page -> page.blocks.flatMap(Block::images) }.distinct().forEach { name ->
                require(name.matches(Regex("[a-f0-9-]+\\.png")))
                File(media, name).copyTo(File(output, name))
            }
            draft.pages.forEach { page ->
                File(output, "${page.id}.html").writeText(SiteHtml.render(draft, page, "/assets/$version/"))
            }
            savePublication(Publication(version, previous.active, routes, previous.routes))
        } catch (error: Exception) {
            output.deleteRecursively()
            throw error
        }
    }

    @Synchronized
    fun restore() {
        val current = publication()
        require(current.previous.isNotEmpty()) { "Попередньої публікації ще немає" }
        savePublication(Publication(current.previous, current.active, current.previousRoutes, current.routes))
    }

    private fun savePublication(value: Publication) = dao.save(SiteDocument("publication", Json.encodeToString(value)))

    companion object {
        @Volatile private var instance: SiteStore? = null
        fun get(context: Context): SiteStore = instance ?: synchronized(this) {
            instance ?: SiteStore(context.applicationContext).also { instance = it }
        }
    }
}
