package com.avidviewer.tv.data

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Plex connection test (Dec 24, 2026, owner: 1.35.0 adds Plex; this comes first). Beta builds only. Signs in with a code
 * entered at plex.tv/link, finds the viewer's server and lists a few titles to play from it.
 *
 * The sign-in is sent only to Plex and to the server it's for, always as a header: never in an address, the playback
 * log or a report. It's kept encrypted on this TV and isn't part of backups or the account.
 */
class PlexApi(
    private val clientId: String,
    private val version: String,
    private val plexTv: String = "https://plex.tv",
    private val clients: String = "https://clients.plex.tv",
    private val http: OkHttpClient = Net.client,
) {
    /** The answer's code, for telling "signed out" (401) from "not reachable". */
    class Refused(val code: Int) : IOException("The server answered $code")

    data class Pin(val id: Long, val code: String, val expiresInSec: Long)
    data class Link(val uri: String, val address: String, val port: Int, val local: Boolean, val relay: Boolean)
    data class Server(val name: String, val token: String, val owned: Boolean, val links: List<Link>)
    /** A server that answered: [base] is the address that worked, [how] says which kind it was. */
    data class Connected(val name: String, val base: String, val token: String, val how: String)
    data class Item(val id: String, val episode: Boolean, val title: String, val format: String, val part: String)

    private fun request(url: String, token: String?): Request.Builder = Request.Builder().url(url)
        .header("Accept", "application/json")
        .header("X-Plex-Client-Identifier", clientId)
        .header("X-Plex-Product", "Avid Viewer")
        .header("X-Plex-Version", version)
        .header("X-Plex-Platform", "Android")
        .header("X-Plex-Device-Name", "Avid Viewer TV")
        .apply { if (!token.isNullOrBlank()) header("X-Plex-Token", token) }

    private fun send(r: Request, client: OkHttpClient = http): String = client.newCall(r).execute().use {
        if (!it.isSuccessful) throw Refused(it.code)
        it.body?.string().orEmpty()
    }

    /** A short code (4 characters) to enter at plex.tv/link. */
    fun newPin(): Pin {
        val o = JSONObject(send(request("$plexTv/api/v2/pins", null).post(ByteArray(0).toRequestBody()).build()))
        return Pin(o.getLong("id"), o.getString("code"), o.optLong("expiresIn", 900L))
    }

    /** The sign-in, once the code was entered; null while it hasn't been. */
    fun pinToken(id: Long): String? = JSONObject(send(request("$plexTv/api/v2/pins/$id", null).build())).let { if (it.isNull("authToken")) null else it.optString("authToken").ifBlank { null } }

    fun servers(token: String): List<Server> {
        val a = JSONArray(send(request("$clients/api/v2/resources?includeHttps=1&includeRelay=1", token).build()))
        return (0 until a.length()).map { a.getJSONObject(it) }.filter { "server" in it.optString("provides").split(',') }.map { s ->
            val c = s.optJSONArray("connections") ?: JSONArray()
            Server(s.optString("name", "Plex server"), if (s.isNull("accessToken")) token else s.optString("accessToken").ifBlank { token }, s.optBoolean("owned"),
                (0 until c.length()).map { c.getJSONObject(it) }.map { Link(it.optString("uri").trimEnd('/'), it.optString("address"), it.optInt("port"), it.optBoolean("local"), it.optBoolean("relay")) })
        }.sortedByDescending { it.owned }
    }

    private val quick = http.newBuilder().connectTimeout(4, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).build()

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
                send(request("$base/library/sections", s.token).build(), quick)
                return Connected(s.name, base, s.token, how)
            } catch (e: Refused) { refused = e } catch (_: IOException) { }
        }
        throw refused ?: IOException("No address of the server answered")
    }

    /** The newest movies and episodes, up to [each] of both. */
    fun newest(c: Connected, each: Int = 6): List<Item> {
        val dirs = JSONObject(send(request("${c.base}/library/sections", c.token).build())).optJSONObject("MediaContainer")?.optJSONArray("Directory") ?: JSONArray()
        val libs = (0 until dirs.length()).map { dirs.getJSONObject(it) }
        fun of(type: String, number: Int) = libs.filter { it.optString("type") == type }.flatMap { d ->
            val r = request("${c.base}/library/sections/${d.optString("key")}/all?type=$number&sort=addedAt:desc", c.token)
                .header("X-Plex-Container-Start", "0").header("X-Plex-Container-Size", "$each").build()
            val m = JSONObject(send(r)).optJSONObject("MediaContainer")?.optJSONArray("Metadata") ?: JSONArray()
            (0 until m.length()).map { m.getJSONObject(it) }
        }.sortedByDescending { it.optLong("addedAt") }.mapNotNull { item(it, number == 4) }.take(each)
        return of("movie", 1) + of("show", 4)
    }

    private fun item(o: JSONObject, episode: Boolean): Item? {
        val media = o.optJSONArray("Media")?.optJSONObject(0) ?: return null
        val part = media.optJSONArray("Part")?.optJSONObject(0)?.optString("key")?.takeIf { it.startsWith("/") } ?: return null
        val title = if (episode) "${o.optString("grandparentTitle")} · S${o.optInt("parentIndex")} E${o.optInt("index")} · ${o.optString("title")}" else o.optString("title")
        val res = media.optString("videoResolution").let { if (it.isNotBlank() && it.all(Char::isDigit)) "${it}p" else it.uppercase() }
        val format = listOf(res, media.optString("videoCodec").uppercase(), media.optString("audioCodec").uppercase(), media.optString("container").uppercase()).filter { it.isNotBlank() }.joinToString(" · ")
        return Item(o.optString("ratingKey"), episode, title, format, part)
    }

    companion object {
        /** A home-network address written as numbers (never looks a name up). */
        fun isPrivate(a: String): Boolean {
            val n = a.split('.').map { it.toIntOrNull() ?: return false }
            if (n.size != 4 || n.any { it !in 0..255 }) return false
            return n[0] == 10 || n[0] == 192 && n[1] == 168 || n[0] == 172 && n[1] in 16..31
        }
    }
}

/** The test's sign-in, on this TV only: encrypted, in its own file (backups and the account never read it). */
class PlexTestStore(context: Context) {
    private val prefs = context.getSharedPreferences("plex-test", Context.MODE_PRIVATE)
    val clientId: String get() = prefs.getString("client", null) ?: UUID.randomUUID().toString().also { prefs.edit().putString("client", it).apply() }
    var token: String?
        get() = prefs.getString("token", null)?.let { Crypto.decrypt(it) }?.ifBlank { null }
        set(v) { prefs.edit().apply { if (v == null) remove("token") else putString("token", Crypto.encrypt(v)) }.apply() }
}

/** Adds the sign-in to the player's requests to the test's Plex server, and to no other address. */
object PlexTestAuth {
    @Volatile private var server: Pair<String, String>? = null
    fun use(c: PlexApi.Connected?) { server = c?.let { "${it.base}/" to it.token } }
    /** The headers for [url]: empty unless it's on that server. */
    fun headers(url: String): Map<String, String> = server?.takeIf { url.startsWith(it.first) }?.let { mapOf("X-Plex-Token" to it.second) } ?: emptyMap()
}
