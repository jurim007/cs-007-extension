version = 5

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "Filma dhe seriale me titra shqip nga FilmaOn"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = true
    language = "sq"
    iconUrl = "$providerDomain/wp-content/uploads/2026/06/apple-touch-icon.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
