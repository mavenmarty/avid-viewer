package com.avidviewer.tv.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.DocumentsContract
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * USB drive check (Dec 24, 2026; owner: pause and rewind live TV, starting with a USB drive on a Fire TV Stick).
 * Before that is built: can the app save to a USB drive with only the remote, and is the drive quick enough to save
 * and play at once for minutes on end? Beta builds only (Settings › Updates & about). It plays and records nothing:
 * it writes made-up data and deletes it afterwards.
 */

/** Somewhere to keep the check's files. */
interface DrivePlace {
    val label: String
    /** The kind of place, for messages. */
    val what: String get() = "the USB drive"
    /** Free space, or -1 when the drive doesn't say. */
    fun freeBytes(): Long
    fun create(name: String): DriveOut
    fun open(name: String): InputStream
    /** The same for a file still being written: only the first [upTo] bytes are sure to be there. */
    fun open(name: String, upTo: () -> Long): InputStream = open(name)
    fun delete(name: String)
    /** Takes the check's own folder, and anything left in it, off the drive. */
    fun cleanUp()
    /** Takes away what an earlier run left behind (the app was closed part way). Only the app's own folder. */
    fun sweep() = cleanUp()
}

/** A file being written; [sync] waits until it's really on the drive. */
interface DriveOut : Closeable {
    fun write(b: ByteArray, n: Int)
    fun sync()
}

private class StreamOut(private val out: FileOutputStream, private val also: Closeable? = null) : DriveOut {
    override fun write(b: ByteArray, n: Int) = out.write(b, 0, n)
    override fun sync() = out.fd.sync()
    override fun close() { try { out.close() } finally { also?.close() } }
}

/** The app's own folder on the drive: needs no permission, where the TV offers it. */
class FolderPlace(root: File, override val label: String = "the app's own folder", folder: String = FOLDER) : DrivePlace {
    private val dir = File(root, folder)
    private fun made(): File { if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("the folder can't be made"); return dir }
    override fun freeBytes(): Long = made().usableSpace
    override fun create(name: String): DriveOut = StreamOut(FileOutputStream(File(made(), name)))
    override fun open(name: String): InputStream = FileInputStream(File(dir, name))
    override fun delete(name: String) { File(dir, name).delete() }
    override fun cleanUp() { dir.deleteRecursively() }
}

/** A folder picked on the TV's own folder screen. */
class PickedPlace(private val context: Context, private val tree: Uri, private val name: String = FOLDER) : DrivePlace {
    override val label = "the folder you picked"
    private val resolver get() = context.contentResolver
    private val files = java.util.concurrent.ConcurrentHashMap<String, Uri>()
    private val root: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private var made: Uri? = null
    private val folder: Uri get() = synchronized(files) {
        made ?: (DocumentsContract.createDocument(resolver, root, DocumentsContract.Document.MIME_TYPE_DIR, name) ?: throw IOException("the folder can't be made")).also { made = it }
    }
    override fun freeBytes(): Long = runCatching {
        resolver.openFileDescriptor(folder, "r")!!.use { android.system.Os.fstatvfs(it.fileDescriptor).let { s -> s.f_bavail * s.f_frsize } }
    }.getOrDefault(-1L)
    override fun create(name: String): DriveOut {
        val uri = DocumentsContract.createDocument(resolver, folder, "application/octet-stream", name) ?: throw IOException("a file can't be made")
        files[name] = uri
        val pfd = resolver.openFileDescriptor(uri, "w") ?: throw IOException("a file can't be opened")
        return StreamOut(FileOutputStream(pfd.fileDescriptor), pfd)
    }
    override fun open(name: String): InputStream = files[name]?.let { resolver.openInputStream(it) } ?: throw IOException("a file is missing")
    override fun delete(name: String) { files.remove(name)?.let { u -> runCatching { DocumentsContract.deleteDocument(resolver, u) } } }
    override fun cleanUp() = synchronized(files) { files.clear(); made?.let { u -> runCatching { DocumentsContract.deleteDocument(resolver, u) } }; made = null }

    /** The app's own folder left by a run that was cut short: "name", or "name (1)" where the drive had one already. */
    override fun sweep() {
        cleanUp()
        val id = DocumentsContract.Document.COLUMN_DOCUMENT_ID; val title = DocumentsContract.Document.COLUMN_DISPLAY_NAME
        val old = ArrayList<Uri>()
        resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)), arrayOf(id, title), null, null, null)?.use { c ->
            while (c.moveToNext()) if (ours(c.getString(1).orEmpty(), name)) old += DocumentsContract.buildDocumentUriUsingTree(tree, c.getString(0))
        }
        old.forEach { u -> runCatching { DocumentsContract.deleteDocument(resolver, u) } }
    }

    companion object {
        internal fun ours(found: String, name: String) = found == name || Regex(Regex.escape(name) + " \\(\\d+\\)").matches(found)
    }
}

