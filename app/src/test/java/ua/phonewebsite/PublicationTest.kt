package ua.phonewebsite

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PublicationTest {
    @get:Rule val files = TemporaryFolder()

    @Test
    fun publishesOnlyCompleteBuildAndCanSwitchBackToPreviousVersion() {
        val builds = files.newFolder("builds")
        val media = files.newFolder("media")
        File(media, "aa.png").writeBytes(byteArrayOf(1, 2, 3))
        val page = Page("До змін", "", blocks = listOf(Block(Kind.Photo, images = listOf("aa.png"))))
        var active = Publication()
        fun publish(document: Draft) = buildPublication(document, builds, media, active) { publication ->
            val result = File(builds, publication.active)
            assertTrue(File(result, "site.css").isFile)
            assertTrue(File(result, "aa.png").isFile)
            assertTrue(File(result, "${page.id}.html").readText().contains("/assets/${publication.active}/aa.png"))
            active = publication
        }
        publish(Draft(pages = listOf(page)))
        val first = active
        publish(Draft(pages = listOf(page.copy(title = "Після змін"))))
        assertEquals(first.active, active.previous)
        assertEquals(first.routes, active.previousRoutes)
        assertFalse(first.active == active.active)
        val rollback = previousPublication(active)
        assertEquals(first.active, rollback.active)
        assertEquals(active.active, rollback.previous)
    }

    @Test
    fun failedAssetsOrActivationRemoveNewBuildWithoutTouchingPublishedFiles() {
        val builds = files.newFolder("builds")
        val media = files.newFolder("media")
        val page = Page("Сайт", "")
        var active = Publication()
        buildPublication(Draft(pages = listOf(page)), builds, media, active) { active = it }
        val previous = active
        val missingImage = page.copy(blocks = listOf(Block(Kind.Photo, images = listOf("aa.png"))))
        assertThrows(java.io.IOException::class.java) {
            buildPublication(Draft(pages = listOf(missingImage)), builds, media, active) { active = it }
        }
        assertThrows(IllegalStateException::class.java) {
            buildPublication(Draft(pages = listOf(page)), builds, media, active) { error("Commit failed") }
        }
        assertEquals(previous, active)
        assertEquals(listOf(previous.active), builds.list()!!.toList())
        assertTrue(File(builds, "${previous.active}/${page.id}.html").isFile)
    }
}
