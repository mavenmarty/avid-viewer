package com.avidviewer.tv.data

import android.content.Context
import android.os.Build
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject

/**
 * Linking this TV to an avidviewer.app account (1.11.0). See src/worker/devices.js in mavenmarty/avidviewer-site.
 *
 * Settings › Account › Link this TV asks for a code ([start]), shows it with a QR code for avidviewer.app/link, and
 * polls ([poll]) until the person approves it on their phone; the TV then gets its own token. A setup code made
 * while signed in carries a link token the TV trades for one ([claim]). The token is kept encrypted on the TV
 * ([AccountStore]); [me] checks it's still linked (a TV removed on the Account page gets 401).
 * Only the TV's name, model and app version are sent: never what's watched. Since 1.15.0 a device with account profiles
 * also sends each account playlist's categories and channel names (for choosing what profiles see) and, while playing,
 * which playlist and profile are in use (Watching now).
 */
object AccountApi {
    const val BASE = "https://avidviewer.app"

    class Problem(message: String) : Exception(message)

    data class Info(val name: String, val model: String, val appVersion: String)
    data class Start(val userCode: String, val deviceCode: String, val interval: Int, val expiresIn: Int, val qrUrl: String)
    data class Linked(val token: String, val email: String, val name: String, val deviceId: String)
    /** [beta]: this device is in the beta (chosen at avidviewer.app/admin); [betaTag]: the beta build offered to it. */
    data class Me(
        val email: String, val name: String, val beta: Boolean = false, val betaTag: String? = null, val sendLog: Boolean = false,
        /** Nov 21, 2026: server addresses that are reseller (set by the owner); empty when that isn't set up. */
        val resellerHosts: List<String> = emptyList(),
        /** reseller renewals this device should carry out: (renewal id, this device's playlist id). */
        val renewals: List<Pair<String, String>> = emptyList(),
        /** Asked on the website's Account › Troubleshooting. */
        val reloadChannels: Boolean = false,
        val checkSubscription: Boolean = false,
        /** Nov 26, 2026: the postal code set on the website ("" = removed there) and when; null when never set there. */
        val postalCode: String? = null,
        val postalAt: Long = 0L,
        /** Nov 28, 2026: problems reported from this device that are fixed in the version it has now. */
        val fixChecks: List<FixCheck> = emptyList(),
        /** Nov 28, 2026: the account's playlists in order for live channels (account playlist ids, primary first). */
        val liveOrder: List<String>? = null,
        /** Nov 29, 2026: shared channel maps this account's playlists use. */
        val maps: List<MapRef> = emptyList(),
        /** Dec 5, 2026: the provider address in use and the other addresses moved to it (null: nothing to move). */
        val serverMove: Pair<String, List<String>>? = null,
        /** Dec 18, 2026: "Suggest local channels" as chosen on one of the account's TVs, and when (null: never chosen). */
        val suggest: Boolean? = null,
        val suggestAt: Long = 0L,
    )
    /**
     * A shared channel map ([id], built [rev]) for account playlist [pl]; [build]: this TV (an admin's) is asked to
     * build it from that playlist's channels and upload it.
     */
    data class MapRef(val pl: String, val id: String, val rev: Long, val build: Boolean)
    /** A problem this device's person reported ([text], their words), fixed in [fixedIn]: "Is it fixed?" */
    data class FixCheck(val id: String, val text: String, val fixedIn: String)
    /** This TV's name (the one in Fire TV / Android settings when there is one), model and app version. */
    fun info(context: Context, appVersion: String): Info {
        val named = runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
        val model = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }.joinToString(" ")
            .replaceFirstChar { it.uppercase() }
        return Info(named?.takeIf { it.isNotBlank() } ?: Build.MODEL ?: "TV", model, appVersion)
    }

    private fun call(base: String, path: String, body: JSONObject?, token: String? = null, appVersion: String? = null): Pair<Int, JSONObject> {
        val b = Request.Builder().url(base + path).header("User-Agent", USER_AGENT)
        token?.let { b.header("Authorization", "Bearer $it") }
        appVersion?.let { b.header("X-App-Version", it) }
        if (body != null) b.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        return try {
            Net.client.newCall(b.build()).execute().use { r -> r.code to runCatching { JSONObject(r.body?.string().orEmpty()) }.getOrDefault(JSONObject()) }
        } catch (e: Exception) {
            throw Problem("Couldn't reach avidviewer.app. Check the TV's internet connection, then try again.")
        }
    }

    private fun Info.json() = JSONObject().put("name", name).put("model", model).put("appVersion", appVersion)

    private fun linked(o: JSONObject) = Linked(o.getString("token"), o.optString("email"), o.optString("name"), o.optString("deviceId"))

    fun start(info: Info, base: String = BASE): Start {
        val (code, o) = call(base, "/api/tv/link/start", info.json())
        if (code != 200) throw Problem(o.optString("error").ifBlank { "avidviewer.app answered $code. Try again in a moment." })
        return Start(o.getString("userCode"), o.getString("deviceCode"), o.optInt("interval", 5).coerceIn(2, 30),
            o.optInt("expiresIn", 600), o.optString("qrUrl").ifBlank { "$base/link/?c=${o.getString("userCode")}" })
    }

    /** null while waiting for approval; throws [Problem] when the code has expired. */
    /**
     * [linked]: approved. [full]: still waiting, and someone tried to approve this code on an account that already has
     * that many devices (the most it can have, from Nov 20, 2026); 0 otherwise.
     */
    data class Poll(val linked: Linked?, val full: Int = 0)

    fun poll(deviceCode: String, base: String = BASE): Poll {
        val (code, o) = call(base, "/api/tv/link/poll", JSONObject().put("deviceCode", deviceCode))
        return when (o.optString("status")) {
            "approved" -> Poll(linked(o))
            "pending" -> Poll(null, if (o.optBoolean("full")) o.optInt("limit", 4).coerceAtLeast(1) else 0)
            else -> throw Problem(if (code == 200) "The code expired before it was used. Choose Link this device for a new one." else "avidviewer.app answered $code.")
        }
    }

    fun claim(linkToken: String, info: Info, base: String = BASE): Linked {
        val (code, o) = call(base, "/api/tv/link/claim", info.json().put("linkToken", linkToken))
        if (code != 200 || o.optString("status") != "approved") throw Problem(o.optString("error").ifBlank { "avidviewer.app answered $code." })
        return linked(o)
    }

    /** Who this TV is linked to; null when the account removed it (or was deleted). Network trouble throws. */
    fun me(token: String, appVersion: String, base: String = BASE): Me? {
        val (code, o) = call(base, "/api/tv/me", null, token, appVersion)
        return when (code) {
            200 -> o.optJSONObject("beta").let { b ->
                val s8 = o.optJSONObject("reseller")
                val hosts = s8?.optJSONArray("hosts")?.let { a -> (0 until a.length()).map { a.optString(it).lowercase() }.filter { it.isNotBlank() } }.orEmpty()
                val renew = s8?.optJSONArray("renew")?.let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { it.optString("id") to it.optString("localId") }?.takeIf { it.first.isNotBlank() && it.second.isNotBlank() } } }.orEmpty()
                val postal = o.optJSONObject("postal")
                Me(o.optString("email"), o.optString("name"), b?.optBoolean("in") == true, b?.optString("tag")?.takeIf { it.isNotBlank() && it != "null" }, o.optBoolean("sendLog"),
                    hosts, renew, o.optBoolean("reloadChannels"), o.optBoolean("checkSubscription"),
                    postal?.takeIf { it.has("code") }?.optString("code")?.trim(), postal?.optLong("at") ?: 0L, fixChecksOf(o.optJSONArray("verify")),
                    o.optJSONArray("liveOrder")?.let { a -> (0 until a.length()).map { a.optString(it) }.filter { it.isNotBlank() } },
                    mapRefsOf(o.optJSONArray("maps")),
                    o.optJSONObject("serverAddresses")?.let { sa -> sa.optString("to").takeIf { it.isNotBlank() }?.let { to ->
                        to to (sa.optJSONArray("from")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()) } })
                    .copy(suggest = postal?.takeIf { it.has("suggest") }?.optBoolean("suggest"), suggestAt = postal?.optLong("suggestAt") ?: 0L)
            }
            401 -> null
            else -> throw Problem("avidviewer.app answered $code.")
        }
    }

    fun fixChecksOf(a: JSONArray?): List<FixCheck> = a?.let { (0 until it.length()).mapNotNull { i -> it.optJSONObject(i) } }.orEmpty()
        .map { FixCheck(it.optString("id"), it.optString("text"), it.optString("fixedIn")) }.filter { it.id.isNotBlank() && it.fixedIn.isNotBlank() }

    /** The answer to "Is it fixed?": fixed, still or later. False when the site couldn't be reached. */
    fun mapRefsOf(a: org.json.JSONArray?): List<MapRef> = a?.let { (0 until it.length()).mapNotNull { i -> it.optJSONObject(i) } }.orEmpty()
        .map { MapRef(it.optString("pl"), it.optString("id"), it.optLong("rev"), it.optBoolean("build")) }.filter { it.pl.isNotBlank() && it.id.isNotBlank() }

    /** A shared channel map, as text (null when it isn't built yet). */
    fun channelMap(token: String, id: String, appVersion: String, base: String = BASE): String? {
        val b = Request.Builder().url("$base/api/tv/maps/item?id=" + java.net.URLEncoder.encode(id, "UTF-8")).header("User-Agent", USER_AGENT)
            .header("Authorization", "Bearer $token").header("X-App-Version", appVersion)
        return try { Net.client.newCall(b.build()).execute().use { r -> if (r.code == 200) r.body?.string() else null } }
        catch (e: Exception) { null }
    }

    /** Uploads the map this TV built for [id]; null when it was taken, else why not. */
    fun uploadMap(token: String, id: String, map: JSONObject, appVersion: String, base: String = BASE): String? = try {
        val (code, o) = call(base, "/api/tv/maps/build", JSONObject().put("id", id).put("map", map), token, appVersion)
        if (code == 200) null else "avidviewer.app answered $code: ${o.optString("error")}"
    } catch (e: Exception) { e.message ?: "couldn't send it" }

    /** Tells the website why building map [id] failed here. */
    fun mapBuildFailed(token: String, id: String, error: String, appVersion: String, base: String = BASE) {
        runCatching { call(base, "/api/tv/maps/build", JSONObject().put("id", id).put("error", error.take(300)), token, appVersion) }
    }

    fun verifyFix(token: String, id: String, answer: String, appVersion: String, base: String = BASE): Boolean =
        runCatching { call(base, "/api/tv/reports/verify", JSONObject().put("id", id).put("answer", answer).put("version", appVersion), token, appVersion).first in listOf(200, 404) }.getOrDefault(false)

    private fun failed(code: Int, o: JSONObject): Nothing = throw Problem(when (code) {
        401 -> "This device is no longer linked to your account. Link it again in Settings › Account."
        403 -> "Your Avid Viewer account is suspended. Email support@avidviewer.app for help."
        else -> o.optString("error").ifBlank { "avidviewer.app answered $code. Try again in a moment." }
    })

    /**
     * reseller (Nov 21, 2026): asks the website to confirm these playlists with the provider's reseller panel. Each
     * login goes to the website for that one call and is never stored there. Only for playlists on the reseller
     * addresses from [me]. Returns localId -> confirmed.
     */
    fun resellerCheck(token: String, playlists: org.json.JSONArray, base: String = BASE): Map<String, Boolean> {
        val (code, o) = call(base, "/api/tv/reseller/check", JSONObject().put("playlists", playlists), token)
        if (code != 200) return emptyMap()
        val a = o.optJSONArray("results") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optString("localId") to it.optBoolean("confirmed") }
    }

    /** Carries out a renewal the owner asked for on the website (paid from the owner's credits). True when renewed. */
    fun resellerRenew(token: String, id: String, localId: String, username: String, password: String, base: String = BASE): Boolean {
        val (code, o) = call(base, "/api/tv/reseller/renew", JSONObject().put("id", id).put("localId", localId).put("username", username).put("password", password), token)
        return code == 200 && o.optBoolean("ok")
    }

    /** Each playlist's last channel load, for the website's Troubleshooting (no channel names, no addresses). */
    fun loadStatus(token: String, playlists: org.json.JSONArray, base: String = BASE): Boolean =
        call(base, "/api/tv/load-status", JSONObject().put("playlists", playlists), token).first == 200

    /** A code for the Report a bug QR code: avidviewer.app/report/?c=… knows which device it's from (no sign-in). */
    data class ReportForm(val url: String, val expiresAt: Long)

    fun reportForm(token: String?, info: Info, device: String, crash: String?, base: String = BASE): ReportForm {
        val body = JSONObject().put("app", "avid-viewer").put("version", info.appVersion).put("device", device).put("name", info.name)
        crash?.let { body.put("crash", it.take(400)) }
        val (code, o) = call(base, "/api/tv/reports/form", body, token)
        if (code != 200 || !o.optString("url").contains("/report/?c=")) failed(code, o)
        return ReportForm(o.getString("url"), o.optLong("expiresAt", System.currentTimeMillis() + 3_600_000L))
    }

    /** After linking: the reports this device sent before it was linked now belong to the account (shown on its Reports page). */
    fun claimReports(token: String, ids: List<String>, base: String = BASE) {
        val (code, o) = call(base, "/api/tv/reports/claim", JSONObject().put("ids", org.json.JSONArray(ids)), token)
        if (code != 200) failed(code, o)
    }

    // ---- playlists from avidviewer.app/playlists (1.14.0) ----
    /** A playlist the account wants added, changed or removed here. [payload] is sealed for this device (or null). */
    data class InboxItem(val playlistId: String, val action: String, val version: Int, val name: String, val type: String,
                         val profiles: List<String>?, val payload: JSONObject?,
                         /** 1.15.1: a playlist added on this device that the account now manages ("Add to account"). */
                         val localId: String? = null)

    /** Tells the account this device's key (for sealing logins to it) and its profiles (to choose on the website). */
    fun report(token: String, publicKey: String, profiles: List<Triple<String, String, Boolean>>, base: String = BASE) {
        val a = JSONArray().apply { profiles.forEach { (id, name, kids) -> put(JSONObject().put("id", id).put("name", name).put("kids", kids)) } }
        val (code, o) = call(base, "/api/tv/report", JSONObject().put("pubkey", publicKey).put("profiles", a), token)
        if (code != 200) failed(code, o)
    }

    fun inbox(token: String, base: String = BASE): List<InboxItem> = inbox2(token, null, base).items

    // ---- account profiles (1.15.0) ----
    /** What the account wants on this device: playlist changes, and its profiles when they changed since [profilesHash]. */
    data class Inbox(val items: List<InboxItem>, val managed: Boolean, val profilesHash: String, val profiles: JSONArray?,
                     /** 1.15.1: the account's public key (raw P-256, base64), to lock this device's logins for the owner's browser. */
                     val accountKey: String? = null,
                     /** The account's network share: what to do about it here, or null when there's nothing to do. */
                     val share: ShareItem? = null)

    /** [action]: set, test or remove. [payload] (set) is sealed for this device: {kind:"share", address, user, password}. */
    data class ShareItem(val version: Long, val action: String, val payload: JSONObject?)

    /** How the account's network share did on this device. [problem] is in plain words, without the address. */
    fun shareAck(token: String, version: Long, problem: String?, freeGb: Long?, base: String = BASE) {
        val (code, o) = call(base, "/api/tv/share/ack", JSONObject().put("version", version).put("ok", problem == null)
            .put("problem", problem ?: JSONObject.NULL).put("freeGb", freeGb ?: JSONObject.NULL), token)
        if (code != 200) failed(code, o)
    }

    fun inbox2(token: String, profilesHash: String?, base: String = BASE): Inbox {
        val q = "?share=1" + (profilesHash?.let { "&ph=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        val (code, o) = call(base, "/api/tv/inbox$q", null, token)
        if (code != 200) failed(code, o)
        val a = o.optJSONArray("items") ?: JSONArray()
        val items = List(a.length()) {
            val x = a.getJSONObject(it)
            InboxItem(x.getString("playlistId"), x.optString("action"), x.optInt("version"), x.optString("name"), x.optString("type"),
                x.optJSONArray("profiles")?.let { p -> List(p.length()) { i -> p.getString(i) } }, x.optJSONObject("payload"),
                x.optString("localId").ifEmpty { null })
        }
        return Inbox(items, o.optBoolean("managed"), o.optString("profilesHash"), o.optJSONArray("profiles"),
            o.optString("accountKey").ifEmpty { null },
            o.optJSONObject("share")?.let { ShareItem(it.optLong("version"), it.optString("action"), it.optJSONObject("payload")) })
    }

    /**
     * Reports this device's key and its profiles (1.15.0 form). The first time, the account takes them in (same name =
     * same profile) and answers which account profile each one now is: local id → account id.
     */
    fun report2(token: String, publicKey: String, profiles: JSONArray, visibility: JSONObject?, base: String = BASE): Map<String, String> {
        val b = JSONObject().put("v", 2).put("pubkey", publicKey).put("profiles", profiles)
        visibility?.let { b.put("visibility", it) }
        val (code, o) = call(base, "/api/tv/report", b, token)
        if (code != 200) failed(code, o)
        val m = o.optJSONObject("profileMap") ?: JSONObject()
        return m.keys().asSequence().associateWith { m.getString(it) }
    }

    /**
     * Every playlist on this device (1.15.1): name, type, what's switched on, and which account playlist it is, so the
     * website can list playlists added on the TV. A login goes only locked for the account's key ([DeviceKey.seal]).
     */
    fun devicePlaylists(token: String, list: JSONArray, base: String = BASE) {
        val (code, o) = call(base, "/api/tv/playlists", JSONObject().put("playlists", list), token)
        if (code != 200) failed(code, o)
    }

    /**
     * 1.16.0: favorites and lists (per account profile) and category/channel order and names (per account playlist):
     * sends what changed here, answers what the account has that this device doesn't ([known] hashes).
     */
    fun listsSync(token: String, data: JSONObject, base: String = BASE): JSONObject {
        val (code, o) = call(base, "/api/tv/sync", data, token)
        if (code != 200) failed(code, o)
        return o
    }

    /**
     * Dec 7, 2026: what each profile hides on this device in the account's playlists, and when it changed here. The
     * answer says, per account profile id, whether the account took it (false: the account changed after).
     */
    fun visibility(token: String, data: JSONObject, base: String = BASE): Map<String, Boolean> {
        val (code, o) = call(base, "/api/tv/visibility", data, token)
        if (code != 200) failed(code, o)
        val a = o.optJSONArray("profiles") ?: JSONArray()
        return (0 until a.length()).map { a.getJSONObject(it) }.associate { it.optString("id") to it.optBoolean("applied") }
    }

    /** 1.17.0: locked places, Discover settings and the TMDB key (see [History]). */
    fun history(token: String, data: JSONObject, base: String = BASE): History.Answer {
        val (code, o) = call(base, "/api/tv/history", data, token)
        if (code != 200) failed(code, o)
        return History.Answer(o.optBoolean("enabled"), o.optJSONObject("key"), o.optJSONObject("tmdb"), o.optJSONArray("profiles") ?: JSONArray(),
            o.optJSONArray("needKey") ?: JSONArray())
    }

    /** A playlist's categories and channels (names and counts only), for choosing what each profile sees on the website. */
    fun catalog(token: String, data: JSONObject, base: String = BASE) {
        val (code, o) = call(base, "/api/tv/catalog", data, token)
        if (code != 200) failed(code, o)
    }

    /**
     * Watching now: which playlist and profile are playing (never the channel or title), or nothing. Answers true when
     * the account asked this device to stop.
     */
    /**
     * Dec 16, 2026: the other devices of this account playing account playlist [playlistId] now (name and profile), for
     * "in use on another device" (HTTP 458); with [stop], they're asked to stop (within about 15 s).
     */
    /** Dec 17, 2026 (#67): a postal code chosen on this TV becomes the account's, for TVs added later. Returns its time there. */
    /** Dec 18, 2026: the account's Sound timing values: hashed key → (ms, when). */
    fun soundTimings(token: String, base: String = BASE): Map<String, Pair<Long, Long>> {
        val (c, o) = call(base, "/api/tv/sound-timing", null, token)
        if (c != 200) failed(c, o)
        val a = o.optJSONArray("items") ?: return emptyMap()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.associate { it.optString("k") to (it.optLong("ms") to it.optLong("at")) }
    }

    fun saveSoundTiming(token: String, k: String, ms: Long, base: String = BASE): Long {
        val (c, o) = call(base, "/api/tv/sound-timing", JSONObject().put("k", k).put("ms", ms), token)
        if (c != 200) failed(c, o)
        return o.optLong("at")
    }

    /** Dec 20, 2026: the account's Match guide… choices for all TVs: (locked blob, when). */
    fun guideMatches(token: String, base: String = BASE): List<Pair<String, Long>> {
        val (c, o) = call(base, "/api/tv/guide-matches", null, token)
        if (c != 200) failed(c, o)
        val a = o.optJSONArray("items") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("blob") to it.optLong("at") }
    }

    /** Dec 20, 2026: one Match guide… choice for all TVs ([id] a keyed hash, [blob] locked with the history key). Returns its time there. */
    fun saveGuideMatch(token: String, id: String, blob: String, base: String = BASE): Long {
        val (c, o) = call(base, "/api/tv/guide-matches", JSONObject().put("k", id).put("blob", blob), token)
        if (c != 200) failed(c, o)
        return o.optLong("at")
    }

    /** Dec 18, 2026: "Suggest local channels" chosen on this TV becomes the account's. Returns its time there. */
    fun suggestLocal(token: String, on: Boolean, base: String = BASE): Long {
        val (c, o) = call(base, "/api/tv/postal", JSONObject().put("suggest", on), token)
        if (c != 200) failed(c, o)
        return o.optJSONObject("postal")?.optLong("suggestAt") ?: 0L
    }

    fun postal(token: String, code: String, base: String = BASE): Long {
        val (c, o) = call(base, "/api/tv/postal", JSONObject().put("code", code), token)
        if (c != 200) failed(c, o)
        return o.optJSONObject("postal")?.optLong("at") ?: 0L
    }

    fun inUse(token: String, playlistId: String, stop: Boolean, base: String = BASE): JSONObject {
        val (code, o) = call(base, "/api/tv/in-use", JSONObject().put("playlistId", playlistId).put("stop", stop), token)
        if (code != 200) failed(code, o)
        return o
    }

    fun playing(token: String, data: JSONObject, base: String = BASE): Boolean {
        val (code, o) = call(base, "/api/tv/playing", data, token)
        if (code != 200) failed(code, o)
        return o.optBoolean("stop")
    }

    fun ack(token: String, item: InboxItem, error: String?, base: String = BASE) {
        val (code, o) = call(base, "/api/tv/inbox/ack", JSONObject().put("playlistId", item.playlistId).put("version", item.version)
            .put("ok", error == null).put("error", error ?: JSONObject.NULL), token)
        if (code != 200) failed(code, o)
    }

    /** "K7M2QX9P" → "K7M2-QX9P", as the link code is shown. */
    fun pretty(code: String) = if (code.length == 8) code.substring(0, 4) + "-" + code.substring(4) else code

    fun signOut(token: String, base: String = BASE) { runCatching { call(base, "/api/tv/signout", JSONObject(), token) } }
}

