// ANZ -->
package eu.kanade.tachiyomi.animeextension.all.pimpbunny
// ANZ <--

import android.annotation.SuppressLint
import android.app.Application
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.preference.ListPreference
import androidx.preference.PreferenceScreen
import eu.kanade.tachiyomi.animesource.ConfigurableAnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Hoster.Companion.toHosterList
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import keiyoushi.annotation.Source
import keiyoushi.network.get
import keiyoushi.source.AniSource
import keiyoushi.source.model.SAnimeUpdate
import keiyoushi.utils.getPreferencesLazy
import keiyoushi.utils.parseAs
import keiyoushi.utils.toJsonString
import keiyoushi.utils.useAsJsoup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.resume

// ANZ -->
@Source
abstract class PimpBunny :
    AniSource(),
    ConfigurableAnimeSource {
    private val preferences by getPreferencesLazy()
    private val catalogCovers = LruCache<String, String>(300)

    override fun setupPreferenceScreen(screen: PreferenceScreen) {
        val qualities = arrayOf("1440p", "1080p", "720p", "480p", "360p")
        screen.addPreference(
            ListPreference(screen.context).apply {
                key = QUALITY_KEY
                title = "Calidad preferida"
                entries = arrayOf("Mejor disponible", *qualities)
                entryValues = arrayOf(BEST, *qualities)
                setDefaultValue(BEST)
                summary = "%s"
            },
        )
    }

    private companion object {
        const val QUALITY_KEY = "preferred_quality"
        const val BEST = "best"
    }

    private suspend fun loadDocument(url: String): Document {
        val response = client.get(url, ensureSuccess = false)
        if (response.isSuccessful) return response.useAsJsoup()
        response.close()
        if (response.code != 403) throw IOException("HTTP ${response.code}")

        val html = withTimeoutOrNull(25_000) { renderPage(url) }
            ?: throw IOException("PimpBunny (403): abre la fuente en WebView, completa la verificacion y vuelve a intentar.")
        return Jsoup.parse(html.parseAs<String>(), url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun renderPage(url: String, player: Boolean = false): String = withContext(Dispatchers.Main) {
        val browser = WebView(Injekt.get<Application>())
        try {
            browser.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                if (player) mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                allowContentAccess = false
                headers["User-Agent"]?.let { userAgentString = it }
            }
            if (player) {
                val width = browser.resources.displayMetrics.widthPixels
                val height = width * 9 / 16
                browser.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
                browser.layout(0, 0, width, height)
                Log.i("PBPlayer", "start v17")
            }
            val requests = ConcurrentLinkedQueue<String>()
            browser.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val path = request.url.encodedPath.orEmpty()
                    if (player && request.method == "GET" && isMainFile(path)) {
                        requests.add(request.url.toString())
                    }
                    return null
                }

                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = request.url.scheme != "https" || request.url.host?.removePrefix("www.") != baseUrl.toHttpUrl().host
            }
            val script = if (player) playerScript else pageScript
            browser.loadUrl(url)
            var result: String? = null
            val candidates = linkedSetOf<String>()
            val started = SystemClock.elapsedRealtime()
            var samples = 0

            while (result == null) {
                delay(if (player) 400 else 750)
                val current = browser.url?.toHttpUrlOrNull() ?: continue
                if (!current.isHttps || current.host.removePrefix("www.") != baseUrl.toHttpUrl().host) continue
                val value = suspendCancellableCoroutine<String?> { continuation ->
                    browser.evaluateJavascript(script) { continuation.resume(it) }
                }
                val data = value?.takeUnless { it == "null" || it.isEmpty() }
                if (!player) {
                    result = data
                    continue
                }
                val values = data?.parseAs<List<String>>().orEmpty()
                values.firstOrNull { it.startsWith("info:") && it.matches(Regex("info:[0-9,;]+")) }?.let { Log.i("PBPlayer", "menu;links;buttons " + it) }
                values.filterTo(candidates) { it.substringAfter("|").toHttpUrlOrNull() != null }
                candidates.addAll(requests)
                if (candidates.isEmpty()) continue
                if ("pending" in values) samples = 0 else samples++
                if (samples >= 4 || SystemClock.elapsedRealtime() - started > 22_000) {
                    result = candidates.toList().toJsonString()
                }
            }
            result
        } finally {
            browser.stopLoading()
            browser.destroy()
        }
    }

    override val supportsLatest = true

    override suspend fun getPopularAnime(page: Int) = listing(page)

    override suspend fun getLatestUpdates(page: Int) = listing(page, latest = true)

    override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
        val link = query.trim().toHttpUrlOrNull()
        if (link != null && link.host.removePrefix("www.") == baseUrl.toHttpUrl().host && link.encodedPath.startsWith("/videos/")) {
            val item = SAnime.create().apply {
                url = link.encodedPath
                title = slugTitle(url)
            }
            return AnimesPage(listOf(details(item)), false)
        }
        return listing(page, query.trim())
    }

    private fun slugTitle(path: String) = path.trimEnd('/').substringAfterLast('/').replace('-', ' ')

    private suspend fun listing(page: Int, query: String = "", latest: Boolean = false): AnimesPage {
        val request = baseUrl.toHttpUrl().newBuilder().apply {
            if (query.isNotBlank()) addPathSegment("search").addPathSegment(query).addPathSegment("")
            if (latest) addQueryParameter("sort_by", "post_date")
            if (page > 1) addQueryParameter("page", page.toString())
        }.build()
        val doc = loadDocument(request.toString())
        val items = doc.select("a[href*=/videos/]").mapNotNull { card ->
            val link = card.absUrl("href").toHttpUrlOrNull() ?: return@mapNotNull null
            if (link.host.removePrefix("www.") != request.host || !link.encodedPath.startsWith("/videos/") || link.pathSegments[1].isBlank()) return@mapNotNull null
            val img = card.selectFirst("img") ?: card.parent()?.selectFirst("img")
            SAnime.create().apply {
                url = link.encodedPath
                title = card.attr("title").ifBlank { img?.attr("alt").orEmpty() }.ifBlank { slugTitle(url) }
                thumbnail_url = img?.absUrl("data-src")?.ifBlank { img.absUrl("src") }
            }
        }.distinctBy { it.url }
        items.forEach { item ->
            item.thumbnail_url?.toHttpUrlOrNull()?.let { catalogCovers.put(item.url.trimEnd('/'), it.toString()) }
        }
        val next = doc.selectFirst("a[rel=next], li:last-child a[class^=includes-pagination-arrow][href], a[href*=?page=${page + 1}]") != null
        return AnimesPage(items, items.isNotEmpty() && next)
    }

    override suspend fun fetchAnimeUpdate(
        anime: SAnime,
        episodes: List<SEpisode>,
        fetchDetails: Boolean,
        fetchEpisodes: Boolean,
    ) = SAnimeUpdate(
        anime = if (fetchDetails) details(anime) else anime,
        episodes = if (fetchEpisodes) {
            listOf(
                SEpisode.create().apply {
                    url = anime.url
                    name = "Video"
                    episode_number = 1f
                },
            )
        } else {
            episodes
        },
    )

    private suspend fun details(anime: SAnime): SAnime {
        val doc = loadDocument(getAnimeUrl(anime))
        return SAnime.create().apply {
            url = anime.url
            title = doc.select("h1").text().ifBlank { doc.select("meta[property=og:title]").attr("content") }.ifBlank { anime.title }
            // The app may return a previously saved social image instead of the current catalog cover.
            thumbnail_url = catalogCovers.get(anime.url.trimEnd('/'))
                ?: anime.thumbnail_url?.toHttpUrlOrNull()?.toString()
                ?: doc.selectFirst("video[poster]")?.absUrl("poster")?.toHttpUrlOrNull()?.toString()
                ?: doc.selectFirst("meta[property=og:image]")?.absUrl("content")?.toHttpUrlOrNull()?.toString()
            description = doc.select("meta[name=description]").attr("content")
            status = SAnime.COMPLETED
        }
    }

    override suspend fun fetchHosterList(episode: SEpisode): List<Hoster> {
        val page = getEpisodeUrl(episode)
        val json = withTimeoutOrNull(30_000) { renderPage(page, player = true) }
        val videos = videosFrom(page, json?.parseAs<List<String>>().orEmpty())
        Log.i("PBPlayer", "resolved count=" + videos.size + " heights=" + videos.map { it.videoTitle })
        if (videos.isEmpty()) throw IOException("PimpBunny: no se detecto el archivo del video principal. Abre la ficha en WebView.")
        val available = coroutineScope {
            videos.distinctBy { it.videoTitle }.chunked(3).flatMap { batch ->
                batch.map { video ->
                    async {
                        try {
                            resolveFile(page, video)
                        } catch (_: IOException) {
                            null
                        }
                    }
                }.awaitAll().filterNotNull()
            }
        }
        Log.i("PBPlayer", "Available=" + available.map { it.videoTitle })
        if (available.isEmpty()) throw IOException("PimpBunny: no se pudo abrir el archivo")
        val preference = preferences.getString(QUALITY_KEY, BEST)
        val selected = preferredIndex(available.map { it.videoTitle }, preference)
        val first = available[selected]
        val preferred = Video(videoUrl = first.videoUrl, videoTitle = first.videoTitle, headers = first.headers, preferred = true)
        return (listOf(preferred) + available.filterIndexed { index, _ -> index != selected }).toHosterList()
    }

    private suspend fun resolveFile(page: String, video: Video): Video {
        val link = video.videoUrl.toHttpUrl()
        if (link.host != baseUrl.toHttpUrl().host || !link.isHttps || !link.encodedPath.startsWith("/get_video/")) return video
        val ua = headers["User-Agent"] ?: WebSettings.getDefaultUserAgent(Injekt.get<Application>())
        val playback = headers.newBuilder().set("User-Agent", ua).set("Referer", page).build()
        val file = withTimeoutOrNull(12_000) { openFile(link, page, ua) } ?: throw IOException("PimpBunny: no se pudo abrir el archivo")
        val probe = playback.newBuilder().set("Range", "bytes=0-1").build()
        client.get(file, probe, ensureSuccess = false).use {
            if (!it.isSuccessful || it.header("Content-Type")?.startsWith("text/") == true) throw IOException("Media unavailable")
            Log.i("PBPlayer", "Media response=" + it.code + " type=" + it.header("Content-Type")?.substringBefore(";") + " size=" + it.header("Content-Range")?.substringAfterLast("/"))
        }
        return Video(videoUrl = file.toString(), videoTitle = video.videoTitle, headers = playback)
    }

    private suspend fun openFile(link: HttpUrl, page: String, ua: String): HttpUrl = withContext(Dispatchers.Main) {
        val browser = WebView(Injekt.get<Application>())
        try {
            var file: HttpUrl? = null
            fun checkUrl(raw: String?) {
                val url = raw?.toHttpUrlOrNull() ?: return
                if (url.isHttps && url.host != link.host && url.encodedPath != "/") file = url
            }
            browser.settings.userAgentString = ua
            browser.setDownloadListener { url, _, _, _, _ -> checkUrl(url) }
            browser.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    if (request.isForMainFrame) checkUrl(request.url.toString())
                    return file != null
                }

                override fun onPageFinished(view: WebView, url: String?) {
                    checkUrl(url)
                    Log.i("PBPlayer", "File navigation: external=" + (url?.toHttpUrlOrNull()?.host != link.host) + " media=" + (file != null))
                }
            }
            browser.loadUrl(link.toString(), mapOf("Referer" to page))
            while (file == null) {
                delay(150)
                checkUrl(browser.url)
            }
            Log.i("PBPlayer", "File redirect OK")
            requireNotNull(file)
        } finally {
            browser.stopLoading()
            browser.destroy()
        }
    }
    private fun videosFrom(page: String, urls: List<String>): List<Video> {
        val playbackHeaders = headers.newBuilder().set("Referer", page).build()
        val origin = page.toHttpUrl()
        val measured = urls.filter { it.startsWith("vod:") }.associate { it.substringAfter("|") to it.substringBefore("|").removePrefix("vod:") }
        val links = urls.mapNotNull { entry ->
            val raw = entry.substringAfter("|")
            if (!raw.startsWith("/") && !raw.startsWith("https://") && !raw.startsWith("http://")) return@mapNotNull null
            val link = origin.resolve(raw) ?: return@mapNotNull null
            if (raw !in measured && (excluded.containsMatchIn(link.encodedPath) || !link.encodedPath.trimEnd('/').endsWith(".mp4", true))) return@mapNotNull null
            link
        }.distinct()
        return links.filter { it.toString() in measured || isMainFile(it.encodedPath) }.ifEmpty { links }.map { link ->
            val quality = resolution.find(link.encodedPath)?.value ?: measured[link.toString()]?.takeUnless { it == "0" }?.plus("p") ?: name
            Video(videoUrl = link.toString(), videoTitle = quality, headers = playbackHeaders)
        }.distinctBy { it.videoUrl }.sortedByDescending { it.videoTitle.removeSuffix("p").toIntOrNull() ?: 0 }
    }

    private val pageScript = """document.readyState !== 'loading' && document.querySelector('a[href*="/videos/"],video,meta[property="og:video"],main h1,main form') ? document.documentElement.outerHTML : null"""

    // Wait for the player itself. KVS can populate currentSrc after the page has finished loading.
    private val playerScript = """
        (function() {
            const urls = new Set();
            function add(raw, trusted = false) {
                if (typeof raw !== 'string' || !/^(https?:|\/)/i.test(raw)) return;
                try {
                    const url = new URL(raw, document.baseURI);
                    if (/preview|trailer|\/ads?\/|\/live\/|videos_screenshots/i.test(url.pathname)) return;
                    if (/^\/get_(?:file|video)\/.+\.mp4\/?$/i.test(url.pathname) || (trusted && /\.mp4\/?$/i.test(url.pathname))) urls.add(url.href);
                } catch (_) {}
            }
            const player = document.querySelector('#kt_player, .flowplayer, .fp-player, [class*="video-player"]');
            const video = player?.querySelector('video') || document.querySelector('main video, video');
            if (video) {
                const finite = Number.isFinite(video.duration) && video.duration > 0;
                const content = finite && video.duration > 30;
                if (finite && video.duration > 0 && /^https?:/.test(video.currentSrc)) {
                    const height = video.videoHeight || 0;
                    urls.add("vod:" + height + "|" + video.currentSrc);
                    video.querySelectorAll("source[src]").forEach(s => {
                        if (/^https?:/.test(s.src)) urls.add("vod:" + (parseInt(s.getAttribute("size") || s.getAttribute("label")) || height) + "|" + s.src);
                    });
                }
                add(video.currentSrc, content);
                add(video.src, content);
                video.querySelectorAll('source').forEach(s => add(s.src, content));
                if (!urls.size && video.paused && !video.ended) {
                    video.muted = true;
                    video.play().catch(() => {});
                }
            }
            for (const script of document.scripts) {
                const re = /\bvideo_(?:alt_)?url\d*["']?\s*:\s*["']([^"']+)/g;
                let m;
                while ((m = re.exec(script.textContent)) !== null) add(m[1].replace(/\\\//g, '/'), true);
            }
            const vars = window.flashvars || {};
            Object.keys(vars).filter(k => /^video_(alt_)?url\d*$/.test(k)).forEach(k => add(vars[k], true));
            document.querySelectorAll('a[href*="/get_file/"]').forEach(a => add(a.href));
            if (!urls.size) performance.getEntriesByType('resource').forEach(r => add(r.name));
            // The active source and its alternatives share the numeric video identifier.
            const active = Array.from(urls).find(u => /\/get_video\//.test(u));
            const id = active?.match(/\/(\d+)_\d{3,4}p\.mp4/i)?.[1];
            const quality = el => {
                const text = (el.textContent || '').trim();
                const match = text.match(/^(?:quality\s*:?\s*)?(144|240|360|480|540|576|720|1080|1440|2160|4320)\s*p\b/i) ||
                    text.match(/^(\d{3,4})p(?:HD|FHD|UHD|2K|4K|60)/i);
                if (match) return match[1];
                if (/^2k\b/i.test(text)) return '1440';
                if (/^4k\b/i.test(text)) return '2160';
            };
            const options = [...document.querySelectorAll('button, [role^="menuitem"], [data-quality], option, [class*="_list_"] [class*="_item_"]')]
                .filter(el => quality(el) && !el.closest('a[href]'));
            const rows = [...document.querySelectorAll('[class*="_list_"] [class*="_item_"]')].filter(el => quality(el));
            const available = rows.length ? rows : options;
            const menu = new Set(available.map(quality));
            if (id) {
                const html = document.documentElement.outerHTML.replace(/\\u002[fF]|\\\//g,'/').replace(/\\u0026|&amp;/g,'&');
                const links = html.match(/\/get_video\/[^"'<>\s\\]+/g) || [];
                for (const path of links) {
                    if (path.includes('/' + id + '_') && path.includes('v-acctoken=')) add(path);
                }
            }
            const qualities = new Set(Array.from(urls).map(u => u.match(/_(\d{3,4})p\.mp4/)?.[1]).filter(Boolean));
            const buttons = document.querySelectorAll('[class*="quality" i],[class*="settings" i],[aria-label*="quality" i]');
            const result = ['info:' + [...menu].join(',') + ';' + [...qualities].join(',') + ';' + buttons.length, ...urls];
            if (!video) return result;
            const state = window.pbMenu || (window.pbMenu = {attempts:{},last:0,seen:new Set(),labels:new Set()});
            if (id) state.id = id;
            if (!state.id) return result;
            for (const q of qualities) state.seen.add(q);
            for (const q of menu) state.labels.add(q);
            const now = Date.now();
            const needed = q => !state.seen.has(q) && (state.attempts[q] || 0) < 2;
            const missing = available.filter(el => needed(quality(el))).sort((a,b) => Number(quality(b))-Number(quality(a)))[0];
            const toggle = options.find(el => el.tagName === 'BUTTON' && el.className.includes('_trigger_')) ||
                options.find(el => el.tagName === 'BUTTON');
            const unfinished = [...state.labels].some(needed);
            const canOpen = toggle && !rows.length && (unfinished || !state.opened);
            const item = rows.length || menu.size > 1 ? missing : (canOpen && toggle);
            if (unfinished || !state.opened || now - state.last < 900) result.push('pending');
            if (item && !item.disabled && now - state.last > 550) {
                state.last = now;
                if (item === toggle && !rows.length) {
                    state.opened = true;
                } else {
                    const q = quality(item);
                    state.attempts[q] = (state.attempts[q] || 0) + 1;
                }
                item.click();
            }
            return result;
        })()
    """.trimIndent()

    // A live pre-roll can start before KVS exposes the requested video.
    private fun isMainFile(path: String) = mainFile.matches(path) && !excluded.containsMatchIn(path)
    private val excluded = Regex("""preview|trailer|/ads?/|/live/|videos_screenshots""", RegexOption.IGNORE_CASE)

    private val mainFile = Regex("""/get_(?:file|video)/.+\.mp4/?""", RegexOption.IGNORE_CASE)
    private val resolution = Regex("""\d{3,4}p""")
}

// The validated files are ordered from highest to lowest resolution.
internal fun preferredIndex(qualities: List<String>, preference: String?): Int {
    val limit = preference?.removeSuffix("p")?.toIntOrNull() ?: Int.MAX_VALUE
    val known = qualities.indices.filter { qualities[it].removeSuffix("p").toIntOrNull() != null }
    return known.firstOrNull { qualities[it].removeSuffix("p").toInt() <= limit } ?: known.lastOrNull() ?: 0
}
// ANZ <--
