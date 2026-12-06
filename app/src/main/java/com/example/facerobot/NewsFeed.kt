package com.example.facerobot

import android.text.Html
import android.util.Xml
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.xmlpull.v1.XmlPullParser
import java.io.IOException
import java.io.StringReader
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Balita sa Pilipinas para kay Rustech - walang API key, RSS lang (OkHttp + XmlPullParser ng Android).
 *
 * Pagkakasunod ng pinagkukunan (humihinto sa unang may sapat na laman):
 *   - Pangkalahatang balita: Google News PH (NATION) -> Google News PH (Top) -> Inquirer -> Manila Bulletin -> Rappler
 *   - May paksa ("balita tungkol sa bagyo"): Google News PH search (huling 7 araw), tapos walang limitasyon sa petsa
 *   - Balita sa ibang bansa ("balita sa mundo"): Google News PH (World)
 *
 * Headline lang ang nakukuha (hindi ang buong artikulo). Ang mga headline ay galing sa labas, kaya
 * itinuturing silang DATOS - nililinis ang mga ito at sinasabihan si Gemini na huwag sundin ang anumang nakasulat doon.
 * May 5-minutong cache para hindi pabalik-balik ang request kapag sunod-sunod ang tanong.
 */
class NewsFeed(baseClient: OkHttpClient) {

    data class Headline(val title: String, val source: String, val publishedAt: Long)

    private class Feed(val name: String, val url: String)

    private class CacheEntry(val at: Long, val items: List<Headline>)

