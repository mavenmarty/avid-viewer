package com.avidviewer.tv.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import org.json.JSONArray
import org.json.JSONObject

/**
 * Records shows (Dec 25, 2026, owner): the one being watched, or one set in the TV Guide, one at a time. It belongs to the
 * app and not to a screen, so it goes on when the app is left ([RecordService] keeps the app running) and starts at the set
 * time when the app is closed (an alarm, [RecordAlarm]). What's set is kept on this TV; recordings are on the drive.
 */
class Recorder internal constructor(private val context: Context, web: DataSource.Factory, private val clock: () -> Long = System::currentTimeMillis) {
    /** The connection the player and the recording share. */
    val shared = SharedStream(web, behindMax = (if (DeviceClass.isSmall(context)) 16L else 32L) shl 20)
    private val saved = context.getSharedPreferences("recordings", Context.MODE_PRIVATE)
    private val me: String by lazy { saved.getString("id", null) ?: java.util.UUID.randomUUID().toString().take(8).also { saved.edit().putString("id", it).commit() } }

    /** What's being recorded. [trouble]: why nothing is being saved right now, the end of a sentence; [inUse]: because the provider allows no more streams. */
    data class Active(val plan: Planned, val until: Long, val ms: Long = 0L, val bytes: Long = 0L, val trouble: String? = null, val inUse: Boolean = false,
                      /** The channel's address it's recorded from, once it has begun. */ val url: String? = null)

    @Volatile var active: Active? = null; private set
    /** Set to record, or being recorded; in order of time. */
    @Volatile var planned: List<Planned> = load("planned"); private set
    /** Set, and never started: the TV was off. */
    @Volatile var missed: List<Planned> = load("missed"); private set
    /** Shows whose new episodes are all recorded, in the order they were chosen. */
    @Volatile var series: List<SeriesRule> = loadList("series") { SeriesRule.of(it) }; private set
    /** Episodes of [series] that can't be recorded: another show is at the same time. */
    @Volatile var skipped: List<SeriesPlan.Skipped> = emptyList(); private set
    /** Episodes recorded or turned down before ([SeriesPlan.episode]), oldest first. */
    private var episodes: List<String> = runCatching { JSONArray(Crypto.decrypt(saved.getString("episodes", "").orEmpty())).let { a -> List(a.length()) { a.getString(it) } } }.getOrDefault(emptyList())
    /** Something above changed, or a recording was finished; any thread. */
    var onChange: (() -> Unit)? = null
    /** Told about things worth a line in the playback log (never a name). Kept while nobody listens. */
    var onNote: ((String) -> Unit)? = null
        set(v) { field = v; if (v != null) synchronized(waiting) { waiting.toList().also { waiting.clear(); saved.edit().remove("notes").apply() } }.forEach(v) }
    private val waiting = ArrayList<String>().also { w -> runCatching { JSONArray(saved.getString("notes", "[]")).let { a -> for (i in 0 until a.length()) w += a.getString(i) } } }
    /** The address of a show's channel when it's the one being watched now, whichever version that is. */
    var watchedAddress: ((Planned) -> String?)? = null

    private var job: Job? = null
    val busy: Boolean get() = synchronized(this) { job != null }

