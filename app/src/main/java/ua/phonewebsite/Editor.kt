package ua.phonewebsite

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun Editor(store: SiteStore, draft: Draft, edit: (Draft) -> Unit, attachPhoto: (ImageTarget, String) -> Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var index by rememberSaveable { mutableIntStateOf(0) }
    var gallery by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Design?>(null) }
    var wide by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf("") }
    val selected = index.coerceIn(draft.pages.indices)
    val page = draft.pages[selected]
    fun savePage(updated: Page) = edit(draft.copy(pages = draft.pages.toMutableList().apply { set(selected, updated) }))
    fun blocks(updated: List<Block>) = savePage(page.copy(blocks = updated))
    var targetPage by rememberSaveable { mutableStateOf<String?>(null) }
    var targetBlock by rememberSaveable { mutableStateOf<String?>(null) }
    var targetImage by rememberSaveable { mutableStateOf<String?>(null) }
    fun pick(pageId: String, blockId: String, previous: String? = null) {
        targetPage = pageId
        targetBlock = blockId
        targetImage = previous
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val target = targetPage?.let { pageId ->
            targetBlock?.let { blockId -> ImageTarget(pageId, blockId, targetImage) }
        }
        targetPage = null
        targetBlock = null
        targetImage = null
        if (uri == null || target == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = File(store.media, "${UUID.randomUUID()}.png")
            var retained = false
            try {
                withContext(Dispatchers.IO) {
                    val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                        val scale = maxOf(1.0, maxOf(info.size.width, info.size.height) / 1600.0)
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        decoder.setTargetSize(maxOf(1, (info.size.width / scale).toInt()), maxOf(1, (info.size.height / scale).toInt()))
                    }
                    try {
                        file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    } finally {
                        bitmap.recycle()
                    }
                }
                retained = attachPhoto(target, file.name)
                errorMessage = if (retained) "" else "Блок або фото вже видалено"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                errorMessage = "Не вдалося імпортувати зображення"
            } finally {
                if (!retained) withContext(NonCancellable + Dispatchers.IO) { file.delete() }
            }
        }
    }
    OutlinedButton({ gallery = true }) { Text("Дизайн · ${draft.design.label}") }
    Text("Сторінки", style = MaterialTheme.typography.titleLarge)
    draft.pages.forEachIndexed { i, item ->
        TextButton({ index = i }) { Text(if (i == selected) "• ${item.title}" else item.title) }
    }
    OutlinedButton({
        val slug = generateSequence(1) { it + 1 }.map { "page-$it" }.first { candidate -> draft.pages.none { it.slug == candidate } }
        index = draft.pages.size
        edit(draft.copy(pages = draft.pages + Page("Нова сторінка", slug)))
    }) { Text("Додати сторінку") }
    OutlinedTextField(page.title, { savePage(page.copy(title = it)) }, label = { Text("Назва") })
    OutlinedTextField(page.slug, { savePage(page.copy(slug = it)) }, label = { Text("Адреса після /") })
    Row {
        TextButton({ edit(draft.copy(pages = draft.pages.moved(selected, -1))); index-- }, enabled = selected > 0) { Text("Вище") }
        TextButton({ edit(draft.copy(pages = draft.pages.moved(selected, 1))); index++ }, enabled = selected < draft.pages.lastIndex) { Text("Нижче") }
        TextButton({
            val remaining = draft.pages.filterNot { it.id == page.id }
            edit(draft.copy(pages = if (page.slug.isEmpty()) remaining.mapIndexed { i, item ->
                if (i == 0) item.copy(slug = "") else item
            } else remaining))
        }, enabled = draft.pages.size > 1) { Text("Видалити") }
    }
    if (page.slug.isNotEmpty()) TextButton({
        edit(draft.copy(pages = draft.pages.map {
            when {
                it.id == page.id -> it.copy(slug = "")
                it.slug.isEmpty() -> it.copy(slug = page.slug)
                else -> it
            }
        }))
    }) { Text("Зробити головною") }
    if (errorMessage.isNotEmpty()) Text(errorMessage)
    for (i in 0..page.blocks.size) {
        AddBlock { kind -> blocks(page.blocks.toMutableList().apply { add(i, Block(kind)) }) }
        val block = page.blocks.getOrNull(i) ?: continue
        fun update(value: Block) = blocks(page.blocks.toMutableList().apply { set(i, value) })
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                OutlinedTextField(block.text, { update(block.copy(text = it)) }, label = { Text(block.kind.label) },
                    supportingText = if (block.kind == Kind.Text) {
                        { Text("**жирний** та *курсив*") }
                    } else null)
                if (block.kind == Kind.Link) OutlinedTextField(block.url, { update(block.copy(url = it)) }, label = { Text("URL") })
                if (block.kind == Kind.Photo || block.kind == Kind.Gallery) {
                    block.images.filter(::isMediaName).forEach { image ->
                        EditablePhoto(File(store.media, image), block.text) {
                            pick(page.id, block.id, image)
                            picker.launch("image/*")
                        }
                        TextButton({ update(block.copy(images = block.images - image)) }) { Text("Видалити фото") }
                    }
                    TextButton({ pick(page.id, block.id); picker.launch("image/*") }) { Text("Вибрати фото") }
                }
                Row {
                    TextButton({ blocks(page.blocks.moved(i, -1)) }, enabled = i > 0) { Text("↑") }
                    TextButton({ blocks(page.blocks.moved(i, 1)) }, enabled = i < page.blocks.lastIndex) { Text("↓") }
                    TextButton({ blocks(page.blocks.toMutableList().apply { add(i + 1, block.duplicate()) }) }) { Text("Копія") }
                    TextButton({ blocks(page.blocks.toMutableList().apply { removeAt(i) }) }) { Text("Видалити") }
                }
            }
        }
    }
    if (gallery) AlertDialog(
        onDismissRequest = { gallery = false },
        title = { Text("Вибрати дизайн") },
        text = {
            Column {
                Design.entries.forEach { design ->
                    OutlinedButton({ gallery = false; preview = design }, modifier = Modifier.fillMaxWidth()) {
                        val accent = Color(android.graphics.Color.parseColor(design.accent))
                        Column(Modifier.size(54.dp, 34.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.fillMaxWidth().height(8.dp).background(accent))
                            Box(Modifier.fillMaxWidth(if (design == Design.Card) .55f else .85f).height(5.dp).background(accent.copy(alpha = .45f)))
                            Box(Modifier.fillMaxWidth(if (design == Design.Portfolio) .9f else .65f).height(5.dp).background(accent.copy(alpha = .25f)))
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(design.label, Modifier.weight(1f))
                        if (draft.design == design) Text("Вибрано")
                    }
                }
            }
        },
        confirmButton = { TextButton({ gallery = false }) { Text("Закрити") } },
    )
    Text("Оформлення", style = MaterialTheme.typography.titleLarge)
    val style = draft.styles[draft.design] ?: Style()
    OutlinedTextField(style.accent, { edit(draft.copy(styles = draft.styles + (draft.design to style.copy(accent = it)))) },
        label = { Text("Колір, наприклад #315f50") })
    listOf("system-ui", "Georgia", "monospace").forEach { font ->
        TextButton({ edit(draft.copy(styles = draft.styles + (draft.design to style.copy(font = font)))) }) { Text(font) }
    }
    Toggle("Показувати лічильник на сайті", draft.counter) { edit(draft.copy(counter = it)) }

    preview?.let { design ->
        AlertDialog(onDismissRequest = { preview = null },
            title = { Text(design.label) },
            text = {
                Column {
                    Toggle("Широкий перегляд", wide) { wide = it }
                    Preview(store, draft.copy(design = design), page, wide)
                }
            },
            confirmButton = { TextButton({ edit(draft.copy(design = design)); preview = null }) { Text("Застосувати до чернетки") } },
            dismissButton = { TextButton({ preview = null }) { Text("Закрити") } })
    }
}

