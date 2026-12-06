version = 4

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "English anime from AniKage"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Anime")
    requiresResources = true
    language = "en"
    iconUrl = "$providerDomain/favicon-96x96.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
