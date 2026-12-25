package com.avidviewer.tv.data

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hierynomus.mserref.NtStatus
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMBApiException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Where recordings are kept (Dec 25, 2026): the folder [FOLDER] on a USB drive or a network share, with a folder in it for
 * each show. Unlike the copy for pausing live TV, nothing here is ever cleaned up by the app: a recording goes only when
 * the viewer deletes it. Names are "Show/File.ts"; every call can touch the drive or the network.
 */
interface RecordingPlace {
    /** For messages: "the USB drive". */
    val what: String
    /** The largest file it takes (USB drives are often FAT32: 4 GB), or null. */
    val fileMax: Long?
    /** Free space, or -1 when it doesn't say. */
    fun freeBytes(): Long
    /** A new file, and its folder when it's the first one there. */
    fun create(name: String): DriveOut
    /** Makes [name] as an empty file for this TV alone; false when there is one already, also when another TV made it a moment ago. */
    fun claim(name: String): Boolean = if (name.substringAfterLast('/') in files(name.substringBeforeLast('/', ""))) false else { create(name).close(); true }
    /** A file from [at] on. */
    fun open(name: String, at: Long = 0L): InputStream
    /** The names of the files in [folder]; empty when there's no such folder. */
    fun files(folder: String): List<String>
    fun delete(name: String)
    /** Takes away a show's folder once it's empty. */
    fun deleteFolder(folder: String)
    /** Lets go of a connection; it's made again when needed. */
    fun release() {}

    fun read(name: String): ByteArray = open(name).use { i -> val o = ByteArrayOutputStream(); i.copyTo(o); o.toByteArray() }
    fun write(name: String, b: ByteArray) = create(name).use { it.write(b, b.size); it.sync() }

    companion object {
        const val FOLDER = "Avid Viewer Recordings"
        private const val FAT32_MAX = 3_900L * 1024 * 1024
        internal const val USB_FILE_MAX = FAT32_MAX

        /** For tests: used instead of a drive or share. */
        @Volatile internal var forTests: RecordingPlace? = null

        /** On the share rather than a USB drive: the choice made for recordings, else the one for pausing live TV. */
        fun onShare(context: Context): Boolean = context.getSharedPreferences("recordings", Context.MODE_PRIVATE).getString("where", null)
            ?.let { it == "share" } ?: (context.getSharedPreferences("live-rewind", Context.MODE_PRIVATE).getString("where", "usb") == "share")

        /** The place set up in Settings › Playback. Throws [Smb.Problem] with the reason when there's none. */
        fun current(context: Context): RecordingPlace {
            forTests?.let { return it }
            val set = context.getSharedPreferences("live-rewind", Context.MODE_PRIVATE)
            if (onShare(context)) {
                val address = set.getString("share", "").orEmpty()
                if (address.isBlank()) throw Smb.Problem("no network share is set up in Settings › Playback")
                return SharePlace(Smb.target(address, set.getString("share-user", "").orEmpty(), Crypto.decrypt(set.getString("share-pass", "").orEmpty())))
            }
            UsbDrives.find(context).firstNotNullOfOrNull { it.folder }?.let { return DiskPlace(it) }
            UsbDrives.picked(context)?.let { return TreePlace(context, it) }
            throw Smb.Problem("no USB drive the app can save to")
        }
    }
}

/** The app's own folder on a USB drive. */
class DiskPlace(root: File, override val fileMax: Long? = RecordingPlace.USB_FILE_MAX) : RecordingPlace {
    private val dir = File(root, RecordingPlace.FOLDER)
    override val what = "the USB drive"
    override fun freeBytes(): Long { if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) throw IOException("the folder can't be made"); return dir.usableSpace }
    override fun create(name: String): DriveOut {
        val f = File(dir, name)
        f.parentFile!!.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("the folder can't be made") }
        val out = FileOutputStream(f)
        return object : DriveOut {
            override fun write(b: ByteArray, n: Int) = out.write(b, 0, n)
            override fun sync() = out.fd.sync()
            override fun close() = out.close()
        }
    }
    override fun claim(name: String): Boolean {
        val f = File(dir, name)
        f.parentFile!!.let { if (!it.isDirectory && !it.mkdirs() && !it.isDirectory) throw IOException("the folder can't be made") }
        return f.createNewFile()
    }
    override fun open(name: String, at: Long): InputStream = FileInputStream(File(dir, name)).also { i -> if (at > 0) i.channel.position(at) }
    override fun files(folder: String): List<String> {
        if (!dir.parentFile!!.isDirectory) throw IOException("ENOENT")
        return File(dir, folder).listFiles().orEmpty().filter { it.isFile }.map { it.name }
    }
    override fun delete(name: String) { val f = File(dir, name); if (!f.delete() && f.exists()) throw IOException("a file can't be deleted") }
    override fun deleteFolder(folder: String) { File(dir, folder).delete() } // only when empty
}

/** A network share. All the TVs that use it see the same recordings. */
class SharePlace(t: Smb.Target) : SmbPlace(t, RecordingPlace.FOLDER), RecordingPlace {
    override val fileMax: Long? = null
    private fun path(name: String) = folder + "\\" + name.replace('/', '\\')

