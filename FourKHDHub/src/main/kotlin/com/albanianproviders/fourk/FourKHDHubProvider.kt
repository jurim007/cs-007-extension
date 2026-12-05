package com.albanianproviders.fourk

import android.content.Context
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@CloudstreamPlugin
class FourKHDHubPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FourKHDHubProvider())
    }
}

private data class FourKSource(val url: String)
private data class FourKLoadData(val sources: List<FourKSource>)

class FourKHDHubProvider : MainAPI() {
    private val mapper = jacksonObjectMapper()
    private val requestHeaders = mapOf(
        "User-Agent" to
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
    )

    override var name = "FourKHDHub"
    override var mainUrl = "https://4khdhub.one"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val mainPage = listOf(
        MainPageData("English movies", "category/english-movies/"),
        MainPageData("English series", "category/english-series/"),
    )

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        val result = listing(request.data, page)
        return newHomePageResponse(request.name, result.items, hasNext = result.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        if (query.isBlank()) emptyList() else listing("", 1, query.trim()).items

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (query.isBlank()) return newSearchResponseList(emptyList(), false)
        val result = listing("", page, query.trim())
        return newSearchResponseList(result.items, result.hasNext)
    }

    private suspend fun listing(path: String, page: Int, query: String? = null): Listing {
        val base = if (path.isBlank()) mainUrl else "$mainUrl/${path.trimStart('/')}"
        val pageUrl = when {
            page <= 1 -> base
            path.isBlank() -> "$mainUrl/page/$page/"
            else -> "${base.trimEnd('/')}/page/$page/"
        }
        val document = app.get(
            pageUrl,
            headers = requestHeaders,
            params = buildMap {
                if (!query.isNullOrBlank()) put("s", query)
            },
        ).document
        return Listing(parseCards(document), document.selectFirst("a.pagination-next") != null)
    }

    override suspend fun load(url: String): LoadResponse? {
        val pageUrl = canonicalPageUrl(url) ?: return null
        val document = app.get(pageUrl, headers = requestHeaders).document
        val title = document.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" - 4K")?.trim()
            ?: return null

