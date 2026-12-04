package com.albanianproviders.animenova

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class AnimeNovaPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(AnimeNovaProvider())
    }
}
