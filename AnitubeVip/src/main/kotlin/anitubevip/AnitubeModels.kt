package anitubevip

internal data class SeriesPath(val section: String, val slug: String)

internal data class Card(
    val name: String,
    val url: String,
    val poster: String,
    val dubbed: Boolean,
)

internal data class ListedEpisode(
    val videoId: String,
    val episode: Int,
    val title: String,
    val released: String?,
)

internal data class PlayerLink(val label: String, val url: String)

internal data class EpisodePage(
    val url: String,
    val title: String,
    val players: List<PlayerLink>,
    val contentUrl: String?,
    val poster: String?,
    val anime: SeriesPath?,
)

internal data class AnimeDetails(
    val name: String,
    val url: String,
    val poster: String,
    val plot: String,
    val genres: List<String>,
    val year: Int?,
    val status: String?,
    val dubbed: Boolean,
    val episodes: List<ListedEpisode>,
)

internal data class PlayerInfo(
    val playerUrl: String,
    val referer: String,
    val videoUrl: String,
)
