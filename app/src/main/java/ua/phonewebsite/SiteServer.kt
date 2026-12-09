package ua.phonewebsite

import fi.iki.elonen.NanoHTTPD
import java.io.ByteArrayInputStream
import java.io.File

internal class SiteServer(
    host: String,
    private val builds: File,
    private val publication: () -> Publication,
    private val record: (String, Int) -> Unit,
    private val totalViews: () -> Long,
    port: Int = PORT,
) : NanoHTTPD(host, port) {
    init {
        setAsyncRunner(LimitedClients(16))
    }

    override fun serve(session: IHTTPSession): Response {
        if (session.method != Method.GET && session.method != Method.HEAD) {
            return newFixedLengthResponse(Response.Status.METHOD_NOT_ALLOWED, MIME_PLAINTEXT, "").apply {
                addHeader("Allow", "GET, HEAD")
                closeConnection(true)
            }
        }
        val head = session.method == Method.HEAD
        return try {
            servePath(session.uri, head)
        } catch (_: Exception) {
            recordSafely("", 500)
            textResponse(Response.Status.INTERNAL_ERROR, TEXT, "Помилка сервера", head)
        }.apply {
            addHeader("X-Content-Type-Options", "nosniff")
        }
    }

    private fun servePath(path: String, head: Boolean): Response {
        val current = publication()
        current.routes[path]?.takeIf { buildIdPattern.matches(it) && buildIdPattern.matches(current.active) }?.let { id ->
            val html = File(File(builds, current.active), "$id.html").readText()
            if (!head) recordSafely(path, 200)
            val body = if (SiteHtml.COUNTER in html) {
                val views = runCatching(totalViews).getOrNull()?.toString() ?: "—"
                html.replace(SiteHtml.COUNTER, views)
            } else html
            return textResponse(Response.Status.OK, "text/html; charset=utf-8", body, head).apply {
                addHeader("Cache-Control", "no-store")
            }
        }
        val parts = path.split('/')
        if (parts.size == 4 && parts[0].isEmpty() && parts[1] == "assets" &&
            buildIdPattern.matches(parts[2]) && (parts[2] == current.active || parts[2] == current.previous) &&
            (parts[3] == "site.css" || isMediaName(parts[3]))
        ) {
            val file = File(File(builds, parts[2]), parts[3])
            if (file.isFile) {
                val mime = if (parts[3] == "site.css") "text/css; charset=utf-8" else "image/png"
                val response = if (head) HeadResponse(Response.Status.OK, mime, file.length())
                else newFixedLengthResponse(Response.Status.OK, mime, file.inputStream(), file.length())
                return response.apply { addHeader("Cache-Control", "public, max-age=31536000, immutable") }
            }
        }
        recordSafely("", 404)
        return textResponse(Response.Status.NOT_FOUND, TEXT, "Сторінку не знайдено", head)
    }

    override fun useGzipWhenAccepted(response: Response): Boolean =
        response !is HeadResponse && super.useGzipWhenAccepted(response)

    private fun textResponse(status: Response.Status, mime: String, text: String, head: Boolean): Response =
        if (head) HeadResponse(status, mime, text.toByteArray(Charsets.UTF_8).size.toLong())
        else newFixedLengthResponse(status, mime, text)

    // NanoHTTPD 2.3.1 still attempts to copy a body for HEAD. Give it an empty stream
    // while preserving the GET representation length and avoiding a gzip wrapper.
    private class HeadResponse(status: Response.Status, mime: String, length: Long) :
        Response(status, mime, ByteArrayInputStream(ByteArray(0)), length)

    private fun recordSafely(path: String, status: Int) {
        runCatching { record(path, status) }
    }

    companion object {
        const val PORT = 8080
        private const val TEXT = "text/plain; charset=utf-8"
    }
}


// Each listener owns a finite number of connection handlers and closes them on stop.
private class LimitedClients(private val capacity: Int) : NanoHTTPD.AsyncRunner {
    private val running = mutableSetOf<NanoHTTPD.ClientHandler>()
    private var stopped = false

    override fun exec(client: NanoHTTPD.ClientHandler) {
        val accepted = synchronized(this) {
            !stopped && running.size < capacity && running.add(client)
        }
        if (accepted) {
            Thread(client, "phone-site-client").apply { isDaemon = true }.start()
        } else client.close()
    }

    override fun closed(client: NanoHTTPD.ClientHandler) {
        synchronized(this) { running.remove(client) }
    }

    override fun closeAll() {
        val clients = synchronized(this) {
            stopped = true
            running.toList().also { running.clear() }
        }
        clients.forEach { it.close() }
    }
}
