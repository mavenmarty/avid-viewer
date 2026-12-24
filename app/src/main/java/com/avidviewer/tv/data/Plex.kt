package com.avidviewer.tv.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/*
 * Plex as a playlist (Dec 24, 2026, owner: 1.35.0 adds Plex). The viewer signs in with a code at plex.tv/link, chooses a
 * server and its movie and TV libraries, and their titles join Movies, Series and Search.
 *
 * Two rules hold everywhere in this file:
 *  - The sign-in is only ever sent as a header, to Plex and to the server it's for. It's kept encrypted on this TV
 *    ([PlexStore]), outside the playlist, so nothing that sends playlists anywhere can carry it.
 *  - A saved title, poster or subtitle never holds the server's address: it holds a reference ([Plex.ref]) that is
 *    turned into the address in use when it's opened. A server's address can change at any time.
 */

/** One movie or TV library of a Plex server. */
data class PlexLibrary(val key: String, val title: String, val show: Boolean) {
    /** The category its titles are listed under ("|" separates the parts of a saved category name). */
    val category get() = "Plex · " + title.replace('|', '/')
}

/** What a Plex playlist loads. The sign-in isn't here on purpose ([PlexStore]). */
data class PlexSource(
    val serverId: String,
    val serverName: String,
    val libraries: List<PlexLibrary>,
    /** The one profile whose places and watched marks are shared with Plex ("" = none): a Plex account has a single record. */
    val watchProfile: String = "",
) {
    fun sharesWith(p: Profile) = watchProfile.isNotEmpty() && (watchProfile == p.accountKey || watchProfile == p.id)

    fun toJson(): JSONObject = JSONObject().put("server", serverId).put("name", serverName).put("watch", watchProfile)
        .put("libraries", JSONArray().apply { libraries.forEach { put(JSONObject().put("k", it.key).put("t", it.title).put("s", it.show)) } })

    companion object {
        fun fromJson(o: JSONObject): PlexSource {
            val a = o.optJSONArray("libraries") ?: JSONArray()
            return PlexSource(o.optString("server"), o.optString("name"),
                (0 until a.length()).map { a.getJSONObject(it) }.map { PlexLibrary(it.optString("k"), it.optString("t"), it.optBoolean("s")) }, o.optString("watch"))
        }
    }
}

/**
 * Why Plex couldn't do something, in the words shown to the viewer. A "file not found" to the player, so it's said at
 * once instead of being tried again several times.
 */
class PlexProblem(val kind: Kind, detail: String = "") : FileNotFoundException(kind.name + detail) {
    enum class Kind(val text: String) {
        SIGNED_OUT("Plex signed this TV out. Open Settings › Playlists, choose the Plex playlist, then Sign in again."),
        SERVER_OFF("Can't reach your Plex server. Check that it's on and connected to the internet. For viewing at home, this TV must be on the same network."),
        REFUSED("Your Plex server refused this request. Check that this account still has access to the library."),
        REMOTE_PLAN("Your Plex server wouldn't play this away from home. Plex needs a paid plan for that (Plex Pass or Remote Watch Pass). " +
            "If you're at home, put this TV on the same network as the server, not guest Wi-Fi or a VPN."),
        GONE("This title is no longer on your Plex server. Refresh the playlist in Settings › Playlists."),
        CONVERT("Your Plex server couldn't convert this title for this TV."),
    }
}

object Plex {
    /** Never a real server: ".invalid" names can't exist, so a reference that isn't resolved goes nowhere. */
    private const val HOST = "http://plex.invalid/"

    /** A saved reference to [path] on the server of playlist [pid]. */
    fun ref(pid: String, path: String) = "$HOST$pid$path"
    fun isRef(url: String?) = url != null && url.startsWith(HOST)
    /** The playlist and the path of a reference. */
    fun parse(url: String): Pair<String, String>? {
        if (!isRef(url)) return null
        val s = url.removePrefix(HOST)
        val i = s.indexOf('/')
        return if (i <= 0) null else s.substring(0, i) to s.substring(i)
    }
    fun title(pid: String, ratingKey: String) = ref(pid, "/library/metadata/$ratingKey")
    /** The title's number in a [title] reference. */
    fun ratingKey(url: String): String? = parse(url)?.second?.removePrefix("/library/metadata/")?.takeIf { it.isNotEmpty() && '/' !in it }
    /** A picture made to size by the server (the originals can be several MB). */
    fun picture(pid: String, path: String, w: Int, h: Int): String? = path.takeIf { it.startsWith("/") }
        ?.let { ref(pid, "/photo/:/transcode?width=$w&height=$h&minSize=1&url=" + URLEncoder.encode(it, "UTF-8")) }

