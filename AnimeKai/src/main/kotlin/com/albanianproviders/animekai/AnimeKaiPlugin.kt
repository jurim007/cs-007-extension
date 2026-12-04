package com.albanianproviders.animekai

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeKaiPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeKaiProvider())
    }
}
