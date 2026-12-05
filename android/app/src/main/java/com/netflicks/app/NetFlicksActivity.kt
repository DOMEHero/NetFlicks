package com.netflicks.app

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.io.ByteArrayInputStream
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Phone entry point for the original NetFlicks web application.
 *
 * The React/Next frontend is bundled under assets/netflicks-web.  API requests
 * that used to go to a NetFlicks server are handled by Android here, so the app
 * can search configured feeds and open details without a Vercel/LAN backend.
 * Media playback remains the browser player in the foreground and is handed
 * to BackgroundPlaybackService when the activity is paused or the screen is
 * locked.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class NetFlicksActivity : ComponentActivity() {
    companion object {
        private const val TAG = "NetFlicksLocal"
        private const val APP_URL = "https://appassets.androidplatform.net/index.html"
        private const val APP_ORIGIN = "https://appassets.androidplatform.net"
        private const val PREFS = "netflicks_tv_settings"
        private const val PREF_BACKGROUND_AUDIO = "background_audio"
    }

    private lateinit var webView: WebView
    private var documentScript: androidx.webkit.ScriptHandler? = null
    private var suspendedPage: String? = null
    private var pendingRestore: JSONObject? = null
    private var lastPlayback: JSONObject? = null
    private val playlistCache = linkedMapOf<String, String>()
    private val sourceRegistry = ConcurrentHashMap<String, NativeCatalog.Source>()
    private val requests: ExecutorService = Executors.newFixedThreadPool(6)
    private val assetLoader by lazy {
        WebViewAssetLoader.Builder()
            .addPathHandler("/", NetFlicksAssetHandler())
            .build()
    }
    private val localAssets by lazy { NetFlicksAssetHandler() }
    private val backgroundPlayerScript by lazy {
        assets.open("playlist-filter.js").bufferedReader().use { it.readText() } +
            "\n" + assets.open("background-player.js").bufferedReader().use { it.readText() }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        webView = WebView(this)
        setContentView(webView)
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = false
            allowContentAccess = false
            loadWithOverviewMode = false
            useWideViewPort = true
            cacheMode = android.webkit.WebSettings.LOAD_DEFAULT
            mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }
        webView.addJavascriptInterface(AndroidBridge(), "NetFlicksAndroid")
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? =
                intercept(request.url, request.requestHeaders) ?: super.shouldInterceptRequest(view, request)

            @Deprecated("Deprecated in Java")
            override fun shouldInterceptRequest(view: WebView, url: String): WebResourceResponse? =
                intercept(Uri.parse(url)) ?: super.shouldInterceptRequest(view, url)

            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                if (url.startsWith(APP_ORIGIN)) {
                    view.evaluateJavascript(pageScript(), null)
                }
            }

            override fun onPageFinished(view: WebView, url: String) {
                super.onPageFinished(view, url)
                if (!url.startsWith(APP_ORIGIN)) return
                view.evaluateJavascript(pageScript(), null)
                val restore = pendingRestore
                if (restore != null && restore.optString("page") == url) {
                    view.evaluateJavascript("window.__netflicksRestore?.(${restore});", null)
                    pendingRestore = null
                }
            }

        }
        installDocumentScript()
        webView.loadUrl(APP_URL)
    }

    private fun intercept(uri: Uri, requestHeaders: Map<String, String>): WebResourceResponse? {
        if (uri.host == "appassets.androidplatform.net" && uri.path == "/api/proxy") {
            // Hls.js uses XMLHttpRequest for proxied manifests.  A JavaScript
            // fetch override cannot see those requests, so serve this one API
            // route through the same native bridge used by fetch().
            val headers = JSONObject(requestHeaders as Map<*, *>).toString()
            val envelope = runCatching {
                JSONObject(AndroidBridge().request(uri.toString(), "GET", "", headers))
            }.getOrNull() ?: return null
            val responseHeaders = linkedMapOf<String, String>()
            envelope.optJSONObject("headers")?.let { supplied ->
                supplied.keys().forEach { key -> responseHeaders[key] = supplied.optString(key) }
            }
            responseHeaders["Access-Control-Allow-Origin"] = APP_ORIGIN
            responseHeaders["Cache-Control"] = "no-store"
            val status = envelope.optInt("status", 502)
            val body = envelope.optString("body").toByteArray(Charsets.UTF_8)
            val contentType = responseHeaders["Content-Type"]?.substringBefore(';')
                ?.ifBlank { null } ?: "application/octet-stream"
            val encoding = if (contentType.startsWith("text/") || contentType.contains("json") ||
                contentType.contains("mpegurl") || contentType.contains("javascript") || contentType.contains("xml")) "UTF-8" else null
            return WebResourceResponse(contentType, encoding, status, if (status in 200..399) "OK" else "Proxy error",
                responseHeaders, ByteArrayInputStream(body))
        }
        if (uri.host == "appassets.androidplatform.net") {
            // WebViewAssetLoader normally requires a non-root path prefix.  We
            // handle the root mapping explicitly so the generated Next assets
            // remain available through the appassets origin.
            return localAssets.handle(uri.path.orEmpty().trimStart('/'))
        }
        return assetLoader.shouldInterceptRequest(uri)
    }

    private fun intercept(uri: Uri): WebResourceResponse? = intercept(uri, emptyMap())

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent ?: return
        if (intent.getBooleanExtra("open_player", false)) webView.loadUrl(APP_URL)
    }

    override fun onResume() {
        super.onResume()
        webView.onResume()
        webView.resumeTimers()
        val service = BackgroundPlaybackService.active
        val snapshot = service?.snapshot() ?: pendingRestore
        if (snapshot != null && suspendedPage != null) {
            pendingRestore = snapshot
            service?.releaseForWeb()
            webView.loadUrl(suspendedPage ?: APP_URL)
            suspendedPage = null
        }
    }

    override fun onPause() {
        val snapshot = lastPlayback
        val canBackground = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean(PREF_BACKGROUND_AUDIO, true)
        if (!isChangingConfigurations && canBackground && snapshot?.optBoolean("playing") == true
            && webView.url?.startsWith(APP_ORIGIN) == true) {
            snapshot.put("playlists", JSONObject(playlistCache as Map<*, *>))
            pendingRestore = snapshot
            suspendedPage = webView.url
            try {
                val start = Intent(this, BackgroundPlaybackService::class.java)
                    .setAction(BackgroundPlaybackService.START)
                    .putExtra("state", snapshot.toString())
                androidx.core.content.ContextCompat.startForegroundService(this, start)
                webView.stopLoading()
                webView.loadUrl("about:blank")
                lastPlayback = null
            } catch (error: Exception) {
                Log.w(TAG, "Unable to start background playback", error)
                pendingRestore = null
                suspendedPage = null
            }
        }
        webView.onPause()
        webView.pauseTimers()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }

    override fun onDestroy() {
        documentScript?.remove()
        webView.destroy()
        requests.shutdownNow()
        super.onDestroy()
    }

    private fun installDocumentScript() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) return
        documentScript?.remove()
        documentScript = WebViewCompat.addDocumentStartJavaScript(webView, pageScript(), setOf(APP_ORIGIN))
    }

    /** Install the API bridge and the same background-player hook used by the TV shell. */
    private fun pageScript(): String = bridgeScript() + "\n" + backgroundPlayerScript

    private fun bridgeScript(): String = """
        (() => {
          if (window.__netflicksAndroidBridge) return;
          window.__netflicksAndroidBridge = true;
          window.NetFlicksBackground = window.NetFlicksBackground || {
            postMessage: value => window.NetFlicksAndroid.postMessage(String(value))
          };
          const nativeFetch = window.fetch.bind(window);
          const shouldUseNative = (url, init) => {
            if (url.origin === location.origin && url.pathname.startsWith('/api/')) return true;
            if (url.origin === location.origin) return false;
            const headers = init?.headers || {};
            const accept = typeof headers === 'object' ? (headers.Accept || headers.accept || '') : '';
            return /application\/json/i.test(String(accept)) || /(?:\.json|\/tv$|api\.php)/i.test(url.pathname);
          };
          window.fetch = function(input, init = {}) {
            const url = new URL(typeof input === 'string' ? input : input.url, location.href);
            if (!shouldUseNative(url, init)) return nativeFetch(input, init);
            const method = init.method || (typeof input === 'object' && input.method) || 'GET';
            const body = init.body || '';
            const headers = init.headers || {};
            return Promise.resolve().then(() => {
              const envelope = JSON.parse(window.NetFlicksAndroid.request(url.href, method, String(body), JSON.stringify(headers)));
              return new Response(envelope.body || '', {
                status: envelope.status || 200,
                headers: envelope.headers || { 'Content-Type': 'application/json' }
              });
            });
          };
        })();
    """.trimIndent()

    private inner class AndroidBridge {
        @JavascriptInterface
        fun postMessage(payload: String) {
            runOnUiThread { receivePlaybackMessage(payload) }
        }

        @JavascriptInterface
        fun setBackgroundAudioEnabled(enabled: Boolean) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                .putBoolean(PREF_BACKGROUND_AUDIO, enabled).apply()
            if (!enabled) BackgroundPlaybackService.active?.releaseForWeb()
        }

        @JavascriptInterface
        fun isBackgroundAudioEnabled(): Boolean = getSharedPreferences(PREFS, MODE_PRIVATE)
            .getBoolean(PREF_BACKGROUND_AUDIO, true)

        @JavascriptInterface
        fun request(url: String, _method: String, body: String, headersJson: String): String {
            return try {
                val uri = Uri.parse(url)
                val path = uri.path.orEmpty()
                when {
                    path == "/api/auth" -> jsonEnvelope(200, "{\"hasAuth\":false,\"persistSession\":false,\"loginMode\":\"none\"}")
                    path == "/api/auth/session" -> jsonEnvelope(200, "{\"authenticated\":false,\"session\":null}")
                    path == "/api/config" -> jsonEnvelope(200, "{\"subscriptionSources\":\"\"}")
                    path == "/api/search-parallel" -> searchEnvelope(body)
                    path == "/api/detail" -> detailEnvelope(uri)
                    path == "/api/probe-resolution" -> probeEnvelope(body)
                    path == "/api/douban/recommend" || path == "/api/douban/tags" ->
                        jsonEnvelope(200, "{\"success\":true,\"data\":[]}")
                    path == "/api/ping" -> jsonEnvelope(200, "{\"ok\":true}")
                    path == "/api/proxy" -> proxyEnvelope(uri, headersJson)
                    uri.scheme == "http" || uri.scheme == "https" -> {
                        val response = httpGet(uri.toString(), headersJson)
                        jsonEnvelope(response.first, response.second, response.third)
                    }
                    else -> jsonEnvelope(404, "{\"error\":\"Not found\"}")
                }
            } catch (error: Exception) {
                Log.w(TAG, "Bridge request failed: $url", error)
                jsonEnvelope(500, JSONObject().put("error", error.message ?: "Request failed").toString())
            }
        }
    }

    private fun searchEnvelope(body: String): String {
        val input = JSONObject(body)
        val query = input.optString("query").trim()
        val page = input.optInt("page", 1).coerceAtLeast(1)
        val configs = input.optJSONArray("sources") ?: JSONArray()
        val sources = (0 until configs.length()).mapNotNull { index ->
            val config = configs.optJSONObject(index) ?: return@mapNotNull null
            NativeCatalog.sourceFromConfig(config)?.also { sourceRegistry[it.id] = it }
        }
        Log.d(TAG, "search '$query' page=$page sources=${sources.size}")
        val events = StringBuilder()
        events.append(sse(JSONObject().put("type", "start").put("totalSources", sources.size)))
        val futures = sources.map { source ->
            CompletableFuture.supplyAsync({
                val start = System.currentTimeMillis()
                runCatching { NativeCatalog.searchRaw(source, query, page) }
                    .map { Triple(source, System.currentTimeMillis() - start, it) }
                    .getOrElse { Triple(source, -1L, emptyList()) }
            }, requests)
        }
        var completed = 0
        var total = 0
        futures.forEach { future ->
            val (source, latency, rows) = future.join()
            completed++
            if (rows.isNotEmpty()) {
                val videos = JSONArray()
                rows.forEach { row ->
                    videos.put(JSONObject(row.toString())
                        .put("source", source.id)
                        .put("sourceName", source.name)
                        .put("sourceDisplayName", source.name)
                        .put("latency", latency.coerceAtLeast(0)))
                }
                total += rows.size
                events.append(sse(JSONObject().put("type", "videos").put("videos", videos)
                    .put("source", source.id).put("completedSources", completed)
                    .put("totalSources", sources.size).put("latency", latency.coerceAtLeast(0))))
            }
            events.append(sse(JSONObject().put("type", "progress").put("completedSources", completed)
                .put("totalSources", sources.size).put("totalVideosFound", total)))
        }
        events.append(sse(JSONObject().put("type", "complete").put("totalVideosFound", total)
            .put("totalSources", sources.size).put("maxPageCount", 1)))
        return envelope(200, events.toString(), "text/event-stream")
    }

    private fun probeEnvelope(body: String): String {
        val videos = JSONObject(body).optJSONArray("videos") ?: JSONArray()
        val stream = buildString {
            for (index in 0 until videos.length()) {
                val video = videos.optJSONObject(index) ?: continue
                append(sse(JSONObject().put("id", video.opt("id")).put("source", video.optString("source"))
                    .put("episodeIndex", video.optInt("episodeIndex", 0)).put("resolution", JSONObject.NULL)))
            }
            append(sse(JSONObject().put("done", true)))
        }
        return envelope(200, stream, "text/event-stream")
    }

    private fun detailEnvelope(uri: Uri): String {
        val sourceId = uri.getQueryParameter("source").orEmpty()
        val id = uri.getQueryParameter("id").orEmpty()
        val source = sourceRegistry[sourceId]
            ?: return jsonEnvelope(400, JSONObject().put("success", false).put("error", "Unknown source").toString())
        val item = NativeCatalog.detailRaw(source, id)
            ?: return jsonEnvelope(404, JSONObject().put("success", false).put("error", "Video not found").toString())
        val groups = item.optString("vod_play_url").split("$$$")
        val formats = item.optString("vod_play_from").split("$$$")
        val preferred = formats.indexOfFirst { it.contains("m3u8", true) }.takeIf { it >= 0 } ?: 0
        val episodeText = groups.getOrNull(preferred).orEmpty()
        val episodes = JSONArray()
        episodeText.split('#').forEachIndexed { index, entry ->
            val parts = entry.split('$', limit = 2)
            val address = NativeCatalog.address(parts.lastOrNull().orEmpty()) ?: return@forEachIndexed
            episodes.put(JSONObject().put("name", parts.firstOrNull()?.takeIf { parts.size > 1 && it.isNotBlank() }
                ?: "第 ${index + 1} 集").put("url", address.toString()).put("index", index))
        }
        val data = JSONObject(item.toString()).put("source", source.id)
            .put("source_code", formats.getOrNull(preferred).orEmpty()).put("episodes", episodes)
        return jsonEnvelope(200, JSONObject().put("success", true).put("data", data).toString())
    }

    private fun proxyEnvelope(uri: Uri, headers: String): String {
        val target = uri.getQueryParameter("url")
            ?: return jsonEnvelope(400, "{\"error\":\"Missing URL parameter\"}")
        return runCatching {
            val response = httpGet(target, headers)
            jsonEnvelope(response.first, response.second, response.third)
        }.getOrElse { jsonEnvelope(502, JSONObject().put("error", it.message ?: "Proxy failed").toString()) }
    }

    private fun httpGet(url: String, headersJson: String): Triple<Int, String, String> {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 15_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 NetFlicks-Android")
            runCatching { JSONObject(headersJson) }.getOrNull()?.keys()?.forEach { key ->
                val value = JSONObject(headersJson).optString(key)
                if (key.equals("accept", true) || key.equals("referer", true)) connection.setRequestProperty(key, value)
            }
            val status = connection.responseCode
            val stream = if (status in 200..399) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText().take(4_000_000) }.orEmpty()
            return Triple(status, text, connection.contentType ?: "application/json")
        } finally {
            connection.disconnect()
        }
    }

    private fun receivePlaybackMessage(payload: String) {
        runCatching {
            val snapshot = JSONObject(payload)
            if (snapshot.optString("type") == "playlist") {
                if (origin(snapshot.optString("page")) == APP_ORIGIN && snapshot.optString("content").length <= 120_000) {
                    val playlistUrl = unwrapLocalProxy(Uri.parse(snapshot.optString("url"))).toString()
                    playlistCache[playlistUrl] = snapshot.optString("content")
                    while (playlistCache.values.sumOf { it.length } > 120_000) playlistCache.remove(playlistCache.keys.first())
                }
                return
            }
            val page = snapshot.optString("page")
            val stream = unwrapLocalProxy(Uri.parse(snapshot.optString("url")))
            if (page.startsWith(APP_ORIGIN) && stream.scheme in listOf("http", "https") && !stream.host.isNullOrBlank()) {
                // Media3 cannot open the WebView's appassets origin.  When
                // NetFlicks has switched to its local proxy, hand the original
                // stream URL to the native player instead.
                snapshot.put("url", stream.toString())
                lastPlayback = snapshot
                if (snapshot.optBoolean("playing")) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    private fun unwrapLocalProxy(uri: Uri): Uri {
        if (uri.host != "appassets.androidplatform.net" || uri.path != "/api/proxy") return uri
        return uri.getQueryParameter("url")?.let { Uri.parse(it) } ?: uri
    }

    private fun sse(value: JSONObject): String = "data: ${value}\n\n"

    private fun envelope(status: Int, body: String, contentType: String): String = JSONObject()
        .put("status", status).put("body", body).put("headers", JSONObject().put("Content-Type", contentType)).toString()

    private fun jsonEnvelope(status: Int, body: String, contentType: String = "application/json"): String =
        envelope(status, body, contentType)

    private fun origin(url: String): String {
        val uri = Uri.parse(url)
        return "${uri.scheme}://${uri.host}" + if (uri.port == -1) "" else ":${uri.port}"
    }

    private inner class NetFlicksAssetHandler : WebViewAssetLoader.PathHandler {
        override fun handle(path: String): WebResourceResponse? {
            val clean = path.trimStart('/').replace("..", "")
            val candidates = buildList {
                add(clean)
                if (clean.isBlank() || clean.endsWith('/')) add(clean + "index.html")
                if (!clean.contains('.')) {
                    add("$clean.html")
                    add("$clean/index.html")
                }
            }.distinct()
            val opened = candidates.firstNotNullOfOrNull { candidate ->
                runCatching { assets.open("netflicks-web/${candidate.trimStart('/')}") }.getOrNull()
            } ?: return null
            val extension = candidates.first { candidate -> candidate.endsWith(".html") || candidate.endsWith(".${candidate.substringAfterLast('.', "")}") }
                .substringAfterLast('.', "")
            val detectedMime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(extension)
                ?: when (extension) {
                    "js" -> "application/javascript"
                    "css" -> "text/css"
                    "json" -> "application/json"
                    "svg" -> "image/svg+xml"
                    else -> "application/octet-stream"
                }
            val mime = if (extension == "js") "application/javascript" else detectedMime
            return WebResourceResponse(mime, if (mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") || mime.contains("svg")) "UTF-8" else null, opened)
        }
    }
}