private const val FOLDER = "AvidViewerCheck"

/** What a run found. [problem] is null when nothing went wrong on the way. */
data class DriveResult(
    val topWriteMBs: Double, val seconds: Int, val writtenBytes: Long, val readBytes: Long,
    val worstWriteLateMs: Long, val worstReadLateMs: Long, val badPieces: Int,
    val problem: String?, val stopped: Boolean = false,
) {
    val passed: Boolean get() = problem == null && !stopped && badPieces == 0 && worstWriteLateMs <= LATE_OK_MS && worstReadLateMs <= LATE_OK_MS

    fun verdict(): String = when {
        stopped -> "Stopped after ${time(seconds)}."
        problem != null -> "Failed after ${time(seconds)}: $problem."
        badPieces > 0 -> "Failed: $badPieces piece${if (badPieces == 1) "" else "s"} came back different from what was saved."
        !passed -> "Too slow at times: saving or reading fell more than ${LATE_OK_MS / 1000} seconds behind."
        else -> "Passed: ${time(seconds)} of saving and reading at once, without falling behind."
    }

    fun details(): String = "Top speed %.1f MB/s · saved %d MB, read %d MB · furthest behind: saving %.1f s, reading %.1f s".format(
        Locale.US, topWriteMBs, writtenBytes / MB, readBytes / MB, worstWriteLateMs / 1000.0, worstReadLateMs / 1000.0)

    companion object {
        /** How far behind the drive may fall: less than the video the player already holds in memory. */
        const val LATE_OK_MS = 5_000L
        private const val MB = 1024L * 1024
        fun time(s: Int): String = if (s < 60) "$s s" else "${s / 60} min" + if (s % 60 > 0) " ${s % 60} s" else ""
    }
}

/**
 * Saves at the pace of a heavy live channel (23 Mb/s) in short pieces, as the real buffer would, while reading what
 * was saved [behindSeconds] ago at the same pace, and removes the oldest pieces. Every piece read is compared with
 * what was written. Blocking: run it off the main thread.
 */
