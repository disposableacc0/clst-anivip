package youtubecs

import com.lagradost.cloudstream3.app
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.temporal.ChronoUnit

data class FeedVideo(
    val id: String,
    val title: String,
    val published: String,
    val thumbnail: String,
)

data class ChannelFeed(
    val name: String,
    val url: String,
    val poster: String?,
    val videos: List<FeedVideo>,
)

object YoutubeChannelFeed {
    private const val MAX_VIDEOS = 60
    private val channelIdRegex = Regex("""(?:channel/|"externalId":"|"browseId":")(UC[\w-]{20,})""")
    private val entryRegex = Regex("""<entry>([\s\S]*?)</entry>""")

    suspend fun currentLive(rawUrl: String): FeedVideo? {
        val base = rawUrl.substringBefore("?").trimEnd('/').removeSuffix("/videos").removeSuffix("/streams").removeSuffix("/live")
        val html = app.get("$base/live", headers = headers()).text
        if (!html.contains("\"isLive\":true")) return null
        val id = Regex("""rel="canonical" href="https://www\.youtube\.com/watch\?v=([\w-]{11})"""")
            .find(html)?.groupValues?.get(1) ?: return null
        val title = Regex("""<meta property="og:title" content="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: Regex("""<title>([^<]+)</title>""").find(html)?.groupValues?.get(1)?.removeSuffix(" - YouTube")
            ?: id
        return FeedVideo(id, title, "", "https://i.ytimg.com/vi/$id/hqdefault.jpg")
    }

    suspend fun load(rawUrl: String): ChannelFeed {
        val pageUrl = videosUrl(rawUrl)
        val html = app.get(pageUrl, headers = headers()).text
        val channelId = channelIdRegex.find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Não achei o id do canal")
        val poster = Regex("""<meta property="og:image" content="([^"]+)"""").find(html)?.groupValues?.get(1)
        val canonical = "https://www.youtube.com/channel/$channelId"
        val parsed = runCatching { loadFromPage(html, channelId) }.getOrNull()
        if (parsed != null && parsed.videos.isNotEmpty()) {
            return parsed.copy(url = canonical, poster = poster ?: parsed.poster)
        }
        return loadFromRss(channelId, canonical, poster)
    }

    private suspend fun loadFromPage(html: String, channelId: String): ChannelFeed {
        val initial = Regex("""var ytInitialData = (\{.*?\});</script>""").find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Página do canal sem lista")
        val apiKey = Regex(""""INNERTUBE_API_KEY":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Página do canal sem chave")
        val clientVersion = Regex(""""INNERTUBE_CLIENT_VERSION":"([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: "2.20251201.00.00"
        val videos = LinkedHashMap<String, FeedVideo>()
        var token = collect(JSONObject(initial), videos)
        var pages = 0
        while (videos.size < MAX_VIDEOS && !token.isNullOrBlank() && pages < 4) {
            val body = JSONObject()
                .put(
                    "context",
                    JSONObject().put(
                        "client",
                        JSONObject()
                            .put("clientName", "WEB")
                            .put("clientVersion", clientVersion)
                            .put("hl", "pt")
                            .put("gl", "BR"),
                    ),
                )
                .put("continuation", token)
                .toString()
            val response = app.post(
                "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false&key=$apiKey",
                headers = headers() + mapOf("Content-Type" to "application/json"),
                requestBody = body.toRequestBody("application/json".toMediaType()),
            ).text
            token = collect(JSONObject(response), videos)
            pages++
        }
        val name = Regex("""<meta property="og:title" content="([^"]+)"""").find(html)?.groupValues?.get(1)
            ?: channelId
        return ChannelFeed(
            name = name,
            url = "https://www.youtube.com/channel/$channelId",
            poster = null,
            videos = videos.values.take(MAX_VIDEOS),
        )
    }

    private fun collect(root: JSONObject, videos: LinkedHashMap<String, FeedVideo>): String? {
        var token: String? = null
        fun walk(value: Any?) {
            when (value) {
                is JSONObject -> {
                    value.optJSONObject("lockupViewModel")?.let { lock ->
                        parseLockup(lock)?.let { video -> videos.putIfAbsent(video.id, video) }
                    }
                    val continuation = value.optJSONObject("continuationItemRenderer")
                        ?.optJSONObject("continuationEndpoint")
                        ?.optJSONObject("continuationCommand")
                        ?.optString("token")
                    if (!continuation.isNullOrBlank()) token = continuation
                    val keys = value.keys()
                    while (keys.hasNext()) walk(value.opt(keys.next()))
                }
                is JSONArray -> {
                    for (i in 0 until value.length()) walk(value.opt(i))
                }
            }
        }
        walk(root)
        return token
    }

    private fun parseLockup(lock: JSONObject): FeedVideo? {
        val type = lock.optString("contentType")
        if (type.isNotBlank() && type != "LOCKUP_CONTENT_TYPE_VIDEO") return null
        val id = lock.optString("contentId")
        if (id.length != 11) return null
        val meta = lock.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = meta?.optJSONObject("title")?.optString("content").orEmpty()
        val texts = ArrayList<String>()
        val rows = meta?.optJSONObject("metadata")
            ?.optJSONObject("contentMetadataViewModel")
            ?.optJSONArray("metadataRows")
        if (rows != null) {
            for (i in 0 until rows.length()) {
                val parts = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
                for (j in 0 until parts.length()) {
                    val text = parts.optJSONObject(j)?.optJSONObject("text")?.optString("content").orEmpty()
                    if (text.isNotBlank()) texts.add(text)
                }
            }
        }
        val published = texts.firstNotNullOfOrNull { relativeDate(it) }.orEmpty()
        return FeedVideo(
            id = id,
            title = title.ifBlank { id },
            published = published,
            thumbnail = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
        )
    }

    private fun relativeDate(text: String): String? {
        val match = Regex("""há\s+(\d+)\s+(minuto|minutos|hora|horas|dia|dias|semana|semanas|mês|meses|ano|anos)""")
            .find(text.lowercase()) ?: return null
        val amount = match.groupValues[1].toLong()
        val unit = match.groupValues[2]
        val now = Instant.now()
        val instant = when (unit) {
            "minuto", "minutos" -> now.minus(amount, ChronoUnit.MINUTES)
            "hora", "horas" -> now.minus(amount, ChronoUnit.HOURS)
            "dia", "dias" -> now.minus(amount, ChronoUnit.DAYS)
            "semana", "semanas" -> now.minus(amount * 7, ChronoUnit.DAYS)
            "mês", "meses" -> now.minus(amount * 30, ChronoUnit.DAYS)
            else -> now.minus(amount * 365, ChronoUnit.DAYS)
        }
        return instant.toString()
    }

    private suspend fun loadFromRss(channelId: String, canonical: String, poster: String?): ChannelFeed {
        val xml = app.get(
            "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId",
            headers = headers(),
        ).text
        val name = Regex("""<title>([^<]+)</title>""").find(xml)?.groupValues?.get(1)?.trim() ?: channelId
        val videos = entryRegex.findAll(xml).mapNotNull { match ->
            val entry = match.groupValues[1]
            val id = Regex("""<yt:videoId>([^<]+)</yt:videoId>""").find(entry)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = Regex("""<title>([^<]+)</title>""").find(entry)?.groupValues?.get(1)?.trim().orEmpty()
            val published = Regex("""<published>([^<]+)</published>""").find(entry)?.groupValues?.get(1).orEmpty()
            val thumbnail = Regex("""<media:thumbnail url="([^"]+)"""").find(entry)?.groupValues?.get(1)
                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
            FeedVideo(id, title.ifBlank { id }, published, thumbnail)
        }.toList()
        return ChannelFeed(name, canonical, poster, videos)
    }

    private fun videosUrl(rawUrl: String): String {
        val pageUrl = if (rawUrl.startsWith("http")) rawUrl else "https://www.youtube.com/$rawUrl"
        val clean = pageUrl.substringBefore("?").trimEnd('/')
        return if (clean.endsWith("/videos")) clean else "$clean/videos"
    }

    private fun headers(): Map<String, String> {
        return mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept-Language" to "pt-BR,pt;q=0.9",
        )
    }
}