    /** The app's connections to Plex servers (set when the app starts; tests set their own). */
    @Volatile var hub: PlexHub? = null
}

class PlexApi(
    private val clientId: String,
    private val version: String,
    private val plexTv: String = "https://plex.tv",
    private val clients: String = "https://clients.plex.tv",
    http: OkHttpClient = Net.client,
) {
    /** The answer's code, for telling "signed out" (401) from "not reachable". */
    class Refused(val code: Int) : IOException("The server answered $code")

    data class Pin(val id: Long, val code: String, val expiresInSec: Long)
    data class Link(val uri: String, val address: String, val port: Int, val local: Boolean, val relay: Boolean)
    data class Server(val id: String, val name: String, val token: String, val owned: Boolean, val links: List<Link>)
    /** A server that answered: [base] is the address that worked, [how] says which kind it was. */
    data class Connected(val name: String, val base: String, val token: String, val how: String, val home: Boolean)

    // A redirect would carry the sign-in to wherever it points; Plex's own answers never need one.
    private val http = http.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val quick = this.http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

    /** What every request says about this app, and the sign-in. */
    fun headers(token: String?): Map<String, String> = LinkedHashMap<String, String>().apply {
        put("X-Plex-Client-Identifier", clientId)
        put("X-Plex-Product", "Avid Viewer")
        put("X-Plex-Version", version)
        put("X-Plex-Platform", "Android")
        put("X-Plex-Device-Name", "Avid Viewer TV")
        if (!token.isNullOrBlank()) put("X-Plex-Token", token)
    }

    private fun request(url: String, token: String?): Request.Builder = Request.Builder().url(url).header("Accept", "application/json")
        .apply { headers(token).forEach { (k, v) -> header(k, v) } }

    private fun send(r: Request, client: OkHttpClient = http): String = client.newCall(r).execute().use {
        if (!it.isSuccessful) throw Refused(it.code)
        it.body?.string().orEmpty()
    }
    private fun container(c: Connected, path: String, start: Int = -1, size: Int = 0): JSONObject {
        val r = request(c.base + path, c.token)
        if (start >= 0) r.header("X-Plex-Container-Start", "$start").header("X-Plex-Container-Size", "$size")
        return JSONObject(send(r.build())).optJSONObject("MediaContainer") ?: JSONObject()
    }

    // ---------------- sign-in and servers ----------------

    /** A short code (4 characters) to enter at plex.tv/link. */
    fun newPin(): Pin {
        val o = JSONObject(send(request("$plexTv/api/v2/pins", null).post(ByteArray(0).toRequestBody()).build()))
        return Pin(o.getLong("id"), o.getString("code"), o.optLong("expiresIn", 900L))
    }

    /** The sign-in, once the code was entered; null while it hasn't been. */
    fun pinToken(id: Long): String? = JSONObject(send(request("$plexTv/api/v2/pins/$id", null).build())).let { if (it.isNull("authToken")) null else it.optString("authToken").ifBlank { null } }

    fun servers(token: String): List<Server> {
        val a = JSONArray(send(request("$clients/api/v2/resources?includeHttps=1&includeRelay=1", token).build()))
        return a.objects().filter { "server" in it.optString("provides").split(',') }.map { s ->
            Server(s.optString("clientIdentifier"), s.optString("name", "Plex server"), if (s.isNull("accessToken")) token else s.optString("accessToken").ifBlank { token }, s.optBoolean("owned"),
                s.optJSONArray("connections").objects().map { Link(it.optString("uri").trimEnd('/'), it.optString("address"), it.optInt("port"), it.optBoolean("local"), it.optBoolean("relay")) })
        }.sortedByDescending { it.owned }
    }

    /** Whether the server at this address answers and accepts the sign-in. */
    fun check(base: String, token: String) { send(request("$base/library/sections", token).build(), quick) }

    /**
     * The first address of [s] that answers: on the home network, then from outside, then Plex's relay. A router can
     * block Plex's secure home addresses (DNS rebinding), so a private home address is also tried without https.
     */
    fun connect(s: Server): Connected {
        val home = s.links.filter { it.local && !it.relay }
        val tries = home.filter { it.uri.isNotBlank() }.map { it.uri to "home network" } +
            home.filter { isPrivate(it.address) }.map { "http://${it.address}:${it.port}" to "home network, not encrypted" } +
            s.links.filter { !it.local && !it.relay && it.uri.startsWith("https://") }.map { it.uri to "from outside the home network" } +
            s.links.filter { it.relay && it.uri.startsWith("https://") }.map { it.uri to "through Plex's relay" }
        var refused: Refused? = null
        for ((base, how) in tries.distinctBy { it.first }) {
            try {
                check(base, s.token)
                return Connected(s.name, base, s.token, how, how.startsWith("home"))
            } catch (e: Refused) { refused = e } catch (e: InterruptedIOException) { if (Thread.interrupted()) { Thread.currentThread().interrupt(); throw e } } catch (_: IOException) { }
        }
        throw refused ?: IOException("No address of the server answered")
    }

    // ---------------- library ----------------

    /** The movie and TV libraries, each with a stamp that changes when its contents do. */
    fun libraries(c: Connected): List<Pair<PlexLibrary, String>> = container(c, "/library/sections").optJSONArray("Directory").objects()
        .filter { it.optString("type") == "movie" || it.optString("type") == "show" }
        .map { d -> PlexLibrary(d.optString("key"), d.optString("title"), d.optString("type") == "show") to listOf("contentChangedAt", "updatedAt", "scannedAt").joinToString("/") { d.optString(it) } }

    /** Hands every title of [lib] to [each], a page at a time; returns how many there were. */
    fun titles(c: Connected, lib: PlexLibrary, each: (JSONObject) -> Unit): Int = pages(c, "/library/sections/${lib.key}/all?type=${if (lib.show) 2 else 1}", Int.MAX_VALUE) { page -> page.forEach(each); true }

    /** Reads [path] page by page, up to [max] items, until [page] says it has seen enough. */
    private fun pages(c: Connected, path: String, max: Int, page: (List<JSONObject>) -> Boolean): Int {
        var at = 0
        while (at < max) {
            val m = container(c, path, at, PAGE)
            val items = m.optJSONArray("Metadata").objects()
            if (items.isEmpty()) break
            at += items.size
            if (!page(items)) break
            // A server that ignores the paging headers sends everything at once.
            if (at >= m.optInt("totalSize", if (items.size < PAGE) at else Int.MAX_VALUE) || items.size > PAGE) break
        }
        return at
    }

    fun metadata(c: Connected, ratingKey: String): JSONObject =
        container(c, "/library/metadata/$ratingKey").optJSONArray("Metadata")?.optJSONObject(0) ?: throw Refused(404)

    /** Every episode of a show. */
    fun episodes(c: Connected, showKey: String): List<JSONObject> = ArrayList<JSONObject>().also { l -> pages(c, "/library/metadata/$showKey/allLeaves", 20_000) { l.addAll(it); true } }

    /** Movies or episodes played after [since] (seconds), most recent first. */
    fun played(c: Connected, lib: PlexLibrary, since: Long): List<JSONObject> = ArrayList<JSONObject>().also { l ->
        pages(c, "/library/sections/${lib.key}/all?type=${if (lib.show) 4 else 1}&sort=lastViewedAt:desc", 500) { page ->
            val new = page.filter { it.optLong("lastViewedAt") > since }
            l.addAll(new); new.isNotEmpty()
        }
    }

    // ---------------- playing ----------------

    /** Tells the server where playback is. [state]: playing, paused, buffering or stopped. */
    fun timeline(c: Connected, session: String, ratingKey: String, state: String, timeMs: Long, durationMs: Long) {
        val q = "/:/timeline?ratingKey=$ratingKey&key=${enc("/library/metadata/$ratingKey")}&identifier=$LIBRARY&state=$state&time=$timeMs&duration=$durationMs"
        change(c, q, session) { it.post(ByteArray(0).toRequestBody()) }
    }

    fun mark(c: Connected, ratingKey: String, watched: Boolean) =
        change(c, "/:/${if (watched) "scrobble" else "unscrobble"}?identifier=$LIBRARY&key=$ratingKey", null) { it.put(ByteArray(0).toRequestBody()) }

    /** Plex documents POST and PUT for these; servers from before that only take GET. */
    private fun change(c: Connected, path: String, session: String?, verb: (Request.Builder) -> Request.Builder) {
        fun r() = request(c.base + path, c.token).apply { session?.let { header("X-Plex-Session-Identifier", it) } }
        try { send(verb(r()).build(), quick) } catch (e: Refused) {
            if (e.code != 404 && e.code != 405) throw e
            send(r().build(), quick)
        }
    }

    /**
     * The path of a stream the server converts for this TV. [soundOnly]: the picture is passed on as it is. The server is
     * asked first whether it can; "no" is a [PlexProblem].
     */
    fun conversion(c: Connected, ratingKey: String, session: String, soundOnly: Boolean, parts: Int, offsetMs: Long): String {
        val q = listOf(
            "path" to "/library/metadata/$ratingKey", "mediaIndex" to "0", "partIndex" to if (parts > 1) "-1" else "0", "protocol" to "hls",
            "directPlay" to "0", "directStream" to if (soundOnly) "1" else "0", "directStreamAudio" to "0", "subtitles" to "none",
            "location" to if (c.home) "lan" else "wan", "videoResolution" to "1920x1080", "maxVideoBitrate" to if (c.home) "20000" else "8000", "videoQuality" to "100",
            "offset" to "${offsetMs / 1000}", "session" to session, "transcodeSessionId" to session, "X-Plex-Session-Identifier" to session,
            // The Generic profile knows nothing of this TV: say what every one of them plays.
            "X-Plex-Client-Profile-Name" to "Generic",
            "X-Plex-Client-Profile-Extra" to "add-transcode-target(type=videoProfile&context=streaming&protocol=hls&container=mpegts&videoCodec=${if (soundOnly) "h264,hevc" else "h264"}&audioCodec=aac)",
        ).joinToString("&") { (k, v) -> "$k=${enc(v)}" }
        val said = container(c, "/video/:/transcode/universal/decision?$q")
        val code = said.optInt("transcodeDecisionCode", said.optInt("generalDecisionCode", 1000))
        // 1xxx is yes; 2xxx and up is a refusal.
        if (code >= 2000) throw PlexProblem(PlexProblem.Kind.CONVERT, " $code")
        return "/video/:/transcode/universal/start.m3u8?$q"
    }

    /** Frees the server from a conversion nobody watches any more. */
    fun stopConversion(c: Connected, session: String) { send(request("${c.base}/video/:/transcode/universal/stop?session=$session", c.token).build(), quick) }

    companion object {
        private const val LIBRARY = "com.plexapp.plugins.library"
        internal const val PAGE = 200
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        /** A home-network address written as numbers (never looks a name up). */
        fun isPrivate(a: String): Boolean {
            val n = a.split('.').map { it.toIntOrNull() ?: return false }
            if (n.size != 4 || n.any { it !in 0..255 }) return false
            return n[0] == 10 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] in 16..31
        }
    }
}