class DriveTest(
    private val place: DrivePlace,
    private val bytesPerSecond: Int = 23_000_000 / 8,
    private val seconds: Int = 600,
    private val behindSeconds: Int = 90,
    private val keepSeconds: Int = 150,
    private val pieceSeconds: Int = 4,
    private val burstBytes: Int = 64 * 1024 * 1024,
    private val giveUpMs: Long = 30_000,
) {
    private val stop = AtomicBoolean(false)
    private val halt = AtomicBoolean(false)
    fun cancel() { stop.set(true) }
    private val over get() = stop.get() || halt.get()

    fun run(progress: (secondsDone: Int, of: Int) -> Unit = { _, _ -> }): DriveResult {
        var top = 0.0
        val written = java.util.concurrent.atomic.AtomicLong(); val read = java.util.concurrent.atomic.AtomicLong()
        var writeLate = 0L; var readLate = 0L; var bad = 0
        var problem: String? = null
        var began = now()
        fun fail(p: String) { synchronized(this) { if (problem == null) problem = p }; halt.set(true) }
        try {
            val need = bytesPerSecond.toLong() * (keepSeconds + 2 * pieceSeconds) + burstBytes
            val free = place.freeBytes()
            if (free in 0 until need) return DriveResult(0.0, 0, 0, 0, 0, 0, 0, "the drive has ${free / MB} MB free and the check needs ${need / MB} MB")
            top = burst()
            val chunk = minOf(256 * 1024, bytesPerSecond / 4).coerceAtLeast(1024)
            val perPiece = (bytesPerSecond.toLong() * pieceSeconds / chunk).toInt().coerceAtLeast(1)
            val pieces = (seconds + pieceSeconds - 1) / pieceSeconds
            val msPerChunk = pieceSeconds * 1000.0 / perPiece
            val ready = AtomicInteger(0)
            began = now()
            val start = began
            val readStart = start + behindSeconds * 1000L
            val reader = kotlin.concurrent.thread(name = "drive-check-read") {
                try {
                    val buf = ByteArray(chunk); val want = ByteArray(chunk)
                    var n = 0L
                    for (p in 0 until pieces - behindSeconds / pieceSeconds) {
                        while (ready.get() <= p && !over) Thread.sleep(20)
                        if (over) return@thread
                        place.open(name(p)).use { input ->
                            for (c in 0 until perPiece) {
                                if (over) return@thread
                                val due = readStart + (n * msPerChunk).toLong()
                                pace(due)
                                var got = 0
                                while (got < chunk) { val r = input.read(buf, got, chunk - got); if (r < 0) break; got += r }
                                pattern(want, p, c)
                                if (got < chunk || !buf.contentEquals(want)) bad++
                                read.addAndGet(got.toLong()); n++
                                readLate = maxOf(readLate, now() - due - msPerChunk.toLong())
                                if (readLate > giveUpMs) { fail("reading fell more than ${giveUpMs / 1000} seconds behind"); return@thread }
                            }
                        }
                    }
                } catch (e: Exception) { if (!stop.get()) fail("reading from the drive stopped (${why(e)})") }
            }
            fun writeAll() {
                val buf = ByteArray(chunk)
                var n = 0L
                for (p in 0 until pieces) {
                    place.create(name(p)).use { out ->
                        for (c in 0 until perPiece) {
                            if (over) return
                            val due = start + (n * msPerChunk).toLong()
                            pace(due)
                            pattern(buf, p, c)
                            out.write(buf, chunk)
                            written.addAndGet(chunk.toLong()); n++
                            writeLate = maxOf(writeLate, now() - due - msPerChunk.toLong())
                            if (writeLate > giveUpMs) { fail("saving fell more than ${giveUpMs / 1000} seconds behind"); return }
                        }
                        out.sync()
                    }
                    writeLate = maxOf(writeLate, now() - start - (n * msPerChunk).toLong())
                    ready.set(p + 1)
                    val old = p - keepSeconds / pieceSeconds
                    if (old >= 0) place.delete(name(old))
                    progress(((p + 1) * pieceSeconds).coerceAtMost(seconds), seconds)
                }
            }
            try { writeAll() } catch (e: Exception) { if (!stop.get()) fail("saving to the drive stopped (${why(e)})") }
            reader.join()
        } catch (e: Exception) {
            fail("the app couldn't save to the drive (${why(e)})")
        } finally {
            runCatching { place.cleanUp() }
        }
        val took = ((now() - began) / 1000).toInt().coerceIn(0, seconds)
        return DriveResult(top, took, written.get(), read.get(), writeLate, readLate, bad, problem, stop.get())
    }

    /** How quickly the drive takes a large file, all of it really written, in MB/s. */
    private fun burst(): Double {
        val buf = ByteArray(1024 * 1024).also { pattern(it, -1, 0) }
        val t = now()
        var done = 0
        try {
            place.create("speed.bin").use { out ->
                while (done < burstBytes && !over) { val n = minOf(buf.size, burstBytes - done); out.write(buf, n); done += n }
                out.sync()
            }
        } finally { place.delete("speed.bin") }
        return done / MB.toDouble() / ((now() - t).coerceAtLeast(1) / 1000.0)
    }

    private fun pace(due: Long) { while (!over) { val left = due - now(); if (left <= 0) return; Thread.sleep(minOf(left, 200L)) } }

    companion object {
        private const val MB = 1024L * 1024
        private fun now() = System.nanoTime() / 1_000_000
        private fun name(p: Int) = "piece-$p.bin"
        /** Every piece and part of it is different, so an old or mixed-up one is noticed. */
        internal fun pattern(b: ByteArray, piece: Int, part: Int) {
            var x = piece * 1_000_003 + part * 7919 + 17
            for (i in b.indices) { x = x * 1_103_515_245 + 12_345; b[i] = (x ushr 16).toByte() }
        }
        /** The kind of error in a few words, never a path. */
        internal fun why(e: Throwable): String {
            generateSequence(e) { it.cause }.filterIsInstance<Smb.Problem>().firstOrNull()?.let { return it.message!! }
            val m = generateSequence(e) { it.cause }.joinToString(" ") { it.message ?: "" }
            return when {
                "ENOSPC" in m -> "the drive is full"
                "EIO" in m || "ENODEV" in m || "ENXIO" in m || "ENOTCONN" in m -> "the drive stopped answering; was it unplugged?"
                "EROFS" in m -> "the drive can only be read"
                "EACCES" in m || "EPERM" in m || e is SecurityException -> "this TV doesn't allow it"
                "ENOENT" in m -> "the folder is gone; was the drive unplugged?"
                else -> e.javaClass.simpleName
            }
        }
    }
}

