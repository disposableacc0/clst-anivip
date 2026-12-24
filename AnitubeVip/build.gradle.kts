// Número inteiro. O CloudStream só oferece atualização quando este valor sobe.
version = 2

cloudstream {
    description = "Animes, dublados, doramas, donghuas e tokusatsus do anitube.vip"
    language = "pt-br"
    authors = listOf("anitube-vip")
    status = 1
    tvTypes = listOf("Anime")
    iconUrl = "https://www.anitube.vip/image.jpg"
    isCrossPlatform = true
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1")
}
