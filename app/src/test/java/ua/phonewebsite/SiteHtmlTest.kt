package ua.phonewebsite

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SiteHtmlTest {
    private val page = Page("Приклад", "", listOf(
        Block(Kind.Heading, "<script>alert(1)</script>"),
        Block(Kind.Text, "**важливо** і *приклад*"),
        Block(Kind.Photo, "Фото", images = listOf("aa.png")),
        Block(Kind.Gallery, "Галерея", images = listOf("bb.png")),
        Block(Kind.Link, "Відкрити", "https://example.org"),
        Block(Kind.Contacts, "Контакт"),
    ))

    @Test
    fun allDesignsPreserveContentAndServeVersionedResources() {
        val prefix = "/assets/previous-version/"
        for (design in Design.entries) {
            val draft = Draft(pages = listOf(page), design = design, counter = true)
            val html = SiteHtml.render(draft, page, prefix)
            assertTrue(html.contains(prefix + "site.css"))
            assertTrue(html.contains(prefix + "aa.png"))
            assertTrue(html.contains(prefix + "bb.png"))
            assertTrue(html.contains("https://example.org"))
            assertTrue(html.contains("<li>Контакт</li>"))
            assertTrue(html.contains(SiteHtml.COUNTER))
            assertTrue(html.contains("<strong>важливо</strong> і <em>приклад</em>"))
            assertTrue(html.contains("&lt;script&gt;"))
            assertFalse(html.contains("<script>"))
        }
    }

    @Test
    fun previewOmitsPublicCounterAndUnsafeLink() {
        val unsafe = page.copy(blocks = listOf(Block(Kind.Link, "Посилання", "javascript:alert(1)")))
        val html = SiteHtml.render(Draft(counter = true), unsafe, "", preview = true)
        assertTrue(html.contains("<p>Посилання</p>"))
        assertFalse(html.contains(SiteHtml.COUNTER))
        assertFalse(html.contains("javascript:"))
    }

    @Test
    fun customStylesAreScopedToTheirDesign() {
        val draft = Draft(styles = mapOf(Design.Minimal to Style("#123456", "monospace")))
        assertTrue(SiteHtml.css(draft).contains("#123456"))
        assertTrue(SiteHtml.css(draft).contains("monospace"))
        assertFalse(SiteHtml.css(draft.copy(design = Design.Event)).contains("#123456"))
    }
}
