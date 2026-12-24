package anitubevip

import com.lagradost.cloudstream3.DubStatus
import com.lagradost.cloudstream3.Episode
import com.lagradost.cloudstream3.ErrorLoadingException
import com.lagradost.cloudstream3.HomePageResponse
import com.lagradost.cloudstream3.LoadResponse
import com.lagradost.cloudstream3.MainAPI
import com.lagradost.cloudstream3.MainPageRequest
import com.lagradost.cloudstream3.SearchResponse
import com.lagradost.cloudstream3.ShowStatus
import com.lagradost.cloudstream3.SubtitleFile
import com.lagradost.cloudstream3.TvType
import com.lagradost.cloudstream3.addDate
import com.lagradost.cloudstream3.addDubStatus
import com.lagradost.cloudstream3.addEpisodes
import com.lagradost.cloudstream3.mainPageOf
import com.lagradost.cloudstream3.newAnimeLoadResponse
import com.lagradost.cloudstream3.newAnimeSearchResponse
import com.lagradost.cloudstream3.newEpisode
import com.lagradost.cloudstream3.newHomePageResponse
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink

class AnitubeProvider : MainAPI() {
    override var name = "AniTube VIP"
    override var mainUrl = BASE_URL
    override var lang = "pt-br"
    override val hasMainPage = true
    override val hasQuickSearch = true
    override val supportedTypes = setOf(TvType.Anime)
    override val hasChromecastSupport = false

    override val mainPage = mainPageOf(
        "latest" to "Lançamentos",
        "anime" to "Animes",
        "animes-dublado" to "Dublados",
        "doramas" to "Doramas",
        "donghua" to "Donghua",
        "tokusatsu" to "Tokusatsu",
        "recomendados" to "Recomendados",
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, hasNext) = try {
            if (request.data == "latest") {
                AnitubeScraper.latest(page)
            } else {
                AnitubeScraper.section(request.data, page)
            }
        } catch (e: Exception) {
            throw ErrorLoadingException("Falha ao abrir ${request.name}: ${e.message}")
        }
        return newHomePageResponse(request, cards.map { it.toSearch() }, hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        return try {
            AnitubeScraper.search(query).map { it.toSearch() }
        } catch (e: Exception) {
            throw ErrorLoadingException("Falha na busca: ${e.message}")
        }
    }

    override suspend fun quickSearch(query: String): List<SearchResponse> = search(query)

    override suspend fun load(url: String): LoadResponse {
        val videoId = Regex("""/video/(\d+)""").find(url)?.groupValues?.get(1)
        if (videoId != null) {
            val episode = try {
                AnitubeScraper.episode(videoId)
            } catch (e: Exception) {
                throw ErrorLoadingException("Falha ao abrir o episódio: ${e.message}")
            }
            val anime = episode.anime
            if (anime != null && anime.section in SECTIONS) {
                return loadAnime(anime.section, anime.slug)
            }
            return loadSingle(episode)
        }

        val path = pathFromHref(url) ?: throw ErrorLoadingException("Link não reconhecido")
        return loadAnime(path.section, path.slug)
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val videoId = Regex("""/video/(\d+)""").find(data)?.groupValues?.get(1)
            ?: data.trim().takeIf { it.all { ch -> ch.isDigit() } }
            ?: return false
        val episode = try {
            AnitubeScraper.episode(videoId)
        } catch (_: Exception) {
            return false
        }

        var found = false
        val seen = HashSet<String>()
        for (player in episode.players.take(3)) {
            val quality = qualityOf(player.label) ?: continue
            val url = try {
                AnitubeExtractor.resolve(player.url, episode.url)
            } catch (_: Exception) {
                continue
            }
            if (!seen.add(url)) continue
            callback(stream(url, player.label, quality))
            found = true
        }

        if (!found && !episode.contentUrl.isNullOrBlank()) {
            val direct = episode.contentUrl
            if (AnitubeExtractor.probe(direct, episode.url)) {
                callback(stream(direct, "MP4 direto", Qualities.Unknown.value))
                found = true
            }
        }
        return found
    }

    private suspend fun loadAnime(section: String, slug: String): LoadResponse {
        val anime = try {
            AnitubeScraper.anime(section, slug)
        } catch (e: Exception) {
            throw ErrorLoadingException(e.message ?: "Anime não encontrado")
        }
        val status = when {
            anime.status?.contains("completo", true) == true -> ShowStatus.Completed
            anime.status?.contains("andamento", true) == true -> ShowStatus.Ongoing
            anime.status?.contains("lançamento", true) == true -> ShowStatus.Ongoing
            else -> null
        }
        val dub = if (anime.dubbed) DubStatus.Dubbed else DubStatus.Subbed
        return newAnimeLoadResponse(anime.name, anime.url, TvType.Anime) {
            this.posterUrl = anime.poster
            this.backgroundPosterUrl = anime.poster
            this.posterHeaders = posterHeaders()
            this.plot = anime.plot
            this.year = anime.year
            this.tags = anime.genres
            this.showStatus = status
            addEpisodes(dub, anime.episodes.map { it.toEpisode(anime.poster) })
        }
    }

    private suspend fun loadSingle(episode: EpisodePage): LoadResponse {
        val title = episode.title.ifBlank { "Episódio" }
        return newAnimeLoadResponse(title, episode.url, TvType.Anime) {
            this.posterUrl = episode.poster
            this.posterHeaders = posterHeaders()
            addEpisodes(
                DubStatus.Subbed,
                listOf(
                    newEpisode(episode.url) {
                        this.name = title
                        this.season = 1
                        this.episode = 1
                        this.posterUrl = episode.poster
                    },
                ),
            )
        }
    }

    private fun Card.toSearch(): SearchResponse {
        val card = this
        return newAnimeSearchResponse(card.name, card.url, TvType.Anime) {
            this.posterUrl = card.poster
            this.posterHeaders = posterHeaders()
            if (!card.url.contains("/video/")) addDubStatus(card.dubbed)
        }
    }

    private fun ListedEpisode.toEpisode(poster: String): Episode {
        return newEpisode("$BASE_URL/video/$videoId") {
            this.name = title
            this.season = 1
            this.episode = episode
            this.posterUrl = poster
            if (!released.isNullOrBlank()) addDate(released, "dd/MM/yyyy")
        }
    }

    private suspend fun stream(url: String, label: String, quality: Int): ExtractorLink {
        return newExtractorLink(
            source = name,
            name = "AniTube VIP $label",
            url = url,
            type = ExtractorLinkType.VIDEO,
        ) {
            this.referer = "$BASE_URL/"
            this.quality = quality
            this.headers = mapOf(
                "User-Agent" to USER_AGENT,
                "Referer" to "$BASE_URL/",
            )
        }
    }

    private fun qualityOf(label: String): Int? {
        val value = label.uppercase()
        return when {
            value.contains("FULL") || value.contains("FHD") || value.contains("1080") -> Qualities.P1080.value
            value.contains("HD") || value.contains("720") -> Qualities.P720.value
            value.contains("SD") || value.contains("480") -> Qualities.P480.value
            else -> null
        }
    }

    private fun posterHeaders(): Map<String, String> {
        return mapOf(
            "User-Agent" to USER_AGENT,
            "Referer" to "$BASE_URL/",
        )
    }
}