/** The account link, for the whole TV (all profiles): SharedPreferences "account", the token encrypted. */
class AccountStore(context: Context) {
    private val prefs = context.getSharedPreferences("account", Context.MODE_PRIVATE)

    val token: String? get() = prefs.getString("token", null)?.let { stored ->
        if (TESTS && stored.startsWith("test:")) stored.removePrefix("test:") else runCatching { Crypto.decrypt(stored) }.getOrNull()
    }?.takeIf { it.isNotBlank() }
    val email: String get() = prefs.getString("email", "").orEmpty()
    val name: String get() = prefs.getString("name", "").orEmpty()
    val linked: Boolean get() = token != null

    fun save(l: AccountApi.Linked) {
        // Robolectric has no Android Keystore: only the tests keep the token unencrypted.
        val enc = runCatching { Crypto.encrypt(l.token) }.getOrElse { if (TESTS) "test:${l.token}" else throw it }
        prefs.edit().putString("token", enc).putString("email", l.email).putString("name", l.name)
            .putString("deviceId", l.deviceId).apply()
    }

    val deviceId: String get() = prefs.getString("deviceId", "").orEmpty()

    /** Dec 3, 2026 (#54): backups are retired; forgets the PIN and backup times earlier versions kept. */
    fun forgetBackups() { if (prefs.contains("backupPin") || prefs.contains("lastBackupAt") || prefs.contains("autoBackup")) prefs.edit().remove("backupPin").remove("backupPrint").remove("lastBackupAt").remove("autoBackup").apply() }
    /** 1.16.1: when "Link this device" was last put off with Not now (devices with playlists that aren't linked). */
    var linkReminderAt: Long
        get() = prefs.getLong("linkReminderAt", 0L)
        set(v) { prefs.edit().putLong("linkReminderAt", v).apply() }
    /** 1.17.2: each profile's hidden items in account playlists were set once to exactly the account's (repair). */
    var hidesRepaired: Boolean
        get() = prefs.getBoolean("hidesRepaired", false)
        set(v) { prefs.edit().putBoolean("hidesRepaired", v).apply() }

