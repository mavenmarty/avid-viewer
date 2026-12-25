package com.avidviewer.tv.data

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mserref.NtStatus
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.mssmb2.SMBApiException
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.share.DiskShare
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit

/**
 * A SAMBA / Windows network share (SMB 2 and 3), e.g. a folder on a NAS or PC: where the copy of a live channel can be
 * kept instead of a USB drive (Dec 24, 2026, owner). The address can be typed as \\server\share\folder,
 * //server/share/folder or smb://server/share/folder. (Backups used this until 1.12.0.)
 */
object Smb {
    data class Target(val host: String, val port: Int, val share: String, val folder: String, val user: String, val password: String, val domain: String) {
        /** Without the password, wherever this ends up being printed. */
        override fun toString() = "a network share"
        /** A Synology NAS's own path (/volume1/Media) typed as the address: the share is what comes after the volume. */
        internal fun withoutVolume(): Target? = if (!VOLUME.matches(share) || folder.isEmpty()) null else copy(share = folder.substringBefore('\\'), folder = folder.substringAfter('\\', ""))
    }

    /** [message]: why the share can't be used, as the end of a sentence; never an address or a name. */
    class Problem(message: String, cause: Throwable? = null) : IOException(message, cause)

    private val VOLUME = Regex("volume(usb)?\\d+", RegexOption.IGNORE_CASE)

    private fun parts(address: String) = address.trim().replace('\\', '/').replace(Regex("^(smb|SMB):"), "").split('/').map { it.trim() }.filter { it.isNotEmpty() }

    /** Only the server of an address, with the login: to ask which shares it has. */
    fun server(address: String, user: String, password: String): Target {
        val host = parts(address).firstOrNull()?.takeIf { !VOLUME.matches(it) } ?: throw Problem("type the server's address first, like 192.168.1.20")
        return target("$host/IPC$", user, password)
    }
    /** The address of a share and the folders in it ([path]) on the server of [address]. */
    fun addressOf(address: String, path: List<String>) = "\\\\" + parts(address).first() + path.joinToString("") { "\\" + it }

    internal fun login(t: Target) = if (t.user.isBlank()) AuthenticationContext.guest() else AuthenticationContext(t.user, t.password.toCharArray(), t.domain.ifBlank { null })

    /** Parses an address plus login into a target. "DOMAIN\user" is understood too. */
    fun target(address: String, user: String, password: String): Target {
        val parts = parts(address)
        if (parts.size < 2 || VOLUME.matches(parts[0])) throw Problem("the address needs a server and a share, like \\\\192.168.1.20\\Media")
        val host = parts[0].substringBefore(':')
        val port = parts[0].substringAfter(':', "").toIntOrNull() ?: 445
        val (domain, name) = if (user.contains('\\')) user.substringBefore('\\') to user.substringAfter('\\') else "" to user
        return Target(host, port, parts[1], parts.drop(2).joinToString("\\"), name.trim(), password, domain.trim())
    }

    /** The reason in plain words, as the end of a sentence. Goes to the playback log, so never the library's own text (it has paths). */
    fun why(e: Throwable): String {
        val all = generateSequence(e) { it.cause }.take(10).toList()
        all.filterIsInstance<Problem>().firstOrNull()?.let { return it.message!! }
        val status = all.filterIsInstance<SMBApiException>().firstOrNull()?.status
        return when {
            status == NtStatus.STATUS_LOGON_FAILURE -> "the share refused the user name or password"
            status == NtStatus.STATUS_BAD_NETWORK_NAME -> "the server is there, but has no share by that name"
            status == NtStatus.STATUS_ACCESS_DENIED -> "this user isn't allowed to save to that share or folder"
            status == NtStatus.STATUS_DISK_FULL -> "the network share is full"
            status != null -> "the network share answered ${status.name}"
            all.any { it is java.net.UnknownHostException } -> "the server wasn't found; try its IP address"
            else -> "the server didn't answer; check that it's on and on the same network"
        }
    }