private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** Plex's sign-ins, on this TV only: encrypted, in their own file, by playlist. */
class PlexStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("plex", Context.MODE_PRIVATE)

    init {
        // The connection test of 1.35.0 beta 2 kept its own sign-in: this TV keeps its name at Plex, the rest goes.
        val test = context.applicationContext.getSharedPreferences("plex-test", Context.MODE_PRIVATE)
        if (test.all.isNotEmpty()) {
            test.getString("client", null)?.let { if (!prefs.contains("client")) prefs.edit().putString("client", it).apply() }
            test.edit().clear().apply()
        }
    }

    /** What Plex knows this TV by; not tied to the device or the account. */
    val clientId: String get() = synchronized(this) { prefs.getString("client", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("client", it).apply() } }

    private fun secret(k: String) = prefs.getString(k, null)?.let { Crypto.decrypt(it) }?.ifBlank { null }
    private fun secret(k: String, v: String?) = prefs.edit().apply { if (v == null) remove(k) else putString(k, Crypto.encrypt(v)) }.apply()

    fun token(pid: String): String? = secret("token|$pid")
    fun setToken(pid: String, v: String?) { secret("token|$pid", v); if (v == null) setLast(pid, null) }

    /** The home address that last worked with its sign-in, so the library still opens while the internet is down. */
    fun last(pid: String): PlexApi.Connected? = secret("last|$pid")?.let { runCatching { JSONObject(it) }.getOrNull() }
        ?.let { PlexApi.Connected(it.optString("n"), it.optString("b"), it.optString("t"), it.optString("h"), true) }
    fun setLast(pid: String, c: PlexApi.Connected?) =
        secret("last|$pid", c?.takeIf { it.home }?.let { JSONObject().put("n", it.name).put("b", it.base).put("t", it.token).put("h", it.how).toString() })

    /** When the server's plays were last read (seconds), and what the libraries' contents were stamped then. */
    fun playedAt(pid: String): Long = prefs.getLong("played|$pid", 0L)
    fun setPlayedAt(pid: String, at: Long) = prefs.edit().putLong("played|$pid", at).apply()
    fun stamp(pid: String): String = prefs.getString("stamp|$pid", "").orEmpty()
    fun setStamp(pid: String, s: String) = prefs.edit().putString("stamp|$pid", s).apply()

    /** Marks the server hasn't been told yet (it was off): title number → watched. */
    fun waiting(pid: String): Map<String, Boolean> = runCatching { JSONObject(prefs.getString("marks|$pid", "{}")!!).let { o -> o.keys().asSequence().associateWith { o.getBoolean(it) } } }.getOrDefault(emptyMap())
    fun setWaiting(pid: String, m: Map<String, Boolean>) = prefs.edit().putString("marks|$pid", JSONObject(m).toString()).apply()

    fun forget(pid: String) = prefs.edit().apply { prefs.all.keys.filter { it.endsWith("|$pid") }.forEach { remove(it) } }.apply()
}

