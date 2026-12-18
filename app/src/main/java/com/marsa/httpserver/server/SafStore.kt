package com.marsa.httpserver.server

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap

fun guessMime(name: String): String {
    val ext = name.substringAfterLast('.', "").lowercase()
    if (ext.isEmpty()) return "application/octet-stream"
    return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
}

/** Akses folder hasil Storage Access Framework. Semua path relatif terhadap folder yang dipilih. */
class SafStore(ctx: Context, private val treeUri: Uri) {

    private val cr = ctx.contentResolver

    class Entry(val id: String, val name: String, val mime: String, val size: Long, val modified: Long) {
        val isDir: Boolean get() = mime == Document.MIME_TYPE_DIR
    }

    val root = Entry(DocumentsContract.getTreeDocumentId(treeUri), "", Document.MIME_TYPE_DIR, -1, 0)

    fun uri(e: Entry): Uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, e.id)

    fun effectiveMime(e: Entry): String =
        if (e.mime.isBlank() || e.mime == "application/octet-stream") guessMime(e.name) else e.mime

    fun children(parent: Entry): List<Entry> {
        val out = ArrayList<Entry>()
        val u = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parent.id)
        val cols = arrayOf(
            Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED
        )
        try {
            cr.query(u, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    out.add(
                        Entry(
                            c.getString(0),
                            c.getString(1) ?: "",
                            c.getString(2) ?: "",
                            if (c.isNull(3)) -1L else c.getLong(3),
                            if (c.isNull(4)) 0L else c.getLong(4)
                        )
                    )
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    /** Pecah path jadi segmen aman. Null jika ada ".." atau karakter terlarang (validasi akses folder). */
    fun segments(path: String): List<String>? {
        val segs = path.split('/').filter { it.isNotEmpty() }
        for (s in segs) {
            if (s == "." || s == ".." || s.contains('\\') || s.contains('\u0000')) return null
        }
        return segs
    }

    fun normalize(path: String): String = segments(path)?.joinToString("/") ?: ""

    fun resolve(path: String): Entry? {
        val segs = segments(path) ?: return null
        var cur = root
        for (s in segs) {
            if (!cur.isDir) return null
            cur = children(cur).firstOrNull { it.name == s } ?: return null
        }
        return cur
    }

    private fun create(parent: Entry, name: String, mime: String): Entry? {
        return try {
            val u = DocumentsContract.createDocument(cr, uri(parent), mime, name) ?: return null
            Entry(DocumentsContract.getDocumentId(u), name, mime, 0L, 0L)
        } catch (e: Exception) {
            null
        }
    }

    fun createFile(parent: Entry, name: String, mime: String): Entry? = create(parent, name, mime)

    fun mkdir(parent: Entry, name: String): Entry? = create(parent, name, Document.MIME_TYPE_DIR)

    fun rename(e: Entry, newName: String): Boolean = try {
        DocumentsContract.renameDocument(cr, uri(e), newName) != null
    } catch (ex: Exception) {
        false
    }

    fun delete(e: Entry): Boolean = try {
        DocumentsContract.deleteDocument(cr, uri(e))
    } catch (ex: Exception) {
        false
    }

    fun uniqueName(parent: Entry, name: String): String {
        val names = children(parent).map { it.name.lowercase() }.toHashSet()
        if (name.lowercase() !in names) return name
        val dot = name.lastIndexOf('.')
        val base = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        var i = 1
        while (true) {
            val n = "$base ($i)$ext"
            if (n.lowercase() !in names) return n
            i++
        }
    }

    /** Jumlah (file, folder) secara rekursif. */
    fun count(limit: Int = 200_000): Pair<Int, Int> {
        var files = 0
        var dirs = 0
        val stack = ArrayDeque<Entry>()
        stack.add(root)
        while (stack.isNotEmpty() && files + dirs < limit) {
            for (e in children(stack.removeLast())) {
                if (e.isDir) {
                    dirs++
                    stack.add(e)
                } else files++
            }
        }
        return files to dirs
    }

    /** Cari nama file/folder secara rekursif. Hasil berupa (path relatif, entry). */
    fun search(q: String, limit: Int = 300): List<Pair<String, Entry>> {
        val needle = q.lowercase()
        val res = ArrayList<Pair<String, Entry>>()
        val queue = ArrayDeque<Pair<String, Entry>>()
        queue.add("" to root)
        var visited = 0
        while (queue.isNotEmpty() && res.size < limit && visited < 20_000) {
            val (p, d) = queue.removeFirst()
            for (e in children(d)) {
                visited++
                val ep = if (p.isEmpty()) e.name else p + "/" + e.name
                if (e.name.lowercase().contains(needle)) {
                    res.add(ep to e)
                    if (res.size >= limit) break
                }
                if (e.isDir) queue.add(ep to e)
            }
        }
        return res
    }
}