    /** After these the same thing may well work on a new connection. */
    internal fun passing(e: Throwable): Boolean = when (val s = generateSequence(e) { it.cause }.take(10).filterIsInstance<SMBApiException>().firstOrNull()?.status) {
        null, NtStatus.STATUS_NETWORK_NAME_DELETED, NtStatus.STATUS_USER_SESSION_DELETED, NtStatus.STATUS_NETWORK_SESSION_EXPIRED,
        NtStatus.STATUS_FILE_CLOSED, NtStatus.STATUS_IO_TIMEOUT, NtStatus.STATUS_CONNECTION_DISCONNECTED, NtStatus.STATUS_CONNECTION_RESET -> true
        else -> false
    }
    internal fun interrupted(e: Throwable) = generateSequence(e) { it.cause }.take(10).any { it is InterruptedException || it is InterruptedIOException && it !is java.net.SocketTimeoutException }
}

/**
 * The app's own folder [own] on a share, which only this device uses (several TVs can share one NAS), over one
 * connection. A connection that's lost is made again and what was being done is done again, for up to [patienceMs]:
 * Wi-Fi drops for a moment more often than a USB drive does.
 */
open class SmbPlace(private val t: Smb.Target, private val own: String, private val patienceMs: Long = 15_000) : DrivePlace {
    override val label = "the network share"
    override val what = "the network share"
    /** The share and folder in use: the typed ones, or those without a NAS's internal volume name. */
    @Volatile private var at = t
    protected val folder get() = if (at.folder.isEmpty()) own else at.folder + "\\" + own
    /** The volume name that was left out of the address, if one was. */
    val leftOut: String? get() = t.share.takeIf { at !== t }

    private val lock = Any()
    private var client: SMBClient? = null
    private var connection: Connection? = null
    private var share: DiskShare? = null
    /** Goes up with each connection; what was opened on an earlier one is gone. */
    private var epoch = 0
    private var madeOn = -1

    private fun connected(): Pair<DiskShare, Int> = synchronized(lock) {
        share?.takeIf { it.isConnected }?.let { return it to epoch }
        drop(epoch)
        val c = SMBClient(SmbConfig.builder().withTimeout(ANSWER_S, TimeUnit.SECONDS).build()).also { client = it }
        val k = c.connect(t.host, t.port).also { connection = it }
        val login = k.authenticate(Smb.login(t))
        fun missing(e: Exception) = (e as? SMBApiException)?.status == NtStatus.STATUS_BAD_NETWORK_NAME
        val found = try { login.connectShare(at.share) } catch (e: SMBApiException) {
            val other = if (at === t && missing(e)) t.withoutVolume() else null
            if (other == null) throw e
            try { login.connectShare(other.share).also { at = other } } catch (e2: SMBApiException) {
                if (missing(e2)) throw Smb.Problem("the server is there, but has no share by that name. Leave out ${t.share.lowercase()}: it's the NAS's own name for its disks", e2)
                throw e2
            }
        }
        val s = found as? DiskShare ?: throw Smb.Problem("that share isn't a folder")
        share = s
        s to ++epoch
    }

    /** Lets go of connection [of], unless there's a newer one. Without goodbyes: those wait for an answer. */
    private fun drop(of: Int) {
        synchronized(lock) {
            if (of != epoch) return
            runCatching { connection?.close(true) }; runCatching { client?.close() }
            connection = null; client = null; share = null
        }
    }

    /** Closes the connection; it's made again when it's needed. */
    open fun release() { synchronized(lock) { drop(epoch) } }

