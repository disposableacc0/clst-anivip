package anitubevip

import com.lagradost.cloudstream3.app
import com.lagradost.nicehttp.NiceResponse
import org.jsoup.Jsoup

/**
 * Mesmo caminho do addon Node (src/extractor.js) e do AnitubeExtractor do Aniyomi:
 * redirect manual até o iframe, script de anúncio, POST no adblock, token em "publicidade".
 */
internal object AnitubeExtractor {
    private const val MAX_REDIRECTS = 6
    private const val ADS_CACHE_TTL_MS = 60 * 60 * 1000L
    private val ADS_URL_REGEX = Regex("""(?:urlToFetch|ADS_URL)\s*=\s*['"]([^'"]+)['"]""")
    private val ADBLOCK_POST_REGEX = Regex("""\$\.post\(\s*['"]([^'"]+)['"]""")
    private const val DEFAULT_ADS_URL = "https://widgets.outbrain.com/outbrain.js"
    private const val DEFAULT_ADBLOCK_URL = "https://ads.anitube.vip/adblock2.php"

    private val baseHeaders = mapOf(
        "User-Agent" to USER_AGENT,
        "Accept" to "text/html,application/xhtml+xml,*/*;q=0.8",
        "Accept-Language" to "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7",
    )

    @Volatile
    private var adsCacheUrl: String? = null
    @Volatile
    private var adsCacheBody: String? = null
    @Volatile
    private var adsCacheAt: Long = 0L

    suspend fun resolve(playerLink: String, episodeUrl: String): String {
        val info = fetchPlayerInfo(playerLink, episodeUrl.ifBlank { "$BASE_URL/" })
        val token = fetchVideoToken(info)
        if (!token.startsWith("?")) throw IllegalStateException("Token de vídeo negado pelo site")
        return info.videoUrl + token
    }

    suspend fun probe(url: String, referer: String): Boolean {
        return try {
            val code = app.get(
                url,
                headers = baseHeaders + mapOf(
                    "Referer" to referer.ifBlank { "$BASE_URL/" },
                    "Range" to "bytes=0-1023",
                ),
            ).code
            code == 200 || code == 206
        } catch (_: Exception) {
            false
        }
    }

    private fun apiHeaders(refererUrl: String): Map<String, String> {
        val host = hostOf(refererUrl)
        return baseHeaders + mapOf(
            "Referer" to if (host.isNotBlank()) "https://$host/" else "$BASE_URL/",
            "Accept" to "*/*",
            "Cache-Control" to "no-cache",
            "Pragma" to "no-cache",
        )
    }

    private fun isDeadPlayerHost(host: String): Boolean {
        return Regex("""(^|\.)google\.""", RegexOption.IGNORE_CASE).containsMatchIn(host)
    }

    private fun pageCarriesPlayer(html: String): Boolean {
        return html.contains("<iframe", ignoreCase = true) ||
            html.contains("http-equiv=\"refresh", ignoreCase = true) ||
            html.contains("http-equiv='refresh", ignoreCase = true) ||
            html.contains("window.location.href = redirectUrl")
    }

    private fun header(response: NiceResponse, name: String): String? {
        return response.headers[name]
    }

    private fun responseText(response: NiceResponse): String {
        return try {
            response.text
        } catch (e: Exception) {
            if (e.message?.contains("textLarge") == true) response.textLarge else throw e
        }
    }

