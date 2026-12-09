package ua.phonewebsite

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class DraftTest {
    @Test
    fun olderDraftWithoutBlockIdsStillLoadsAndCanBeSaved() {
        val legacy = """{"pages":[{"title":"Сайт","slug":"","blocks":[{"kind":"Photo"},{"kind":"Photo"}]}]}"""
        val draft = Json.decodeFromString<Draft>(legacy)
        val (first, second) = draft.pages.single().blocks
        assertNotEquals(first.id, second.id)
        assertNotEquals(first.id, first.duplicate().id)
        assertEquals(draft, Json.decodeFromString<Draft>(Json.encodeToString(Draft.serializer(), draft)))
    }

    @Test
    fun pendingPhotoUsesBlockIdentityAfterReorderAndOtherEdits() {
        val original = Block(Kind.Photo)
        val copy = original.duplicate()
        val page = Page("Сайт", "", listOf(copy, original.copy(text = "Новий підпис")))
        val result = Draft(pages = listOf(page)).attachPhoto(ImageTarget(page.id, original.id), "ab.png")!!
        assertEquals(copy, result.pages.single().blocks[0])
        assertEquals(original.copy(text = "Новий підпис", images = listOf("ab.png")), result.pages.single().blocks[1])
    }

    @Test
    fun removedBlockOrImageDoesNotReceiveLatePhoto() {
        val block = Block(Kind.Gallery, images = listOf("aa.png"))
        val page = Page("Сайт", "", listOf(block))
        assertNull(Draft(pages = listOf(page.copy(blocks = emptyList())))
            .attachPhoto(ImageTarget(page.id, block.id), "bb.png"))
        assertNull(Draft(pages = listOf(page))
            .attachPhoto(ImageTarget(page.id, block.id, "cc.png"), "bb.png"))
    }

    @Test
    fun publicationRequiresAHomePageAndDistinctAddressesAndIds() {
        val home = Page("Головна", "")
        val next = Page("Друга", "second")
        assertEquals(mapOf("/" to home.id, "/second" to next.id), publicationRoutes(Draft(pages = listOf(home, next))))
        assertThrows(IllegalArgumentException::class.java) { publicationRoutes(Draft(pages = listOf(home, next.copy(slug = "")))) }
        assertThrows(IllegalArgumentException::class.java) { publicationRoutes(Draft(pages = listOf(next))) }
        assertThrows(IllegalArgumentException::class.java) { publicationRoutes(Draft(pages = listOf(home, next.copy(id = home.id)))) }
    }
}