    internal fun <T> doing(patience: Long = patienceMs, f: (DiskShare, Int) -> T): T {
        val until = System.nanoTime() + patience * 1_000_000
        var pause = 250L
        while (true) {
            var on = synchronized(lock) { epoch }
            try {
                val (s, e) = connected()
                on = e
                return f(s, e)
            } catch (e: Exception) {
                // The player stops a read it no longer wants this way; the connection is fine.
                if (Smb.interrupted(e)) throw InterruptedIOException()
                if (e is Smb.Problem || !Smb.passing(e)) throw Smb.Problem(Smb.why(e), e)
                drop(on)
                if (System.nanoTime() > until) throw Smb.Problem(Smb.why(e), e)
                try { Thread.sleep(pause) } catch (i: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
                pause = (pause * 2).coerceAtMost(2_000)
            }
        }
    }

    protected fun makeFolder(s: DiskShare, e: Int) {
        if (madeOn == e) return
        var p = ""
        for (part in folder.split('\\').filter { it.isNotBlank() }) { p = if (p.isEmpty()) part else "$p\\$part"; if (!s.folderExists(p)) s.mkdir(p) }
        madeOn = e
    }

    /** Whether the share can be saved to, without waiting for it to come back. Throws why not. */
    fun tryOut(): Long = doing(0) { s, e ->
        makeFolder(s, e)
        val f = "$folder\\try-${System.nanoTime()}.bin"
        open(s, f, write = true, SMB2CreateDisposition.FILE_OVERWRITE_IF).use { it.write(ByteArray(1024), 0L) }
        s.rm(f)
        s.shareInformation.callerFreeSpace
    }

    override fun freeBytes(): Long = doing { s, _ -> s.shareInformation.callerFreeSpace }
    override fun delete(name: String) { runCatching { doing(0) { s, _ -> s.rm("$folder\\$name") } } }
    /** Only this device's own folder. */
    override fun cleanUp() { doing(0) { s, _ -> madeOn = -1; if (s.folderExists(folder)) s.rmdir(folder, true) } }

    protected fun open(s: DiskShare, path: String, write: Boolean, how: SMB2CreateDisposition) = s.openFile(path,
        setOf(if (write) AccessMask.GENERIC_WRITE else AccessMask.GENERIC_READ), null, SMB2ShareAccess.ALL, how, null)

    override fun create(name: String): DriveOut = object : DriveOut {
        private var file: com.hierynomus.smbj.share.File? = null
        private var on = -1
        private var at = 0L
        override fun write(b: ByteArray, n: Int) {
            doing { s, e ->
                if (file == null || on != e) {
                    makeFolder(s, e)
                    // On a new connection the file goes on where it was.
                    file = open(s, "$folder\\$name", write = true, if (at == 0L) SMB2CreateDisposition.FILE_OVERWRITE_IF else SMB2CreateDisposition.FILE_OPEN_IF)
                    on = e
                }
                file!!.write(b, at, 0, n)
            }
            at += n
        }
        // The server says a part is written once it has it; waiting for its disks isn't needed for a copy that's thrown away.
        override fun sync() {}
        override fun close() { val f = file ?: return; file = null; if (synchronized(lock) { on == epoch && share != null }) runCatching { f.close() } }
    }

    override fun open(name: String): InputStream = open(name) { Long.MAX_VALUE }

    override fun open(name: String, upTo: () -> Long): InputStream = object : InputStream() {
        private var file: com.hierynomus.smbj.share.File? = null
        private var on = -1
        /** Where in the file [buf]'s first byte is. */
        private var from = 0L
        private val buf = ByteArray(READ)
        private var len = 0
        private var i = 0

        private fun fill(): Boolean {
            val pos = from + len
            // Never past what's known to be saved: a part being written now may read back as anything.
            val most = minOf(READ.toLong(), upTo() - pos).toInt()
            if (most <= 0) return false
            val got = doing { s, e ->
                if (file == null || on != e) { file = open(s, "$folder\\$name", write = false, SMB2CreateDisposition.FILE_OPEN); on = e }
                file!!.read(buf, pos, 0, most)
            }
            if (got <= 0) return false
            from = pos; len = got; i = 0
            return true
        }
        override fun read(): Int = if (i < len || fill()) buf[i++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, n: Int): Int {
            if (n == 0) return 0
            if (i >= len && !fill()) return -1
            val take = minOf(n, len - i)
            System.arraycopy(buf, i, b, off, take); i += take
            return take
        }
        override fun skip(n: Long): Long {
            if (n <= 0) return 0
            if (n <= len - i) i += n.toInt() else { from += i + n; len = 0; i = 0 }
            return n
        }
        override fun close() {
            val f = file ?: return
            file = null
            // Waits for an answer, and the player is the one closing it.
            if (synchronized(lock) { on == epoch && share != null }) kotlin.concurrent.thread(isDaemon = true, name = "smb-close") { runCatching { f.close() } }
        }
    }

    private companion object {
        const val ANSWER_S = 6L
        const val READ = 256 * 1024
    }
}
