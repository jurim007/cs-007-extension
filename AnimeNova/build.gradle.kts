version = 6

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "English anime from AnimeNova"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Anime")
    requiresResources = false
    language = "en"
    iconUrl = "$providerDomain/storage/2026/06/cropped-1000686943-192x192.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
