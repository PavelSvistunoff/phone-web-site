package ua.phonewebsite

import kotlinx.serialization.Serializable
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
data class Block(
    val kind: Kind,
    val text: String = "",
    val url: String = "",
    val images: List<String> = emptyList(),
    val id: String = UUID.randomUUID().toString(),
) {
    fun duplicate() = copy(id = UUID.randomUUID().toString())
}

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

internal data class ImageTarget(val pageId: String, val blockId: String, val replace: String? = null)

internal fun Draft.attachPhoto(target: ImageTarget, name: String): Draft? {
    val page = pages.firstOrNull { it.id == target.pageId } ?: return null
    val block = page.blocks.firstOrNull { it.id == target.blockId } ?: return null
    if (block.kind !in listOf(Kind.Photo, Kind.Gallery)) return null
    val previous = target.replace
    if (previous != null && previous !in block.images) return null
    val images = when {
        block.kind == Kind.Photo -> listOf(name)
        previous != null -> block.images.map { if (it == previous) name else it }
        else -> block.images + name
    }
    return copy(pages = pages.map {
        if (it.id != page.id) it
        else it.copy(blocks = it.blocks.map { block -> if (block.id == target.blockId) block.copy(images = images) else block })
    })
}
