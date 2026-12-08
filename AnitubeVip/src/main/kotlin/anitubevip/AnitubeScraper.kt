package anitubevip

import com.lagradost.cloudstream3.app
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

private const val MAX_EPISODE_PAGES = 40
private const val EPISODE_PAGE_CONCURRENCY = 4

internal object AnitubeScraper {
    suspend fun latest(page: Int): Pair<List<Card>, Boolean> {
        val doc = page("$BASE_URL/?page=$page")
        return parseLatest(doc) to hasPage(doc, page + 1)
    }

    suspend fun section(section: String, page: Int): Pair<List<Card>, Boolean> {
        if (section !in SECTIONS && section != "recomendados") return emptyList<Card>() to false
        if (section == "recomendados" && page > 1) return emptyList<Card>() to false
        val doc = page(listingUrl(section, null, page))
        val hasNext = section != "recomendados" && hasPage(doc, page + 1)
        return parseCards(doc) to hasNext
    }

    suspend fun search(query: String): List<Card> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val doc = page("$BASE_URL/busca?s=${encodeComponent(q)}&submit=Buscar")
        return parseCards(doc)
    }

    suspend fun episode(videoId: String): EpisodePage {
        if (!videoId.all { it.isDigit() }) {
            throw IllegalArgumentException("id de episódio inválido")
        }
        val url = "$BASE_URL/video/$videoId"
        return parseEpisode(page(url), url)
    }

    suspend fun anime(section: String, slug: String): AnimeDetails {
        if (section !in SECTIONS || slug.isBlank()) {
            throw IllegalArgumentException("anime inválido")
        }
        val url = "$BASE_URL/$section/$slug"
        val doc = page(url)
        val name = cleanText(doc.selectFirst("div.anime_container_titulo")?.text())
        if (name.isBlank()) throw IllegalArgumentException("Anime não encontrado: $section/$slug")

        val poster = imageUrl(
            doc.selectFirst("div.anime_container_content img")?.absSrc()
                ?: doc.selectFirst("meta[property=og:image]")?.attr("content"),
        )
        val sinopse = cleanText(doc.selectFirst("div.sinopse_container_content")?.text())
        val info = buildList {
            for (label in listOf("Ano", "Episódios", "Temporada", "Autor", "Direção", "Estúdio", "Status")) {
                val value = infoValue(doc, label) ?: continue
                add("$label: $value")
            }
        }
        val genres = infoValue(doc, "Gêneros")
            ?.split(",")
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val year = (infoValue(doc, "Ano") ?: infoValue(doc, "Temporada") ?: "")
            .let { Regex("""(19|20)\d{2}""").find(it)?.value?.toIntOrNull() }

        return AnimeDetails(
            name = name,
            url = url,
            poster = poster,
            plot = (listOf(sinopse) + info).filter { it.isNotBlank() }.joinToString("\n"),
            genres = genres,
            year = year,
            status = infoValue(doc, "Status"),
            dubbed = section == "animes-dublado",
            episodes = collectEpisodes(section, slug, doc),
        )
    }

    private suspend fun page(url: String): Document {
        return app.get(url, headers = PAGE_HEADERS).document
    }

    private fun parseCards(doc: Document): List<Card> {
        val seen = HashSet<String>()
        val out = ArrayList<Card>()
        for (el in doc.select("div.lista_de_animes div.ani_loop_item_img > a")) {
            val path = pathFromHref(el.attr("href")) ?: continue
            val key = path.section + ":" + path.slug
            if (!seen.add(key)) continue
            val img = el.selectFirst("img")
            val name = img?.attr("title").orEmpty().ifBlank { img?.attr("alt").orEmpty() }
                .ifBlank { el.attr("title") }
            if (name.isBlank()) continue
            out.add(
                Card(
                    name = cleanText(name),
                    url = "$BASE_URL/${path.section}/${path.slug}",
                    poster = imageUrl(img?.absSrc()),
                    dubbed = path.section == "animes-dublado",
                ),
            )
        }
        return out
    }

    private fun parseLatest(doc: Document): List<Card> {
        val seen = HashSet<String>()
        val out = ArrayList<Card>()
        for (el in doc.select("div.threeItensPerContent > div.epi_loop_item > a")) {
            val videoId = Regex("""/video/(\d+)""").find(el.attr("href"))?.groupValues?.get(1) ?: continue
            if (!seen.add(videoId)) continue
            val img = el.selectFirst("img")
            val name = el.attr("title").ifBlank { img?.attr("alt").orEmpty() }
                .ifBlank { img?.attr("title").orEmpty() }
            if (name.isBlank()) continue
            out.add(
                Card(
                    name = cleanText(name),
                    url = "$BASE_URL/video/$videoId",
                    poster = imageUrl(img?.absSrc()),
                    dubbed = false,
                ),
            )
        }
        return out
    }

    private fun hasPage(doc: Document, page: Int): Boolean {
        return doc.select("div.pagination a.page-numbers").any { el ->
            val href = el.attr("href")
            val number = Regex("""(?:[?&]page=|/page/)(\d+)""").find(href)?.groupValues?.get(1)
            number?.toIntOrNull() == page
        }
    }

    private fun infoValue(doc: Document, key: String): String? {
        for (el in doc.select("div.anime_info")) {
            val label = el.selectFirst("b")?.text()
                ?.replace(Regex("\\s+"), " ")
                ?.replace(":", "")
                ?.trim()
                ?: continue
            if (!label.equals(key, ignoreCase = true)) continue
            val links = el.select("a")
            if (links.isNotEmpty()) {
                return cleanText(
                    links.map { it.text().trim() }.filter { it.isNotEmpty() }.joinToString(", "),
                ).ifBlank { null }
            }
            val full = el.text().replace(Regex("\\s+"), " ").trim()
            return cleanText(full.replace(Regex("^\\s*[^:]+:\\s*"), "")).ifBlank { null }
        }
        return null
    }

    private fun parseEpisodes(doc: Document): List<ListedEpisode> {
        val out = ArrayList<ListedEpisode>()
        val links = doc.select("div.animepag_episodios_item > a")
        links.forEachIndexed { index, el ->
            val videoId = Regex("""/video/(\d+)""").find(el.attr("href"))?.groupValues?.get(1) ?: return@forEachIndexed
            val views = el.selectFirst("div.animepag_episodios_item_views")?.text().orEmpty()
            val title = el.attr("title").ifBlank {
                el.selectFirst("div.animepag_episodios_item_nome")?.text().orEmpty()
            }
            val dateText = el.selectFirst("div.animepag_episodios_item_date")?.text().orEmpty()
            var episode = Regex("""(\d+)""").find(views)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            if (episode == 0 && title.isNotBlank()) {
                episode = Regex("""ep\.?\s*(\d+)""", RegexOption.IGNORE_CASE)
                    .find(title)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            }
            if (episode == 0) episode = index + 1
            out.add(
                ListedEpisode(
                    videoId = videoId,
                    episode = episode,
                    title = cleanText(title).ifBlank { "Episódio $episode" },
                    released = Regex("""(\d{2})/(\d{2})/(\d{4})""").find(dateText)?.value,
                ),
            )
        }
        return out
    }

    private fun parseEpisode(doc: Document, pageUrl: String): EpisodePage {
        val labels = HashMap<String, String>()
        for (el in doc.select("div.abaItem[aba-tg]")) {
            val key = el.attr("aba-tg")
            if (key.isNotBlank()) labels[key] = el.text().replace(Regex("\\s+"), " ").trim()
        }
        val players = ArrayList<PlayerLink>()
        for (el in doc.select("div.vp_vc.video_container, div.playerContainer")) {
            val href = el.selectFirst("a[href]")?.attr("href") ?: continue
            val target = el.attr("id")
            val label = target.takeIf { it.isNotBlank() }?.let { labels[it]?.trim() }.orEmpty()
            if (label.isBlank()) continue
            val url = absolutize(href) ?: continue
            players.add(PlayerLink(label, url))
        }
        val anime = doc.select("div.controles_ep a[href]").firstOrNull { link ->
            link.selectFirst("i.spr.listaEP") != null
        }?.let { pathFromHref(it.attr("href")) }
        val title = cleanText(
            doc.selectFirst("meta[itemprop=name]")?.attr("content")
                ?: doc.selectFirst("meta[property=og:title]")?.attr("content"),
        )
        val poster = doc.selectFirst("meta[property=og:image]")?.attr("content")
            ?: doc.selectFirst("meta[itemprop=thumbnailUrl]")?.attr("content")
        return EpisodePage(
            url = pageUrl,
            title = title,
            players = players,
            contentUrl = doc.selectFirst("meta[itemprop=contentURL]")?.attr("content")?.ifBlank { null },
            poster = imageUrl(poster).ifBlank { null },
            anime = anime,
        )
    }

    private suspend fun collectEpisodes(
        section: String,
        slug: String,
        first: Document,
    ): List<ListedEpisode> {
        val episodes = LinkedHashMap<String, ListedEpisode>()
        fun add(batch: List<ListedEpisode>) {
            for (ep in batch) episodes.putIfAbsent(ep.videoId, ep)
        }
        add(parseEpisodes(first))

        var doc = first
        var fetchedUpTo = 1
        while (fetchedUpTo < MAX_EPISODE_PAGES) {
            val todo = ArrayList<Int>()
            var next = fetchedUpTo + 1
            while (next <= MAX_EPISODE_PAGES && hasPage(doc, next)) {
                todo.add(next)
                next++
            }
            if (todo.isEmpty()) break

            val batches = ArrayList<Pair<Int, Document>>()
            for (chunk in todo.chunked(EPISODE_PAGE_CONCURRENCY)) {
                val fetched = coroutineScope {
                    chunk.map { pageNumber ->
                        async {
                            runCatching {
                                pageNumber to page(listingUrl(section, slug, pageNumber))
                            }.getOrNull()
                        }
                    }.awaitAll()
                }
                for (item in fetched) if (item != null) batches.add(item)
            }

            var highest: Pair<Int, Document>? = null
            for (batch in batches) {
                add(parseEpisodes(batch.second))
                if (highest == null || batch.first > highest.first) highest = batch
            }
            val top = highest ?: break
            doc = top.second
            fetchedUpTo = todo.last()
        }

        return episodes.values.sortedWith(compareBy({ it.episode }, { it.videoId.toIntOrNull() ?: 0 }))
    }
}

private fun Element.absSrc(): String {
    val src = attr("abs:src").ifBlank { attr("src") }.ifBlank { attr("data-src") }
    return src
}