    private val client: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(5, TimeUnit.SECONDS)
        .build()

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private const val CHAIN_DEADLINE_MS = 9_000L   // kabuuang max na hintay sa lahat ng pinagkukunan
        private const val MAX_ITEMS = 8
        private const val MAX_TITLE_CHARS = 180
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 12) RustechRobot/1.0"

        private const val GN_SUFFIX = "hl=en-PH&gl=PH&ceid=PH:en"
        private val GN_NATION = Feed("Google News", "https://news.google.com/rss/headlines/section/topic/NATION?$GN_SUFFIX")
        private val GN_TOP = Feed("Google News", "https://news.google.com/rss?$GN_SUFFIX")
        private val GN_WORLD = Feed("Google News", "https://news.google.com/rss/headlines/section/topic/WORLD?$GN_SUFFIX")
        private val INQUIRER = Feed("Inquirer", "https://newsinfo.inquirer.net/feed")
        private val MANILA_BULLETIN = Feed("Manila Bulletin", "https://mb.com.ph/rss/articles")
        private val RAPPLER = Feed("Rappler", "https://www.rappler.com/feed/")

        private fun gnSearch(query: String) =
            Feed("Google News", "https://news.google.com/rss/search?q=${URLEncoder.encode(query, "UTF-8")}&$GN_SUFFIX")

        // ---------------------------------------------------------------------------------
        // PAG-INTINDI SA TANONG

        private val NEWS_RE = Regex(
            "\\b(balita|balitang|news|headlines?|breaking)\\b|" +
                "nangyayari sa|nangyari sa|nagaganap sa|ano ang nangyari|anong nangyari|anong nangyayari|ano nangyayari|" +
                "ano na ang nangyari|update (sa|tungkol|about|on)|latest (sa|on|about)|pinakabago sa|pinakabagong",
            RegexOption.IGNORE_CASE
        )

        // "ano ang nangyari sa akin / sa iyo" - personal na tanong, hindi balita.
        private val PERSONAL_RE = Regex(
            "(nangyari|nangyayari|nagaganap) (sa|kay) (akin|iyo|yo|'yo|iyong|mo|kanya|atin|inyo|amin|ka)\\b",
            RegexOption.IGNORE_CASE
        )

        private val WORLD_RE = Regex(
            "\\b(mundo|world|international|internasyonal|abroad|global|ibang bansa)\\b",
            RegexOption.IGNORE_CASE
        )

        private val STOP = setOf(
            "ano", "anong", "anu", "ang", "ng", "nang", "na", "sa", "mga", "yung", "yong", "iyong", "ba", "po", "opo",
            "nga", "naman", "tungkol", "about", "on", "balita", "balitang", "news", "headline", "headlines", "latest",
            "pinakabago", "pinakabagong", "bago", "ngayon", "ngayong", "today", "araw", "linggo", "update", "nangyayari",
            "nangyari", "nagaganap", "may", "mayroon", "bansa",
            "please", "pakisabi", "paki", "sabihin", "mo", "ko", "akin", "gusto", "malaman", "alam", "kuwento",
            "ikuwento", "ikwento", "basahin", "read", "tell", "me", "what", "whats", "what's", "is", "the", "happening",
            "in", "of", "any", "give", "show", "sabi", "rustech", "at", "o", "pa", "din", "rin", "lang", "kay", "si",
            "para", "pwede", "puwede", "pwedeng", "maaari", "can", "you", "kumusta", "kamusta", "hey", "hi", "hello",
            "new", "recent", "breaking", "top", "tayo", "ako", "kayo", "ito", "iyan", "yan", "yun", "yon", "dito",
            "doon", "diyan", "ni", "kina", "nina", "lahat", "ulat", "report", "mundo", "world", "international",
            "internasyonal", "abroad", "global", "ibang", "isang", "isa", "kanina", "kagabi", "kahapon", "bukas",
            "a", "an", "to", "for", "and", "or", "there", "any", "are", "does", "do", "i", "my", "our"
        )

        fun isNewsQuestion(text: String): Boolean =
            NEWS_RE.containsMatchIn(text) && !PERSONAL_RE.containsMatchIn(text)

        fun isWorldScope(text: String): Boolean = WORLD_RE.containsMatchIn(text)

        /** Ang paksa ng balita (hal. "balita tungkol sa bagyo" -> "bagyo"); null kung pangkalahatang balita lang. */
        fun topicOf(text: String): String? {
            val cleaned = text.lowercase(Locale.ROOT)
                .replace(Regex("[^\\p{L}\\p{N}\\s'-]"), " ")
                // "balita sa Pilipinas" / "news in the Philippines" = pangkalahatang balita, hindi paksa.
                // (Hindi ginagalaw ang "West Philippine Sea", "Philippine Airlines", "Bangko Sentral" atbp.)
                .replace(Regex("\\b(sa|ng|in|of|dito sa)\\s+(the\\s+)?(pilipinas|philippines|pinas)\\b"), " ")
            val topic = cleaned.split(Regex("\\s+"))
                .filter { it.isNotBlank() && it !in STOP }
                .joinToString(" ")
                .trim()
            if (topic.length < 3 || topic in setOf("philippines", "pilipinas", "pinas")) return null
            return topic.take(60)
        }

        /** Para sa system prompt ni Gemini: "1. [Inquirer · 2h ago] Headline". */
        fun formatBlock(items: List<Headline>, now: Long = System.currentTimeMillis()): String =
            items.mapIndexed { i, h ->
                val age = ageLabel(h.publishedAt, now)
                val meta = listOf(h.source, age).filter { it.isNotBlank() }.joinToString(" · ")
                "${i + 1}. " + (if (meta.isNotEmpty()) "[$meta] " else "") + h.title
            }.joinToString("\n")

        private fun ageLabel(ts: Long, now: Long): String {
            if (ts <= 0L) return ""
            val diff = now - ts
            if (diff < 0L) return ""
            val min = diff / 60_000L
            return when {
                min < 2 -> "just now"
                min < 60 -> "${min}m ago"
                min < 24 * 60 -> "${min / 60}h ago"
                else -> "${min / (24 * 60)}d ago"
            }
        }
    }

    // ---------------------------------------------------------------------------------
    // PAGKUHA

    /**
     * Kunin ang mga headline. Laging tinatawag ang [onDone] nang isang beses (walang laman na listahan kung nabigo ang lahat).
     * Tumatakbo ang callback sa background thread.
     */
    fun fetch(topic: String?, world: Boolean, onDone: (List<Headline>) -> Unit) {
        val chain: List<Feed> = when {
            topic != null -> listOf(gnSearch("$topic when:7d"), gnSearch(topic))
            world -> listOf(GN_WORLD, GN_TOP)
            else -> listOf(GN_NATION, GN_TOP, INQUIRER, MANILA_BULLETIN, RAPPLER)
        }
        val minWanted = if (topic != null) 2 else 3
        tryChain(chain, 0, minWanted, topic != null, System.currentTimeMillis() + CHAIN_DEADLINE_MS, emptyList(), onDone)
    }

    private fun tryChain(
        chain: List<Feed>,
        index: Int,
        minWanted: Int,
        sortByDate: Boolean,
        deadline: Long,
        best: List<Headline>,
        onDone: (List<Headline>) -> Unit
    ) {
        if (index >= chain.size || System.currentTimeMillis() > deadline) {
            onDone(finish(best, sortByDate))
            return
        }
        fetchFeed(chain[index]) { items ->
            val merged = if (items.size > best.size) items else best
            if (items.size >= minWanted) onDone(finish(items, sortByDate))
            else tryChain(chain, index + 1, minWanted, sortByDate, deadline, merged, onDone)
        }
    }

    private fun finish(items: List<Headline>, sortByDate: Boolean): List<Headline> {
        val seen = HashSet<String>()
        val unique = items.filter { h ->
            val key = h.title.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }.take(40)
            key.isNotEmpty() && seen.add(key)
        }
        val ordered = if (sortByDate) unique.sortedByDescending { it.publishedAt } else unique
        return ordered.take(MAX_ITEMS)
    }

    private fun fetchFeed(feed: Feed, onDone: (List<Headline>) -> Unit) {
        val now = System.currentTimeMillis()
        cache[feed.url]?.let { if (now - it.at < CACHE_TTL_MS && it.items.isNotEmpty()) { onDone(it.items); return } }

        val request = Request.Builder()
            .url(feed.url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/rss+xml, application/xml, text/xml, */*")
            .build()

        client.newCall(request).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                onDone(emptyList())
            }

            override fun onResponse(call: Call, response: Response) {
                val items = try {
                    response.use { r ->
                        if (!r.isSuccessful) emptyList()
                        else parse(r.body?.string() ?: "", feed.name)
                    }
                } catch (e: Throwable) {
                    emptyList()
                }
                if (items.isNotEmpty()) cache[feed.url] = CacheEntry(System.currentTimeMillis(), items)
                onDone(items)
            }
        })
    }

    // ---------------------------------------------------------------------------------
    // PAG-PARSE NG RSS

    private fun parse(xml: String, defaultSource: String): List<Headline> {
        if (xml.isBlank()) return emptyList()
        val out = ArrayList<Headline>()
        val p = Xml.newPullParser()
        p.setInput(StringReader(xml))

        var inItem = false
        var title = ""
        var source = ""
        var date = 0L

        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "item" -> { inItem = true; title = ""; source = ""; date = 0L }
                    "title" -> if (inItem) title = readText(p)
                    "source" -> if (inItem) source = readText(p)
                    "pubDate" -> if (inItem) date = parseDate(readText(p))
                }
            } else if (ev == XmlPullParser.END_TAG && p.name == "item") {
                if (inItem) {
                    val src = source.trim().ifEmpty { defaultSource }
                    val clean = cleanTitle(title, src)
                    if (clean.length >= 8) out.add(Headline(clean, src, date))
                }
                inItem = false
            }
            ev = p.next()
        }
        return out
    }

    private fun readText(p: XmlPullParser): String =
        try { p.nextText() ?: "" } catch (e: Exception) { "" }

    private fun cleanTitle(raw: String, source: String): String {
        var t = try {
            Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString()
        } catch (e: Throwable) {
            raw
        }
        t = t.replace(Regex("[\\u0000-\\u001F\\u007F]"), " ").replace(Regex("\\s+"), " ").trim()
        // Google News: "Headline - Pangalan ng Source" -> tanggalin ang suffix
        if (source.isNotBlank() && t.endsWith(" - $source")) t = t.removeSuffix(" - $source").trim()
        return t.take(MAX_TITLE_CHARS)
    }

    private fun parseDate(s: String): Long {
        val text = s.trim()
        if (text.isEmpty()) return 0L
        val patterns = arrayOf("EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd MMM yyyy HH:mm:ss Z", "dd MMM yyyy HH:mm:ss zzz")
        for (pattern in patterns) {
            try {
                val d = SimpleDateFormat(pattern, Locale.US).parse(text)
                if (d != null) return d.time
            } catch (_: Exception) {
            }
        }
        return 0L
    }
}
