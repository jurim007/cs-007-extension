version = 48

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "4K movies and series"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    requiresResources = false
    language = "en"
    iconUrl = "$providerDomain/images/4KHDHUB-Bright-Logo.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