/** A place or a watched mark Plex has for a title, under the app's own key for it. */
data class PlexPlace(val key: String, val watched: Boolean, val posMs: Long, val durMs: Long, val at: Long)

/** What's needed to play a title. */
data class PlexFile(
    val ratingKey: String, val part: String, val parts: Int, val durationMs: Long, val subtitles: List<Subtitle>, val place: PlexPlace?,
    /** "1080p · HEVC · EAC3 · MKV", for the playback log. */
    val format: String,
) {
    data class Subtitle(val path: String, val codec: String, val lang: String?, val label: String?)
}

/**
 * The connections to the servers of the Plex playlists on this TV, found again when an address stops answering. Every
 * call here can wait for the network: never on the screen's thread.
 */
class PlexHub(val store: PlexStore, val api: PlexApi, private val now: () -> Long = System::currentTimeMillis) {
    private val sources = ConcurrentHashMap<String, PlexSource>()
    private val connected = ConcurrentHashMap<String, PlexApi.Connected>()
    /** Every address used since the app started (base + "/") and its playlist and sign-in: a stream that is already open keeps working. */
    private val issued = ConcurrentHashMap<String, Pair<String, String>>()
    private val locks = ConcurrentHashMap<String, ReentrantLock>()
    /** A server that didn't answer isn't asked again for a moment (a page of posters would each wait for it). */
    private val down = ConcurrentHashMap<String, Pair<Long, PlexProblem>>()