/** The USB drives this TV shows to the app. */
object UsbDrives {
    /** [folder]: where the app may save without asking, or null when this TV offers nothing. [detail]: "58 GB, 40 GB free, FAT32". */
    data class Drive(val name: String, val state: String, val folder: File?, val volume: StorageVolume?, val detail: String = "")

    /** Size, free space and format, as far as this TV tells. Reads only. */
    internal fun detail(root: File?, uuid: String?, mounts: String): String {
        val parts = ArrayList<String>()
        val total = root?.let { runCatching { it.totalSpace }.getOrNull() } ?: 0L
        if (total > 0) { parts += size(total); parts += size(root!!.usableSpace) + " free" }
        format(uuid, mounts)?.let { parts += it }
        return parts.joinToString(", ")
    }

    /** The drive's format from Android's list of what's plugged in; the app sees it through a layer named fuse or sdcardfs, which says nothing. */
    internal fun format(uuid: String?, mounts: String): String? {
        if (uuid.isNullOrBlank()) return null
        val types = mounts.lineSequence().map { it.split(' ') }.filter { it.size > 2 && it[1].substringAfterLast('/').equals(uuid, ignoreCase = true) }.map { it[2] }
        return types.firstOrNull { it !in setOf("fuse", "sdcardfs", "esdfs") }?.let { when (it) { "vfat", "msdos" -> "FAT32"; "exfat", "texfat" -> "exFAT"; "ntfs", "ntfs3", "tntfs", "ufsd", "fuseblk" -> "NTFS"; else -> it } }
    }

    private fun size(b: Long) = if (b >= 1_000_000_000L) "${b / 1_000_000_000L} GB" else "${b / 1_000_000L} MB"
    private fun mounts() = runCatching { File("/proc/mounts").readText() }.getOrDefault("")

    fun find(context: Context): List<Drive> {
        val own = context.getExternalFilesDirs(null).filterNotNull().filter { runCatching { Environment.isExternalStorageRemovable(it) }.getOrDefault(false) }
        if (Build.VERSION.SDK_INT < 24) return own.map { Drive("USB drive", Environment.getExternalStorageState(it), usable(it), null, detail(it, null, "")) }
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as StorageManager
        val seen = sm.storageVolumes.filter { it.isRemovable && !it.isPrimary }.map { v ->
            val offered = own.firstOrNull { f -> runCatching { sm.getStorageVolume(f) }.getOrNull()?.uuid == v.uuid }
            // Some TVs don't list the drive's folder for the app, but still let the app make it.
            val guess = if (Build.VERSION.SDK_INT >= 30) v.directory else v.uuid?.let { File("/storage/$it") }
            Drive(v.getDescription(context) ?: "USB drive", v.state, usable(offered) ?: usable(guess?.let { File(it, "Android/data/${context.packageName}/files") }), v,
                detail(offered ?: guess, v.uuid, mounts()))
        }
        return seen.ifEmpty { own.map { Drive("USB drive", Environment.getExternalStorageState(it), usable(it), null, detail(it, null, "")) } }
    }

    /** [f] when a file can really be made in it. */
    private fun usable(f: File?): File? = f?.takeIf {
        runCatching { it.mkdirs(); val t = File(it, ".avid-check"); t.writeText("x"); t.readText() == "x" && t.delete() }.getOrDefault(false)
    }

    /** Opens the TV's own folder screen, on the drive where Android can. */
    fun pickIntent(d: Drive?): Intent {
        val i = if (Build.VERSION.SDK_INT >= 29) runCatching { d?.volume?.createOpenDocumentTreeIntent() }.getOrNull() else null
        return (i ?: Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)).addFlags(
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    /** The folder picked before, when Android still lets the app use it (it should, after a restart too). */
    fun picked(context: Context): Uri? = context.contentResolver.persistedUriPermissions
        .filter { it.isWritePermission && DocumentsContract.isTreeUri(it.uri) }.maxByOrNull { it.persistedTime }?.uri

    /** Remembers a picked folder. False when it's on the TV itself rather than on a drive, or can't be kept. */
    fun keep(context: Context, uri: Uri): Boolean {
        if (onTv(uri)) return false
        return runCatching {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.isSuccess
    }

    /** "primary:Movies" is the TV's own storage; a drive has its own id ("1A2B-3C4D:Avid"). */
    internal fun onTv(uri: Uri): Boolean = runCatching { DocumentsContract.getTreeDocumentId(uri).substringBefore(':') in setOf("primary", "home", "downloads", "raw") }.getOrDefault(true)
}
