package com.avidviewer.tv.data

import android.util.Xml
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

const val USER_AGENT = "AvidViewer/1.0 (Android TV)"

object Net {
    /**
     * A stalled download gives up after 45 s without a byte (it used to wait 2 minutes, DATA-08). A request that
     * fails before anything is read (no connection, a timeout waiting for the answer, a busy server) is tried
     * again after 1 s and then 3 s; once data is flowing it isn't, so nothing is read twice.
     */
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /** Pauses before the 2nd and 3rd tries (tests make them short). */
    @Volatile var backoffMs = longArrayOf(1_000L, 3_000L)

    /**
     * Downloads [url] and hands its body to [block]. [onResponse] sees the answer's headers first (to keep an
     * ETag / Last-Modified for next time).
     */
    fun <T> open(url: String, onResponse: ((okhttp3.Response) -> Unit)? = null, block: (InputStream) -> T): T {
        val req = Request.Builder().url(url).header("User-Agent", USER_AGENT).build()
        var attempt = 0
        while (true) {
            val last = attempt >= backoffMs.size
            val resp = try {
                client.newCall(req).execute()
            } catch (e: IOException) {
                if (last || Thread.currentThread().isInterrupted) throw e
                Thread.sleep(backoffMs[attempt++]); continue
            }
            if (!last && (resp.code >= 500 || resp.code == 429 || resp.code == 408)) {
                resp.close(); Thread.sleep(backoffMs[attempt++]); continue
            }
            resp.use {
                if (!resp.isSuccessful) throw IOException("Server answered ${resp.code}")
                onResponse?.invoke(resp)
                val body = resp.body ?: throw IOException("Empty response")
                val raw = BufferedInputStream(body.byteStream(), 64 * 1024)
                // Some guides are served gzipped without a header saying so.
                raw.mark(2)
                val b1 = raw.read(); val b2 = raw.read()
                raw.reset()
                val stream: InputStream = if (b1 == 0x1f && b2 == 0x8b) GZIPInputStream(raw, 64 * 1024) else raw
                return block(stream)
            }
        }
    }

    /** What a server said about a file last time, to ask "has it changed?" (DATA-05). */
    data class Validators(val etag: String?, val lastModified: String?) {
        val any get() = !etag.isNullOrBlank() || !lastModified.isNullOrBlank()
        companion object { fun of(r: okhttp3.Response) = Validators(r.header("ETag"), r.header("Last-Modified")) }
    }

    /** True when the server answers 304 Not Modified to a conditional request for [url] (nothing is downloaded). */
    fun unchanged(url: String, v: Validators): Boolean {
        if (!v.any) return false
        val b = Request.Builder().url(url).header("User-Agent", USER_AGENT)
        v.etag?.takeIf { it.isNotBlank() }?.let { b.header("If-None-Match", it) }
        v.lastModified?.takeIf { it.isNotBlank() }?.let { b.header("If-Modified-Since", it) }
        return client.newCall(b.build()).execute().use { it.code == 304 }
    }

    fun text(url: String): String = open(url) { it.readBytes().toString(Charsets.UTF_8) }
}

/** Xtream Codes "player_api" provider. */
object Xtream {
    private fun api(p: Playlist, action: String? = null): String {
        val u = java.net.URLEncoder.encode(p.username, "UTF-8")
        val pw = java.net.URLEncoder.encode(p.password, "UTF-8")
        return "${p.xtreamBase()}/player_api.php?username=$u&password=$pw" + (action?.let { "&action=$it" } ?: "")
    }

    /** Checks the login. Returns null when it works, or a message explaining the problem. */
    fun checkLogin(p: Playlist): String? = try {
        val o = JSONObject(Net.text(api(p)))
        val info = o.optJSONObject("user_info")
        when {
            info == null -> "The server didn't recognise this as an Xtream Codes login."
            info.optInt("auth", 1) == 0 -> "Username or password was not accepted."
            info.optString("status").equals("Expired", true) -> "This account has expired."
            else -> null
        }
    } catch (e: Exception) {
        "Couldn't reach the server: ${e.message}"
    }

    /**
     * When the provider says the login's subscription ends (ms), from the login answer's exp_date; null when it doesn't
     * say (unlimited, or not an Xtream login). Throws when the server can't be reached.
     */
    fun expiry(p: Playlist): Long? {
        val info = JSONObject(Net.text(api(p))).optJSONObject("user_info") ?: return null
        val v = info.opt("exp_date")
        val n = when (v) { is Number -> v.toLong(); is String -> v.trim().toLongOrNull(); else -> null } ?: return null
        return if (n <= 0) null else if (n < 100_000_000_000L) n * 1000 else n
    }

