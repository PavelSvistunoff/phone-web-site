package ua.phonewebsite

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.CancellationException
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

class MainActivity : ComponentActivity() {
    private val store by lazy { SiteStore.get(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { Website(store) } }
    }
}

@Composable
private fun Website(store: SiteStore) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by SiteService.status.collectAsState()
    var loaded by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(Draft()) }
    var publication by remember { mutableStateOf(Publication()) }
    val metrics by store.metrics.collectAsState(initial = emptyList())
    val draftSaveFailed by store.draftSaveFailed.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    val access = remember { context.getSharedPreferences("access", android.content.Context.MODE_PRIVATE) }
    var lan by remember { mutableStateOf(access.getBoolean(SiteService.LAN, false)) }
    var public by remember { mutableStateOf(access.getBoolean(SiteService.PUBLIC, false)) }
    var privateAccess by remember { mutableStateOf(access.getBoolean(SiteService.PRIVATE, false)) }
    var tokenDialog by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var publishing by remember { mutableStateOf(false) }
    val undo = remember { mutableStateListOf<Draft>() }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(store) {
        try {
            val documents = withContext(Dispatchers.IO) { store.draft() to store.publication() }
            draft = documents.first
            publication = documents.second
            loaded = true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            message = "Не вдалося відкрити дані сайту. Закрийте застосунок і спробуйте знову."
        }
    }

    fun edit(next: Draft) {
        if (draft == next) return
        undo.add(draft)
        if (undo.size > 50) undo.removeAt(0)
        draft = next
        store.saveDraft(next)
    }
    fun publish(restore: Boolean = false) {
        val snapshot = draft
        publishing = true
        scope.launch {
            try {
                publication = withContext(Dispatchers.IO) {
                    if (restore) store.restore() else store.publish(snapshot)
                    store.publication()
                }
                message = if (restore) "Версію відновлено" else "Сайт опубліковано"
            } catch (error: CancellationException) {
                throw error
            } catch (error: IllegalArgumentException) {
                message = error.message.orEmpty()
            } catch (_: Exception) {
                message = "Не вдалося підготувати публікацію"
            } finally {
                publishing = false
            }
        }
    }
    val service = Intent(context, SiteService::class.java)

    fun start(reloadTunnel: Boolean = false) {
        try {
            context.startForegroundService(Intent(service)
                .putExtra(SiteService.LAN, lan)
                .putExtra(SiteService.PUBLIC, public)
                .putExtra(SiteService.PRIVATE, privateAccess)
                .putExtra(SiteService.RELOAD_TUNNEL, reloadTunnel))
        } catch (_: IllegalStateException) {
            message = "Не вдалося запустити сервер. Відкрийте застосунок і спробуйте знову."
        } catch (_: SecurityException) {
            message = "Android не дозволив запустити сервер."
        }
    }
    fun accessChanged(key: String, enabled: Boolean) {
        access.edit().putBoolean(key, enabled).apply()
        if (status.address.isNotEmpty()) start()
    }

    Scaffold { padding ->
        Column(Modifier.padding(padding).padding(top = 12.dp)) {
            TabRow(tab) {
                listOf("Сайт", "Редактор", "Аналітика").forEachIndexed { index, title ->
                    Tab(tab == index, { tab = index }, text = { Text(title) })
                }
            }
            key(tab) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (message.isNotEmpty()) Text(message)
                    if (draftSaveFailed) Text("Не вдалося зберегти чернетку")
                    if (!loaded) {
                        if (message.isEmpty()) CircularProgressIndicator()
                    } else when (tab) {
                        0 -> {
                            Text("Сайт на телефоні", style = MaterialTheme.typography.headlineMedium)
                            Toggle("Сайт увімкнено", status.address.isNotEmpty()) {
                                if (it) {
                                    if (publication.active.isEmpty()) {
                                        message = "Спочатку опублікуйте чернетку"
                                        tab = 1
                                    } else {
                                        start()
                                        notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                } else context.stopService(service)
                            }
                            Toggle("Доступ із локальної мережі", lan) {
                                lan = it
                                accessChanged(SiteService.LAN, it)
                            }
                            Toggle("Приватний доступ через Tailscale", privateAccess) {
                                privateAccess = it
                                accessChanged(SiteService.PRIVATE, it)
                            }
                            Toggle("Публічний доступ через ngrok", public) {
                                public = it
                                accessChanged(SiteService.PUBLIC, it)
                            }
                            OutlinedButton({ tokenDialog = true }) { Text("Налаштувати токен ngrok") }
                            if (status.tunnel.message.isNotEmpty()) Text(status.tunnel.message)
                            if (status.error.isNotEmpty()) Text(status.error)
                            if (status.address.isNotEmpty()) {
                                SiteAddress("Сайт", status.address, lan && !status.address.contains("127.0.0.1"))
                                if (status.privateAddress.isNotEmpty()) SiteAddress("Tailscale", status.privateAddress, false)
                                if (status.tunnel.url.isNotEmpty()) SiteAddress("Публічний сайт", status.tunnel.url, false)
                            }
                            val today = metrics.filter { it.status == 200 && it.day == LocalDate.now().toString() }.sumOf(Metric::count)
                            Text("Перегляди сьогодні: $today")
                            if (publication.previous.isNotEmpty()) OutlinedButton({ publish(true) }, enabled = !publishing) {
                                Text("Відновити попередню версію")
                            }
                        }
                        1 -> {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button({
                                    val addresses = draft.pages.associate { "/${it.slug}" to it.id }
                                    confirm = publication.routes.any { (path, id) -> addresses[path] != id }
                                    if (!confirm) publish()
                                }, enabled = !publishing) { Text("Опублікувати") }
                                OutlinedButton({
                                    draft = undo.removeAt(undo.lastIndex)
                                    store.saveDraft(draft)
                                }, enabled = undo.isNotEmpty()) { Text("Скасувати правку") }
                            }
                            Editor(store, draft, ::edit) { target, image ->
                                val updated = draft.attachPhoto(target, image)
                                if (updated == null) false else {
                                    edit(updated)
                                    true
                                }
                            }
                        }
                        2 -> Analytics(metrics, status.started)
                    }
                }
            }
        }
    }
    if (tokenDialog) TokenDialog(onDismiss = { tokenDialog = false }) { token ->
        scope.launch {
            try {
                withContext(Dispatchers.IO) { TunnelToken(context).save(token) }
                tokenDialog = false
                message = if (token.isBlank()) "Токен видалено" else "Токен збережено"
                if (status.address.isNotEmpty()) start(reloadTunnel = true)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                message = "Не вдалося зберегти токен"
                tokenDialog = false
            }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Адреси сторінок змінилися") },
        text = { Text("Після публікації старі посилання можуть перестати відкриватися.") },
        confirmButton = { TextButton({ confirm = false; publish() }) { Text("Опублікувати") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Назад") } },
    )
}

@Composable
private fun TokenDialog(onDismiss: () -> Unit, save: (String) -> Unit) {
    var token by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Токен ngrok") },
        text = {
            OutlinedTextField(token, { token = it }, label = { Text("Токен") },
                singleLine = true, visualTransformation = PasswordVisualTransformation())
        },
        confirmButton = { TextButton({ save(token) }, enabled = token.isNotBlank()) { Text("Зберегти") } },
        dismissButton = {
            Row {
                TextButton({ save("") }) { Text("Видалити") }
                TextButton(onDismiss) { Text("Закрити") }
            }
        },
    )
}

@Composable
private fun SiteAddress(label: String, address: String, qr: Boolean) {
    val context = LocalContext.current
    Text("$label · $address")
    OutlinedButton({
        val open = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        runCatching { context.startActivity(open) }
    }) { Text("Відкрити сайт") }
    OutlinedButton({
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, address))
    }) { Text("Копіювати посилання") }
    OutlinedButton({
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, address)
        context.startActivity(Intent.createChooser(send, "Поділитися сайтом"))
    }) { Text("Поділитися") }
    if (qr) {
        val image = remember(address) {
            val matrix = QRCodeWriter().encode(address, BarcodeFormat.QR_CODE, 240, 240)
            val pixels = IntArray(matrix.width * matrix.height) { index ->
                if (matrix.get(index % matrix.width, index / matrix.width)) android.graphics.Color.BLACK
                else android.graphics.Color.WHITE
            }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888).asImageBitmap()
        }
        Image(image, "QR-код сайту", Modifier.size(160.dp))
    }
}

