package com.avidviewer.tv.data

import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone
import java.util.UUID

/** "Record every new episode" of a show on one channel (Dec 25, 2026, owner): kept on this TV until it's taken off. */
data class SeriesRule(
    val id: String, val title: String, val channelKey: String, val channel: String,
    /** The channel's address and playlist, and where its guide is: as last seen, so nothing has to be on screen. */
    val url: String, val playlistId: String, val guidePid: String, val guideId: String,
    val earlyMs: Long, val lateMs: Long, val addedAt: Long,
    /** When the show it was chosen on starts: its time of day counts where the guide doesn't tell episodes apart. */
    val slot: Long,
) {
    fun isFor(key: String, name: String) = channelKey == key && SeriesPlan.norm(title) == SeriesPlan.norm(name)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("key", channelKey).put("channel", channel).put("url", url).put("pid", playlistId)
        .put("gp", guidePid).put("ge", guideId).put("early", earlyMs).put("late", lateMs).put("added", addedAt).put("slot", slot)

    companion object {
        fun of(o: JSONObject) = SeriesRule(o.getString("id"), SeriesPlan.name(o.getString("title")), o.getString("key"), o.optString("channel"), o.getString("url"), o.optString("pid"),
            o.getString("gp"), o.getString("ge"), o.optLong("early"), o.optLong("late"), o.optLong("added"), o.optLong("slot"))
    }
}

/** Which shows in the guide are the new episodes of a [SeriesRule], and which airing of each is recorded. */
object SeriesPlan {
    /** What a channel's guide gives to go by. */
    enum class How {
        /** It marks what's new, or what's a repeat. */ MARKED,
        /** It marks nothing, but names the episodes: each is recorded once. */ ONCE,
        /** Neither, or nothing about this show: whenever it's on around the same time of day. */ TIME,
    }
    /** An episode that can't be recorded, and the show recorded at that time instead. */
    data class Skipped(val plan: Planned, val by: String)
    data class Result(val planned: List<Planned>, val skipped: List<Skipped>)

    // Dec 27, 2026: a guide saved by an older version still had "New" in small raised letters in the title. A show chosen from it
    // was never found again once the guide was downloaded anew, without them. "Live" and the like can come and go the same way.
    private val newRx = Regex("""\[(?i:new)]|\((?i:new)\)$|^NEW[:!] """)
    private fun raised(c: Char) = c in '\u02B0'..'\u02FF' || c in '\u1D2C'..'\u1D6A' || c in '\u1D9B'..'\u1DBF' || c in '\u2070'..'\u209F'
    /** A show's title without the marks for one airing. */
    fun name(title: String): String = title.replace(newRx, " ").filterNot(::raised).replace(Regex("\\s+"), " ").trim().ifEmpty { title }

    fun norm(s: String): String = name(s).lowercase().filter { it.isLetterOrDigit() }

    /** The same for every airing of an episode; for one without a name, each airing is its own. */
    fun episode(title: String, subtitle: String?, start: Long): String =
        norm(title) + (subtitle?.let(::norm)?.takeIf { it.isNotEmpty() }?.let { "|" + it.take(120) } ?: "@$start")

    fun how(title: String, guide: List<Program>): How {
        val shows = guide.filter { norm(it.title) == norm(title) }
        if (guide.any { it.isNew || it.repeat }) {
            // Dec 27, 2026: a daily newscast often has no episode name and no mark, on a channel that marks its other shows.
            // Going by the marks would never record it.
            val untold = shows.isNotEmpty() && shows.none { it.isNew } && (shows.all { it.subtitle.isNullOrBlank() } || slogan(shows))
            return if (untold) How.TIME else How.MARKED
        }
        val names = shows.count { p -> !p.subtitle.isNullOrBlank() }
        return if (names * 2 > shows.size && !slogan(shows)) How.ONCE else How.TIME
    }

    /** The same subtitle every time ("The news at eight"), on three days or more, or with nothing marked: it isn't an episode's name. */
    private fun slogan(shows: List<Program>): Boolean {
        val named = shows.filter { !it.subtitle.isNullOrBlank() }
        if (named.size < 2 || named.distinctBy { norm(it.subtitle!!) }.size > 1) return false
        return shows.none { it.isNew || it.repeat } || named.distinctBy { it.start / 86_400_000L }.size >= 3
    }

