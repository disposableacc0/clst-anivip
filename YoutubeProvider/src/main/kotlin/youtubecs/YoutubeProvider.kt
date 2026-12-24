package youtubecs

import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.SearchResponseList
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.addSeasonNames
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.newLiveSearchResponse
import com.lagradost.cloudstream3.newLiveStreamLoadResponse
import com.lagradost.cloudstream3.newAudioFile
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.newMovieSearchResponse
import com.lagradost.cloudstream3.newSearchResponseList
import com.lagradost.cloudstream3.newSubtitleFile
import com.lagradost.cloudstream3.newTvSeriesLoadResponse
import com.lagradost.cloudstream3.newTvSeriesSearchResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.loadExtractor
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfoItem
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabExtractor
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import java.time.Instant

class YoutubeProvider : MainAPI() {
    override var mainUrl = "https://www.youtube.com"
    override var name = "YouTube"
    override var lang = "pt-br"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Others, TvType.TvSeries, TvType.Live)

    override val mainPage = mainPageOf(
        "followed" to "Canais acompanhados",
        "followed_live" to "Ao vivo nos canais",
        "followed_videos" to "Vídeos dos canais",
        "live" to "Ao vivo",
    )

    private val searchPages = mutableMapOf<String, Page?>()
    private val kioskPages = mutableMapOf<String, Page?>()

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        return withContext(Dispatchers.IO) {
            try {
                when (request.data) {
                    "followed" -> followedChannels(page)
                    "followed_live" -> followedLives(page)
                    "followed_videos" -> followedVideos(page)
                    else -> kiosk(page, request)
                }
            } catch (_: Exception) {
                newHomePageResponse(request, emptyList(), false)
            }
        }
    }

    override suspend fun search(query: String, page: Int): SearchResponseList {
        return withContext(Dispatchers.IO) {
            val extractor = ServiceList.YouTube.getSearchExtractor(query)
            localize(extractor)
            if (page <= 1) searchPages.remove(query)
            val pageData = if (page <= 1 || !searchPages.containsKey(query)) {
                extractor.fetchPage()
                extractor.initialPage.also { searchPages[query] = it.nextPage }
            } else {
                val next = searchPages[query] ?: return@withContext newSearchResponseList(emptyList(), false)
                extractor.getPage(next).also { searchPages[query] = it.nextPage }
            }
            newSearchResponseList(pageData.items.mapNotNull { it.toSearch() }, pageData.hasNextPage())
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> {
        return search(query, 1).items
    }

    override suspend fun load(url: String): LoadResponse {
        return withContext(Dispatchers.IO) {
            when {
                isWatch(url) -> loadWatch(url)
                isPlaylist(url) -> loadPlaylist(url)
                else -> loadChannel(url)
            }
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val watch = if (data.startsWith("http")) data else "https://www.youtube.com/watch?v=$data"
        val extracted = withContext(Dispatchers.IO) {
            runCatching { extractLinks(watch, subtitleCallback, callback) }.getOrDefault(false)
        }
        if (extracted) return true
        return loadExtractor(watch, subtitleCallback, callback)
    }

    private suspend fun extractLinks(
        watch: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val info = StreamInfo.getInfo(watch)
        val headers = mapOf(
            "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
            "Referer" to "https://www.youtube.com/",
        )
        var found = false
        val hls = info.hlsUrl
        if (!hls.isNullOrBlank()) {
            callback(
                newExtractorLink(name, "YouTube", hls, ExtractorLinkType.M3U8) {
                    this.referer = "https://www.youtube.com/"
                    this.headers = headers
                },
            )
            found = true
        }

        val audio = info.audioStreams.orEmpty().filter { it.isUrl && !it.content.isNullOrBlank() }
        val chosen = LinkedHashMap<Int, Pair<org.schabi.newpipe.extractor.stream.VideoStream, Boolean>>()
        for (video in info.videoStreams.orEmpty()) {
            if (!video.isUrl || video.content.isNullOrBlank() || video.height <= 0) continue
            chosen.putIfAbsent(video.height, video to false)
        }
        for (video in info.videoOnlyStreams.orEmpty()) {
            if (!video.isUrl || video.content.isNullOrBlank() || video.height <= 0) continue
            chosen.putIfAbsent(video.height, video to true)
        }
        for ((height, choice) in chosen.entries.sortedByDescending { it.key }) {
            val video = choice.first
            val needsAudio = choice.second
            callback(
                newExtractorLink(name, "YouTube ${height}p", video.content, ExtractorLinkType.VIDEO) {
                    this.referer = "https://www.youtube.com/"
                    this.headers = headers
                    this.quality = height
                    if (needsAudio) this.audioTracks = audio.map { newAudioFile(it.content) }
                },
            )
            found = true
        }

        for (subtitle in info.subtitles.orEmpty()) {
            val subUrl = subtitle.content ?: continue
            subtitleCallback(
                newSubtitleFile(subtitle.displayLanguageName ?: subtitle.languageTag ?: "Legenda", subUrl),
            )
        }
        return found
    }

    private fun followedChannels(page: Int): HomePageResponse {
        if (page > 1) return newHomePageResponse("Canais acompanhados", emptyList(), false)
        val items = YoutubeStore.channels().map { channel ->
            newTvSeriesSearchResponse(channel.name, channel.url, TvType.TvSeries) {
                posterUrl = null
            }
        }
        return newHomePageResponse("Canais acompanhados", items, false)
    }

    private suspend fun followedVideos(page: Int): HomePageResponse {
        if (page > 1) return newHomePageResponse("Vídeos dos canais", emptyList(), false)
        val videos = YoutubeStore.channels().flatMap { channel ->
            runCatching { YoutubeChannelFeed.load(channel.url).videos }.getOrDefault(emptyList())
        }.sortedByDescending { it.published }
        val items = videos.map { video ->
            newMovieSearchResponse(video.title, "https://www.youtube.com/watch?v=${video.id}", TvType.Others) {
                posterUrl = video.thumbnail
            }
        }
        return newHomePageResponse("Vídeos dos canais", items, false)
    }

    private suspend fun followedLives(page: Int): HomePageResponse {
        if (page > 1) return newHomePageResponse("Ao vivo nos canais", emptyList(), false)
        val items = YoutubeStore.channels().mapNotNull { channel ->
            val live = runCatching { YoutubeChannelFeed.currentLive(channel.url) }.getOrNull() ?: return@mapNotNull null
            newLiveSearchResponse(live.title, "https://www.youtube.com/watch?v=${live.id}", TvType.Live) {
                posterUrl = live.thumbnail
            }
        }
        return newHomePageResponse("Ao vivo nos canais", items, false)
    }

    private fun kiosk(page: Int, request: MainPageRequest): HomePageResponse {
        val id = request.data
        val extractor = ServiceList.YouTube.kioskList.getExtractorById(id, null)
        localize(extractor)
        val key = request.data
        if (page <= 1) kioskPages.remove(key)
        val pageData = if (page <= 1 || !kioskPages.containsKey(key)) {
            extractor.fetchPage()
            extractor.initialPage.also { kioskPages[key] = it.nextPage }
        } else {
            val next = kioskPages[key] ?: return newHomePageResponse(request, emptyList(), false)
            extractor.getPage(next).also { kioskPages[key] = it.nextPage }
        }
        return newHomePageResponse(request, pageData.items.mapNotNull { it.toSearch() }, pageData.hasNextPage())
    }

    private suspend fun loadWatch(url: String): LoadResponse {
        val info = StreamInfo.getInfo(url)
        val live = info.streamType == StreamType.LIVE_STREAM ||
            info.streamType == StreamType.AUDIO_LIVE_STREAM
        val poster = info.thumbnails.maxByOrNull { it.height }?.url
        return if (live) {
            newLiveStreamLoadResponse(info.name, url, url) {
                posterUrl = poster
                plot = info.description?.content
                backgroundPosterUrl = poster
            }
        } else {
            newMovieLoadResponse(info.name, url, TvType.Others, url) {
                posterUrl = poster
                plot = info.description?.content
                if (info.duration > 0) duration = (info.duration / 60).toInt()
                backgroundPosterUrl = poster
            }
        }
    }

    private suspend fun loadChannel(url: String): LoadResponse {
        val feed = YoutubeChannelFeed.load(url)
        val channelUrl = feed.url
        val streams = runCatching { tabItems(channelUrl, "streams", STREAM_PAGES) }.getOrDefault(emptyList())
        val current = runCatching { YoutubeChannelFeed.currentLive(channelUrl) }.getOrNull()
        val liveNow = if (current == null) emptyList() else listOf(current)
        val pastStreams = streams.filter { !it.live && it.item.url?.contains(current?.id ?: "\u0000") != true }

        val episodes = ArrayList<Episode>()
        val seasonNames = ArrayList<com.lagradost.cloudstream3.SeasonData>()
        var season = 1
        if (liveNow.isNotEmpty()) {
            episodes.addAll(
                liveNow.mapIndexed { index, video ->
                    newEpisode("https://www.youtube.com/watch?v=${video.id}") {
                        name = video.title
                        this.season = season
                        episode = index + 1
                        posterUrl = video.thumbnail
                    }
                },
            )
            seasonNames.add(com.lagradost.cloudstream3.SeasonData(season, "Ao vivo", displaySeason = null))
            season++
        }
        episodes.addAll(
            feed.videos.mapIndexed { index, video ->
                newEpisode("https://www.youtube.com/watch?v=${video.id}") {
                    name = video.title
                    this.season = season
                    episode = index + 1
                    posterUrl = video.thumbnail
                    if (video.published.isNotBlank()) addDate(video.published)
                }
            },
        )
        seasonNames.add(com.lagradost.cloudstream3.SeasonData(season, "Vídeos", displaySeason = null))
        season++
        if (pastStreams.isNotEmpty()) {
            episodes.addAll(toEpisodes(pastStreams, season))
            seasonNames.add(com.lagradost.cloudstream3.SeasonData(season, "Transmissões", displaySeason = null))
        }

        return newTvSeriesLoadResponse(feed.name, channelUrl, TvType.TvSeries, episodes) {
            posterUrl = feed.poster
            backgroundPosterUrl = feed.poster
            addSeasonNames(seasonNames)
        }
    }

    private suspend fun loadPlaylist(url: String): LoadResponse {
        val extractor = ServiceList.YouTube.getPlaylistExtractor(url)
        localize(extractor)
        extractor.fetchPage()
        val items = ArrayList<StreamInfoItem>()
        var page = extractor.initialPage
        var loaded = 0
        items.addAll(page.items.filterIsInstance<StreamInfoItem>())
        loaded++
        while (page.hasNextPage() && loaded < VIDEO_PAGES) {
            page = extractor.getPage(page.nextPage)
            items.addAll(page.items.filterIsInstance<StreamInfoItem>())
            loaded++
        }
        val dated = items.map { DatedItem(it, uploadInstant(it), isLive(it)) }
        return newTvSeriesLoadResponse(extractor.name ?: "Playlist", url, TvType.TvSeries, toEpisodes(dated, 1)) {
            posterUrl = extractor.thumbnails.maxByOrNull { it.height }?.url
            plot = extractor.description?.content
        }
    }

    private fun tabItems(channelUrl: String, tab: String, maxPages: Int): List<DatedItem> {
        val channel = ServiceList.YouTube.getChannelExtractor(channelUrl)
        localize(channel)
        channel.fetchPage()
        val link = channel.tabs.firstOrNull { handler ->
            handler.url.contains("/$tab") || handler.contentFilters.any { it.equals(tab, true) }
        } ?: return emptyList()
        val extractor: ChannelTabExtractor = ServiceList.YouTube.getChannelTabExtractor(link)
        localize(extractor)
        extractor.fetchPage()
        val out = ArrayList<DatedItem>()
        var page = extractor.initialPage
        var loaded = 0
        fun take(items: List<InfoItem>) {
            for (item in items.filterIsInstance<StreamInfoItem>()) {
                out.add(DatedItem(item, uploadInstant(item), isLive(item)))
            }
        }
        take(page.items)
        loaded++
        while (page.hasNextPage() && loaded < maxPages) {
            page = extractor.getPage(page.nextPage)
            take(page.items)
            loaded++
        }
        return out
    }

    private fun toEpisodes(items: List<DatedItem>, season: Int): List<Episode> {
        // O YouTube já entrega do mais novo para o mais antigo.
        // O CloudStream abre a lista em ordem crescente de número, então o mais novo recebe o número 1.
        return items.mapIndexed { index, dated ->
            newEpisode(dated.item.url) {
                name = dated.item.name
                this.season = season
                episode = index + 1
                posterUrl = dated.item.thumbnails.maxByOrNull { it.height }?.url
                dated.uploadedAt?.let {
                    addDate(kotlin.time.Instant.fromEpochMilliseconds(it.toEpochMilli()))
                }
            }
        }
    }

    private fun InfoItem.toSearch(): SearchResponse? {
        val link = url ?: return null
        val image = thumbnails.maxByOrNull { it.height }?.url
        return when (this) {
            is ChannelInfoItem -> newTvSeriesSearchResponse(name ?: return null, link, TvType.TvSeries) {
                posterUrl = image
            }
            is PlaylistInfoItem -> newTvSeriesSearchResponse(name ?: return null, link, TvType.TvSeries) {
                posterUrl = image
            }
            is StreamInfoItem -> if (isLive(this)) {
                newLiveSearchResponse(name ?: return null, link, TvType.Live) {
                    posterUrl = image
                }
            } else {
                newMovieSearchResponse(name ?: return null, link, TvType.Others) {
                    posterUrl = image
                }
            }
            else -> null
        }
    }

    private fun localize(extractor: org.schabi.newpipe.extractor.Extractor) {
        extractor.forceLocalization(Localization("pt", "BR"))
        extractor.forceContentCountry(ContentCountry("BR"))
    }

    private fun isWatch(url: String): Boolean {
        return url.contains("watch?v=") || url.contains("youtu.be/") || url.contains("/shorts/") || url.contains("/live/")
    }

    private fun isPlaylist(url: String): Boolean {
        return url.contains("list=") && !url.contains("/channel/") && !url.contains("/@")
    }

    private fun isLive(item: StreamInfoItem): Boolean {
        return item.streamType == StreamType.LIVE_STREAM || item.streamType == StreamType.AUDIO_LIVE_STREAM
    }

    private fun uploadInstant(item: StreamInfoItem): Instant? {
        return try {
            item.uploadDate?.offsetDateTime()?.toInstant()
        } catch (_: Exception) {
            null
        }
    }

    private data class DatedItem(
        val item: StreamInfoItem,
        val uploadedAt: Instant?,
        val live: Boolean,
    )

    companion object {
        private const val VIDEO_PAGES = 12
        private const val STREAM_PAGES = 4
    }
}
