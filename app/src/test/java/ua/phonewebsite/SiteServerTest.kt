package ua.phonewebsite

import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SiteServerTest {
    @get:Rule val files = TemporaryFolder()

    private fun fetch(server: SiteServer, path: String, method: String = "GET"): Triple<Int, String, String> {
        val connection = URI("http://127.0.0.1:${server.listeningPort}$path").toURL().openConnection() as HttpURLConnection
        return try {
            connection.requestMethod = method
            connection.connectTimeout = 2_000
            connection.readTimeout = 2_000
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            Triple(status, connection.contentType.orEmpty(), stream?.bufferedReader()?.use { it.readText() }.orEmpty())
        } finally {
            connection.disconnect()
        }
    }

    @Test
    fun loopbackServesPublishedPagesCurrentAndPreviousAssetsAndCountsOnlyHtmlGet() {
        val current = UUID.randomUUID().toString()
        val previous = UUID.randomUUID().toString()
        val older = UUID.randomUUID().toString()
        val page = UUID.randomUUID().toString()
        listOf(current, previous, older).forEach {
            File(files.newFolder(it), "site.css").writeText("body {}")
        }
        File(files.root, "$current/$page.html").writeText("<p>Hello ${SiteHtml.COUNTER}</p>")
        val seen = mutableListOf<Pair<String, Int>>()
        val server = SiteServer("127.0.0.1", files.root,
            { Publication(current, previous, mapOf("/" to page)) },
            { path, status -> synchronized(seen) { seen += path to status } },
            { synchronized(seen) { seen.count { it.second == 200 }.toLong() } }, 0)
        server.start()
        try {
            val (status, mime, body) = fetch(server, "/")
            assertEquals(200, status)
            assertTrue(mime.startsWith("text/html"))
            assertTrue(body.contains("Hello 1"))
            assertEquals(Triple(200, mime, ""), fetch(server, "/", "HEAD"))
            assertEquals("", fetch(server, "/assets/$current/site.css", "HEAD").third)
            assertTrue(fetch(server, "/assets/$current/site.css").second.startsWith("text/css"))
            assertEquals(200, fetch(server, "/assets/$previous/site.css").first)
            assertEquals(404, fetch(server, "/assets/$older/site.css").first)
            assertEquals(405, fetch(server, "/", "POST").first)
            assertEquals(listOf("/" to 200, "" to 404), synchronized(seen) { seen.toList() })
        } finally {
            server.stop()
        }
    }

    @Test
    fun analyticsFailureDoesNotTakePublishedSiteOffline() {
        val current = UUID.randomUUID().toString()
        val page = UUID.randomUUID().toString()
        File(files.newFolder(current), "$page.html").writeText("<p>Available ${SiteHtml.COUNTER}</p>")
        val server = SiteServer("127.0.0.1", files.root, { Publication(current, routes = mapOf("/" to page)) },
            { _, _ -> error("Metrics unavailable") }, { error("Metrics unavailable") }, 0)
        server.start()
        try {
            val result = fetch(server, "/")
            assertEquals(200, result.first)
            assertTrue(result.third.contains("Available"))
            assertFalse(result.third.contains(SiteHtml.COUNTER))
            assertEquals(404, fetch(server, "/not-a-page").first)
        } finally {
            server.stop()
        }
    }
}
