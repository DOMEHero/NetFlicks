package com.netflicks.app

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.HttpURLConnection
import java.net.URL

internal object NativeCatalog {
    data class Source(
        val name: String,
        val endpoint: String,
        val detailEndpoint: String = endpoint,
        val id: String = name,
    )
    data class Title(val id: String, val name: String, val year: String, val source: Source,
        val poster: String, val category: String)
    data class Stream(val title: String, val episode: String, val url: String, val hls: Boolean = false)
    data class Preset(val id: String, val name: String, val url: String)

    val presets = listOf(
        Preset("ew", "NetFlicks sources", "https://raw.githubusercontent.com/rapier15sapper/ew/refs/heads/main/test.json"),
        Preset("qist", "qist", "https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/jsm.json"),
        Preset("gao", "高天流云", "https://raw.githubusercontent.com/gaotianliuyun/gao/master/js.json"),
        Preset("fty", "饭太硬", "http://www.xn--sss604efuw.cc/tv"),
        Preset("tvbox", "TVBox", "http://tvbox.xn--4kq62z5rby2qupq9ub.top/"),
        Preset("liucn", "liucn", "https://raw.liucn.cc/box/m.json"),
        Preset("nxog", "讴歌", "https://xn--xkkx-rp5imh.v.nxog.top/api.php?id=1"),
        Preset("hezi", "盒子迷", "https://xn--i8sz35d1yr.top/%E7%A6%81%E6%AD%A2%E8%B4%A9%E5%8D%96"),
    )
    val defaultPresets = setOf("ew", "qist", "gao")

    fun address(input: String): Uri? = Uri.parse(input.trim()).takeIf {
        it.scheme in listOf("http", "https") && !it.host.isNullOrBlank()
    }

    fun sources(input: String): List<Source> = input.lineSequence().map(String::trim)
        .filter(String::isNotEmpty).map { line ->
            val fields = line.split('|', limit = 2).map(String::trim)
            val url = address(fields.last()) ?: error("Enter a valid HTTP or HTTPS catalog URL.")
            Source(if (fields.size == 2 && fields[0].isNotBlank()) fields[0] else url.host.orEmpty(), url.toString())
        }.distinctBy { it.endpoint }.toList()

    private fun request(source: Source, key: String, value: String, page: Int? = null): List<JSONObject> {
        val endpoint = Uri.parse(if (key == "ids") source.detailEndpoint else source.endpoint)
        val url = endpoint.buildUpon().clearQuery().fragment(null)
        for (name in endpoint.queryParameterNames - setOf("ac", "wd", "ids")) {
            endpoint.getQueryParameters(name).forEach { url.appendQueryParameter(name, it) }
        }
        url.appendQueryParameter("ac", "detail").appendQueryParameter(key, value)
        if (page != null) url.appendQueryParameter("pg", page.toString())
        val body = readText(url.build().toString())
        val list = JSONObject(body).optJSONArray("list") ?: error("Unsupported catalog response.")
        return objects(list)
    }

    /** Search using the same MacCMS API contract as the original NetFlicks client. */
    fun searchRaw(source: Source, query: String, page: Int = 1): List<JSONObject> =
        request(source, "wd", query, page)

    /** Fetch a single detail object for the Android bridge. */
    fun detailRaw(source: Source, id: String): JSONObject? =
        request(source, "ids", id).firstOrNull()

    /** Build a source from the object sent by NetFlicks's search request. */
    fun sourceFromConfig(item: JSONObject): Source? {
        val id = item.optString("id").trim()
        val name = item.optString("name").trim().ifBlank { id }
        val base = item.optString("baseUrl").trim()
        if (id.isBlank() || name.isBlank() || base.isBlank()) return null
        val endpoint = address(joinUrl(base, item.optString("searchPath")))?.toString() ?: return null
        val detail = address(joinUrl(base, item.optString("detailPath").ifBlank { item.optString("searchPath") }))
            ?.toString() ?: endpoint
        return Source(name, endpoint, detail, id)
    }