    private suspend fun fetchPlayerInfo(link: String, referer: String, depth: Int = 0): PlayerInfo {
        if (depth > MAX_REDIRECTS) throw IllegalStateException("Muitos redirecionamentos no player")
        val finalLink = resolveUrl(link, referer)
        val response = app.get(
            finalLink,
            headers = baseHeaders + mapOf("Referer" to referer.ifBlank { "$BASE_URL/" }),
            allowRedirects = false,
        )
        val html = responseText(response)
        val pageUrl = response.url.ifBlank { finalLink }

        if (response.code in 300..399 && !pageCarriesPlayer(html)) {
            val next = resolveUrl(header(response, "location"), finalLink)
            if (next.isBlank()) throw IllegalStateException("Redirect do player sem destino")
            if (isDeadPlayerHost(hostOf(next))) {
                throw IllegalStateException("Player redirecionou para ${hostOf(next)}")
            }
            return fetchPlayerInfo(next, finalLink, depth + 1)
        }

        if (isDeadPlayerHost(hostOf(pageUrl)) && !pageCarriesPlayer(html)) {
            throw IllegalStateException("Player redirecionou para ${hostOf(pageUrl)}")
        }

        val doc = Jsoup.parse(html, pageUrl)
        val refresh = doc.select("meta[http-equiv]").firstOrNull { el ->
            el.attr("http-equiv").equals("refresh", ignoreCase = true)
        }?.attr("content").orEmpty()
        if (refresh.contains("=")) {
            val next = resolveUrl(refresh.substring(refresh.indexOf("=") + 1), pageUrl)
            if (next.isNotBlank()) return fetchPlayerInfo(next, pageUrl, depth + 1)
        }

        if (html.contains("window.location.href = redirectUrl")) {
            val template = Regex("""redirectUrl\s*=\s*`([^`]*)`""").find(html)?.groupValues?.get(1)
            if (template != null) {
                val token = queryParam(pageUrl, "t").orEmpty()
                val next = resolveUrl(template.replace("\${token}", token), pageUrl)
                return fetchPlayerInfo(next, pageUrl, depth + 1)
            }
        }

        val moved = Regex("""Novo\s+end[eé]re[^<]*<[^>]*>([^<]+)""", RegexOption.IGNORE_CASE).find(html)
        if (moved != null && Regex("""Configur|novo dom""", RegexOption.IGNORE_CASE).containsMatchIn(html)) {
            throw IllegalStateException("Site avisa novo endereço: ${moved.groupValues[1].trim()}")
        }

        val iframe = doc.select("iframe").firstOrNull { el ->
            Regex("""[?&]url=|playerricas|\.mp4""", RegexOption.IGNORE_CASE).containsMatchIn(el.attr("src"))
        } ?: doc.selectFirst("iframe")
        val iframeSrc = iframe?.attr("src").orEmpty()
        if (iframeSrc.isBlank()) {
            throw IllegalStateException("Página do player sem iframe (host: ${hostOf(pageUrl).ifBlank { pageUrl }})")
        }

        val playerUrl = resolveUrl(iframeSrc, pageUrl)
        val videoUrl = queryParam(playerUrl, "url")
            ?: throw IllegalStateException("Iframe do player sem parâmetro \"url\"")
        return PlayerInfo(playerUrl = playerUrl, referer = pageUrl, videoUrl = videoUrl)
    }

    private fun publicidade(text: String): String {
        val parts = text.split("\"publicidade\"")
        if (parts.size < 2) return ""
        val quoted = parts[1].split("\"")
        return if (quoted.size > 1) quoted[1] else ""
    }

    private suspend fun adsContent(adsUrl: String): String {
        val now = System.currentTimeMillis()
        val cached = adsCacheBody
        if (cached != null && adsCacheUrl == adsUrl && now - adsCacheAt < ADS_CACHE_TTL_MS) {
            return cached
        }
        val body = responseText(app.get(adsUrl, headers = mapOf("User-Agent" to USER_AGENT)))
        adsCacheUrl = adsUrl
        adsCacheBody = body
        adsCacheAt = now
        return body
    }

    private suspend fun fetchVideoToken(info: PlayerInfo): String {
        val headers = apiHeaders(info.referer)
        var adsUrl = DEFAULT_ADS_URL
        var adblockUrl = DEFAULT_ADBLOCK_URL
        try {
            val body = responseText(app.get(info.playerUrl, headers = headers))
            val ads = ADS_URL_REGEX.find(body)?.groupValues?.get(1)
            val adblock = ADBLOCK_POST_REGEX.find(body)?.groupValues?.get(1)
            if (!ads.isNullOrBlank() && ads.startsWith("http") &&
                !adblock.isNullOrBlank() && adblock.startsWith("http")
            ) {
                adsUrl = ads
                adblockUrl = adblock
            }
        } catch (_: Exception) {
        }

        val ads = adsContent(adsUrl)
        val posted = app.post(
            adblockUrl,
            headers = headers + mapOf(
                "Content-Type" to "application/x-www-form-urlencoded;charset=UTF-8",
            ),
            data = mapOf(
                "category" to "client",
                "type" to "premium",
                "ad" to ads,
                "url" to info.videoUrl,
            ),
        ).text
        val token = publicidade(posted).ifBlank { "undefined" }
        val confirmed = app.get(
            "$adblockUrl?token=${encodeComponent(token)}&url=${encodeComponent(info.videoUrl)}",
            headers = headers,
        ).text
        return publicidade(confirmed)
    }
}