    /** An Xtream login for [p]: itself, or an M3U link of the get.php?username=…&password=… kind on an Xtream server. */
    fun loginOf(p: Playlist): Playlist? {
        if (p.isXtream) return p.takeIf { it.username.isNotBlank() && it.password.isNotBlank() }
        val uri = runCatching { java.net.URI(ServerAddresses.move(p.m3uUrl.trim())) }.getOrNull() ?: return null
        if (uri.host == null || !uri.path.orEmpty().endsWith("get.php")) return null
        val q = uri.rawQuery.orEmpty().split('&').mapNotNull { kv -> kv.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to java.net.URLDecoder.decode(it[1], "UTF-8") } }.toMap()
        val u = q["username"].orEmpty(); val pw = q["password"].orEmpty()
        if (u.isBlank() || pw.isBlank()) return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        return p.copy(type = "xtream", server = "${uri.scheme ?: "http"}://${uri.host}$port", username = u, password = pw)
    }

    fun liveChannels(p: Playlist, format: String): List<Channel> = ArrayList<Channel>().also { l -> liveChannels(p, format, emptySet(), null) { l.add(it) } }

    /** Most separate category downloads [liveChannels] makes instead of one big one. */
    const val MAX_CATEGORY_CALLS = 60

    /**
     * Hands each live channel to [emit] as it's read; returns how many. Categories named in [skip] (hidden in every
     * profile) are left out when at most [MAX_CATEGORY_CALLS] categories remain: each remaining category is then
     * downloaded on its own, so a big provider's full list is never read (the caller passes [skip] only when those
     * categories hold a large share of the channels). [skipped] gets the names actually left out (none when
     * everything was downloaded in one go).
     */
    fun liveChannels(p: Playlist, format: String, skip: Set<String> = emptySet(), skipped: MutableSet<String>? = null, emit: (Channel) -> Unit): Int {
        val cats = JSONArray(Net.text(api(p, "get_live_categories")))
        val catNames = LinkedHashMap<String, String>()
        for (i in 0 until cats.length()) {
            val c = cats.optJSONObject(i) ?: continue
            catNames[c.optString("category_id")] = c.optString("category_name", "Uncategorized")
        }
        val ext = if (format == "m3u8") "m3u8" else "ts"
        val base = p.xtreamBase()
        val u = p.username; val pw = p.password
        val keepIds = catNames.filterValues { it !in skip }.keys
        val perCategory = skip.isNotEmpty() && catNames.isNotEmpty() && keepIds.size < catNames.size && keepIds.size <= MAX_CATEGORY_CALLS
        if (!perCategory) return readStreams(api(p, "get_live_streams"), p, base, u, pw, ext, catNames, emit)
        skipped?.addAll(catNames.filterKeys { it !in keepIds }.values)
        var n = 0
        for (id in keepIds) n += readStreams(api(p, "get_live_streams") + "&category_id=" + java.net.URLEncoder.encode(id, "UTF-8"), p, base, u, pw, ext, catNames, emit)
        return n
    }

    private fun readStreams(url: String, p: Playlist, base: String, u: String, pw: String, ext: String, catNames: Map<String, String>, emit: (Channel) -> Unit): Int =
        // Read the list one channel at a time: a big provider's answer is tens of MB, and holding it
        // as one string plus a JSON tree is what runs a Fire TV Stick out of memory.
        Net.open(url) { input ->
            var n = 0
            android.util.JsonReader(java.io.InputStreamReader(input, Charsets.UTF_8)).use { r ->
                if (r.peek() != android.util.JsonToken.BEGIN_ARRAY) { r.skipValue(); return@use } // empty or an error object
                r.beginArray()
                while (r.hasNext()) {
                    if (r.peek() != android.util.JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                    var id = ""; var name = ""; var cat = ""; var icon = ""; var epg = ""
                    r.beginObject()
                    while (r.hasNext()) {
                        when (r.nextName()) {
                            "stream_id" -> id = r.text()
                            "name" -> name = r.text()
                            "category_id" -> cat = r.text()
                            "stream_icon" -> icon = r.text()
                            "epg_channel_id" -> epg = r.text()
                            else -> r.skipValue()
                        }
                    }
                    r.endObject()
                    if (id.isBlank()) continue
                    n++
                    emit(
                        Channel(
                            key = "${p.id}:$id",
                            name = name.trim().ifBlank { "Channel $id" },
                            group = catNames[cat] ?: "Uncategorized",
                            logo = icon.ifBlank { null },
                            url = "$base/live/$u/$pw/$id.$ext",
                            epgId = epg.ifBlank { null },
                        )
                    )
                }
                r.endArray()
            }
            n
        }

    /** A JSON value as text: numbers and booleans as written, null as "". */
    private fun android.util.JsonReader.text(): String = when (peek()) {
        android.util.JsonToken.NULL -> { nextNull(); "" }
        android.util.JsonToken.STRING, android.util.JsonToken.NUMBER -> nextString()
        android.util.JsonToken.BOOLEAN -> nextBoolean().toString()
        else -> { skipValue(); "" }
    }
}

