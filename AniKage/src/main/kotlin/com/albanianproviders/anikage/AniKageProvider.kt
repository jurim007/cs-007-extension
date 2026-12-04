package com.albanianproviders.anikage

import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.albanianproviders.catalogUrl
import android.net.Uri
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*
import kotlinx.coroutines.CancellationException

class AniKageProvider : MainAPI() {
    private val domain = ProviderDomain("AniKage", BuildConfig.PROVIDER_DOMAIN)
    private val mapper = jacksonObjectMapper()
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "AniKage"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime)
    override val hasMainPage = true
    override val mainPage = listOf(MainPageData("Popular anime", "popularity"))

    private suspend fun browse(params: Map<String, String>): Pair<List<SearchResponse>, Boolean> {
        mainUrl = domain.current()
        val response = app.get("$mainUrl/api/media/anime/browse", params = params + ("adult" to "false"))
        val result = mapper.readTree(response.text)
        val cards = result.path("data").mapNotNull { item ->
            val slug = item.path("slug").asText("")
            val title = item.path("title").let { it.path("english").asText("").ifBlank { it.path("romaji").asText("") } }
            if (slug.isBlank() || title.isBlank()) return@mapNotNull null
            newAnimeSearchResponse(title, "$mainUrl/anime/info/$slug", TvType.Anime) {
                posterUrl = item.path("coverImage").path("large").asText(null)
                addSub(item.path("subCount").asInt())
                addDub(item.path("dubCount").asInt())
            }
        }
        return cards to result.path("hasNext").asBoolean()
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val (cards, more) = browse(mapOf("page" to page.toString(), "sort" to request.data))
        return newHomePageResponse(request.name, cards, hasNext = more)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        if (query.isBlank()) emptyList() else browse(mapOf("q" to query, "page" to "1")).first

    override suspend fun load(url: String): LoadResponse? {
        mainUrl = domain.current()
        val currentUrl = catalogUrl(mainUrl, url)
        if (!currentUrl.startsWith("$mainUrl/anime/info/")) return null
        val doc = app.get(currentUrl).document
        val title = doc.selectFirst("h1")?.text() ?: return null
        val slug = currentUrl.trimEnd('/').substringAfterLast('/')
        val rows = mapper.readTree(app.get("$mainUrl/api/media/anime/$slug/episodes").text)
        return newAnimeLoadResponse(title, currentUrl, TvType.Anime) {
            plot = doc.selectFirst("meta[name=description]")?.attr("content")
            posterUrl = doc.selectFirst("meta[property=og:image]")?.attr("content")
            for ((audio, status) in listOf("sub" to DubStatus.Subbed, "dub" to DubStatus.Dubbed)) {
                val label = if (audio == "sub") "subbed episodes" else "dubbed episodes"
                val count = doc.selectFirst("[title*=${label.removeSuffix("s")}]")?.attr("title")?.substringBefore(' ')?.toIntOrNull() ?: 0
                addEpisodes(status, rows.filter { it.path("number").asDouble() in 1.0..count.toDouble() }.map { row ->
                    val number = row.path("number")
                    newEpisode("$mainUrl/anime/watch/$slug?ep=$number&audio=$audio") {
                        episode = row.path("episodeInSeason").asInt(number.asInt())
                        season = row.path("seasonNumber").takeIf { it.isInt }?.asInt()
                        name = row.path("title").asText(null)
                        posterUrl = row.path("image").asText(null)
                    }
                })
            }
        }
    }

    override suspend fun loadLinks(
        data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        mainUrl = domain.current()
        val url = catalogUrl(mainUrl, data)
        if (!url.startsWith("$mainUrl/anime/watch/")) return false
        val watch = Uri.parse(url)
        val slug = watch.lastPathSegment ?: return false
        val number = watch.getQueryParameter("ep") ?: return false
        val audio = watch.getQueryParameter("audio") ?: return false
        val endpoint = "$mainUrl/api/media/anime/$slug/episodes/$number"
        try {
            val servers = mapper.readTree(app.get("$endpoint/servers").text).path("servers")
            val available = servers.filter { server -> server.path("subTypes").any { it.asText() == audio } }
            val embeds = available.mapNotNull { it.path("urls").path(audio).asText(null) }.toMutableSet()
            available.firstOrNull()?.let { server ->
                val params = mapOf("provider" to server.path("id").asText(), "lang" to audio)
                val sources = mapper.readTree(app.get("$endpoint/sources", params = params).text)
                sources.path("embedOptions").mapNotNullTo(embeds) { it.path("url").asText(null) }
            }
            for (embed in embeds) {
                if (embed.startsWith("https://") && loadExtractor(embed, url, subtitleCallback, callback)) return true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The watch page can still select a working server itself.
        }
        val media = Regex("""(?i)https?://.*\.(m3u8|mp4)(?:[?#].*)?$""")
        val request = WebViewResolver(media).resolveUsingWebView(url, referer = mainUrl).first ?: return false
        callback(newExtractorLink(name, name, request.url.toString(), INFER_TYPE) {
            headers = request.headers.toMap()
            referer = request.header("Referer") ?: url
        })
        return true
    }
}
