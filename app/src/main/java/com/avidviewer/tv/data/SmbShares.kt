package com.avidviewer.tv.data

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ImpersonationLevel
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.NamedPipe
import com.hierynomus.smbj.share.PipeShare
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * What a NAS or PC shares and the folders in it, to pick from instead of typing an address (Dec 25, 2026, owner). smbj
 * has no call for the shares: [list] asks the server's "srvsvc" service (NetShareEnum, MS-SRVS 3.1.4.8) over its named pipe, by hand.
 */
object SmbShares {
    /** The names of the shared folders, without hidden ones (C$, IPC$) and printers. Throws a [Smb.Problem] saying why not. */
    fun list(server: Smb.Target): List<String> = try {
        SMBClient(SmbConfig.builder().withTimeout(6, TimeUnit.SECONDS).build()).use { client ->
            client.connect(server.host, server.port).use { c ->
                val pipes = c.authenticate(Smb.login(server)).connectShare("IPC$") as? PipeShare ?: throw Smb.Problem(REFUSED)
                val pipe = pipes.open("srvsvc", SMB2ImpersonationLevel.Impersonation, setOf(AccessMask.GENERIC_READ, AccessMask.GENERIC_WRITE), null,
                    SMB2ShareAccess.ALL, SMB2CreateDisposition.FILE_OPEN, null)
                pipe.use {
                    it.write(bind()); if (answer(it).first != BIND_ACK) throw Smb.Problem(REFUSED)
                    it.write(request()); val (type, body) = answer(it)
                    if (type != RESPONSE) throw Smb.Problem(REFUSED)
                    names(body)
                }
            }
        }
    } catch (e: Smb.Problem) { throw e } catch (e: Exception) {
        val why = Smb.why(e)
        throw Smb.Problem(if (why.startsWith("the network share answered") || why.startsWith("this user isn't")) REFUSED else why, e)
    }

    /** The folders in [at]'s folder, without hidden ones, a NAS's own (@eaDir, #recycle) and this app's. */
    fun folders(at: Smb.Target): List<String> = try {
        SMBClient(SmbConfig.builder().withTimeout(6, TimeUnit.SECONDS).build()).use { client ->
            client.connect(at.host, at.port).use { c ->
                val s = c.authenticate(Smb.login(at)).connectShare(at.share) as? DiskShare ?: throw Smb.Problem("that share isn't a folder")
                val hidden = FileAttributes.FILE_ATTRIBUTE_HIDDEN.value or FileAttributes.FILE_ATTRIBUTE_SYSTEM.value
                s.list(at.folder).filter { it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L && it.fileAttributes and hidden == 0L }
                    .map { it.fileName }.filter { it[0] !in ".@#$" && !it.startsWith(LiveCopy.FOLDER) }.sortedBy { it.lowercase() }
            }
        }
    } catch (e: Smb.Problem) { throw e } catch (e: Exception) {
        throw Smb.Problem(Smb.why(e).let { if (it.startsWith("this user isn't")) "this user isn't allowed to open that folder" else it }, e)
    }

    private const val REFUSED = "the server doesn't show its shares to this user; type the share's name instead"
    private const val REQUEST = 0; private const val RESPONSE = 2; private const val BIND = 11; private const val BIND_ACK = 12
    private const val LAST = 2

    private fun packet(type: Int, body: ByteBuffer.() -> Unit): ByteArray {
        val b = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        // Version 5.0, first and last part, little-endian; the length goes in at the end; no authentication; call 1.
        b.put(5).put(0).put(type.toByte()).put(3).putInt(0x10).putShort(0).putShort(0).putInt(1)
        b.body()
        b.putShort(8, b.position().toShort())
        return b.array().copyOf(b.position())
    }

    private fun bind() = packet(BIND) {
        putShort(4280).putShort(4280).putInt(0)
        putInt(1)                                   // one context
        putShort(0).putShort(1)                     // number 0, one way to pack data
        uuid(0x4b324fc8, 0x1670, 0x01d3, 0x12785a47bf6ee188L); putInt(3)   // srvsvc 3.0
        uuid(0x8a885d04.toInt(), 0x1ceb, 0x11c9, -0x6017f7ffd4efb7a0L); putInt(2) // NDR 2.0
    }
    private fun ByteBuffer.uuid(a: Int, b: Int, c: Int, d: Long) {
        putInt(a).putShort(b.toShort()).putShort(c.toShort())
        for (i in 7 downTo 0) put((d ushr (8 * i)).toByte())
    }

    private fun request() = packet(REQUEST) {
        putInt(0).putShort(0).putShort(15)          // context 0, call 15: NetrShareEnum
        putInt(0)                                   // this server
        putInt(1).putInt(1).putInt(0x20000).putInt(0).putInt(0) // level 1 (names and kinds), nothing in it yet
        putInt(-1)                                  // all at once
        putInt(0)                                   // from the start
    }

    /** One answer, put together from its parts: its kind and what it holds. */
    private fun answer(pipe: NamedPipe): Pair<Int, ByteArray> {
        val got = ByteArrayOutputStream(); val body = ByteArrayOutputStream(); val buf = ByteArray(16 * 1024)
        while (true) {
            var p = got.toByteArray()
            fun size() = if (p.size < 16) Int.MAX_VALUE else (p[8].toInt() and 0xff) or ((p[9].toInt() and 0xff) shl 8)
            while (p.size < size()) {
                val n = pipe.read(buf)
                if (n <= 0 || got.size() > 1_000_000) throw Smb.Problem(REFUSED)
                got.write(buf, 0, n); p = got.toByteArray()
            }
            val size = size(); val type = p[2].toInt()
            if (size < 24) throw Smb.Problem(REFUSED)
            if (type != RESPONSE) return type to ByteArray(0)
            body.write(p, 24, size - 24)
            if (p[3].toInt() and LAST != 0) return type to body.toByteArray()
            got.reset(); got.write(p, size, p.size - size)
        }
    }

    /** The folders in NetrShareEnum's answer. */
    internal fun names(answer: ByteArray): List<String> = try {
        val b = ByteBuffer.wrap(answer).order(ByteOrder.LITTLE_ENDIAN)
        b.getInt(); b.getInt(); val some = b.getInt()
        val n = if (some == 0) 0 else b.getInt()
        val list = some != 0 && b.getInt() != 0
        if (!list || n == 0) emptyList() else {
            require(b.getInt() == n && n in 1..10_000)
            val rows = List(n) { Triple(b.getInt() != 0, b.getInt(), b.getInt() != 0) }
            rows.mapNotNull { (named, kind, remark) ->
                val name = if (named) text(b) else ""
                if (remark) text(b)
                // Kind 0 is a folder; the top bit marks the system's own.
                name.takeIf { kind and 0x0fffffff == 0 && kind >= 0 && it.isNotBlank() && !it.endsWith("$") }
            }.sortedBy { it.lowercase() }
        }
    } catch (e: Exception) { throw Smb.Problem(REFUSED, e) }

    private fun text(b: ByteBuffer): String {
        b.getInt(); b.getInt(); val n = b.getInt()
        require(n in 0..b.remaining() / 2)
        val s = String(CharArray(n) { b.getShort().toInt().toChar() })
        if (n % 2 == 1 && b.remaining() >= 2) b.getShort()
        return s.trimEnd('\u0000')
    }
}