@Composable
private fun EditablePhoto(file: File, description: String, replace: () -> Unit) {
    val bitmap by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(file.path) }
    }
    bitmap?.let {
        Image(it.asImageBitmap(), description.ifBlank { "Замінити фото" },
            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp).clickable(onClick = replace))
    }
}

@Composable
private fun Preview(store: SiteStore, draft: Draft, page: Page, wide: Boolean) {
    val origin = "https://preview.invalid/"
    val html = SiteHtml.render(draft, page, "${origin}media/", preview = true)
    AndroidView(factory = { context ->
        WebView(context).apply {
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            settings.javaScriptEnabled = false
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                    val url = request.url
                    val parts = url.pathSegments
                    val name = parts.getOrNull(1)
                    if (request.method == "GET" && url.scheme == "https" && url.authority == "preview.invalid" &&
                        parts.size == 2 && parts[0] == "media" && name != null && isMediaName(name)
                    ) {
                        val stream = runCatching { File(store.media, name).inputStream() }.getOrNull()
                        if (stream != null) return WebResourceResponse("image/png", null, stream)
                    }
                    return WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), null)
                }
            }
        }
    }, modifier = Modifier.fillMaxWidth().height(230.dp), onReset = null, onRelease = { it.destroy() }, update = { web ->
        web.settings.useWideViewPort = wide
        web.settings.loadWithOverviewMode = wide
        val content = if (wide) html.replace("width=device-width", "width=1024") else html
        web.loadDataWithBaseURL(origin, content, "text/html", "utf-8", null)
    })
}

@Composable
private fun AddBlock(add: (Kind) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton({ expanded = true }) { Text("Додати блок") }
        DropdownMenu(expanded, { expanded = false }) {
            Kind.entries.forEach { kind ->
                DropdownMenuItem({ Text(kind.label) }, { expanded = false; add(kind) })
            }
        }
    }
}

private fun <T> List<T>.moved(index: Int, offset: Int): List<T> =
    toMutableList().apply { add(index + offset, removeAt(index)) }
