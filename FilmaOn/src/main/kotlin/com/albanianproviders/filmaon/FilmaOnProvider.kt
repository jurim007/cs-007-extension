package com.albanianproviders.filmaon

import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.albanianproviders.catalogUrl
import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.newExtractorLink

@JsonIgnoreProperties(ignoreUnknown = true)
data class FilmaOnPlayerResponse(
    val embed_url: String? = null,
    val type: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class FilmaOnLoadData(
    val postId: String = "",
    val serverNumbers: List<String> = emptyList(),
    val subtitles: List<String> = emptyList(),
    val type: String = "movie",
    val episodeUrl: String? = null,
    val serverUrls: Map<String, String> = emptyMap(),
    val pageUrl: String? = null,
)

class FilmaOnProvider : MainAPI() {
    private val domain = ProviderDomain("FilmaOn", BuildConfig.PROVIDER_DOMAIN)
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "FilmaOn"
    override val supportedTypes = setOf(TvType.Movie, TvType.TvSeries)
    override var lang = "sq"
    override val hasMainPage = true
    override val hasQuickSearch = false

    override val mainPage = listOf(
        MainPageData("Filmat e fundit", "latest"),
        MainPageData("Serialet e fundit", "latest-series"),
        MainPageData("Aksion", "genre/action"),
        MainPageData("Aventurë", "genre/adventure"),
        MainPageData("Animacion", "genre/animation"),
        MainPageData("Komedi", "genre/comedy"),
        MainPageData("Krim", "genre/crime"),
        MainPageData("Dramë", "genre/drama"),
        MainPageData("Fantazi", "genre/fantasy"),
        MainPageData("Horor", "genre/horror"),
        MainPageData("Romancë", "genre/romance"),
        MainPageData("Fantashkencë", "genre/science-fiction"),
        MainPageData("Thriller", "genre/thriller"),
        MainPageData("Dokumentar", "genre/documentary"),
        MainPageData("Familje", "genre/family"),
        MainPageData("Luftë", "genre/war"),
        MainPageData("Historik", "genre/history"),
    )

    override suspend fun getMainPage(
        page: Int,
        request: MainPageRequest
    ): HomePageResponse {
        mainUrl = domain.current()
        val pageUrl = when (request.data) {
            "latest" ->
                if (page == 1) "$mainUrl/filma/" else "$mainUrl/filma/page/$page/"
            "latest-series" ->
                if (page == 1) "$mainUrl/seriale/" else "$mainUrl/seriale/page/$page/"
            else -> {
                val base = "$mainUrl/${request.data}/"
                if (page == 1) base else "$mainUrl/${request.data}/page/$page/"
            }
        }

        val document = app.get(pageUrl).document
        val items = parseCards(document).mapNotNull { it.toSearchResponse() }
        return newHomePageResponse(request.name, items)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        mainUrl = domain.current()

        return try {
            val document = app.get(
                "$mainUrl/",
                params = mapOf("s" to query),
            ).document
            parseCards(document).mapNotNull { it.toSearchResponse() }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    override suspend fun load(url: String): LoadResponse? {
        mainUrl = domain.current()
        return loadCatalogPage(catalogUrl(mainUrl, url))
    }

    private suspend fun loadCatalogPage(url: String): LoadResponse? {
        val document = try {
            app.get(url).document
        } catch (_: Throwable) {
            return null
        }

        val h1 = document.selectFirst("h1")?.text()?.trim()
            ?: document.selectFirst("meta[property=og:title]")
                ?.attr("content")
                ?.substringBefore(" me Titra Shqip")
            ?: return null
        val title = h1
            .replace(Regex("""\s+HD\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+\(\d{4}\)\s*$"""), "")
            .trim()
            .ifBlank { "Film pa titull" }
        val isSeries = url.contains("/seriale/")

        val description = document.selectFirst("meta[property=og:description]")
            ?.attr("content")
            ?.takeIf { it.isNotBlank() }
            ?: document.selectFirst("meta[name=description]")
                ?.attr("content")

        val poster = document.select("meta[property=og:image]")
            .map { it.attr("content") }
            .firstOrNull { it.startsWith("http") && it.contains("image.tmdb.org") }
            ?: document.select("meta[property=og:image]")
                .map { it.attr("content") }
                .firstOrNull { it.startsWith("http") }

        val year = Regex("""(?:\(|\b)(20\d{2}|19\d{2})(?:\)|\b)""")
            .find(h1)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()
            ?: document.select(".film24-movie-year")
                .text()
                .toIntOrNull()
            ?: Regex("""\b(19|20)\d{2}\b""")
                .find(document.select(".sheader .date").text())
                ?.value
                ?.toIntOrNull()

        val duration = Regex("""(\d+)\s*(?:min|minuta?)""",
            RegexOption.IGNORE_CASE)
            .find(document.select(".film24-movie-meta").text())
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()

        val rating = Regex("""IMDb</b>\s*(\d+(?:[.,]\d+)?)""",
            RegexOption.IGNORE_CASE)
            .find(document.html())
            ?.groupValues
            ?.get(1)
            ?.replace(',', '.')
            ?.toDoubleOrNull()

        val tags = document.select(".film24-card-meta span")
            .map { it.text().trim() }
            .filter { it.isNotBlank() && it.firstOrNull()?.isDigit() != true }
            .distinct()
        val genres = document.select("a[href*=/genre/]")
            .map { it.text().trim() }
            .filter { it.isNotBlank() }
            .distinct()

        val actorNames = document.select(".cast_list li, .persons li")
            .mapNotNull { element ->
                element.selectFirst(".name, h2, a")?.text()?.trim()
            }
            .distinct()

        val actors = actorNames.map {
            ActorData(Actor(it, null), ActorRole.Supporting, null, null)
        }

        if (isSeries) {
            val episodes = document.select("#seasons ul.episodios li").mapNotNull { item ->
                val link = item.selectFirst(".episodiotitle a[href]") ?: return@mapNotNull null
                val episodeUrl = link.absUrl("href").ifBlank { link.attr("href") }
                if (episodeUrl.isBlank()) return@mapNotNull null

                val numbers = Regex("""(\d+)\s*[-x×]\s*(\d+)""")
                    .find(item.selectFirst(".numerando")?.text().orEmpty())
                    ?.groupValues
                val episodeData = FilmaOnLoadData(
                    type = "tv",
                    episodeUrl = episodeUrl,
                )

                newEpisode(jacksonObjectMapper().writeValueAsString(episodeData)) {
                    this.name = link.text().trim().ifBlank { "Episodi" }
                    this.season = numbers?.getOrNull(1)?.toIntOrNull()
                    this.episode = numbers?.getOrNull(2)?.toIntOrNull()
                    this.posterUrl = item.selectFirst(".imagen img")
                        ?.absUrl("src")
                        ?.takeIf { it.isNotBlank() }
                }
            }

            val seriesPlot = document.selectFirst("#info .wp-content p")
                ?.text()
                ?.takeIf { it.isNotBlank() }
                ?: description

            return newTvSeriesLoadResponse(title, url, TvType.TvSeries, episodes) {
                this.posterUrl = poster
                this.backgroundPosterUrl = poster
                this.plot = seriesPlot
                this.year = year
                this.tags = if (genres.isNotEmpty()) genres else tags
                this.actors = actors
            }
        }

        val playerData = extractPlayerData(document, "movie") ?: return null
        val data = jacksonObjectMapper().writeValueAsString(playerData)

        return newMovieLoadResponse(
            title,
            url,
            TvType.Movie,
            data,
        ) {
            this.posterUrl = poster
            this.backgroundPosterUrl = poster
            this.plot = description
            this.year = year
            this.duration = duration
            this.tags = if (genres.isNotEmpty()) genres else tags
            this.actors = actors
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        mainUrl = domain.current()
        val loadData = try {
            jacksonObjectMapper().readValue<FilmaOnLoadData>(data)
        } catch (_: Throwable) {
            return false
        }

        val resolvedData = if (!loadData.episodeUrl.isNullOrBlank()) {
            val episodeDocument = try {
                app.get(catalogUrl(mainUrl, loadData.episodeUrl)).document
            } catch (_: Exception) {
                return false
            }
            extractPlayerData(episodeDocument, loadData.type)?.copy(
                subtitles = extractSubtitles(episodeDocument),
            ) ?: return false
        } else {
            loadData
        }

        resolvedData.subtitles.forEach { subtitle ->
            val name = subtitle.substringAfterLast('/').substringBefore('?')
            val lang = if (name.contains("sq", ignoreCase = true) ||
                name.contains("alban", ignoreCase = true)
            ) "Shqip" else "Titra"
            subtitleCallback(newSubtitleFile(lang, subtitle))
        }

        val referer = resolvedData.pageUrl?.let { catalogUrl(mainUrl, it) } ?: "$mainUrl/"
        val mirrors = linkedSetOf<String>()
        val resolved = mutableSetOf<String>()
        val streams = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val emit: (ExtractorLink) -> Unit = { if (streams.add(it.url)) callback(it) }
        for (number in resolvedData.serverNumbers) {
            try {
                val source = resolvedData.serverUrls[number] ?: app.post(
                    "$mainUrl/wp-admin/admin-ajax.php",
                    referer = referer,
                    headers = mapOf("X-Requested-With" to "XMLHttpRequest"),
                    data = mapOf(
                        "action" to "doo_player_ajax", "post" to resolvedData.postId,
                        "nume" to number, "type" to resolvedData.type,
                    ),
                ).parsed<FilmaOnPlayerResponse>().embed_url
                if (source.isNullOrBlank() || !source.startsWith("https://") || !mirrors.add(source)) continue
                withTimeoutOrNull(8_000L) {
                    loadExtractor(source, referer, subtitleCallback) {
                        emit(it)
                        resolved.add(source)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Another advertised mirror can still provide the video.
            }
        }

        val media = Regex("""(?i)https?://.*\.(?:mp4|m3u8|mpd)(?:[?#].*)?$""")
        for (mirror in mirrors - resolved) {
            try {
                val video = WebViewResolver(media, useOkhttp = false, timeout = 12_000L)
                    .resolveUsingWebView(mirror, referer = referer).first ?: continue
                emit(newExtractorLink(name, android.net.Uri.parse(mirror).host ?: video.url.host, video.url.toString(), INFER_TYPE) {
                    this.referer = video.header("Referer") ?: mirror
                    headers = video.headers.toMap()
                })
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
        }
        return streams.isNotEmpty()
    }

    private fun parseCards(document: org.jsoup.nodes.Document): List<FilmaOnCard> {
        return document.select("article.film24-card").mapNotNull { card ->
            val link = card.selectFirst("a[href*=/filma/], a[href*=/seriale/]")
                ?.attr("href")
                ?.trim()
                ?: return@mapNotNull null
            val url = if (link.startsWith("http")) link else "$mainUrl$link"
            val title = card.selectFirst("h3 a")?.text()?.trim()
                ?: card.selectFirst("img[alt]")?.attr("alt")?.trim()
                ?: return@mapNotNull null
            val poster = card.selectFirst("img[src]")?.attr("src")
            val year = card.selectFirst(".film24-year")?.text()?.trim()?.toIntOrNull()
                ?: Regex("""\b(19|20)\d{2}\b""").find(title)?.value?.toIntOrNull()
            val quality = card.selectFirst(".film24-quality")?.text()?.trim()
            val type = if (url.contains("/seriale/")) TvType.TvSeries else TvType.Movie

            FilmaOnCard(title, url, poster, year, quality, type)
        }.distinctBy { it.url }
    }

    private fun FilmaOnCard.toSearchResponse(): SearchResponse {
        if (type == TvType.TvSeries) {
            return newTvSeriesSearchResponse(title, url, TvType.TvSeries) {
                posterUrl = this@toSearchResponse.poster
                year = this@toSearchResponse.year
            }
        }

        return newMovieSearchResponse(title, url, TvType.Movie) {
            posterUrl = poster
            year = this@toSearchResponse.year
            quality = when (this@toSearchResponse.quality?.uppercase()) {
                "4K", "UHD" -> SearchQuality.UHD
                "1080P", "FULL HD" -> SearchQuality.HD
                "720P", "HD" -> SearchQuality.HD
                "480P", "SD" -> SearchQuality.SD
                else -> null
            }
        }
    }

    private fun extractPlayerData(
        document: org.jsoup.nodes.Document,
        defaultType: String,
    ): FilmaOnLoadData? {
        val options = document.select("li.dooplay_player_option[data-post][data-nume]").filter { it.attr("data-nume") != "trailer" }
        val firstOption = options.firstOrNull() ?: return null
        val postId = firstOption.attr("data-post").takeIf { it.isNotBlank() } ?: return null
        val serverNumbers = options.map { it.attr("data-nume") }
            .filter { it.isNotBlank() && it != "trailer" }
            .distinct()
        if (serverNumbers.isEmpty()) return null

        val type = firstOption.attr("data-type").ifBlank { defaultType }
        return FilmaOnLoadData(
            postId = postId,
            pageUrl = document.location().takeIf { it.startsWith("https://") },
            serverUrls = options.mapNotNull { option ->
                val source = option.absUrl("data-source")
                if (source.startsWith("https://")) option.attr("data-nume") to source else null
            }.toMap(),
            serverNumbers = serverNumbers,
            subtitles = extractSubtitles(document),
            type = type,
        )
    }

    private fun extractSubtitles(document: org.jsoup.nodes.Document): List<String> {
        val trackUrls = document.select("track[src]")
            .mapNotNull { it.attr("src").takeIf { src -> src.isNotBlank() } }
        val html = document.html()
        val regexUrls = Regex("""https?[^""\\\s]+?\.(?:srt|vtt)(?:\?[^""\\\s]*)?""",
            RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { it.value.replace("\\/", "/").replace("\\u0026", "&") }
            .toList()
        val urls = (trackUrls + regexUrls).distinct()
        return urls
    }

    private data class FilmaOnCard(
        val title: String,
        val url: String,
        val poster: String?,
        val year: Int?,
        val quality: String?,
        val type: TvType,
    )
}
