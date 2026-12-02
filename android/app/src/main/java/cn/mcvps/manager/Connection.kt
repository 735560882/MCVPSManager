package cn.mcvps.manager

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Url

const val DEFAULT_URL = "https://your-server.example.com"
private const val ALIAS = "mcvps-admin-v1"

internal class Credentials(val url: String, val secret: String)

internal class Settings(context: Context) {
    val prefs = context.getSharedPreferences("mcvps", Context.MODE_PRIVATE)
    val url get() = prefs.getString("url", DEFAULT_URL) ?: DEFAULT_URL
    private fun store() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }

    fun load(): Credentials? = runCatching {
        val encoded = prefs.getString("credentials", null) ?: return null
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        val key = store().getKey(ALIAS, null) as SecretKey
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, packed.copyOfRange(0, 12)))
        cipher.updateAAD(url.toByteArray())
        Credentials(url, String(cipher.doFinal(packed.copyOfRange(12, packed.size)), Charsets.UTF_8))
    }.getOrNull()

    fun save(credentials: Credentials) {
        val key = (store().getKey(ALIAS, null) as? SecretKey)
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
                generateKey()
            }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key)
        cipher.updateAAD(credentials.url.toByteArray())
        val encoded = Base64.encodeToString(cipher.iv + cipher.doFinal(credentials.secret.toByteArray()), Base64.NO_WRAP)
        check(prefs.edit().putString("url", credentials.url).putString("credentials", encoded).commit())
    }

    fun clear() {
        prefs.edit().remove("credentials").apply()
        store().deleteEntry(ALIAS)
    }

    fun thresholds() = Thresholds(
        prefs.getInt("cpu", 85), prefs.getInt("seconds", 120),
        prefs.getInt("ram", 90), prefs.getInt("disk", 90),
        prefs.getInt("bandwidth", 80)
    )
}

internal data class Thresholds(val cpu: Int, val seconds: Int, val ram: Int, val disk: Int, val bandwidth: Int) {
    val query get() = "cpu_threshold=$cpu&cpu_seconds=$seconds"
}

internal interface Rest {
    @GET suspend fun get(@Url path: String): Response<ResponseBody>
    @POST suspend fun post(@Url path: String, @Body body: RequestBody): Response<ResponseBody>
}

internal class ApiException(val status: Int, message: String) : Exception(message)

internal class ServerApi(credentials: Credentials) {
    private val root = normalize(credentials.url)
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false)
        .connectTimeout(10, TimeUnit.SECONDS).readTimeout(110, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val request = chain.request().newBuilder()
                .header("Authorization", "Bearer ${credentials.secret}").build()
            chain.proceed(request)
        }.build()
    private val rest = Retrofit.Builder().baseUrl(root).client(client).build().create(Rest::class.java)

    suspend fun get(path: String): String = unwrap(rest.get("api/v1/$path"))
    suspend fun post(path: String, field: String, value: String): String {
        val body = JSONObject().put(field, value).toString().toRequestBody("application/json".toMediaType())
        return unwrap(rest.post("api/v1/$path", body))
    }

    private fun unwrap(response: Response<ResponseBody>): String {
        if (response.isSuccessful) return requireNotNull(response.body()).use { it.string() }
        val raw = response.errorBody()?.use { it.string() }
        val detail = runCatching { JSONObject(raw.orEmpty()).getString("detail") }.getOrNull()
        throw ApiException(response.code(), detail ?: "API 请求失败（HTTP ${response.code()}）")
    }

    fun live(thresholds: Thresholds, logs: Boolean, limit: Int) = callbackFlow {
        val request = Request.Builder().url("${root}api/v1/live?${thresholds.query}&logs=$logs&limit=$limit").build()
        val socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { JSONObject(text) }.onSuccess { trySend(it) }.onFailure { close(it) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: okhttp3.Response?) {
                close(response?.let { ApiException(it.code, "实时连接被拒绝（HTTP ${it.code}）") } ?: t)
            }
        })
        awaitClose { socket.cancel() }
    }

    companion object {
        fun normalize(input: String): String {
            val url = input.trim().toHttpUrlOrNull()
            require(url != null && url.isHttps && url.username.isEmpty() && url.password.isEmpty()
                && url.encodedPath == "/" && url.query == null && url.fragment == null) {
                "请输入 HTTPS 服务地址，例如 https://your-server.example.com"
            }
            return url.toString()
        }
    }
}

internal fun errorMessage(error: Throwable): String = when (error) {
    is ApiException -> error.message.orEmpty()
    is javax.net.ssl.SSLException -> "HTTPS 验证失败，请检查证书、主机名与手机时间"
    is IllegalArgumentException -> error.message ?: "输入无效"
    else -> "无法连接或处理服务器响应，请检查网络和 API 服务"
}
