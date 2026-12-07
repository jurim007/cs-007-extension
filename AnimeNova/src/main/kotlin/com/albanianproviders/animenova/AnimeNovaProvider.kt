package com.albanianproviders.animenova

import android.util.Base64
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.lagradost.cloudstream3.network.WebViewResolver
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.Qualities
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.CancellationException
import java.net.URI
import com.albanianproviders.BuildConfig
import com.albanianproviders.ProviderDomain
import com.albanianproviders.catalogUrl
import com.lagradost.cloudstream3.*
import com.lagradost.cloudstream3.utils.ExtractorLink
import com.lagradost.cloudstream3.utils.loadExtractor
import org.jsoup.nodes.Element

class AnimeNovaProvider : MainAPI() {
    private val domain = ProviderDomain("AnimeNova", BuildConfig.PROVIDER_DOMAIN)
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "AnimeNova"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime)
    override val hasMainPage = true
    override val mainPage = listOf(MainPageData("AnimeNova", "home"))

    private fun cards(document: Element): List<SearchResponse> =
        document.select("h3 a[href*=/anime/]").distinctBy { it.absUrl("href") }.mapNotNull { link ->
            val title = link.selectFirst("[data-en-title]")?.text().orEmpty().ifBlank { link.text() }
            if (title.isBlank()) return@mapNotNull null
            newAnimeSearchResponse(title, link.absUrl("href"), TvType.Anime) {
                posterUrl = link.parents().firstOrNull { it.selectFirst("img") != null }
                    ?.selectFirst("img")?.absUrl("src")
            }
        }

    override suspend fun getMainPage(page: Int, request: MainPageRequest): HomePageResponse {
        mainUrl = domain.current()
        val doc = app.get("$mainUrl/").document
        val rows = mutableListOf<HomePageList>()
        fun addRow(name: String, items: List<SearchResponse>) {
            if (items.isNotEmpty()) rows.add(HomePageList(name, items))
        }
        for ((name, selector) in listOf("Spotlight" to ".swiper-spotlight", "Trending" to ".swiper-trending")) {
            val items = doc.select("$selector .swiper-slide").mapNotNull { slide ->
                val link = slide.selectFirst("a[href*=/anime/]") ?: return@mapNotNull null
                val title = slide.selectFirst("[data-en-title]")?.text()?.takeIf { it.isNotBlank() }
                    ?: slide.selectFirst("[data-nt-title]")?.text() ?: return@mapNotNull null
                newAnimeSearchResponse(title, link.absUrl("href"), TvType.Anime) {
                    posterUrl = slide.selectFirst("img")?.absUrl("src")
                }
            }.distinctBy { it.url }
            addRow(name, items)
        }
        val episodes = doc.select(".grid-episode-auto a[href*=/watch/]").mapNotNull { link ->
            val heading = link.selectFirst("h3")?.text() ?: return@mapNotNull null
            val number = link.selectFirst("span.rounded-br-md")?.text().orEmpty()
            newAnimeSearchResponse(listOf(number, heading).filter { it.isNotBlank() }.joinToString(" · "),
                link.absUrl("href"), TvType.Anime) {
                posterUrl = link.selectFirst("img")?.absUrl("src")
            }
        }
        addRow("Latest Episodes", episodes)
        val latest: Element? = doc.selectFirst(".kira-grid-listing")
        if (latest != null) addRow("Latest Anime", cards(latest))
        return newHomePageResponse(rows, hasNext = false)
    }

    override suspend fun search(query: String): List<SearchResponse> {
        if (query.isBlank()) return emptyList()
        mainUrl = domain.current()
        return cards(app.get("$mainUrl/search/", params = mapOf("s_keyword" to query)).document)
    }

    override suspend fun load(url: String): LoadResponse? {
        mainUrl = domain.current()
        val currentUrl = catalogUrl(mainUrl, url)
        val doc = app.get(currentUrl).document
        if (currentUrl.startsWith("$mainUrl/watch/")) {
            val title = doc.selectFirst("meta[property=og:title]")?.attr("content") ?: return null
            val selected = newEpisode(currentUrl) {
                name = title
                episode = doc.selectFirst(".episode-list-item.current-episode")?.attr("data-episode-search-query")?.toIntOrNull()
            }
            return newAnimeLoadResponse(title, currentUrl, TvType.Anime) {
                addEpisodes(DubStatus.Subbed, listOf(selected))
                posterUrl = doc.selectFirst("meta[property=og:image]")?.attr("content")
            }
        }
        val title = doc.selectFirst("h1 [data-en-title]")?.text() ?: doc.selectFirst("h1")?.text() ?: return null
        val episodes = doc.select("a[title][href*=/watch/]").distinctBy { it.absUrl("href") }.map { link ->
            newEpisode(link.absUrl("href")) {
                name = link.attr("title")
                episode = Regex("""(?i)episode\s+(\d+)""").find(link.attr("title"))?.groupValues?.get(1)?.toIntOrNull()
            }
        }.sortedBy { it.episode }
        return newAnimeLoadResponse(title, currentUrl, TvType.Anime) {
            addEpisodes(DubStatus.Subbed, episodes)
            plot = doc.selectFirst("[data-synopsis]")?.text()
            posterUrl = doc.selectFirst("meta[property=og:image]")?.attr("content")
        }
    }

    override suspend fun loadLinks(
        data: String,
        isCasting: Boolean,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        mainUrl = domain.current()
        val episodeUrl = catalogUrl(mainUrl, data)
        val response = app.get(episodeUrl)
        val doc = org.jsoup.Jsoup.parse(response.text, response.url)
        val sources = doc.select("[data-embed-id]").mapNotNull { server ->
            val encoded = server.attr("data-embed-id").substringAfter(':', "")
            try {
                String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                null
            }
        } + doc.select("iframe[allowfullscreen][src]").map { it.absUrl("src") }
        val players = sources.distinct().filter { it.startsWith("https://") }
        val embeddedPlayer = doc.selectFirst("iframe[allowfullscreen][src]")?.absUrl("src")
        val streams = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val tracks = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        val emit: (ExtractorLink) -> Unit = { if (streams.add(it.url)) callback(it) }
        val captions: (SubtitleFile) -> Unit = { if (tracks.add(it.url)) subtitleCallback(it) }
        val unresolved = mutableListOf<String>()
        for (player in players) {
            var emitted = false
            try {
                val host = URI(player).host.orEmpty()
                if (host.endsWith(".zpnshare.org") && loadConfiguredPlayer(player, episodeUrl, emit)) continue
                loadExtractor(player, episodeUrl, captions) { link ->
                    emit(link)
                    emitted = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Retry this host through its web player.
            }
            if (!emitted) unresolved.add(player)
        }
        for (player in unresolved) {
            try {
                if (player == embeddedPlayer && URI(player).host == "tplayer.apnshare.org" &&
                    resolveWebPlayer(episodeUrl, episodeUrl, player, captions, emit)) continue
                resolveWebPlayer(player, episodeUrl, player, captions, emit)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The next host can still serve the episode.
            }
        }
        return streams.isNotEmpty()
    }

    private suspend fun resolveWebPlayer(
        pageUrl: String,
        episodeUrl: String,
        player: String,
        subtitleCallback: (SubtitleFile) -> Unit,
        callback: (ExtractorLink) -> Unit
    ): Boolean {
        val media = Regex("""(?i)https?://.*\.(?:m3u8|mp4|mkv)(?:[?#].*)?$""")
        val (video, subtitles) = WebViewResolver(media, additionalUrls = listOf(
            Regex("""(?i)https?://.*\.(?:vtt|srt)(?:[?#].*)?$""")
        ), useOkhttp = false, timeout = 15_000L).resolveUsingWebView(pageUrl, referer = episodeUrl)
        if (video == null) return false
        for (track in subtitles.distinctBy { it.url }) {
            if (track.url.encodedPath.contains("thumbnail", true)) continue
            subtitleCallback(newSubtitleFile(track.url.pathSegments.last(), track.url.toString()) {
                headers = track.headers.toMap()
            })
        }
        callback(newExtractorLink(name, URI(player).host, video.url.toString(), INFER_TYPE) {
            headers = video.headers.toMap().filterKeys { !it.equals("Range", ignoreCase = true) }
            referer = video.header("Referer") ?: player
        })
        return true
    }

    private suspend fun loadConfiguredPlayer(player: String, episodeUrl: String, callback: (ExtractorLink) -> Unit): Boolean {
        val script = app.get(player, referer = episodeUrl).document.select("script")
            .firstOrNull { it.data().contains("var cfg =") } ?: return false
        val json = script.data().substringAfter("var cfg =").trimStart()
        val config = jacksonObjectMapper().readTree(json)
        val hls = config.path("hls").asText()
        var found = false
        if (hls.startsWith("https://")) {
            callback(newExtractorLink(name, "DCloud HLS", hls, ExtractorLinkType.M3U8) { referer = player })
            found = true
        }
        for (source in config.path("sources")) {
            val url = source.path("src").asText()
            if (!url.startsWith("https://")) continue
            callback(newExtractorLink(name, "DCloud " + source.path("label").asText(), url, ExtractorLinkType.VIDEO) {
                referer = player
                quality = source.path("q").asInt().takeIf { it > 0 } ?: Qualities.Unknown.value
            })
            found = true
        }
        return found
    }
}
