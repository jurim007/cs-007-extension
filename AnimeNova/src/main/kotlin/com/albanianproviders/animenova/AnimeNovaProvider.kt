package com.albanianproviders.animenova

import android.util.Base64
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
        val doc = app.get(episodeUrl).document
        val sources = doc.select("[data-embed-id]").mapNotNull { server ->
            val encoded = server.attr("data-embed-id").substringAfter(':', "")
            try {
                String(Base64.decode(encoded, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: IllegalArgumentException) {
                null
            }
        } + doc.select("iframe[allowfullscreen][src]").map { it.absUrl("src") }
        var found = false
        for (source in sources.distinct().filter { it.startsWith("https://") }) {
            found = loadExtractor(source, episodeUrl, subtitleCallback, callback) || found
        }
        return found
    }
}
