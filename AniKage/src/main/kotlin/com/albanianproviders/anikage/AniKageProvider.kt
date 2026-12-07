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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import com.fasterxml.jackson.databind.JsonNode
import java.util.concurrent.ConcurrentHashMap

class AniKageProvider : MainAPI() {
    private val domain = ProviderDomain("AniKage", BuildConfig.PROVIDER_DOMAIN)
    private val mapper = jacksonObjectMapper()
    override var mainUrl = BuildConfig.PROVIDER_DOMAIN
    override var name = "AniKage"
    override var lang = "en"
    override val supportedTypes = setOf(TvType.Anime)
    override val hasMainPage = true
    override val mainPage = listOf(
        MainPageData("Popular anime", "popularity"),
        MainPageData("Trending anime", "trending"),
        MainPageData("Top rated anime", "score"),
        MainPageData("Recently updated anime", "updated"),
    )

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
                        episode = number.asInt()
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
        val seenLinks = ConcurrentHashMap.newKeySet<String>()
        val seenTracks = ConcurrentHashMap.newKeySet<String>()
        val emit: (ExtractorLink) -> Unit = { if (seenLinks.add(it.url)) callback(it) }
        val captions: (SubtitleFile) -> Unit = { if (seenTracks.add(it.url)) subtitleCallback(it) }
        try {
            val watchHtml = app.get(url).text
            val proxy = Regex("""PUBLIC_PROXY_URL:\s*"([^"]+)"""").find(watchHtml)
                ?.groupValues?.get(1)?.trimEnd('/')?.takeIf { it.startsWith("https://") }
            val servers = mapper.readTree(app.get("$endpoint/servers").text).path("servers")
            val limit = Semaphore(3)
            coroutineScope {
                servers.filter { server -> server.path("subTypes").any { it.asText() == audio } }.map { server ->
                    async {
                        limit.withPermit {
                            try {
                                resolveServer(server, endpoint, audio, url, proxy, captions, emit)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // One offline server should not hide the other mirrors.
                            }
                        }
                    }
                }.awaitAll()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The watch page can still choose a server if the API is unavailable.
        }
        if (seenLinks.isEmpty()) resolvePage(url, url, name, captions, emit)
        return seenLinks.isNotEmpty()
    }

    private suspend fun resolveServer(
        server: JsonNode, endpoint: String, audio: String, watch: String, proxy: String?,
        subtitles: (SubtitleFile) -> Unit, emit: (ExtractorLink) -> Unit,
    ) {
        val id = server.path("id").asText()
        val label = server.path("label").asText(id.replaceFirstChar { it.uppercase() })
        val embeds = linkedSetOf(server.path("urls").path(audio).asText(""))
        suspend fun fetchSources(mirror: String): JsonNode? = try {
            val params = mapOf("provider" to id, "lang" to audio, "server" to mirror)
            val response = app.get("$endpoint/sources", params = params, timeout = 5)
            if (response.code == 200) mapper.readTree(response.text) else null
        } catch (_: java.io.IOException) { null }
        fun asset(value: String, route: String): String? = when {
            value.startsWith("https://") -> value
            proxy != null && value.matches(Regex("[A-Za-z0-9_-]+")) -> "$proxy/$route/$value"
            else -> null
        }
        suspend fun emitSources(sources: JsonNode, mirror: String?) {
            for (option in sources.path("embedOptions")) embeds.add(option.path("url").asText())
            for (source in sources.path("sources")) {
                val hls = source.path("isM3U8").asBoolean()
                val file = asset(source.path("url").asText(), if (hls) "m3u8" else "stream") ?: continue
                if (hls) {
                    val playlist = try { app.get(file, referer = watch, timeout = 8).text }
                    catch (_: java.io.IOException) { continue }
                    if (!playlist.trimStart().startsWith("#EXTM3U")) continue
                }
                val title = listOfNotNull(label, mirror, source.path("quality").asText("")).filter { it.isNotBlank() }.distinct().joinToString(" · ")
                emit(newExtractorLink(name, title, file, if (hls) ExtractorLinkType.M3U8 else INFER_TYPE) { referer = watch })
            }
            for (track in sources.path("subtitles")) {
                if (track.path("kind").asText() == "thumbnails") continue
                val file = asset(track.path("file").asText(), "stream") ?: continue
                subtitles(newSubtitleFile(track.path("label").asText("Subtitles"), file) {
                    headers = mapOf("Referer" to watch)
                })
            }
        }
        val initial = fetchSources(id)
        if (initial != null) {
            val mirrors = initial.path("mirrors").map { it.asText() }.filter { it.isNotBlank() }.distinct()
            emitSources(initial, mirrors.firstOrNull())
            for (mirror in mirrors.drop(1)) {
                fetchSources(mirror)?.let { emitSources(it, mirror) }
            }
        }
        for (embed in embeds.filter { it.startsWith("https://") }) {
            var extracted = false
            loadExtractor(embed, watch, subtitles) { link ->
                emit(link)
                extracted = true
            }
            if (!extracted) resolvePage(embed, watch, label, subtitles, emit)
        }
    }

    private suspend fun resolvePage(page: String, watch: String, label: String,
                                    subtitleCallback: (SubtitleFile) -> Unit, callback: (ExtractorLink) -> Unit) {
        val media = Regex("""(?i)https?://.*\.(m3u8|mp4)(?:[?#].*)?$""")
        val captions = Regex("""(?i).*\.(vtt|srt)(?:[?#].*)?$""")
        val request = WebViewResolver(media, additionalUrls = listOf(captions), timeout = 12_000L)
            .resolveUsingWebView(page, referer = watch)
        val video = request.first ?: return
        for (track in request.second.distinctBy { it.url }) {
            subtitleCallback(newSubtitleFile("Subtitles", track.url.toString()))
        }
        callback(newExtractorLink(name, label, video.url.toString(), INFER_TYPE) {
            headers = video.headers.toMap()
            referer = video.header("Referer") ?: page
        })
    }
}
