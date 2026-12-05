package com.albanianproviders.vixsrc

import android.net.Uri
import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.LoadResponse.Companion.addImdbId
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import com.lagradost.cloudstream3.utils.*

class VixSrcProvider : MainAPI() {
    private val domain = ProviderDomain("VixSrc", BuildConfig.PROVIDER_DOMAIN)
    private val catalog = "https://v3-cinemeta.strem.io"
    private val mapper = jacksonObjectMapper()
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "VixSrc"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val mainPage = listOf(MainPageData("Popular movies", "movie"), MainPageData("Popular series", "series"))

    private suspend fun cards(type: String, extra: String): List<SearchResponse> {
        val rows = mapper.readTree(app.get("$catalog/catalog/$type/top$extra.json").text).path("metas")
        return rows.mapNotNull { item ->
            val id = item.path("id").asText()
            if (!id.matches(Regex("tt[0-9]+"))) return@mapNotNull null
            val tv = if (type == "movie") TvType.Movie else TvType.TvSeries
            newMovieSearchResponse(item.path("name").asText(), "$catalog/meta/$type/$id.json", tv) {
                posterUrl = item.path("poster").asText(null)
            }
        }
    }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val items = cards(request.data, if (page == 1) "" else "/skip=${(page - 1) * 100}")
        return newHomePageResponse(request.name, items, hasNext = items.size == 100)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        val extra = "/search=${Uri.encode(query.trim())}"
        return cards("movie", extra) + cards("series", extra)
    }

    override suspend fun load(url: String): LoadResponse? {
        val meta = mapper.readTree(app.get(url).text).path("meta")
        val title = meta.path("name").asText(null) ?: return null
        val id = meta.path("moviedb_id").asText(null) ?: meta.path("imdb_id").asText(null) ?: return null
        val result = if (meta.path("type").asText() == "series") {
            val episodes = meta.path("videos").mapNotNull { video ->
                val seasonNum = video.path("season").takeIf { it.isInt }?.asInt() ?: return@mapNotNull null
                val ep = video.path("episode").takeIf { it.isInt }?.asInt() ?: return@mapNotNull null
                newEpisode("tv/$id/$seasonNum/$ep") {
                    season = seasonNum
                    episode = ep
                    name = video.path("name").asText(null)
                    description = video.path("overview").asText(null)
                    posterUrl = video.path("thumbnail").asText(null)
                }
            }
            newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes)
        } else newMovieLoadResponse(title, url, TvType.Movie, "movie/$id")
        return result.apply {
            plot = meta.path("description").asText(null)
            posterUrl = meta.path("poster").asText(null)
            backgroundPosterUrl = meta.path("background").asText(null)
            year = meta.path("releaseInfo").asText().take(4).toIntOrNull()
            duration = meta.path("runtime").asText().substringBefore(' ').toIntOrNull()
            tags = meta.path("genres").map(JsonNode::asText)
            actors = meta.path("cast").map { ActorData(Actor(it.asText())) }
            addImdbId(meta.path("imdb_id").asText())
            meta.path("trailers").firstOrNull { it.path("type").asText() == "Trailer" }
                ?.path("source")?.asText()?.let { addTrailer("https://www.youtube.com/watch?v=$it") }
        }
    }

    override suspend fun loadLinks(data: String, isCasting: Boolean, subtitleCallback: (SubtitleFile) -> Unit,
                                   callback: (ExtractorLink) -> Unit): Boolean {
        mainUrl = domain.current()
        val page = "$mainUrl/$data"
        val api = app.get("$mainUrl/api/$data", params = mapOf("lang" to "en", "autoplay" to "false"), referer = page)
        if (api.code != 200) return false
        val embedPath = mapper.readTree(api.text).path("src").asText()
        if (!embedPath.startsWith("/embed/")) return false
        val embed = "$mainUrl$embedPath"
        val script = app.get(embed, referer = page).document.select("script")
            .firstOrNull { it.data().contains("window.masterPlaylist") }?.data() ?: return false
        val config = script.substringAfter("window.masterPlaylist").substringBefore("window.")
        val base = Regex("""url:\s*'([^']+)'""").find(config)?.groupValues?.get(1) ?: return false
        val playlist = Uri.parse(base).buildUpon()
        for (match in Regex("""'(\w+)':\s*'([^']*)'""").findAll(config)) {
            playlist.appendQueryParameter(match.groupValues[1], match.groupValues[2])
        }
        playlist.appendQueryParameter("lang", "en")
        val link = playlist.build().toString()
        val manifest = app.get(link, referer = embed).text
        if (!manifest.trimStart().startsWith("#EXTM3U")) return false
        val height = Regex("""RESOLUTION=\d+x(\d+)""").findAll(manifest).map { it.groupValues[1].toInt() }.maxOrNull()
        callback(newExtractorLink(name, name, link, ExtractorLinkType.M3U8) {
            referer = embed
            quality = height ?: Qualities.Unknown.value
        })
        return true
    }
}
