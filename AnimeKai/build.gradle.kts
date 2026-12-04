version = 1

val providerDomain = file("domain.txt").readText().trim().trimEnd('/')

cloudstream {
    description = "English anime from AnimeKai"
    authors = listOf("jurim007")
    status = 1
    tvTypes = listOf("Anime")
    requiresResources = true
    language = "en"
    iconUrl = "$providerDomain/img/favicon_hu_307990343dbe97fa.a6b5e7cccacffafb4eae4c800c0214a8d43382181ee7b524e2cfc32048b43461.png"
}

android {
    defaultConfig.buildConfigField("String", "PROVIDER_DOMAIN", "\"$providerDomain\"")

    buildFeatures {
        buildConfig = true
        viewBinding = false
    }
}