    override fun freeBytes(): Long = doing { s, e -> makeFolder(s, e); s.shareInformation.callerFreeSpace }
    private fun showFolder(name: String) {
        val sub = name.substringBeforeLast('/', "")
        if (sub.isNotEmpty()) doing { s, e ->
            makeFolder(s, e)
            val p = path(sub)
            if (!s.folderExists(p)) try { s.mkdir(p) } catch (x: SMBApiException) { if (x.status != NtStatus.STATUS_OBJECT_NAME_COLLISION) throw x } // another TV just did
        }
    }
    /** The server makes the file only when there's none, so of two TVs that ask at once just one gets it. */
    override fun claim(name: String): Boolean {
        showFolder(name)
        return doing { s, e ->
            makeFolder(s, e)
            try { open(s, path(name), write = true, SMB2CreateDisposition.FILE_CREATE).close(); true }
            catch (x: SMBApiException) { if (x.status == NtStatus.STATUS_OBJECT_NAME_COLLISION) false else throw x }
        }
    }
    override fun create(name: String): DriveOut {
        showFolder(name)
        return super<SmbPlace>.create(name.replace('/', '\\'))
    }
    override fun open(name: String, at: Long): InputStream = super<SmbPlace>.open(name.replace('/', '\\')).also { if (at > 0) it.skip(at) }
    override fun files(folder: String): List<String> = doing(LOOK_MS) { s, _ ->
        val p = path(folder)
        if (!s.folderExists(p)) emptyList()
        else s.list(p).filter { it.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value == 0L }.map { it.fileName }
    }
    override fun delete(name: String) = doing(LOOK_MS) { s, _ -> val p = path(name); if (s.fileExists(p)) s.rm(p) }
    override fun deleteFolder(folder: String) { runCatching { doing(0) { s, _ -> s.rmdir(path(folder), false) } } } // refused unless empty
    override fun release() = super<SmbPlace>.release()
    // The shared folder isn't this TV's to empty.
    override fun cleanUp() {}
    override fun sweep() {}

    private companion object { const val LOOK_MS = 4_000L }
}

/** A folder picked on the TV's own folder screen, where the drive offers the app none. */
class TreePlace(private val context: Context, private val tree: Uri) : RecordingPlace {
    override val what = "the USB drive"
    override val fileMax: Long? = RecordingPlace.USB_FILE_MAX
    private val resolver get() = context.contentResolver
    private val root: Uri get() = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    private val folders = HashMap<String, Uri>()

    private fun children(of: Uri): List<Triple<String, Uri, Boolean>> {
        val id = DocumentsContract.Document.COLUMN_DOCUMENT_ID; val title = DocumentsContract.Document.COLUMN_DISPLAY_NAME; val type = DocumentsContract.Document.COLUMN_MIME_TYPE
        val out = ArrayList<Triple<String, Uri, Boolean>>()
        val c = resolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getDocumentId(of)), arrayOf(id, title, type), null, null, null) ?: throw IOException("ENOENT")
        c.use { while (it.moveToNext()) out += Triple(it.getString(1).orEmpty(), DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0)), it.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) }
        return out
    }
    private fun find(name: String): Uri? {
        val folder = folder(name.substringBeforeLast('/', ""), make = false) ?: return null
        return children(folder).firstOrNull { !it.third && it.first == name.substringAfterLast('/') }?.second
    }
    @Synchronized private fun folder(path: String, make: Boolean): Uri? {
        folders[path]?.let { return it }
        var at = root
        for (part in listOf(RecordingPlace.FOLDER) + path.split('/').filter { it.isNotEmpty() }) {
            at = children(at).firstOrNull { it.third && it.first == part }?.second
                ?: if (make) DocumentsContract.createDocument(resolver, at, DocumentsContract.Document.MIME_TYPE_DIR, part) ?: throw IOException("the folder can't be made") else return null
        }
        folders[path] = at
        return at
    }
    override fun freeBytes(): Long = runCatching {
        resolver.openFileDescriptor(folder("", make = true)!!, "r")!!.use { android.system.Os.fstatvfs(it.fileDescriptor).let { s -> s.f_bavail * s.f_frsize } }
    }.getOrDefault(-1L)
    override fun create(name: String): DriveOut {
        val uri = find(name) ?: DocumentsContract.createDocument(resolver, folder(name.substringBeforeLast('/', ""), make = true)!!, "application/octet-stream", name.substringAfterLast('/')) ?: throw IOException("a file can't be made")
        val pfd = resolver.openFileDescriptor(uri, "wt") ?: throw IOException("a file can't be opened")
        val out = FileOutputStream(pfd.fileDescriptor)
        return object : DriveOut {
            override fun write(b: ByteArray, n: Int) = out.write(b, 0, n)
            override fun sync() = out.fd.sync()
            override fun close() { try { out.close() } finally { pfd.close() } }
        }
    }
    override fun open(name: String, at: Long): InputStream {
        val i = resolver.openInputStream(find(name) ?: throw IOException("ENOENT")) ?: throw IOException("ENOENT")
        var left = at
        while (left > 0) { val k = i.skip(left); if (k <= 0) { i.close(); throw IOException("a file is too short") }; left -= k }
        return i
    }
    override fun files(folder: String): List<String> = folder(folder, make = false)?.let { f -> children(f).filter { !it.third }.map { it.first } } ?: emptyList()
    override fun delete(name: String) { find(name)?.let { DocumentsContract.deleteDocument(resolver, it) } }
    override fun deleteFolder(folder: String) {
        val f = folder(folder, make = false) ?: return
        if (children(f).isEmpty()) { runCatching { DocumentsContract.deleteDocument(resolver, f) }; synchronized(this) { folders.remove(folder) } }
    }
}
