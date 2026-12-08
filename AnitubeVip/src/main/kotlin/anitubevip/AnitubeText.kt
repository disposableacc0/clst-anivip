package anitubevip

import java.net.URLDecoder
import java.net.URLEncoder

internal const val BASE_URL = "https://www.anitube.vip"

internal const val USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

internal val SECTIONS = setOf(
    "anime",
    "animes-dublado",
    "doramas",
    "donghua",
    "tokusatsu",
)

internal val PAGE_HEADERS = mapOf(
    "User-Agent" to USER_AGENT,
    "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    "Accept-Language" to "pt-BR,pt;q=0.9,en-US;q=0.8,en;q=0.7",
    "Referer" to "$BASE_URL/",
)

private val TRIPLE_MOJIBAKE = Regex("\u00C3\u00C2\u0083\u00C2([\u0080-\u00BF])")
private val PAIR_MOJIBAKE = Regex("[\u00C3\u00C2][\u0080-\u00BF]")

/**
 * A sinopse do site chega com o acento reescrito. É o mesmo reparo do addon Node.
 */
internal fun fixMojibake(str: String): String {
    if (str.isEmpty()) return str
    var out = TRIPLE_MOJIBAKE.replace(str) { match ->
        val second = match.groupValues[1][0].code
        String(byteArrayOf(0xC3.toByte(), second.toByte()), Charsets.UTF_8)
    }
    if (PAIR_MOJIBAKE.containsMatchIn(out)) {
        val fixed = String(out.toByteArray(Charsets.ISO_8859_1), Charsets.UTF_8)
        if (!fixed.contains('\uFFFD')) out = fixed
    }
    return out
}

internal fun cleanText(str: String?): String {
    return fixMojibake(str.orEmpty().replace(Regex("\\s+"), " ").trim())
}

internal fun encodeComponent(value: String): String {
    return URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}

internal fun decodeComponent(value: String): String {
    return try {
        URLDecoder.decode(value, Charsets.UTF_8.name())
    } catch (_: Exception) {
        value
    }
}

internal fun absolutize(href: String?): String? {
    if (href.isNullOrBlank()) return null
    val value = href.trim()
    return when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("http://") || value.startsWith("https://") -> value
        value.startsWith("/") -> BASE_URL + value
        else -> "$BASE_URL/$value"
    }
}

internal fun resolveUrl(href: String?, base: String?): String {
    if (href.isNullOrBlank()) return ""
    val value = href.trim()
    if (value.startsWith("http://") || value.startsWith("https://")) return value
    if (value.startsWith("//")) return "https:$value"
    return try {
        java.net.URL(java.net.URL(base ?: "$BASE_URL/"), value).toString()
    } catch (_: Exception) {
        value
    }
}

internal fun hostOf(url: String): String {
    return try {
        java.net.URL(url).host ?: ""
    } catch (_: Exception) {
        ""
    }
}

internal fun queryParam(url: String, name: String): String? {
    val query = try {
        java.net.URL(url).query
    } catch (_: Exception) {
        null
    } ?: return null
    for (part in query.split("&")) {
        val cut = part.indexOf("=")
        if (cut <= 0) continue
        val key = decodeComponent(part.substring(0, cut))
        if (key == name) return decodeComponent(part.substring(cut + 1))
    }
    return null
}

/**
 * Thumb de episódio em /1.webp chega como AVIF. default.jpg é JPEG.
 * Capa .webp tem o mesmo arquivo em .jpg.
 */
internal fun imageUrl(src: String?): String {
    val absolute = absolutize(src) ?: return ""
    val thumb = Regex("""/media/videos/tmb/(\d+)/""").find(absolute)
    if (thumb != null) {
        return "$BASE_URL/media/videos/tmb/${thumb.groupValues[1]}/default.jpg"
    }
    return absolute.replace(Regex("""\.webp(?=$|\?)""", RegexOption.IGNORE_CASE), ".jpg")
}

internal fun pathFromHref(href: String?): SeriesPath? {
    val match = Regex(
        """/(anime|animes-dublado|doramas|donghua|tokusatsu)/([^/?#]+)""",
    ).find(href ?: return null) ?: return null
    val slug = match.groupValues[2]
    if (slug == "page" || slug == "letra") return null
    return SeriesPath(match.groupValues[1], slug)
}

internal fun listingUrl(section: String, slug: String?, page: Int): String {
    val path = if (slug.isNullOrEmpty()) "/$section" else "/$section/$slug"
    if (page <= 1) return BASE_URL + path
    return "$BASE_URL$path/page/$page"
}