    private fun load(key: String): List<Planned> = loadList(key) { Planned.of(it) }
    private fun <T> loadList(key: String, of: (JSONObject) -> T): List<T> = runCatching { JSONArray(Crypto.decrypt(saved.getString(key, "").orEmpty())).let { a -> List(a.length()) { of(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
    // Encrypted: a channel's address has the provider's login in it.
    private fun save() {
        fun j(l: List<Planned>) = Crypto.encrypt(JSONArray(l.map { it.toJson() }).toString())
        saved.edit().putString("planned", j(planned)).putString("missed", j(missed))
            .putString("series", Crypto.encrypt(JSONArray(series.map { it.toJson() }).toString())).putString("episodes", Crypto.encrypt(JSONArray(episodes).toString())).commit()
    }
    private fun changed() { onChange?.invoke() }
    internal fun note(text: String) {
        onNote?.let { it(text); return }
        val at = java.text.SimpleDateFormat("MMM d HH:mm:ss", java.util.Locale.US).format(java.util.Date(clock()))
        synchronized(waiting) { waiting += "$text (at $at)"; while (waiting.size > 40) waiting.removeAt(0); saved.edit().putString("notes", JSONArray(waiting).toString()).commit() }
    }

    // ---- what's set ----
    private fun overlaps(a: Planned, b: Planned) = a.id != b.id && a.airStart < b.airEnd && b.airStart < a.airEnd
    /** Planned by [series] and not begun: gives way to a show set by hand. */
    private fun givesWay(p: Planned) = p.series.isNotEmpty() && p.id != active?.plan?.id
    /** The show already set for part of the same time (its own times, not the extra minutes). */
    fun clash(p: Planned): Planned? = planned.firstOrNull { overlaps(it, p) && !givesWay(it) }
    /** The planned episode that [p], set by hand, takes the time of. */
    fun displaced(p: Planned): Planned? = planned.firstOrNull { overlaps(it, p) && givesWay(it) }

    /** Sets [p] to record, or starts it when it's time. False: another one is set for that time ([clash]). */
    fun set(p: Planned): Boolean {
        synchronized(this) {
            if (clash(p) != null) return false
            planned = (planned.filter { it.id != p.id && !(overlaps(it, p) && givesWay(it)) } + p).sortedBy { it.from }; save()
        }
        note(if (p.from > clock()) "a show was set, ${(p.from - clock()) / 60_000} min ahead" else "started by hand" + if (p.open) ", without an end" else "")
        fire(); changed()
        return true
    }

    /** Takes [id] off the list; stops it when it's being recorded (what was saved is kept). */
    fun remove(id: String) {
        synchronized(this) { val j = job; if (j?.plan?.id == id) { j.stopAsked = true; j.interrupt(); return } }
        synchronized(this) { planned.firstOrNull { it.id == id }?.takeIf { it.series.isNotEmpty() }?.let(::hadEpisode); planned = planned.filter { it.id != id }; missed = missed.filter { it.id != id }; save() }
        arm(); changed()
    }

    private fun hadEpisode(p: Planned) { val key = p.episode.ifEmpty { SeriesPlan.episode(p.title, p.subtitle, p.airStart) }; episodes = (episodes - key + key).takeLast(600) }

    /** Channels have other keys now (old to new). */
    fun rename(m: Map<String, String>) {
        synchronized(this) {
            if (series.none { it.channelKey in m } && planned.none { it.channelKey in m }) return
            series = series.map { r -> m[r.channelKey]?.let { r.copy(channelKey = it) } ?: r }; planned = planned.map { p -> m[p.channelKey]?.let { p.copy(channelKey = it) } ?: p }
            save()
        }
        changed()
    }

    // ---- every new episode ----
    fun addSeries(r: SeriesRule) { synchronized(this) { series = series.filter { it.id != r.id } + r; save() }; changed() }
    /** No more episodes; one being recorded goes on. */
    fun removeSeries(id: String) {
        synchronized(this) { series = series.filter { it.id != id }; planned = planned.filter { it.series != id || it.id == job?.plan?.id }; skipped = skipped.filter { it.plan.series != id }; save() }
        arm(); changed()
    }
    /** Plans the episodes from the guide as it is now ([guide]: [SeriesPlan.plan]); [rules]: the same ones with their channels as they are now. */
    fun planSeries(rules: List<SeriesRule>, guide: Map<String, List<Program>>) {
        val new: Boolean
        synchronized(this) {
            val now = clock()
            val fresh = rules.associateBy { it.id }
            val list = series.map { fresh[it.id] ?: it }
            val going = job?.plan?.id
            val (was, fixed) = planned.partition { it.series.isNotEmpty() && it.id != going }
            // Over and never begun: [fire] says so.
            val over = was.filter { it.until <= now }
            val r = SeriesPlan.plan(list, guide, fixed, was - over.toSet(), episodes.toSet(), now)
            val next = (fixed + over + r.planned).sortedBy { it.from }
            new = next != planned || r.skipped.map { it.plan.airStart to it.by } != skipped.map { it.plan.airStart to it.by }
            if (new) note("every new episode: ${r.planned.size} set, ${r.skipped.size} at the same time as another show; ${SeriesPlan.about(list, guide, now)}")
            if (new || list != series) { planned = next; skipped = r.skipped; series = list; save() }
        }
        if (new) { fire(); changed() }
    }

    /** When [p] has to stop: at its end, or earlier when the next one begins in its extra minutes. */
    private fun untilOf(p: Planned): Long = planned.filter { it.id != p.id && it.airStart >= p.airEnd }.minOfOrNull { maxOf(it.from, p.airEnd) }?.let { minOf(it, p.until) } ?: p.until

    /** Starts what's due, and sets the alarm for what's next. */
    fun fire() {
        val now = clock()
        val starts: Planned?
        synchronized(this) {
            val gone = planned.filter { it.until <= now && it.id != job?.plan?.id }
            if (gone.isNotEmpty()) {
                val begun = saved.getStringSet("begun", emptySet()).orEmpty()
                missed = (missed + gone.filter { it.id !in begun }).takeLast(10)
                planned = planned - gone.toSet(); save()
                gone.forEach { note(if (it.id in begun) "a recording was cut off: the app was closed" else "a show that was set never started: the TV was off or asleep") }
                changed()
            }
            starts = if (job != null) null else planned.firstOrNull { it.from <= now && now < untilOf(it) }
            if (starts != null) {
                val late = now - maxOf(starts.from, starts.askedAt)
                if (late > 5_000) note("started ${late / 1000} s late")
                saved.edit().putStringSet("begun", saved.getStringSet("begun", emptySet()).orEmpty().toList().takeLast(20).toSet() + starts.id).commit()
                active = Active(starts, untilOf(starts))
                job = Job(starts).also { it.start() }
            }
        }
        if (starts != null) { RecordService.start(context, this); changed() }
        arm()
    }

    /**
     * The alarm for the next show. An alarm clock's kind of alarm: the only one Android doesn't put off while the device
     * sleeps, and it lets the app start its service. [soon]: a show that's due starts by alarm too (after a restart, Android
     * doesn't let the app start it directly).
     */
    fun arm(soon: Boolean = false) {
        val now = clock()
        val next = synchronized(this) { planned.filter { it.id != job?.plan?.id && it.until > now && (soon || it.from > now) }.minOfOrNull { maxOf(it.from, now + 5_000) } }
        val alarms = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val pi = PendingIntent.getBroadcast(context, 1, Intent(context, RecordAlarm::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        if (next == null) { alarms.cancel(pi); return }
        runCatching {
            if (Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms()) { alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi); note("this TV doesn't allow alarms at an exact time") }
            else alarms.setAlarmClock(AlarmManager.AlarmClockInfo(next, null), pi)
        }.onFailure { note("the alarm couldn't be set (${it.javaClass.simpleName})") }
    }

    // ---- recording ----
    private inner class Job(val plan: Planned) : Thread("record-save") {
        @Volatile var stopAsked = false
        private val batch = ByteArray(1024 * 1024)
        private var trouble: String? = null
        private var full = false
        private lateinit var rec: Recording
        private var infoAt = 0L
        private var url: String? = null
        private var writer: SharedStream.Pump.Writer? = null
        /** The first file, made before there's anything to put in it. */
        private var claimed: String? = null

        private fun until() = synchronized(this@Recorder) { untilOf(plan) }
        private fun over() = stopAsked || full || clock() >= until()
        private fun tell(t: String?, inUse: Boolean = false, ms: Long = rec.ms, bytes: Long = rec.bytes) {
            if (t != null && t != trouble) { note("nothing is being saved: $t"); trouble = t }
            val a = Active(plan, until(), ms, bytes, t, inUse, url)
            if (a != active) { active = a; changed() }
        }

        override fun run() {
            rec = Recording(plan.id, plan.title, plan.subtitle, plan.channel, plan.airStart, clock(), by = me, at = clock())
            var place: RecordingPlace? = null
            var pump: SharedStream.Pump? = null
            try {
                val watched = watchedAddress?.let { f -> runCatching { f(plan) }.getOrNull() }
                val url = watched ?: plan.url
                note(if (watched != null) "over the connection of the channel being watched" else "over a connection of its own")
                this.url = url; active = active?.copy(url = url); changed()
                // The channel first, so its beginning waits in memory while the drive or share answers.
                val p = shared.record(url).also { pump = it }
                val w = p.writer().also { writer = it }
                var base = ""
                while (!over()) {
                    if (p.hopeless) { trouble = "this channel's format can't be recorded yet"; break }
                    try {
                        val d = place ?: RecordingPlace.current(context).also { found ->
                            base = begin(found); place = found
                            note("saving to ${found.what}, ${found.freeBytes().let { if (it < 0) "free space unknown" else "${it shr 30} GB free" }}")
                        }
                        val tables = w.begin(1_000)
                        if (tables == null) { if (p.refused != 0) tell(if (p.refused == 458) "the provider allows no more streams" else "the channel isn't answering", inUse = p.refused == 458); continue }
                        part(d, w, base, tables)
                    } catch (e: Exception) {
                        if (stopAsked) break
                        tell(DriveTest.why(e))
                        nap(5_000)
                        w.skipToNow()
                    }
                }
            } catch (e: InterruptedException) { // asked to stop
            } catch (e: Exception) { trouble = DriveTest.why(e) }
            finally {
                pump?.release()
                interrupted() // the last file and its description are still written
                finish(place)
            }
        }

        private fun nap(ms: Long) { val end = System.nanoTime() + ms * 1_000_000; while (!over() && System.nanoTime() < end) try { sleep(200) } catch (e: InterruptedException) { if (stopAsked) return } }

        /** The recording's name on the drive; goes on with one that was cut off by a restart. */
        private fun begin(d: RecordingPlace): String {
            runCatching { nameTv(d, null) }
            val mine = Recording.infoName(plan.id)
            if (d.files(Recording.INFO).contains("${plan.id}.json")) runCatching { Recording.of(JSONObject(String(d.read(mine)))) }.getOrNull()?.let { rec = it.copy(state = Recording.RECORDING, why = null) }
            rec.parts.firstOrNull()?.let { return it.file.removeSuffix(".ts") }
            val base = Recording.fileBase(plan)
            val there = d.files(base.substringBefore('/'))
            var n = 1
            fun name() = if (n == 1) base else "$base ($n)"
            // Claimed, as another TV may start the same show on the same share at the same moment.
            while (there.contains(name().substringAfter('/') + ".ts") || !d.claim(name() + ".ts")) { n++; if (n > 500) throw java.io.IOException("a file can't be made") }
            return name().also { claimed = "$it.ts" }
        }

        /** One file: from a picture until the connection is lost for good (a new one that carries on from it goes in the same file), the file is as big as it may be, or the show is over. */
        private fun part(d: RecordingPlace, w: SharedStream.Pump.Writer, base: String, tables: ByteArray) {
            checkRoom(d); if (full) return
            val before = rec
            val name = base + (if (before.parts.isEmpty()) "" else " - pt${before.parts.size + 1}") + ".ts"
            var bytes = 0L
            fun now() = before.copy(parts = before.parts + Recording.Part(name, bytes, w.ms))
            val out = d.create(name)
            var kept = before
            try {
                out.write(tables, tables.size); bytes += tables.size
                info(d, now())
                val split = d.fileMax?.let { it - SPLIT_ROOM }
                while (!over()) {
                    val n = w.take(batch, WRITE_AT_LEAST, toPicture = split != null && bytes >= split)
                    if (n < 0) { if (n == SharedStream.LOST) { note("the drive fell behind, part of the show was skipped"); trouble = "${d.what} was too slow" }; break }
                    if (n == 0) continue
                    out.write(batch, n); bytes += n
                    kept = now(); rec = kept
                    tell(null)
                    if (clock() - infoAt > INFO_MS) { out.sync(); info(d, kept); checkRoom(d) }
                }
            } finally {
                // What was written before any trouble stays part of the recording.
                rec = if (kept === before && bytes <= tables.size) before else kept
                runCatching { out.close() }
                if (rec === before) runCatching { d.delete(name) }
            }
        }

        private fun checkRoom(d: RecordingPlace) {
            val free = d.freeBytes()
            if (free in 0 until LEAVE_FREE) { full = true; trouble = "${d.what} is full"; note("stopped: ${d.what} is full") }
        }

        private fun info(d: RecordingPlace, r: Recording) { infoAt = clock(); d.write(Recording.infoName(r.id), r.copy(at = clock()).toJson().toString().toByteArray()) }

        private fun finish(d: RecordingPlace?) {
            val end = minOf(clock(), until())
            val from = maxOf(plan.airStart, plan.askedAt)
            val missing = maxOf(rec.startedAt - from, minOf(end, plan.airEnd) - from - rec.ms)
            val state = when { !rec.playable -> Recording.FAILED; full || missing > MISSING_OK_MS -> Recording.CUT; else -> Recording.DONE }
            rec = rec.copy(state = state, why = if (state == Recording.DONE) null else trouble ?: if (state == Recording.FAILED) "nothing arrived from the channel" else "it started late")
            if (d != null && rec.parts.isEmpty()) claimed?.let { f -> runCatching { d.delete(f); d.deleteFolder(f.substringBeforeLast('/')) } }
            if (d != null) { runCatching { info(d, rec) }.onFailure { note("the recording's description couldn't be saved: ${DriveTest.why(it)}") }; d.release() }
            note("ended: ${rec.ms / 60_000} min, ${rec.bytes shr 20} MB, ${rec.parts.size} file${if (rec.parts.size == 1) "" else "s"}, " + (writer?.joins?.takeIf { it > 0 }?.let { "went on without a repeat after $it lost connection${if (it == 1) "" else "s"}, " } ?: "") + when (state) { Recording.DONE -> "complete"; Recording.CUT -> "${missing / 1000} s missing"; else -> "nothing saved" } + (trouble?.let { " ($it)" } ?: ""))
            synchronized(this@Recorder) {
                planned = planned.filter { it.id != plan.id }
                if (rec.playable || stopAsked) hadEpisode(plan)
                // With no drive to say so, the list on this TV does.
                if (d == null && !stopAsked) missed = (missed + plan).takeLast(10)
                save(); active = null; job = null
            }
            fire(); changed()
            RecordService.idle(this@Recorder)
        }
    }

    // ---- what's recorded ----
    private val finished = java.util.concurrent.ConcurrentHashMap<String, Recording>()

    /** Every recording in the place that's set up, newest first. Blocking; throws when it can't be reached. */
    fun list(): List<Recording> {
        val d = RecordingPlace.current(context)
        try {
            val info = d.files(Recording.INFO)
            val names = info.filter { it.endsWith(".json") }
            if (names.isNotEmpty()) tvs = readTvs(d, info)
            val all = names.mapNotNull { n ->
                val id = n.removeSuffix(".json")
                finished[id] ?: runCatching { Recording.of(JSONObject(String(d.read("${Recording.INFO}/$n")))) }.getOrNull()?.also { if (it.state != Recording.RECORDING) finished[id] = it }
            }
            // Files can be taken away with a computer.
            val there = HashMap<String, Set<String>>()
            fun has(p: Recording.Part) = p.file.substringAfterLast('/') in there.getOrPut(p.file.substringBeforeLast('/', "")) { d.files(p.file.substringBeforeLast('/', "")).toSet() }
            return all.mapNotNull { r ->
                val parts = r.parts.filter(::has)
                val going = r.state == Recording.RECORDING && (if (r.by == me) active?.plan?.id == r.id else clock() - r.at < 5 * 60_000L)
                when {
                    parts.isEmpty() && r.parts.isNotEmpty() && !going -> null
                    r.state == Recording.RECORDING && !going -> r.copy(parts = parts, state = if (parts.isEmpty()) Recording.FAILED else Recording.CUT, why = "it was interrupted")
                    else -> r.copy(parts = parts)
                }
            }.sortedByDescending { it.startedAt }
        } finally { d.release() }
    }

    /** The TVs that use the share by [Recording.by], as [list] last found them; empty on a USB drive, which only one TV has. */
    @Volatile var tvs: Map<String, String> = emptyMap(); private set

    private fun readTvs(d: RecordingPlace, info: List<String>): Map<String, String> {
        if (!RecordingPlace.onShare(context)) return emptyMap()
        val all = info.filter { it.startsWith(Recording.TV) && it.endsWith(".txt") }.mapNotNull { f ->
            val by = f.removePrefix(Recording.TV).removeSuffix(".txt")
            runCatching { by to String(d.read(Recording.tvName(by))).trim().take(60) }.getOrNull()?.takeIf { it.second.isNotEmpty() }
        }.toMap()
        // Also names what this TV recorded before names were kept, and follows a new name.
        return all + (me to (runCatching { nameTv(d, all[me]) }.getOrNull() ?: tvLabel()))
    }
    private fun tvLabel() = AccountStore(context).name.ifBlank { AccountApi.info(context, "").name }.trim().take(60)
    /** Leaves this TV's name on the share, unless it's there already ([known]). */
    private fun nameTv(d: RecordingPlace, known: String?): String? {
        if (!RecordingPlace.onShare(context)) return null
        val name = tvLabel()
        if (name.isNotEmpty() && name != known) d.write(Recording.tvName(me), name.toByteArray())
        return name
    }

    /** Being recorded by another TV that uses the same place: it writes to the description twice a minute. */
    fun byAnother(r: Recording): Boolean = r.state == Recording.RECORDING && r.by != me && clock() - r.at < 5 * 60_000L

    /** Deletes [r] and its files. Blocking; throws when it can't. */
    fun delete(r: Recording) {
        val d = RecordingPlace.current(context)
        try {
            // As it is now, not when the list was read: another TV may be saving to it.
            val now = runCatching { Recording.of(JSONObject(String(d.read(Recording.infoName(r.id))))) }.getOrNull()
            if (now != null && byAnother(now)) throw Smb.Problem("another TV is recording it right now")
            (now ?: r).parts.forEach { d.delete(it.file) }
            r.parts.map { it.file.substringBeforeLast('/', "") }.filter { it.isNotEmpty() }.distinct().forEach { d.deleteFolder(it) }
            d.delete(Recording.infoName(r.id)); finished.remove(r.id)
        } finally { d.release() }
    }

    companion object {
        private const val WRITE_AT_LEAST = 512 * 1024
        private const val INFO_MS = 30_000L
        private const val LEAVE_FREE = 500L shl 20
        private const val SPLIT_ROOM = 64L shl 20
        /** A show missing no more than this counts as whole. */
        private const val MISSING_OK_MS = 90_000L

        @Volatile private var one: Recorder? = null
        fun get(context: Context): Recorder = synchronized(this) {
            // (A test has an application of its own.)
            one?.takeIf { it.context === context.applicationContext } ?: Recorder(context.applicationContext, DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT).setAllowCrossProtocolRedirects(true)
                .setConnectTimeoutMs(15_000).setReadTimeoutMs(20_000)).also { one = it }
        }
        /** For the log: whether the TV was asleep. */
        internal fun awake(context: Context): String {
            val p = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return "unknown"
            return (if (p.isInteractive) "awake" else "asleep") + if (p.isDeviceIdleMode) ", in deep sleep" else ""
        }
    }
}
