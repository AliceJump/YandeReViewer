package com.alicejump.yandeviewer.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.concurrent.TimeUnit

class DynamicProxySelector(
    private val channel: TrafficChannel,
    private val settingsProvider: () -> NetworkSettings = { NetworkSettingsManager.settings.value },
    private val systemFallback: ProxySelector? = ProxySelector.getDefault()
) : ProxySelector() {

    override fun select(uri: URI?): List<Proxy> {
        val current = settingsProvider()
        return when (current.effectiveMode(channel)) {
            ProxyMode.DIRECT -> listOf(Proxy.NO_PROXY)
            ProxyMode.SYSTEM -> {
                if (uri == null) {
                    listOf(Proxy.NO_PROXY)
                } else {
                    systemFallback?.select(uri)?.takeIf { it.isNotEmpty() } ?: listOf(Proxy.NO_PROXY)
                }
            }
            ProxyMode.HTTP -> {
                val port = current.port ?: return listOf(Proxy.NO_PROXY)
                listOf(Proxy(Proxy.Type.HTTP, InetSocketAddress(current.host.trim(), port)))
            }
            ProxyMode.SOCKS5 -> {
                val port = current.port ?: return listOf(Proxy.NO_PROXY)
                listOf(Proxy(Proxy.Type.SOCKS, InetSocketAddress(current.host.trim(), port)))
            }
        }
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        if (settingsProvider().effectiveMode(channel) == ProxyMode.SYSTEM) {
            systemFallback?.connectFailed(uri, sa, ioe)
        }
    }
}

object NetworkClient {
    private const val USER_AGENT = "YandeReViewer/Android (https://github.com/AliceJump/YandeReViewer)"
    private const val PROBE_API_URL = "https://yande.re/post.json?limit=1"
    private const val FALLBACK_CDN_URL = "https://assets.yande.re/assets/logo_small-418e8d5ec0229f274edebe4af43b01aa29ed83b715991ba14bb41ba06b5b57b5.png"

    private val userAgentInterceptor = Interceptor { chain ->
        val original = chain.request()
        val builder = original.newBuilder()
        if (original.header("User-Agent").isNullOrBlank()) {
            builder.header("User-Agent", USER_AGENT)
        }
        chain.proceed(builder.build())
    }

    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(DynamicProxySelector(TrafficChannel.API))
            .addInterceptor(userAgentInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    val mediaClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .proxySelector(DynamicProxySelector(TrafficChannel.MEDIA))
            .addInterceptor(userAgentInterceptor)
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(45, TimeUnit.SECONDS)
            .writeTimeout(25, TimeUnit.SECONDS)
            .build()
    }

    fun buildProbeClient(settings: NetworkSettings, channel: TrafficChannel): OkHttpClient {
        val validated = settings.validate()
        return OkHttpClient.Builder()
            .proxySelector(DynamicProxySelector(channel, settingsProvider = { validated }))
            .addInterceptor(userAgentInterceptor)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    fun evictAllConnections() {
        runCatching {
            apiClient.connectionPool.evictAll()
            mediaClient.connectionPool.evictAll()
        }
    }

    data class ProbeResult(
        val success: Boolean,
        val statusCode: Int? = null,
        val elapsedMs: Long = 0L,
        val detail: String = ""
    )

    suspend fun probeApi(settings: NetworkSettings): ProbeResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val client = buildProbeClient(settings, TrafficChannel.API)
            val request = Request.Builder().url(PROBE_API_URL).get().build()
            client.newCall(request).execute().use { response ->
                val elapsed = System.currentTimeMillis() - start
                val bodyPreview = response.body?.string()?.take(512).orEmpty()
                val ok = response.isSuccessful && bodyPreview.trimStart().startsWith("[")
                ProbeResult(
                    success = ok,
                    statusCode = response.code,
                    elapsedMs = elapsed,
                    detail = if (ok) "HTTP ${response.code} (${elapsed}ms)" else "HTTP ${response.code}"
                )
            }
        } catch (e: Exception) {
            ProbeResult(
                success = false,
                elapsedMs = System.currentTimeMillis() - start,
                detail = e.message ?: e.javaClass.simpleName
            )
        }
    }

    suspend fun probeMediaCdn(settings: NetworkSettings): ProbeResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        try {
            val apiProbeClient = buildProbeClient(settings, TrafficChannel.API)
            val previewUrl = runCatching {
                val req = Request.Builder().url(PROBE_API_URL).get().build()
                apiProbeClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val arr = JSONArray(resp.body?.string().orEmpty())
                    if (arr.length() > 0) arr.getJSONObject(0).optString("preview_url").takeIf { it.startsWith("https://") } else null
                }
            }.getOrNull() ?: FALLBACK_CDN_URL

            val mediaProbeClient = buildProbeClient(settings, TrafficChannel.MEDIA)
            val cdnStart = System.currentTimeMillis()
            val cdnReq = Request.Builder()
                .url(previewUrl)
                .header("Range", "bytes=0-1023")
                .get()
                .build()
            mediaProbeClient.newCall(cdnReq).execute().use { response ->
                val elapsed = System.currentTimeMillis() - cdnStart
                // Drain small bounded probe bytes to verify media stream readability
                val bytesRead = response.body?.byteStream()?.use { it.read(ByteArray(1024)) } ?: -1
                val ok = (response.code == 200 || response.code == 206) && bytesRead > 0
                ProbeResult(
                    success = ok,
                    statusCode = response.code,
                    elapsedMs = elapsed,
                    detail = if (ok) "HTTP ${response.code} (${elapsed}ms)" else "HTTP ${response.code}"
                )
            }
        } catch (e: Exception) {
            ProbeResult(
                success = false,
                elapsedMs = System.currentTimeMillis() - start,
                detail = e.message ?: e.javaClass.simpleName
            )
        }
    }
}