@Composable
internal fun Toggle(title: String, checked: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f))
        Switch(checked, change)
    }
}

@Composable
private fun Analytics(metrics: List<Metric>, started: Long) {
    var days by remember { mutableIntStateOf(7) }
    val today = LocalDate.now()
    val views = metrics.filter { it.status == 200 }
    val dates = (days - 1 downTo 0).map { today.minusDays(it.toLong()).toString() }
    val totals = dates.associateWith { date -> views.filter { it.day == date }.sumOf(Metric::count) }
    Text("Перегляди сторінок", style = MaterialTheme.typography.headlineSmall)
    Text("Сьогодні: ${totals[today.toString()] ?: 0} · За весь час: ${views.sumOf(Metric::count)}")
    Text("Враховуються успішні відкриття сторінок, зокрема оновлення та автоматичні запити.")
    Row {
        TextButton({ days = 7 }) { Text("7 днів") }
        TextButton({ days = 30 }) { Text("30 днів") }
    }
    val maximum = (totals.values.maxOrNull() ?: 0).coerceAtLeast(1)
    totals.forEach { (date, count) ->
        Text("${date.takeLast(5)} · $count")
        LinearProgressIndicator(progress = { count.toFloat() / maximum }, modifier = Modifier.fillMaxWidth())
    }
    Text("Популярні сторінки", style = MaterialTheme.typography.titleLarge)
    views.filter { it.day in dates }.groupBy(Metric::path).mapValues { it.value.sumOf(Metric::count) }
        .entries.sortedByDescending { it.value }.forEach { Text("${it.key} · ${it.value}") }
    var uptime by remember(started) { mutableLongStateOf(0) }
    LaunchedEffect(started) {
        while (started > 0) {
            uptime = (android.os.SystemClock.elapsedRealtime() - started) / 1000
            delay(1000)
        }
    }
    Text("Час роботи: $uptime с")
    Text("404: ${metrics.filter { it.status == 404 }.sumOf(Metric::count)} · 5xx: ${metrics.filter { it.status >= 500 }.sumOf(Metric::count)}")
}