        if (isAnimeDetail(document)) return null

        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.startsWith("https://") }
            ?: document.selectFirst(".movie-poster img[src], .poster img[src]")?.absUrl("src")
                ?.takeIf { it.isNotBlank() }
        val plot = document.selectFirst("meta[property=og:description]")?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst(".movie-description, .description")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
        val year = Regex("\\b(19|20)\\d{2}\\b").find(title)?.value?.toIntOrNull()
        val genres = document.select("a[href*=/category/genre]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() && !it.equals("Anime", true) }
            .distinct()
        val runtime = document.select(".metadata-item").firstOrNull {
            it.selectFirst(".metadata-label")?.text()?.trim()?.trimEnd(':')
                ?.equals("Runtime", true) == true
        }?.selectFirst(".metadata-value")?.text()
        val duration = Regex("\\d+").find(runtime.orEmpty())?.value?.toIntOrNull()

        val episodeItems = document.select(".episode-download-item")
        if (episodeItems.isNotEmpty()) {
            val episodes = episodeItems.mapNotNull { item ->
                val fileTitle = item.selectFirst(".episode-file-title")?.text()?.trim()
                    ?: return@mapNotNull null
                val sources = parseSources(item, ".episode-links a[href]")
                if (sources.isEmpty()) return@mapNotNull null
                val episodeMatch = Regex("(?i)\\bS(\\d{1,2})E(\\d{1,3})\\b")
                    .find(fileTitle)
                val season = episodeMatch?.groupValues?.get(1)?.toIntOrNull()
                    ?: item.closest(".season-item")?.selectFirst(".episode-header .episode-number")
                        ?.text()?.let { Regex("\\d+").find(it)?.value?.toIntOrNull() }
                    ?: return@mapNotNull null
                val episode = episodeMatch?.groupValues?.get(2)?.toIntOrNull()
                    ?: Regex("(?i)\\bEpisode[- ]?(\\d{1,3})\\b").find(fileTitle)
                        ?.groupValues?.get(1)?.toIntOrNull()
                    ?: return@mapNotNull null
                val quality = Regex("(?i)\\b(\\d{3,4}p)\\b").find(fileTitle)
                    ?.groupValues?.get(1)?.uppercase()
                val data = mapper.writeValueAsString(FourKLoadData(sources))
                newEpisode(data) {
                    this.name = "Episode $episode${quality?.let { " · $it" }.orEmpty()}"
                    this.season = season
                    this.episode = episode
                    this.posterUrl = poster
                }
            }.sortedWith(compareBy<Episode> { it.season ?: 0 }.thenBy { it.episode ?: 0 })
                .distinctBy { "${it.season}-${it.episode}-${it.name}" }
            if (episodes.isEmpty()) return null
            return newTvSeriesLoadResponse(title, pageUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = poster
                this.plot = plot
                this.year = year
                this.duration = duration
                this.tags = genres
            }
        }

        val sources = document.select(".download-item").flatMap { item ->
            parseSources(item, "a[href]")
        }.distinctBy { it.url }
        if (sources.isEmpty()) return null

        val data = mapper.writeValueAsString(FourKLoadData(sources))
        return newMovieLoadResponse(title, pageUrl, TvType.Movie, data) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.plot = plot
            this.year = year
            this.duration = duration
            this.tags = genres
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit,
    ): Boolean {
        val sources = try {
            mapper.readValue<FourKLoadData>(data).sources
        } catch (_: Exception) {
            return false
        }

        var found = false
        for (source in sources) {
            try {
                val extracted = withTimeoutOrNull(10_000L) {
                    loadExtractor(source.url, mainUrl, subtitleCallback, callback)
                } ?: false
                found = extracted || found
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Continue to other links when an individual host is unavailable.
            }
        }
        return found
    }

    private fun parseCards(document: Document): List<SearchResponse> =
        document.select("a.movie-card[href]").mapNotNull { card ->
            val formats = card.select(".movie-card-format").map { it.text().trim() }
            if (formats.any { it.equals("Anime", true) }) return@mapNotNull null

            val title = card.selectFirst(".movie-card-title")?.text()?.trim()
                ?.takeIf { it.isNotBlank() }
                ?: card.attr("aria-label").removeSuffix(" details").trim()
                    .takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val url = card.absUrl("href").takeIf { it.isNotBlank() }
                ?: return@mapNotNull null
            val poster = card.selectFirst("img[src]")?.absUrl("src")
                ?.takeIf { it.isNotBlank() }
            val type = if (formats.any { it.equals("Series", true) }) TvType.TvSeries else TvType.Movie
            val quality = when {
                formats.any { it.equals("2160p", true) } -> SearchQuality.UHD
                formats.any { it.equals("1080p", true) } -> SearchQuality.HD
                formats.any { it.equals("720p", true) } -> SearchQuality.HD
                else -> null
            }
            val year = Regex("\\b(19|20)\\d{2}\\b").find(card.text())?.value?.toIntOrNull()
            newMovieSearchResponse(title, url, type) {
                this.posterUrl = poster
                this.year = year
                this.quality = quality
            }
        }.distinctBy { it.url }

    private fun parseSources(root: Element, selector: String): List<FourKSource> =
        root.select(selector).mapNotNull { link ->
            val url = link.absUrl("href").trim()
            if (!url.startsWith("https://")) return@mapNotNull null
            val host = url.substringAfter("https://").substringBefore('/').substringBefore('?')
            if (host.equals("4khdhub.one", true) || host.equals("4khdhub.dad", true)) {
                return@mapNotNull null
            }
            FourKSource(url)
        }.distinctBy { it.url }

    private fun isAnimeDetail(document: Document): Boolean {
        return document.select(".badge-outline a[href]").any { link ->
            link.attr("href").trimEnd('/').endsWith("/category/anime", ignoreCase = true)
        }
    }

    private fun canonicalPageUrl(url: String): String? {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://")) return null
        val host = trimmed.substringAfter("https://").substringBefore('/').substringBefore('?')
            .lowercase()
        if (host !in setOf("4khdhub.one", "4khdhub.dad")) return null
        return trimmed.substringBefore('#')
    }

    private data class Listing(val items: List<SearchResponse>, val hasNext: Boolean)
}
