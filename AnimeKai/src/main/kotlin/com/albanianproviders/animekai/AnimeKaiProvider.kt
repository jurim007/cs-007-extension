package com.albanianproviders.animekai

import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.albanianproviders.catalogUrl
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.*

class AnimeKaiProvider : MainAPI() {
    private val domain = ProviderDomain("AnimeKai", BuildConfig.PROVIDER_DOMAIN)
    private val mapper = jacksonObjectMapper()
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "AnimeKai"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime)
    override val hasMainPage = true
    override val mainPage = listOf(MainPageData("AnimeKai", "home"))

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        mainUrl = domain.current()
        val doc = app.get("$mainUrl/home/").document
        val rows = doc.select("section.hero, section.latest-section, section.mini-section, section.trending")
            .mapNotNull { section ->
                val heading = if (section.hasClass("hero")) "Featured" else section.selectFirst("h2")?.text()
                val cards = section.select(".hero-slide, article.anime-card, a.mini-item, .trending a[href^=/watch/]")
                    .mapNotNull { card ->
                        val link = if (card.tagName() == "a") card else card.selectFirst("a[href^=/watch/]")
                        val path = link?.attr("href") ?: return@mapNotNull null
                        val title = card.selectFirst("[data-title-en]")?.attr("data-title-en")
                        if (!path.startsWith("/watch/") || title.isNullOrBlank()) return@mapNotNull null
                        newAnimeSearchResponse(title, "$mainUrl$path", TvType.Anime) {
                            val image = card.selectFirst("img")
                            posterUrl = image?.attr("src")?.ifBlank { image.attr("data-src") }
                        }
                    }
                if (heading.isNullOrBlank() || cards.isEmpty()) null else HomePageList(heading, cards)
            }
        return newHomePageResponse(rows, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        mainUrl = domain.current()
        val doc = app.get("$mainUrl/home/").document
        val imageHost = doc.selectFirst("html")?.attr("data-image-host").orEmpty()
        val index = mapper.readTree(app.get("$mainUrl/catalog-index.json").text)
        return index.asSequence().filter { item ->
            listOf("n", "e", "j", "na").any { item.path(it).asText("").contains(query.trim(), true) }
        }.map { item ->
            val slug = item.path("s").asText()
            newAnimeSearchResponse(item.path("n").asText(), "$mainUrl/watch/$slug/", TvType.Anime) {
                val id = item.path("i").asText()
                val imageSlug = if (slug.endsWith("-$id")) slug else "$slug-$id"
                if (imageHost.isNotBlank()) posterUrl = "$imageHost/poster/w_360/h_480/$imageSlug.webp"
            }
        }.toList()
    }

    override suspend fun load(url: String): LoadResponse? {
        mainUrl = domain.current()
        val currentUrl = catalogUrl(mainUrl, url)
        val doc = app.get(currentUrl).document
        val watch = doc.selectFirst("#watch-page") ?: return null
        val title = watch.selectFirst("h1.watch-title")?.text() ?: return null
        val rows = mapper.readTree(app.get("$mainUrl/episodes/${watch.attr("data-id")}.json").text)
        return newAnimeLoadResponse(title, currentUrl, TvType.Anime) {
            plot = watch.selectFirst("#synopsis-text")?.text()
            posterUrl = watch.selectFirst("img[src*=/poster]")?.absUrl("src")
            for ((audio, status) in listOf("sub" to DubStatus.Subbed, "dub" to DubStatus.Dubbed)) {
                if (watch.selectFirst("[data-audio=$audio]:not([disabled])") == null) continue
                addEpisodes(status, rows.mapNotNull { row ->
                    val number = row.path(0).takeIf { it.isNumber } ?: return@mapNotNull null
                    newEpisode("$currentUrl?ep=${number.asText()}#$audio") {
                        episode = number.asInt()
                        name = row.path(1).asText("").ifBlank { "Episode $number" }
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
        val audio = if (data.substringAfterLast('#') == "dub") "dub" else "sub"
        val servers = app.get(url).document.select("button[data-server]:not([disabled])")
            .map { it.attr("data-server") }.filter { it.toIntOrNull() != null }.distinct()
        val captions = Regex("""(?i).*\.(vtt|srt)(?:[?#].*)?$""")
        val emittedTracks = mutableSetOf<String>()
        var found = false
        for (server in servers) {
            // The watch page enables Start after its asynchronous episode list has selected ?ep.
            val script = """
                if (!window.__cloudstreamStarting) {
                window.__cloudstreamStarting = true;
                (function start() {
                    const button = document.querySelector('#start-player');
                    if (!button || button.disabled) { setTimeout(start, 250); return; }
                    document.querySelector('[data-server="$server"]').click();
                    document.querySelector('[data-audio=$audio]').click();
                    button.click();
                })();
                }
            """.trimIndent()
            val media = Regex("""(?i)https?://.*\.(m3u8|mp4)(?:[?#].*)?$""")
            // A caption request can follow the HLS master. Keep the WebView alive for both.
            val (_, requests) = WebViewResolver(
                Regex("(?!)"), additionalUrls = listOf(media, captions),
                useOkhttp = false, script = script, timeout = 16_000L
            ).resolveUsingWebView(url, referer = mainUrl)
            for (track in requests.filter { captions.matches(it.url.toString()) }) {
                val file = track.url.toString()
                val filename = track.url.pathSegments.lastOrNull().orEmpty()
                if (filename.contains("thumbnail", true) || !emittedTracks.add(file)) continue
                val label = filename.substringBeforeLast('.').replace(Regex("^track_\\d+_"), "")
                    .replace(Regex("_+"), " ").trim().ifBlank { "Subtitles" }
                subtitleCallback(newSubtitleFile(label, file) { headers = track.headers.toMap() })
            }
            val video = requests.firstOrNull { media.matches(it.url.toString()) } ?: continue
            callback(newExtractorLink(name, "$name ($audio, server $server)", video.url.toString(), INFER_TYPE) {
                referer = video.header("Referer") ?: url
                headers = video.headers.toMap()
            })
            found = true
        }
        return found
    }
}