    /** This device's key for playlists from avidviewer.app (made once; the private half encrypted like the token). */
    fun deviceKey(): DeviceKey.Pair? = runCatching {
        var pub = prefs.getString("devPub", null)
        var priv = prefs.getString("devKey", null)?.let { s ->
            if (TESTS && s.startsWith("test:")) s.removePrefix("test:") else Crypto.decrypt(s)
        }
        if (pub == null || priv.isNullOrBlank()) {
            val (p, k) = DeviceKey.generate()
            val enc = runCatching { Crypto.encrypt(k) }.getOrElse { if (TESTS) "test:$k" else throw it }
            prefs.edit().putString("devPub", p).putString("devKey", enc).apply()
            pub = p; priv = k
        }
        DeviceKey.load(pub!!, priv!!)
    }.getOrNull()

    /** 1.15.0: the hash of the account profiles last applied here, and that list (to map it again when playlists arrive). */
    var profilesHash: String
        get() = prefs.getString("profilesHash", "").orEmpty()
        set(v) { prefs.edit().putString("profilesHash", v).apply() }
    var profilesJson: String
        get() = prefs.getString("profilesJson", "").orEmpty()
        set(v) { prefs.edit().putString("profilesJson", v).apply() }
    /** What this device last told the account about its playlists (a signature), so unchanged lists aren't sent again. */
    var playlistsSent: String
        get() = prefs.getString("playlistsSent", "").orEmpty()
        set(v) { prefs.edit().putString("playlistsSent", v).apply() }
    /**
     * 1.16.0: favorites/lists and order sync state: {"p":{accountProfileId:{"h":hash,"s":sig,"d":lastAccountDoc}},
     * "o":{accountPlaylistId:{"h","s"}}} — the account's version last received (hash), and this device's own version
     * last sent or applied (signature), so only real changes go up.
     */
    var listsState: String
        get() = prefs.getString("listsState", "{}").orEmpty()
        set(v) { prefs.edit().putString("listsState", v).apply() }
    /** When favorites or lists last changed on this device, per local profile id; when order or names last changed. */
    var listsChanged: String
        get() = prefs.getString("listsChanged", "{}").orEmpty()
        set(v) { prefs.edit().putString("listsChanged", v).apply() }
    /** 1.17.0: the account's history key (opened from what the website locked for this device), kept encrypted. */
    var historyKey: ByteArray?
        get() = prefs.getString("historyKey", null)?.let { stored ->
            if (TESTS && stored.startsWith("test:")) stored.removePrefix("test:") else runCatching { Crypto.decrypt(stored) }.getOrNull()
        }?.let { runCatching { android.util.Base64.decode(it, android.util.Base64.NO_WRAP) }.getOrNull() }
        set(v) {
            if (v == null) { prefs.edit().remove("historyKey").apply(); return }
            val b = android.util.Base64.encodeToString(v, android.util.Base64.NO_WRAP)
            val enc = runCatching { Crypto.encrypt(b) }.getOrElse { if (TESTS) "test:$b" else throw it }
            prefs.edit().putString("historyKey", enc).apply()
        }
    /** The TMDB key last received from the account (to tell a new one from the same one). */
    var tmdbFromAccount: String
        get() = prefs.getString("tmdbFromAccount", "").orEmpty()
        set(v) { prefs.edit().putString("tmdbFromAccount", v).apply() }
    var orderChangedAt: Long
        get() = prefs.getLong("orderChangedAt", 0L)
        set(v) { prefs.edit().putLong("orderChangedAt", v).apply() }