    /** The airings of [rule]'s show in [guide] (all its channel's shows) that count, in order of time. */
    fun airings(rule: SeriesRule, guide: List<Program>, zone: TimeZone = TimeZone.getDefault()): List<Program> {
        val shows = guide.filter { norm(it.title) == norm(rule.title) }.sortedBy { it.start }
        return when (how(rule.title, guide)) {
            How.MARKED -> if (guide.any { it.isNew }) shows.filter { it.isNew } else shows.filter { !it.repeat }
            How.ONCE -> shows.filter { !it.subtitle.isNullOrBlank() || sameTime(it.start, rule.slot, zone) }
            How.TIME -> shows.filter { sameTime(it.start, rule.slot, zone) }
        }
    }

    private fun sameTime(a: Long, b: Long, zone: TimeZone): Boolean {
        fun minutes(t: Long) = Calendar.getInstance(zone).let { it.timeInMillis = t; it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
        val apart = Math.abs(minutes(a) - minutes(b))
        return minOf(apart, 24 * 60 - apart) <= 30
    }

    private fun overlap(a: Planned, b: Planned) = a.airStart < b.airEnd && b.airStart < a.airEnd

    /** For the log, without names: what each rule had to go by. */
    fun about(rules: List<SeriesRule>, guide: Map<String, List<Program>>, now: Long, zone: TimeZone = TimeZone.getDefault()): String = rules.joinToString("; ") { r ->
        val week = guide[r.id].orEmpty()
        if (week.isEmpty()) "no guide" else {
            val shows = week.filter { norm(it.title) == norm(r.title) }
            // A weekend edition can have a name of its own.
            val alike = week.count { norm(it.title) != norm(r.title) && norm(it.title).take(6) == norm(r.title).take(6) && sameTime(it.start, r.slot, zone) }
            "by ${how(r.title, week).name.lowercase()}, the show ${shows.size} times (${shows.count { it.isNew }} new, ${shows.count { it.repeat }} repeats, ${shows.count { !it.subtitle.isNullOrBlank() }} named, ${shows.count { sameTime(it.start, r.slot, zone) }} at its time of day, $alike there with a similar name) " +
                "in a guide of ${(week.maxOf { it.end } - now) / 3_600_000} h (${week.count { it.isNew }} new, ${week.count { it.repeat }} repeats of ${week.size})"
        }
    }

    /**
     * What to record. One show at a time: [fixed] (set by hand, or being recorded) goes first, then the [rules] in the order
     * they were made. An episode whose time is taken is recorded at a later airing if the guide has one.
     * [guide]: each rule's channel's shows by [SeriesRule.id]; without it (not downloaded), what was planned ([was]) stays.
     * [done]: the episodes recorded or turned down before ([episode]).
     */
    fun plan(rules: List<SeriesRule>, guide: Map<String, List<Program>>, fixed: List<Planned>, was: List<Planned>, done: Set<String>, now: Long, zone: TimeZone = TimeZone.getDefault()): Result {
        val taken = ArrayList(fixed)
        val out = ArrayList<Planned>()
        val skipped = ArrayList<Skipped>()
        for (rule in rules) {
            val mine = was.filter { it.series == rule.id }
            val shows = guide[rule.id]
            val noNames = shows != null && slogan(shows.filter { norm(it.title) == norm(rule.title) })
            fun key(p: Planned) = episode(p.title, p.subtitle.takeIf { !noNames }, p.airStart)
            val wanted: List<List<Planned>> = if (shows.isNullOrEmpty()) mine.map { listOf(it) }
            else airings(rule, shows, zone).filter { it.end > now }.mapNotNull { p ->
                val before = mine.firstOrNull { it.airStart == p.start }
                // One that's on already is joined only if it was planned, or asked for while it was on: half an episode isn't it.
                if (p.start < now - 60_000 && before == null && rule.addedAt < p.start) return@mapNotNull null
                Planned(before?.id ?: UUID.randomUUID().toString().take(12), rule.channelKey, rule.channel, rule.url, p.title, p.subtitle, p.start, p.end,
                    rule.earlyMs, rule.lateMs, askedAt = rule.addedAt, playlistId = rule.playlistId, series = rule.id).let { it.copy(episode = key(it)) }
            }.groupBy { it.episode }.values.toList() +
                // A guide that ends sooner than the last one did (a short one, or a download cut off) says nothing about later episodes.
                shows.maxOf { it.end }.let { end -> mine.filter { it.airStart >= end }.map { listOf(it) } }
            for (airings in wanted) {
                val first = airings.first()
                val key = first.episode
                if (key in done || (fixed + out).any { it.channelKey == rule.channelKey && key(it) == key }) continue
                val free = airings.firstOrNull { a -> taken.none { overlap(it, a) } }
                if (free != null) { taken += free; out += free }
                else skipped += Skipped(first, taken.first { overlap(it, first) }.title)
            }
        }
        return Result(out.sortedBy { it.from }, skipped.sortedBy { it.plan.airStart })
    }
}