    /** The playlists as they are now. */
    fun use(playlists: List<Playlist>) {
        val m = playlists.mapNotNull { p -> p.plex?.let { p.id to it } }.toMap()
        for (gone in sources.keys - m.keys) { sources.remove(gone); forget(gone, all = true) }
        for ((pid, s) in m) if (sources.put(pid, s)?.serverId.let { it != null && it != s.serverId }) forget(pid, all = true)
    }

    /** The address in use isn't trusted any more; the next request looks for the server again. */
    fun forget(pid: String, all: Boolean = false) {
        connected.remove(pid)
        if (all) { down.remove(pid); issued.entries.removeAll { it.value.first == pid } }
    }

    /** The playlist was removed: its sign-in goes too. */
    fun remove(pid: String) { sources.remove(pid); forget(pid, all = true); store.forget(pid) }

    /** The server's connection; [fresh] asks again even if it was just found to be off. Throws [PlexProblem]. */
    fun connection(pid: String, fresh: Boolean = false): PlexApi.Connected {
        connected[pid]?.let { return it }
        val lock = locks.getOrPut(pid) { ReentrantLock() }
        try { lock.lockInterruptibly() } catch (_: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
        try {
            connected[pid]?.let { return it }
            down[pid]?.takeIf { !fresh && now() - it.first < 20_000 }?.let { throw it.second }
            try {
                return find(pid).also { connected[pid] = it; issued["${it.base}/"] = pid to it.token; store.setLast(pid, it); down.remove(pid) }
            } catch (e: PlexProblem) { down[pid] = now() to e; throw e }
        } finally { lock.unlock() }
    }

    private fun find(pid: String): PlexApi.Connected {
        val s = sources[pid] ?: throw PlexProblem(PlexProblem.Kind.GONE)
        store.last(pid)?.let { l ->
            try { api.check(l.base, l.token); return l } catch (_: PlexApi.Refused) { store.setLast(pid, null) } catch (e: IOException) { stopIfAsked(e) }
        }
        val token = store.token(pid) ?: throw PlexProblem(PlexProblem.Kind.SIGNED_OUT)
        val server = try { api.servers(token).firstOrNull { it.id == s.serverId } } catch (e: PlexApi.Refused) {
            throw PlexProblem(if (e.code == 401) PlexProblem.Kind.SIGNED_OUT else PlexProblem.Kind.SERVER_OFF)
        } catch (e: IOException) { stopIfAsked(e); throw PlexProblem(PlexProblem.Kind.SERVER_OFF) }
            ?: throw PlexProblem(PlexProblem.Kind.REFUSED)
        return try { api.connect(server) } catch (e: PlexApi.Refused) { throw PlexProblem(PlexProblem.Kind.REFUSED) } catch (e: IOException) { stopIfAsked(e); throw PlexProblem(PlexProblem.Kind.SERVER_OFF) }
    }

    private fun stopIfAsked(e: IOException) { if (Thread.currentThread().isInterrupted) throw e }

    /** Runs [block] on the server; an address or sign-in that stopped working is looked up again once. */
    fun <T> ask(pid: String, fresh: Boolean = false, block: (PlexApi.Connected) -> T): T {
        val c = connection(pid, fresh)
        try { return block(c) } catch (e: PlexProblem) { throw e } catch (e: PlexApi.Refused) {
            if (e.code != 401) throw problem(e, c)
            store.setLast(pid, null)
        } catch (e: IOException) { stopIfAsked(e) }
        forget(pid)
        val again = connection(pid)
        try { return block(again) } catch (e: PlexProblem) { throw e } catch (e: PlexApi.Refused) { throw problem(e, again) } catch (e: IOException) {
            stopIfAsked(e); forget(pid); throw PlexProblem(PlexProblem.Kind.SERVER_OFF)
        }
    }

    private fun problem(e: PlexApi.Refused, c: PlexApi.Connected) = PlexProblem(refusal(e.code, c.home), " ${e.code}")

    /** What an answer from playlist [pid]'s server means for the viewer. */
    fun refusal(pid: String, code: Int): PlexProblem.Kind = refusal(code, connected[pid]?.home ?: true)
    private fun refusal(code: Int, home: Boolean) = when {
        code == 404 -> PlexProblem.Kind.GONE
        code in 400..499 && !home -> PlexProblem.Kind.REMOTE_PLAN
        code in 400..499 -> PlexProblem.Kind.REFUSED
        else -> PlexProblem.Kind.SERVER_OFF
    }

    /** The real address of a reference. Anything else comes back as it is. */
    fun resolve(url: String): String {
        val (pid, path) = Plex.parse(url) ?: return url
        return connection(pid).base + path
    }
    /** The headers a request to [url] needs: none unless it's on a Plex server in use. */
    fun headers(url: String): Map<String, String> = issued.entries.firstOrNull { url.startsWith(it.key) }?.let { api.headers(it.value.second) } ?: emptyMap()

    fun how(pid: String): String? = connected[pid]?.how

    // ---------------- library ----------------

    /** Changes when the playlist's libraries do. */
    fun stamp(p: Playlist): String = ask(p.id, fresh = true) { api.libraries(it) }.filter { (l, _) -> p.plex?.libraries.orEmpty().any { it.key == l.key } }.joinToString("|") { (l, s) -> l.key + "=" + s }

    /** Hands every title of the playlist's chosen libraries to [add]; returns how many movies and series. */
    fun load(p: Playlist, add: (VodItem) -> Unit, place: (PlexPlace) -> Unit): Pair<Int, Int> {
        var movies = 0; var series = 0
        for (lib in p.plex?.libraries.orEmpty()) ask(p.id) { c ->
            // Asked again after a dropped connection, a library starts over; the catalog keeps the first of each title.
            var n = 0
            api.titles(c, lib) { o -> title(p.id, lib, o)?.let { add(it); n++ }; if (!lib.show) placeOf(p.id, o)?.let(place) }
            if (lib.show) series += n else movies += n
        }
        return movies to series
    }

    private fun title(pid: String, lib: PlexLibrary, o: JSONObject): VodItem? {
        val id = o.optString("ratingKey").ifBlank { return null }
        return VodItem(
            key = "$pid:${if (lib.show) "s" else "m"}$id", playlistId = pid, kind = if (lib.show) "series" else "movie", name = o.optString("title").trim(),
            logo = Plex.picture(pid, o.optString("thumb"), 400, 600), url = Plex.title(pid, id), seriesId = if (lib.show) id else null, category = lib.category,
            added = o.optLong("addedAt"), rating = rating(o), year = o.optString("year"),
        )
    }
    private fun rating(o: JSONObject) = listOf("audienceRating", "rating").firstNotNullOfOrNull { k -> o.optDouble(k).takeIf { !it.isNaN() && it > 0 } }?.let { "%.1f".format(java.util.Locale.US, it) }.orEmpty()

    private fun info(pid: String, o: JSONObject): VodInfo {
        fun tags(k: String, max: Int) = o.optJSONArray(k).objects().take(max).joinToString(", ") { it.optString("tag") }
        return VodInfo(plot = o.optString("summary"), genre = tags("Genre", 4), year = o.optString("year"), duration = length(o.optLong("duration")).takeIf { o.optString("type") != "show" }.orEmpty(),
            cast = tags("Role", 8), director = tags("Director", 3), rating = rating(o), image = Plex.picture(pid, o.optString("art").ifBlank { o.optString("thumb") }, 1280, 720),
            certification = Certification.clean(o.optString("contentRating")))
    }
    private fun length(ms: Long): String { val m = ms / 60_000; return if (m <= 0) "" else if (m < 60) "$m min" else "${m / 60}h ${m % 60}m" }

    fun movieInfo(pid: String, ratingKey: String, place: (PlexPlace) -> Unit): VodInfo =
        ask(pid) { api.metadata(it, ratingKey) }.let { o -> placeOf(pid, o)?.let(place); info(pid, o) }

    fun seriesInfo(pid: String, showKey: String, place: (PlexPlace) -> Unit): Pair<VodInfo, List<Episode>> =
        ask(pid) { info(pid, api.metadata(it, showKey)) } to episodes(pid, showKey, place)

    /** A show's episodes; [place] hears what Plex knows of each one watched or started. */
    fun episodes(pid: String, showKey: String, place: (PlexPlace) -> Unit): List<Episode> = ask(pid) { api.episodes(it, showKey) }.mapNotNull { o ->
        val id = o.optString("ratingKey").ifBlank { return@mapNotNull null }
        placeOf(pid, o, showKey)?.let(place)
        val n = o.optInt("index")
        Episode(season = o.optInt("parentIndex").toString(), number = n, title = o.optString("title").ifBlank { "Episode $n" }, url = Plex.title(pid, id), key = "$pid:e$id",
            plot = o.optString("summary"), duration = length(o.optLong("duration")), released = episodeReleased(JSONObject().put("added", o.optLong("addedAt")), JSONObject().put("air_date", o.optString("originallyAvailableAt"))))
    }.sortedWith(compareBy({ it.season.toIntOrNull() ?: 0 }, { it.number }))

    // ---------------- places and watched marks ----------------

    /** Null when Plex has nothing for the title. */
    private fun placeOf(pid: String, o: JSONObject, show: String = o.optString("grandparentRatingKey")): PlexPlace? {
        val at = o.optLong("lastViewedAt") * 1000
        val pos = o.optLong("viewOffset"); val seen = o.optInt("viewCount") > 0
        if (at <= 0 || (pos <= 0 && !seen)) return null
        val key = if (o.optString("type") == "episode") { if (show.isBlank()) return null else "$pid:s$show:${o.optInt("parentIndex")}:${o.optInt("index")}" } else "$pid:m${o.optString("ratingKey")}"
        return PlexPlace(key, watched = pos <= 0, posMs = pos, durMs = o.optLong("duration"), at = at)
    }

    /** What was played on Plex, anywhere, since this was last asked. */
    fun played(p: Playlist): List<PlexPlace> {
        val since = store.playedAt(p.id)
        val found = p.plex?.libraries.orEmpty().flatMap { lib -> ask(p.id) { api.played(it, lib, since) } }
        found.maxOfOrNull { it.optLong("lastViewedAt") }?.let { store.setPlayedAt(p.id, it) }
        return found.mapNotNull { placeOf(p.id, it) }
    }

    /** Tells the server; if it can't be reached, the marks wait for [sendWaiting]. */
    fun mark(pid: String, ratingKeys: List<String>, watched: Boolean) {
        synchronized(store) { store.setWaiting(pid, store.waiting(pid) + ratingKeys.associateWith { watched }) }
        sendWaiting(pid)
    }
    fun sendWaiting(pid: String) {
        for ((k, watched) in store.waiting(pid)) {
            // A title that's gone from the server has nothing left to mark.
            try { ask(pid) { api.mark(it, k, watched) } } catch (e: PlexProblem) { if (e.kind != PlexProblem.Kind.GONE) return }
            synchronized(store) { val w = store.waiting(pid); if (w[k] == watched) store.setWaiting(pid, w - k) }
        }
    }

    // ---------------- playing ----------------

    fun file(pid: String, ratingKey: String): PlexFile {
        val o = ask(pid, fresh = true) { api.metadata(it, ratingKey) }
        val media = o.optJSONArray("Media").objects().firstOrNull { it.optJSONArray("Part").objects().isNotEmpty() } ?: throw PlexProblem(PlexProblem.Kind.GONE)
        val parts = media.optJSONArray("Part").objects()
        val res = media.optString("videoResolution").let { if (it.isNotBlank() && it.all(Char::isDigit)) "${it}p" else it.uppercase() }
        return PlexFile(ratingKey, parts[0].optString("key").takeIf { it.startsWith("/") } ?: throw PlexProblem(PlexProblem.Kind.GONE), parts.size, o.optLong("duration"),
            // Subtitles beside the file (those inside it, the player finds by itself).
            parts[0].optJSONArray("Stream").objects().filter { it.optInt("streamType") == 3 && it.optString("key").startsWith("/") }
                .map { PlexFile.Subtitle(it.optString("key"), it.optString("codec").lowercase(), it.optString("languageTag").ifBlank { it.optString("languageCode") }.ifBlank { null }, it.optString("displayTitle").ifBlank { null }) },
            placeOf(pid, o), listOf(res, media.optString("videoCodec").uppercase(), media.optString("audioCodec").uppercase(), media.optString("container").uppercase()).filter { it.isNotBlank() }.joinToString(" · "))
    }

    /** A reference to the converted stream; opening it starts the conversion. */
    fun convert(pid: String, f: PlexFile, session: String, soundOnly: Boolean, offsetMs: Long): String =
        Plex.ref(pid, ask(pid) { api.conversion(it, f.ratingKey, session, soundOnly, f.parts, offsetMs) })
}

/** Lets the picture loader open Plex references: the address and the sign-in are added here, and nowhere are they saved. */
class PlexPictures : okhttp3.Interceptor {
    override fun intercept(chain: okhttp3.Interceptor.Chain): okhttp3.Response {
        val r = chain.request()
        val url = r.url.toString()
        val hub = Plex.hub
        if (!Plex.isRef(url) || hub == null) return chain.proceed(r)
        val real = hub.resolve(url)
        return client.newCall(r.newBuilder().url(real).apply { hub.headers(real).forEach { (k, v) -> header(k, v) } }.build()).execute()
            // The answer is filed under the reference, not the address.
            .newBuilder().request(r).build()
    }
    private val client by lazy { Net.client.newBuilder().followRedirects(false).followSslRedirects(false).build() }
}
