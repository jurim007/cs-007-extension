version = 4

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "Filma dhe seriale me titra shqip nga CineShqip"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = true
    language = "sq"
    iconUrl = "$providerDomain/favicon.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
