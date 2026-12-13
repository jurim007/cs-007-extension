package com.albanianproviders.fourk

import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.albanianproviders.catalogUrl
import com.lagradost.cloudstream3.LoadResponse.Companion.addTrailer
import android.content.Context
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

@CloudstreamPlugin
class FourKHDHubPlugin : Plugin() {
    override fun load(context: Context) {
        registerMainAPI(FourKHDHubProvider())
        listOf(HubCloud(), HdStream4u(), Hubstream(), Hblinks(), Hubcdnn(), PixelDrainDev(), Hubdrive()).forEach { registerExtractorAPI(it) }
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

    override var name = "4K HDHUB"
    private val domain = ProviderDomain("FourKHDHub", BuildConfig.PROVIDER_DOMAIN)
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override val hasMainPage = true
    override val hasQuickSearch = false
    override val mainPage = listOf(
        MainPageData("Home", ""),
        MainPageData("Latest Movies", "category/movies"),
        MainPageData("Latest Episodes", "category/series"),
        MainPageData("Korean Series", "category/korean-series"),
        MainPageData("Netflix", "category/netflix"),
        MainPageData("Amazon Prime Video", "category/amazon_prime_video"),
        MainPageData("JioHotstar", "category/jiohotstar"),
        MainPageData("Disney+", "category/disney"),
        MainPageData("Apple TV+", "category/Apple_TV"),
        MainPageData("Anime", "category/anime"),
        MainPageData("4K HDR", "category/2160p-HDR"),
        MainPageData("Top IMDb", "category/imdb"),
        MainPageData("Hindi Movies", "category/hindi-movies"),
        MainPageData("English Movies", "category/english-movies"),
    )

    private val lastHomeRows = java.util.concurrent.ConcurrentHashMap<String, Listing>()

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        if (page > 1) {
            val result = listing(request.data, page)
            return newHomePageResponse(request.name, result.items, hasNext = result.hasNext)
        }

        // CloudStream awaits every category together. Keep a slow row from cancelling its siblings.
        val fresh = try {
            withTimeoutOrNull(12_000L) { listing(request.data, 1) }
        } catch (e: java.io.IOException) {
            null
        }
        val row = if (fresh != null && fresh.items.isNotEmpty()) {
            lastHomeRows[request.data] = fresh
            fresh
        } else lastHomeRows[request.data]
        return if (row == null) newHomePageResponse(emptyList<HomePageList>(), hasNext = false)
        else newHomePageResponse(request.name, row.items, hasNext = row.hasNext)
    }

    override suspend fun search(query: String): List<SearchResponse> =
        if (query.isBlank()) emptyList() else listing("", 1, query.trim()).items

    override suspend fun search(query: String, page: Int): SearchResponseList {
        if (query.isBlank()) return newSearchResponseList(emptyList(), false)
        val result = listing("", page, query.trim())
        return newSearchResponseList(result.items, result.hasNext)
    }

    private suspend fun listing(path: String, page: Int, query: String? = null): Listing {
        mainUrl = domain.current()
        val base = if (path.isBlank()) mainUrl else "$mainUrl/${path.trimStart('/')}"
        val pageUrl = when {
            page <= 1 -> base
            path.isBlank() -> "$mainUrl/page/$page/"
            else -> "${base.trimEnd('/')}/page/$page/"
        }
        val response = app.get(
            pageUrl,
            headers = requestHeaders,
            params = buildMap {
                if (!query.isNullOrBlank()) put("s", query)
            },
        )
        val document = org.jsoup.Jsoup.parse(response.text, response.url)
        return Listing(parseCards(document), document.selectFirst("a.pagination-next") != null)
    }

    override suspend fun load(url: String): LoadResponse? {
        mainUrl = domain.current()
        val pageUrl = catalogUrl(mainUrl, url)
        val response = app.get(pageUrl, headers = requestHeaders)
        val document = org.jsoup.Jsoup.parse(response.text, response.url)
        val title = document.selectFirst("h1")?.text()?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[property=og:title]")?.attr("content")
                ?.substringBefore(" - 4K")?.trim()
            ?: return null

        val cast = document.select(".metadata-item").filter { it.selectFirst(".metadata-label")?.text() == "Stars:" }
            .flatMap { it.select(".metadata-value").eachText() }.flatMap { it.split(", ") }.map { ActorData(Actor(it.substringBefore(" (")), roleString = it.substringAfter(" (", "").removeSuffix(")").ifBlank { null }) }
        val trailer = document.selectFirst("[data-trailer-url]")?.absUrl("data-trailer-url")
        val related = parseCards(document)

        val poster = document.selectFirst("meta[property=og:image]")?.attr("content")
            ?.takeIf { it.startsWith("https://") }
            ?: document.selectFirst(".movie-poster img[src], .poster img[src]")?.absUrl("src")
                ?.takeIf { it.isNotBlank() }
        val plot = document.selectFirst(".content-section p.mt-4")?.text()?.takeIf { it.isNotBlank() } ?: document.selectFirst("meta[property=og:description]")?.attr("content")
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
                (season to episode) to sources
            }.groupBy({ it.first }, { it.second }).map { (number, mirrors) ->
                val sources = mirrors.flatten().distinctBy { it.url }
                newEpisode(mapper.writeValueAsString(FourKLoadData(sources))) {
                    season = number.first
                    episode = number.second
                    name = "Episode ${number.second}"
                    posterUrl = poster
                }
            }.sortedWith(compareBy<Episode> { it.season }.thenBy { it.episode })
            if (episodes.isEmpty()) return null
            return newTvSeriesLoadResponse(title, pageUrl, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = poster
                actors = cast
                recommendations = related
                addTrailer(trailer)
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
            actors = cast
                recommendations = related
                addTrailer(trailer)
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
            if (data.trimStart().startsWith("[")) mapper.readValue<List<String>>(data).map(::FourKSource) else mapper.readValue<FourKLoadData>(data).sources
        } catch (_: Exception) {
            return false
        }

        val limit = Semaphore(4)
        return coroutineScope {
            sources.distinctBy { it.url }.map { source ->
                async { limit.withPermit { resolveSource(source.url, subtitleCallback, callback) } }
            }.awaitAll().any { it }
        }
    }

    private suspend fun resolveSource(raw: String, subtitleCallback: (SubtitleFile) -> Unit,
                                      callback: (ExtractorLink) -> Unit): Boolean {
        val found = java.util.concurrent.atomic.AtomicBoolean()
        try {
            withTimeoutOrNull(20_000L) {
                val url = if ("?id=" in raw) getRedirectLinks(raw) else raw
                if (!url.startsWith("https://")) return@withTimeoutOrNull
                val emit: (ExtractorLink) -> Unit = { link ->
                    callback(link)
                    found.set(true)
                }
                when (java.net.URI(url).host.orEmpty().split('.').first()) {
                    "hubcloud" -> HubCloud().getUrl(url, name, subtitleCallback, emit)
                    "hubdrive" -> Hubdrive().getUrl(url, name, subtitleCallback, emit)
                    else -> loadExtractor(url, mainUrl, subtitleCallback, emit)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Individual mirrors can disappear independently.
        }
        return found.get()
    }

    private fun parseCards(document: Document): List<SearchResponse> =
        document.select("a.movie-card[href]").mapNotNull { card ->
            val formats = card.select(".movie-card-format").map { it.text().trim() }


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

    private data class Listing(val items: List<SearchResponse>, val hasNext: Boolean)
}
