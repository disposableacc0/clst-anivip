version = 5

cloudstream {
    description = "YouTube: busca, canais acompanhados, vídeos e lives"
    language = "pt-br"
    authors = listOf("anitube-vip")
    status = 1
    tvTypes = listOf("Others", "TvSeries", "Live")
    iconUrl = "https://www.gstatic.com/youtube/img/branding/favicon/favicon_192x192.png"
    isCrossPlatform = false
}

dependencies {
    val cloudstream by configurations
    cloudstream("com.lagradost:cloudstream3:pre-release")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
}