    private fun joinUrl(base: String, path: String): String = when {
        path.isBlank() -> base
        base.endsWith("/") && path.startsWith("/") -> base + path.drop(1)
        !base.endsWith("/") && !path.startsWith("/") -> "$base/$path"
        else -> base + path
    }

    private fun readText(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 5000
            connection.readTimeout = 7000
            connection.setRequestProperty("User-Agent", "Mozilla/5.0")
            val status = connection.responseCode
            check(status in 200..299) { "Catalog returned HTTP $status." }
            return connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                val buffer = CharArray(8192)
                val text = StringBuilder()
                while (true) {
                    val count = reader.read(buffer)
                    if (count < 0) break
                    check(text.length + count <= 4_000_000) { "Catalog response is too large." }
                    text.append(buffer, 0, count)
                }
                text.toString().trimStart('\uFEFF')
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun objects(array: JSONArray) = (0 until array.length()).mapNotNull(array::optJSONObject)

    fun readPreset(preset: Preset): List<Source> = parsePreset(readText(preset.url), preset.url)

    internal fun parsePreset(text: String, feedUrl: String): List<Source> {
        val root = JSONTokener(text).nextValue()
        val tvbox = (root as? JSONObject)?.optJSONArray("sites")
        val entries = tvbox ?: when (root) {
            is JSONArray -> root
            is JSONObject -> root.optJSONArray("sources") ?: root.optJSONArray("list")
            else -> null
        } ?: error("The feed is not a supported catalog list.")
        return objects(entries).sortedBy { it.optInt("priority", Int.MAX_VALUE) }.mapNotNull { item ->
            val name = item.optString("name").trim()
            if (name.isEmpty() || !item.optBoolean("enabled", true)) return@mapNotNull null
            val endpoint = if (tvbox != null) {
                // Types 0/1 are collection APIs. A type 3 spider or JS adapter is executable code.
                if (item.optInt("type", -1) != 1 || item.optString("searchable") in listOf("0", "false")) return@mapNotNull null
                val api = item.optString("api").trim()
                if (api.isEmpty() || api.endsWith(".js", true) || api.endsWith(".jar", true)) return@mapNotNull null
                runCatching { URL(URL(feedUrl), api).toString() }.getOrNull() ?: return@mapNotNull null
            } else {
                item.optString("baseUrl") + item.optString("searchPath")
            }
            val url = address(endpoint) ?: return@mapNotNull null
            val detailPath = item.optString("detailPath")
            val detail = if (tvbox == null && detailPath.isNotBlank()) {
                address(item.optString("baseUrl") + detailPath) ?: return@mapNotNull null
            } else url
            Source(name, url.toString(), detail.toString())
        }.distinctBy { it.endpoint }
    }

    fun featured(source: Source): List<Title> = titles(source, "pg", "1")
    fun search(source: Source, query: String): List<Title> = titles(source, "wd", query)

    private fun titles(source: Source, key: String, value: String): List<Title> = request(source, key, value).mapNotNull {
        val id = it.optString("vod_id")
        val name = it.optString("vod_name").trim()
        if (id.isBlank() || name.isBlank()) null else Title(id, name, it.optString("vod_year"), source,
            it.optString("vod_pic"), it.optString("type_name"))
    }

    fun episodes(title: Title): List<Stream> {
        val detail = request(title.source, "ids", title.id).firstOrNull() ?: return emptyList()
        val formats = detail.optString("vod_play_from").split("$$$")
        return detail.optString("vod_play_url").split("$$$").flatMapIndexed { group, entries ->
            val format = formats.getOrNull(group).orEmpty()
            entries.split('#').mapIndexedNotNull { index, entry ->
                val parts = entry.split('$', limit = 2)
                val url = address(parts.last()) ?: return@mapIndexedNotNull null
                val name = if (parts.size == 2) parts.first().trim() else "Episode ${index + 1}"
                Stream(title.name, name, url.toString(), format.contains("m3u8", ignoreCase = true))
            }
        }.distinctBy { it.url }
    }
}
