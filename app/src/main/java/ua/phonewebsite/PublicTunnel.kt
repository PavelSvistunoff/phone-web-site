package ua.phonewebsite

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.ngrok.Http
import com.ngrok.Session
import java.net.URL
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import java.util.concurrent.atomic.AtomicReference
import java.time.Duration
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class TunnelToken(context: Context) {
    private val preferences = context.getSharedPreferences("tunnel", Context.MODE_PRIVATE)

    fun save(token: String) {
        if (token.isBlank()) {
            check(preferences.edit().remove("token").commit())
            return
        }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val data = cipher.iv + cipher.doFinal(token.trim().toByteArray())
        check(preferences.edit().putString("token", Base64.encodeToString(data, Base64.NO_WRAP)).commit())
    }

    fun read(): String? {
        val encoded = preferences.getString("token", null) ?: return null
        val data = Base64.decode(encoded, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data.copyOfRange(0, 12)))
        return cipher.doFinal(data.copyOfRange(12, data.size)).decodeToString()
    }

    private fun key(): SecretKey {
        val alias = "ngrok-token"
        val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        return (keystore.getKey(alias, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .build())
                generateKey()
            }
    }
}

data class TunnelState(val message: String = "", val url: String = "")

suspend fun runTunnel(token: String, update: (TunnelState) -> Unit) = withContext(Dispatchers.IO) {
    var errorCode: String? = null
    repeat(5) { attempt ->
        ensureActive()
        update(TunnelState(if (attempt == 0) "Підключення ngrok" else "Перепідключення ngrok"))
        try {
            val address = AtomicReference("")
            val heartbeat = object : Session.HeartbeatHandler {
                override fun heartbeat(durationMs: Long) {
                    address.get().takeIf(String::isNotEmpty)?.let {
                        update(TunnelState("Публічний доступ увімкнено", it))
                    }
                }

                override fun timeout() {
                    update(TunnelState("Перепідключення ngrok"))
                }
            }
            Session.withAuthtoken(token)
                .heartbeatInterval(Duration.ofSeconds(10))
                .heartbeatTolerance(Duration.ofSeconds(20))
                .heartbeatHandler(heartbeat).connect().use { session ->
                ensureActive()
                session.httpEndpoint().scheme(Http.Scheme.HTTPS)
                    .forward(URL("http://127.0.0.1:${SiteServer.PORT}")).use { endpoint ->
                        ensureActive()
                        address.set(endpoint.url)
                        update(TunnelState("Публічний доступ увімкнено", endpoint.url))
                        awaitCancellation()
                    }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: LinkageError) {
            update(TunnelState("SDK ngrok недоступний для цього пристрою"))
            return@withContext
        } catch (error: Exception) {
            ensureActive()
            val causes = generateSequence<Throwable>(error) { cause -> cause.cause?.takeUnless { it === cause } }
                .take(8).toList()
            if (causes.any { it is LinkageError }) {
                update(TunnelState("SDK ngrok недоступний для цього пристрою"))
                return@withContext
            }
            errorCode = causes.firstNotNullOfOrNull { cause ->
                Regex("ERR_NGROK_\\d+").find(cause.message.orEmpty())?.value
            }
            if (errorCode in setOf("ERR_NGROK_105", "ERR_NGROK_107", "ERR_NGROK_121")) {
                update(TunnelState("ngrok відхилив підключення ($errorCode). Перевірте токен і вимоги облікового запису"))
                return@withContext
            }
            if (attempt < 4) delay(1000L shl attempt)
        }
    }
    val detail = errorCode?.let { " ($it)" }.orEmpty()
    update(TunnelState("Не вдалося підключити ngrok$detail. Перевірте токен і підключення до інтернету"))
}