/** Plain M3U / M3U Plus playlists. */
object M3u {
    private val attr = Regex("""([A-Za-z0-9_-]+)="([^"]*)"""")

    /** Live channels; movies and series entries go into [vodOut] when given. */
    fun channels(p: Playlist, vodOut: MutableList<VodItem>? = null): List<Channel> =
        read(p, if (vodOut == null) null else { v -> vodOut.add(v) })

    /** Live channels; each movie or series entry is handed to [onVod] as it's read (none kept here). */
    fun read(p: Playlist, onVod: ((VodItem) -> Unit)?): List<Channel> = ArrayList<Channel>().also { l -> read(p, { l.add(it) }, onVod) }

    /** Hands each live channel to [onLive] and each movie/series entry to [onVod] as the file is read; returns live count. */
    fun read(p: Playlist, onLive: (Channel) -> Unit, onVod: ((VodItem) -> Unit)?): Int = Net.open(ServerAddresses.move(p.m3uUrl.trim())) { input ->
        var n = 0
        var pending: Triple<String, Map<String, String>, String?>? = null
        // Named after the stream address, not the position, so a changed list doesn't shift favorites.
        val liveKeys = ChannelKeys.Namer("${p.id}:u")
        val vodKeys = ChannelKeys.Namer("${p.id}:vu")
        input.bufferedReader().forEachLine { raw ->
            val line = raw.trim()
            when {
                line.startsWith("#EXTINF", true) -> {
                    val attrs = attr.findAll(line).associate { it.groupValues[1].lowercase() to it.groupValues[2] }
                    val name = line.substringAfterLast(',').trim().ifBlank { attrs["tvg-name"] ?: "Channel" }
                    pending = Triple(name, attrs, attrs["group-title"])
                }
                line.startsWith("#EXTGRP:", true) -> pending = pending?.let { Triple(it.first, it.second, line.substringAfter(':').trim()) }
                line.isNotEmpty() && !line.startsWith("#") -> {
                    val pnd = pending
                    if (pnd != null) {
                        val url = line
                        val isMovie = url.contains("/movie/"); val isEpisode = url.contains("/series/")
                        if (isMovie || isEpisode) {
                            onVod?.invoke(
                                VodItem(
                                    key = vodKeys.next(url), playlistId = p.id, kind = if (isMovie) "movie" else "episode",
                                    name = pnd.first, logo = pnd.second["tvg-logo"]?.ifBlank { null }, url = url,
                                    category = pnd.third?.ifBlank { null } ?: "Other",
                                )
                            )
                        } else {
                            n++
                            onLive(
                                Channel(
                                    key = liveKeys.next(url, ChannelMerge.isEvent(pnd.first, pnd.third.orEmpty())),
                                    name = pnd.first,
                                    group = pnd.third?.ifBlank { null } ?: "Uncategorized",
                                    logo = pnd.second["tvg-logo"]?.ifBlank { null },
                                    url = url,
                                    epgId = pnd.second["tvg-id"]?.ifBlank { null },
                                )
                            )
                        }
                    }
                    pending = null
                }
            }
        }
        n
    }

    /** M3U Plus lists often name their guide in the header: url-tvg="...". */
    fun headerGuideUrl(p: Playlist): String? = try {
        Net.open(ServerAddresses.move(p.m3uUrl.trim())) { input ->
            val first = input.bufferedReader().readLine() ?: ""
            attr.findAll(first).firstOrNull { it.groupValues[1].lowercase() in setOf("url-tvg", "x-tvg-url") }?.groupValues?.get(2)
        }
    } catch (e: Exception) {
        null
    }
}

/** Streaming XMLTV reader that keeps only the channels we have and a time window. */
object Xmltv {
    private val fmtZ = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.US)
    }
    private val fmtNoZ = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("yyyyMMddHHmmss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
    }

    fun parseTime(s: String): Long? = try {
        val t = s.trim()
        if (t.length > 14 && (t.contains('+') || t.contains('-'))) fmtZ.get()!!.parse(t)?.time
        else fmtNoZ.get()!!.parse(t.take(14))?.time
    } catch (e: Exception) {
        null
    }

    /**
     * Reads programmes for [wanted] channel ids between [from] and [to]. [offsetMs] shifts every time
     * (for a guide published in another time zone). [directory], when given, receives every channel the
     * guide lists (id and first display name), for matching channels by hand.
     */
    fun read(
        url: String, wanted: Set<String>, from: Long, to: Long,
        offsetMs: Long = 0L, directory: MutableList<Pair<String, String>>? = null,
    ): Map<String, List<Program>> {
        val out = HashMap<String, MutableList<Program>>()
        read(url, wanted, from, to, offsetMs, directory) { id, pr -> out.getOrPut(id) { ArrayList() }.add(pr) }
        return out.mapValues { (_, v) -> v.sortedBy { it.start } }
    }

    /** The same, handing each programme to [emit] (channel id as in [wanted]) as it's read; returns how many. */
    fun read(
        url: String, wanted: Set<String>, from: Long, to: Long,
        offsetMs: Long, directory: MutableList<Pair<String, String>>?, onResponse: ((okhttp3.Response) -> Unit)? = null,
        /** Asked for each channel the guide lists (id, name) before its programmes: true = read its programmes too ([GuideMatch]). */
        also: ((String, String) -> Boolean)? = null, emit: (String, Program) -> Unit,
    ): Int = Net.open(url, onResponse) { input ->
        val wantedLower = wanted.associateByTo(HashMap()) { it.lowercase() }
        var n = 0
        val xp = Xml.newPullParser()
        xp.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        xp.setInput(input, null)
        var event = xp.eventType
        var chId: String? = null; var start = 0L; var end = 0L
        var title: String? = null; var sub: String? = null; var isNew = false; var repeat = false
        var tag: String? = null
        var dirId: String? = null; var dirName: String? = null
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> when (xp.name) {
                    "channel" -> if (directory != null) { dirId = xp.getAttributeValue(null, "id"); dirName = null }
                    "display-name" -> if (dirId != null && dirName == null) tag = "display-name"
                    "programme" -> {
                        val id = xp.getAttributeValue(null, "channel")
                        val key = id?.let { wantedLower[it.lowercase()] }
                        val s = xp.getAttributeValue(null, "start")?.let { parseTime(it) }?.plus(offsetMs)
                        val e = xp.getAttributeValue(null, "stop")?.let { parseTime(it) }?.plus(offsetMs)
                        if (key != null && s != null && e != null && e > from && s < to) {
                            chId = key; start = s; end = e; title = null; sub = null; isNew = false; repeat = false
                        } else chId = null
                    }
                    "title", "sub-title" -> tag = if (chId != null) xp.name else null
                    "new" -> if (chId != null) isNew = true
                    "premiere" -> if (chId != null) isNew = true
                    "previously-shown" -> if (chId != null) repeat = true
                }
                XmlPullParser.TEXT -> when (tag) {
                    "title" -> if (title == null) title = xp.text
                    "sub-title" -> if (sub == null) sub = xp.text
                    "display-name" -> if (dirName == null) dirName = xp.text?.trim()?.ifBlank { null }
                }
                XmlPullParser.END_TAG -> when (xp.name) {
                    "title", "sub-title", "display-name" -> tag = null
                    "channel" -> {
                        val id = dirId
                        if (directory != null && !id.isNullOrBlank()) {
                            directory.add(id to clean(dirName ?: id))
                            if (also != null && also(id, dirName ?: id)) wantedLower.getOrPut(id.lowercase()) { id }
                        }
                        dirId = null
                    }
                    "programme" -> {
                        val id = chId
                        if (id != null) {
                            val named = title ?: "Untitled"
                            // Dec 25, 2026: some guides say it in the title only, as "[New]" or in small raised letters.
                            val marked = newRx.containsMatchIn(named)
                            emit(id, Program(start, end, clean(if (marked) named.replace(newRx, " ") else named).ifEmpty { clean(named) }, sub?.let { clean(it) }, isNew || marked, repeat && !isNew && !marked)); n++
                        }
                        chId = null
                    }
                }
            }
            event = xp.next()
        }
        n
    }

    // Some community guides put emoji and [TAGS] in titles; keep titles tidy on a TV.
    private val newRx = Regex("""ᴺᴱᵂ|ᴺᵉʷ|\[(?i:new)]|\((?i:new)\)$|^NEW[:!] """)
    private val tagRx = Regex("""\[[^\]]{1,20}]""")
    private fun clean(s: String): String =
        s.replace(tagRx, " ").filter { !it.isSurrogate() && it.code !in 0x2190..0x2BFF && it != '\uFE0F' }.replace(Regex("\\s+"), " ").trim()
}