    /**
     * Dec 7, 2026: when what a profile hides (categories, channels, movie and series categories) last changed on this
     * device, per local profile id, until the account has it. See AppViewModel.syncHides.
     */
    var hidesChanged: String
        get() = prefs.getString("hidesChanged", "{}").orEmpty()
        set(v) { prefs.edit().putString("hidesChanged", v).apply() }

    /** Each account playlist's catalog as last sent: playlist id → "signature@time". */
    var catalogSent: String
        get() = prefs.getString("catalogSent", "{}").orEmpty()
        set(v) { prefs.edit().putString("catalogSent", v).apply() }

    fun update(me: AccountApi.Me) { prefs.edit().putString("email", me.email).putString("name", me.name).apply() }

    /** Nov 28, 2026: the account's playlist order for live channels (account ids, comma-separated). */
    var liveOrder: String
        get() = prefs.getString("liveOrder", "").orEmpty()
        set(v) { prefs.edit().putString("liveOrder", v).apply() }

    /** Nov 28, 2026: the last "Is it fixed?" list from the account, as JSON (asked at a later opening, maybe offline). */
    /** Nov 29, 2026: the shared channel maps from the last check-in (JSON array, as sent). */
    var maps: String
        get() = prefs.getString("maps", "[]").orEmpty()
        set(v) { prefs.edit().putString("maps", v).apply() }
    var fixChecks: String
        get() = prefs.getString("fixChecks", "[]").orEmpty()
        set(v) { prefs.edit().putString("fixChecks", v).apply() }
    /** Reports answered here (never asked again), and answers not sent yet ("id:answer"). */
    var fixAnswered: Set<String>
        get() = prefs.getStringSet("fixAnswered", emptySet()).orEmpty()
        set(v) { prefs.edit().putStringSet("fixAnswered", v).apply() }
    var fixUnsent: Set<String>
        get() = prefs.getStringSet("fixUnsent", emptySet()).orEmpty()
        set(v) { prefs.edit().putStringSet("fixUnsent", v).apply() }
    /** Openings of the app on [opensVersion] (a new one: started, or back after 30 minutes away). */
    var opensVersion: String
        get() = prefs.getString("opensVersion", "").orEmpty()
        set(v) { prefs.edit().putString("opensVersion", v).apply() }
    var opens: Int
        get() = prefs.getInt("opens", 0)
        set(v) { prefs.edit().putInt("opens", v).apply() }
    var awaySince: Long
        get() = prefs.getLong("awaySince", 0L)
        set(v) { prefs.edit().putLong("awaySince", v).apply() }

    fun clear() { prefs.edit().clear().apply() }

    private companion object { val TESTS = Build.FINGERPRINT == "robolectric" }
}
