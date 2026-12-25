package com.avidviewer.tv.data

import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** A show set to record, or being recorded: kept on this TV until it's over. Times are in ms since 1970. */
data class Planned(
    val id: String, val channelKey: String, val channel: String, val url: String,
    val title: String, val subtitle: String?,
    /** The show's own times; for "until I stop it", when it was started and the latest it runs to. */
    val airStart: Long, val airEnd: Long,
    val earlyMs: Long = 0L, val lateMs: Long = 0L,
    /** Started by hand, with no end of its own. */
    val open: Boolean = false,
    /** When it was asked for: a show that had begun by then isn't missing its start. */
    val askedAt: Long = 0L,
    /** The playlist its stream is from: many providers count streams. */
    val playlistId: String = "",
    /** The [SeriesRule] it was planned by; "" when it was set by hand. */
    val series: String = "",
    /** Which episode it is, as [SeriesPlan] tells them apart; "" when it was set by hand. */
    val episode: String = "",
) {
    val from: Long get() = airStart - earlyMs
    val until: Long get() = airEnd + lateMs
    /** The same show of the same channel in the guide. */
    fun isFor(key: String, start: Long) = !open && channelKey == key && airStart == start

    fun toJson(): JSONObject = JSONObject().put("id", id).put("key", channelKey).put("channel", channel).put("url", url).put("title", title).put("sub", subtitle ?: "")
        .put("start", airStart).put("end", airEnd).put("early", earlyMs).put("late", lateMs).put("open", open).put("asked", askedAt).put("pid", playlistId).put("series", series).put("ep", episode)

    companion object {
        fun of(o: JSONObject) = Planned(o.getString("id"), o.getString("key"), o.optString("channel"), o.getString("url"), o.getString("title"), o.optString("sub").ifBlank { null },
            o.getLong("start"), o.getLong("end"), o.optLong("early"), o.optLong("late"), o.optBoolean("open"), o.optLong("asked"), o.optString("pid"), o.optString("series"), o.optString("ep"))
    }
}

/** One recording, as described by the small file beside it on the drive, so every TV that uses the place can list it. */
data class Recording(
    val id: String, val title: String, val subtitle: String?, val channel: String,
    val airStart: Long, val startedAt: Long,
    val parts: List<Part> = emptyList(),
    val state: String = RECORDING,
    /** Why part of it, or all of it, is missing; the end of a sentence. */
    val why: String? = null,
    /** The TV that records it, and when it last wrote here. */
    val by: String = "", val at: Long = 0L,
) {
    /** A file of its own: a new one begins after a lost connection, or when a file is as big as the drive allows. */
    data class Part(val file: String, val bytes: Long, val ms: Long)
    val ms: Long get() = parts.sumOf { it.ms }
    val bytes: Long get() = parts.sumOf { it.bytes }
    val playable: Boolean get() = parts.any { it.bytes > 0 && it.ms > 0 }

    fun toJson(): JSONObject = JSONObject().put("v", 1).put("id", id).put("title", title).put("sub", subtitle ?: "").put("channel", channel)
        .put("air", airStart).put("started", startedAt).put("state", state).put("why", why ?: "").put("by", by).put("at", at)
        .put("parts", JSONArray(parts.map { JSONObject().put("f", it.file).put("b", it.bytes).put("ms", it.ms) }))

    companion object {
        const val RECORDING = "recording"
        const val DONE = "done"
        const val CUT = "cut"
        const val FAILED = "failed"
        /** Where the descriptions are, out of the way of the shows' folders. */
        const val INFO = ".avid"

        fun infoName(id: String) = "$INFO/$id.json"
        /** The name of the TV [by], as its account has it, for every TV that lists what it recorded. */
        fun tvName(by: String) = "$INFO/$TV$by.txt"
        const val TV = "tv-"

        fun of(o: JSONObject): Recording {
            val p = o.optJSONArray("parts") ?: JSONArray()
            return Recording(o.getString("id"), o.getString("title"), o.optString("sub").ifBlank { null }, o.optString("channel"), o.optLong("air"), o.optLong("started"),
                List(p.length()) { i -> p.getJSONObject(i).let { Part(it.getString("f"), it.optLong("b"), it.optLong("ms")) } },
                o.optString("state", DONE), o.optString("why").ifBlank { null }, o.optString("by"), o.optLong("at"))
        }

        /** A name every drive and share takes. */
        fun safe(name: String): String = name.map { if (it < ' ' || it in "\\/:*?\"<>|") ' ' else it }.joinToString("").replace(Regex("\\s+"), " ").trim().trim('.').trim().take(80).trim().trimEnd('.').ifEmpty { "Recording" }

        /** "Harbor Lights/Harbor Lights - 2026-12-25 - The Last Ferry": the air date stands in for a season and episode number, as Plex accepts. */
        fun fileBase(p: Planned, zone: TimeZone = TimeZone.getDefault()): String {
            fun f(pattern: String) = SimpleDateFormat(pattern, Locale.US).also { it.timeZone = zone }.format(Date(p.airStart))
            val show = safe(p.title)
            return "$show/$show - " + f("yyyy-MM-dd") + (p.subtitle?.takeIf { it.isNotBlank() }?.let { " - " + safe(it.lineSequence().first()) } ?: if (p.open) f(" HH-mm") else "")
        }
    }
}
