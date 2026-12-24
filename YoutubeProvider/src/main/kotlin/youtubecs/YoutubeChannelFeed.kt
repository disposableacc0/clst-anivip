package youtubecs

import com.lagradost.cloudstream3.app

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
    private val channelIdRegex = Regex("""(?:channel/|"externalId":"|"browseId":")(UC[\w-]{20,})""")
    private val entryRegex = Regex("""<entry>([\s\S]*?)</entry>""")

    suspend fun load(rawUrl: String): ChannelFeed {
        val pageUrl = if (rawUrl.startsWith("http")) rawUrl else "https://www.youtube.com/$rawUrl"
        val html = app.get(pageUrl, headers = headers()).text
        val channelId = channelIdRegex.find(html)?.groupValues?.get(1)
            ?: throw IllegalStateException("Não achei o id do canal")
        val poster = Regex("""<meta property="og:image" content="([^"]+)"""").find(html)?.groupValues?.get(1)
        val xml = app.get(
            "https://www.youtube.com/feeds/videos.xml?channel_id=$channelId",
            headers = headers(),
        ).text
        val name = Regex("""<title>([^<]+)</title>""").find(xml)?.groupValues?.get(1)?.trim()
            ?: channelId
        val videos = entryRegex.findAll(xml).mapNotNull { match ->
            val entry = match.groupValues[1]
            val id = Regex("""<yt:videoId>([^<]+)</yt:videoId>""").find(entry)?.groupValues?.get(1) ?: return@mapNotNull null
            val title = Regex("""<title>([^<]+)</title>""").find(entry)?.groupValues?.get(1)?.trim().orEmpty()
            val published = Regex("""<published>([^<]+)</published>""").find(entry)?.groupValues?.get(1).orEmpty()
            val thumbnail = Regex("""<media:thumbnail url="([^"]+)"""").find(entry)?.groupValues?.get(1)
                ?: "https://i.ytimg.com/vi/$id/hqdefault.jpg"
            FeedVideo(id, title.ifBlank { id }, published, thumbnail)
        }.toList()
        return ChannelFeed(
            name = name,
            url = "https://www.youtube.com/channel/$channelId",
            poster = poster,
            videos = videos,
        )
    }

    private fun headers(): Map<String, String> {
        return mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Accept-Language" to "pt-BR,pt;q=0.9",
        )
    }
}
