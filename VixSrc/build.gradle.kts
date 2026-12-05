version = 1

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "Movies and series with cast, trailers and episode guides"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = false
    language = "en"
    iconUrl = "$providerDomain/favicon.ico"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
