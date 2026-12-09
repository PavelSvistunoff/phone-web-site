package ua.phonewebsite

import kotlinx.serialization.Serializable
import java.io.File
import java.util.UUID

@Serializable
data class Publication(
    val active: String = "",
    val previous: String = "",
    val routes: Map<String, String> = emptyMap(),
    val previousRoutes: Map<String, String> = emptyMap(),
)

internal val buildIdPattern = Regex("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")
private val mediaNamePattern = Regex("[a-f0-9-]+\\.png")
internal fun isMediaName(name: String): Boolean = mediaNamePattern.matches(name)

internal fun publicationRoutes(draft: Draft): Map<String, String> {
    val routes = draft.pages.associate { "/${it.slug}" to it.id }
    require(routes.size == draft.pages.size && "/" in routes) { "Вкажіть унікальні адреси й головну сторінку" }
    require(draft.pages.all { it.slug.matches(Regex("[a-z0-9-]*")) }) { "Адреси можуть містити латиницю, цифри й дефіс" }
    require(draft.pages.map(Page::id).toSet().size == draft.pages.size &&
        draft.pages.all { buildIdPattern.matches(it.id) }) { "Некоректні ідентифікатори сторінок" }
    return routes
}

internal fun buildPublication(
    draft: Draft,
    builds: File,
    media: File,
    previous: Publication,
    activate: (Publication) -> Unit,
) {
    val routes = publicationRoutes(draft)
    val version = UUID.randomUUID().toString()
    val output = File(builds, version)
    check(output.mkdir())
    try {
        File(output, "site.css").writeText(SiteHtml.css(draft))
        draft.pages.flatMap { page -> page.blocks.flatMap(Block::images) }.distinct().forEach { name ->
            require(isMediaName(name)) { "Некоректна назва зображення" }
            File(media, name).copyTo(File(output, name))
        }
        draft.pages.forEach { page ->
            File(output, "${page.id}.html").writeText(SiteHtml.render(draft, page, "/assets/$version/"))
        }
        activate(Publication(version, previous.active, routes, previous.routes))
    } catch (error: Exception) {
        output.deleteRecursively()
        throw error
    }
}

internal fun previousPublication(current: Publication): Publication {
    require(current.previous.isNotEmpty()) { "Попередньої публікації ще немає" }
    return Publication(current.previous, current.active, current.previousRoutes, current.routes)
}
