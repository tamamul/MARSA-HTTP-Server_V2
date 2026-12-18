
package com.marsa.httpserver.server

import android.content.Context
import android.net.Uri
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.headersOf
import io.ktor.http.withCharset
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveMultipart
import io.ktor.server.request.receiveParameters
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.route
import io.ktor.server.routing.routing
import io.ktor.utils.io.ByteWriteChannel
import io.ktor.utils.io.writeFully
import io.ktor.utils.io.core.copyTo
import io.ktor.utils.io.streams.asOutput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * HTTP Server:
 * - File manager API
 * - Web interface dari assets/web
 * - Login PIN dan session
 * - Upload, download, CRUD file
 * - HTTP Range untuk streaming
 */
class FileServer(
    private val ctx: Context,
    private val store: SafStore,
    private val pin: String
) {

    // --------------------------------------------------
    // SERVER
    // --------------------------------------------------

    fun start(port: Int): ApplicationEngine {
        val engine = embeddedServer(
            CIO,
            port = port,
            host = "0.0.0.0",
            configure = {
                connectionIdleTimeoutSeconds = 120
            }
        ) {
            module()
        }

        engine.start(wait = false)
        return engine
    }

    // --------------------------------------------------
    // LOGIN DAN SESSION
    // --------------------------------------------------

    private class Fails {
        var count = 0
        var lockUntil = 0L
    }

    private val fails = ConcurrentHashMap<String, Fails>()
    private val sessions = ConcurrentHashMap<String, Long>()

    private fun newSid(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    // --------------------------------------------------
    // ROUTING
    // --------------------------------------------------

    private fun Application.module() {
        routing {

            // Halaman web
            get("/") {
                call.asset(
                    "index.html",
                    ContentType.Text.Html.withCharset(Charsets.UTF_8)
                )
            }

            get("/app.css") {
                call.asset(
                    "app.css",
                    ContentType.Text.CSS.withCharset(Charsets.UTF_8)
                )
            }

            get("/app.js") {
                call.asset(
                    "app.js",
                    ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)
                )
            }

            // Login
            post("/login") {
                val ip = call.request.local.remoteHost
                val now = System.currentTimeMillis()
                val fail = fails.getOrPut(ip) { Fails() }

                if (now < fail.lockUntil) {
                    val remaining = (fail.lockUntil - now) / 1000 + 1

                    call.fail(
                        HttpStatusCode.TooManyRequests,
                        "Terlalu banyak percobaan. Coba lagi $remaining detik."
                    )
                    return@post
                }

                val enteredPin = call.receiveParameters()["pin"] ?: ""

                if (enteredPin == pin) {
                    fail.count = 0

                    val sid = newSid()
                    sessions[sid] = now

                    call.response.cookies.append(
                        "msid",
                        sid,
                        path = "/",
                        httpOnly = true,
                        maxAge = 86400L,
                        extensions = mapOf("SameSite" to "Lax")
                    )

                    call.respondJson(
                        JSONObject().put("ok", true)
                    )
                } else {
                    fail.count++

                    if (fail.count % 5 == 0) {
                        fail.lockUntil = now + 60_000L * (fail.count / 5)
                    }

                    call.fail(
                        HttpStatusCode.Unauthorized,
                        "PIN salah"
                    )
                }
            }

            // Semua endpoint API wajib login
            route("/api") {

                intercept(ApplicationCallPipeline.Plugins) {
                    val sid = call.request.cookies["msid"]

                    val authenticated = sid != null &&
                        (
                            sessions[sid]?.let {
                                System.currentTimeMillis() - it < 86_400_000L
                            } ?: false
                        )

                    if (!authenticated) {
                        call.fail(
                            HttpStatusCode.Unauthorized,
                            "unauthorized"
                        )
                        finish()
                    }
                }

                // --------------------------------------
                // LIST FILE
                // --------------------------------------

                get("/list") {
                    val path = call.request.queryParameters["path"] ?: ""

                    val dir = withContext(Dispatchers.IO) {
                        store.resolve(path)
                    }

                    if (dir == null || !dir.isDir) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Folder tidak ditemukan"
                        )
                        return@get
                    }

                    val children = withContext(Dispatchers.IO) {
                        store.children(dir)
                    }

                    val base = store.normalize(path)
                    val array = JSONArray()

                    for (entry in children) {
                        array.put(
                            itemJson(
                                entry,
                                join(base, entry.name)
                            )
                        )
                    }

                    call.respondJson(
                        JSONObject()
                            .put("path", base)
                            .put("items", array)
                    )
                }

                // --------------------------------------
                // SEARCH
                // --------------------------------------

                get("/search") {
                    val query = (
                        call.request.queryParameters["q"] ?: ""
                    ).trim()

                    if (query.isEmpty()) {
                        call.respondJson(
                            JSONObject().put("items", JSONArray())
                        )
                        return@get
                    }

                    val results = withContext(Dispatchers.IO) {
                        store.search(query)
                    }

                    val array = JSONArray()

                    for ((path, entry) in results) {
                        array.put(itemJson(entry, path))
                    }

                    call.respondJson(
                        JSONObject().put("items", array)
                    )
                }

                // --------------------------------------
                // DOWNLOAD / STREAM FILE
                // --------------------------------------

                get("/file") {
                    val download =
                        call.request.queryParameters["dl"] == "1"

                    serveFile(
                        call,
                        call.request.queryParameters["path"] ?: "",
                        download
                    )
                }

                // --------------------------------------
                // THUMBNAIL
                // --------------------------------------

                get("/thumb") {
                    val entry = withContext(Dispatchers.IO) {
                        store.resolve(
                            call.request.queryParameters["path"] ?: ""
                        )
                    }

                    if (entry == null || entry.isDir) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Tidak ada"
                        )
                        return@get
                    }

                    val mime = store.effectiveMime(entry)
                    val isVideo = mime.startsWith("video/")

                    if (!isVideo && !mime.startsWith("image/")) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Bukan media"
                        )
                        return@get
                    }

                    val bytes = Thumbs.make(
                        ctx,
                        store.uri(entry),
                        isVideo
                    )

                    if (bytes == null) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Thumbnail gagal"
                        )
                        return@get
                    }

                    call.response.header(
                        HttpHeaders.CacheControl,
                        "private, max-age=3600"
                    )

                    call.respondBytes(
                        bytes,
                        ContentType.Image.JPEG
                    )
                }

                // --------------------------------------
                // UPLOAD
                // --------------------------------------

                post("/upload") {
                    val path = call.request.queryParameters["path"] ?: ""

                    val dir = withContext(Dispatchers.IO) {
                        store.resolve(path)
                    }

                    if (dir == null || !dir.isDir) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Folder tujuan tidak ada"
                        )
                        return@post
                    }

                    var saved = 0
                    var failed = 0

                    val multipart = call.receiveMultipart()

                    multipart.forEachPart { part ->
                        try {
                            if (part is PartData.FileItem) {
                                val name = sanitize(
                                    part.originalFileName ?: "file"
                                )

                                val success = withContext(Dispatchers.IO) {
                                    val uniqueName = store.uniqueName(
                                        dir,
                                        name
                                    )

                                    val created = store.createFile(
                                        dir,
                                        uniqueName,
                                        guessMime(uniqueName)
                                    )

                                    if (created == null) {
                                        false
                                    } else {
                                        try {
                                            val output =
                                                ctx.contentResolver.openOutputStream(
                                                    store.uri(created),
                                                    "wt"
                                                ) ?: throw IllegalStateException(
                                                    "Tidak bisa membuka file"
                                                )

                                            output.use { stream ->
                                                part.provider().use { input ->
                                                    input.copyTo(
                                                        stream.asOutput()
                                                    )
                                                }
                                            }

                                            true
                                        } catch (e: Exception) {
                                            store.delete(created)
                                            false
                                        }
                                    }
                                }

                                if (success) {
                                    saved++
                                } else {
                                    failed++
                                }
                            }
                        } finally {
                            part.dispose()
                        }
                    }

                    if (saved == 0) {
                        call.fail(
                            HttpStatusCode.InternalServerError,
                            "Upload gagal disimpan"
                        )
                    } else {
                        call.respondJson(
                            JSONObject()
                                .put("ok", true)
                                .put("saved", saved)
                                .put("failed", failed)
                        )
                    }
                }

                // --------------------------------------
                // CREATE FOLDER
                // --------------------------------------

                post("/mkdir") {
                    val path = call.request.queryParameters["path"] ?: ""
                    val name = (
                        call.request.queryParameters["name"] ?: ""
                    ).trim()

                    val dir = withContext(Dispatchers.IO) {
                        store.resolve(path)
                    }

                    if (dir == null || !dir.isDir) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Folder tidak ada"
                        )
                        return@post
                    }

                    if (!validName(name)) {
                        call.fail(
                            HttpStatusCode.BadRequest,
                            "Nama tidak valid"
                        )
                        return@post
                    }

                    val created = withContext(Dispatchers.IO) {
                        if (store.children(dir).any { it.name == name }) {
                            null
                        } else {
                            store.mkdir(dir, name)
                        }
                    }

                    if (created == null) {
                        call.fail(
                            HttpStatusCode.Conflict,
                            "Nama sudah dipakai atau gagal dibuat"
                        )
                    } else {
                        call.respondJson(
                            JSONObject().put("ok", true)
                        )
                    }
                }

                // --------------------------------------
                // RENAME
                // --------------------------------------

                post("/rename") {
                    val path = call.request.queryParameters["path"] ?: ""
                    val name = (
                        call.request.queryParameters["name"] ?: ""
                    ).trim()

                    val segments = store.segments(path)

                    if (
                        segments == null ||
                        segments.isEmpty() ||
                        !validName(name)
                    ) {
                        call.fail(
                            HttpStatusCode.BadRequest,
                            "Permintaan tidak valid"
                        )
                        return@post
                    }

                    val result = withContext(Dispatchers.IO) {
                        val entry = store.resolve(path)
                        val parent = store.resolve(
                            segments.dropLast(1).joinToString("/")
                        )

                        when {
                            entry == null || parent == null -> 404

                            store.children(parent).any {
                                it.name == name
                            } -> 409

                            store.rename(entry, name) -> 200

                            else -> 500
                        }
                    }

                    when (result) {
                        200 -> call.respondJson(
                            JSONObject().put("ok", true)
                        )

                        404 -> call.fail(
                            HttpStatusCode.NotFound,
                            "Item tidak ditemukan"
                        )

                        409 -> call.fail(
                            HttpStatusCode.Conflict,
                            "Nama sudah dipakai"
                        )

                        else -> call.fail(
                            HttpStatusCode.InternalServerError,
                            "Gagal ganti nama"
                        )
                    }
                }

                // --------------------------------------
                // DELETE
                // --------------------------------------

                post("/delete") {
                    val path = call.request.queryParameters["path"] ?: ""
                    val segments = store.segments(path)

                    if (segments == null || segments.isEmpty()) {
                        call.fail(
                            HttpStatusCode.BadRequest,
                            "Tidak boleh menghapus folder utama"
                        )
                        return@post
                    }

                    val result = withContext(Dispatchers.IO) {
                        val entry = store.resolve(path)

                        when {
                            entry == null -> 404
                            store.delete(entry) -> 200
                            else -> 500
                        }
                    }

                    when (result) {
                        200 -> call.respondJson(
                            JSONObject().put("ok", true)
                        )

                        404 -> call.fail(
                            HttpStatusCode.NotFound,
                            "Item tidak ditemukan"
                        )

                        else -> call.fail(
                            HttpStatusCode.InternalServerError,
                            "Gagal menghapus"
                        )
                    }
                }
            }
        }
    }

    // --------------------------------------------------
    // FILE STREAMING + HTTP RANGE
    // --------------------------------------------------

    private suspend fun serveFile(
        call: ApplicationCall,
        path: String,
        download: Boolean
    ) {
        val entry = withContext(Dispatchers.IO) {
            store.resolve(path)
        }

        if (entry == null || entry.isDir) {
            call.fail(
                HttpStatusCode.NotFound,
                "File tidak ditemukan"
            )
            return
        }

        val uri = store.uri(entry)
        var total = entry.size

        if (total < 0) {
            total = withContext(Dispatchers.IO) {
                try {
                    ctx.contentResolver
                        .openFileDescriptor(uri, "r")
                        ?.use { it.statSize } ?: -1L
                } catch (e: Exception) {
                    -1L
                }
            }
        }

        if (total < 0) {
            call.fail(
                HttpStatusCode.InternalServerError,
                "Ukuran file tidak diketahui"
            )
            return
        }

        var start = 0L
        var end = total - 1
        var partial = false

        val rangeHeader = call.request.headers[HttpHeaders.Range]

        if (rangeHeader != null && rangeHeader.startsWith("bytes=") && total > 0) {
            val spec = rangeHeader
                .removePrefix("bytes=")
                .substringBefore(',')
                .trim()

            val first = spec.substringBefore('-')
            val last = spec.substringAfter('-', "")

            try {
                if (first.isEmpty()) {
                    start = maxOf(0L, total - last.toLong())
                } else {
                    start = first.toLong()

                    if (last.isNotEmpty()) {
                        end = minOf(last.toLong(), total - 1)
                    }
                }

                if (start > end || start >= total) {
                    call.response.header(
                        HttpHeaders.ContentRange,
                        "bytes */$total"
                    )

                    call.respond(
                        HttpStatusCode.RequestedRangeNotSatisfiable
                    )
                    return
                }

                partial = true
            } catch (e: NumberFormatException) {
                start = 0L
                end = total - 1
                partial = false
            }
        }

        val mime = store.effectiveMime(entry)

        val contentType = try {
            ContentType.parse(mime)
        } catch (e: Exception) {
            ContentType.Application.OctetStream
        }

        call.response.header(
            HttpHeaders.AcceptRanges,
            "bytes"
        )

        if (download) {
            val asciiName = entry.name.map {
                if (
                    it.code in 32..126 &&
                    it != '"' &&
                    it != '\\'
                ) {
                    it
                } else {
                    '_'
                }
            }.joinToString("")

            val encodedName = URLEncoder
                .encode(entry.name, "UTF-8")
                .replace("+", "%20")

            call.response.header(
                HttpHeaders.ContentDisposition,
                "attachment; filename=\"$asciiName\"; filename*=UTF-8''$encodedName"
            )
        }

        val length = if (total == 0L) {
            0L
        } else {
            end - start + 1
        }

        val rangeStart = start
        val rangeEnd = end
        val isPartial = partial

        call.respond(
            object : OutgoingContent.WriteChannelContent() {

                override val contentType: ContentType? = contentType
                override val contentLength: Long? = length

                override val status: HttpStatusCode? =
                    if (isPartial) {
                        HttpStatusCode.PartialContent
                    } else {
                        HttpStatusCode.OK
                    }

                override val headers: Headers =
                    if (isPartial) {
                        headersOf(
                            HttpHeaders.ContentRange,
                            "bytes $rangeStart-$rangeEnd/$total"
                        )
                    } else {
                        Headers.Empty
                    }

                override suspend fun writeTo(channel: ByteWriteChannel) {
                    copyRange(
                        uri,
                        rangeStart,
                        length,
                        channel
                    )
                }
            }
        )
    }

    private suspend fun copyRange(
        uri: Uri,
        start: Long,
        length: Long,
        channel: ByteWriteChannel
    ) {
        if (length <= 0L) return

        val input = ctx.contentResolver.openInputStream(uri) ?: return

        input.use { stream ->
            withContext(Dispatchers.IO) {
                skipFully(stream, start)
            }

            val buffer = ByteArray(64 * 1024)
            var remaining = length

            while (remaining > 0) {
                val count = withContext(Dispatchers.IO) {
                    stream.read(
                        buffer,
                        0,
                        minOf(buffer.size.toLong(), remaining).toInt()
                    )
                }

                if (count < 0) break

                channel.writeFully(
                    buffer,
                    0,
                    count
                )

                remaining -= count
            }
        }
    }

    private fun skipFully(
        stream: InputStream,
        count: Long
    ) {
        var remaining = count

        while (remaining > 0) {
            val skipped = stream.skip(remaining)

            if (skipped > 0) {
                remaining -= skipped
            } else {
                if (stream.read() == -1) break
                remaining--
            }
        }
    }

    // --------------------------------------------------
    // HELPERS
    // --------------------------------------------------

    private suspend fun ApplicationCall.asset(
        name: String,
        type: ContentType
    ) {
        val bytes = withContext(Dispatchers.IO) {
            ctx.assets.open("web/$name").use {
                it.readBytes()
            }
        }

        response.header(
            HttpHeaders.CacheControl,
            "no-cache"
        )

        respondBytes(bytes, type)
    }

    private suspend fun ApplicationCall.respondJson(
        value: Any
    ) {
        respondText(
            value.toString(),
            ContentType.Application.Json,
            HttpStatusCode.OK
        )
    }

    private suspend fun ApplicationCall.fail(
        status: HttpStatusCode,
        message: String
    ) {
        respondText(
            message,
            ContentType.Text.Plain,
            status
        )
    }

    private fun itemJson(
        entry: SafStore.Entry,
        path: String
    ): JSONObject {
        return JSONObject()
            .put("name", entry.name)
            .put("path", path)
            .put("dir", entry.isDir)
            .put("size", entry.size)
            .put("mod", entry.modified)
            .put(
                "mime",
                if (entry.isDir) "" else store.effectiveMime(entry)
            )
    }

    private fun join(
        base: String,
        name: String
    ): String {
        return if (base.isEmpty()) {
            name
        } else {
            "$base/$name"
        }
    }

    private fun validName(name: String): Boolean {
        return name.isNotBlank() &&
            name.length <= 200 &&
            !name.contains('/') &&
            !name.contains('\\') &&
            name != "." &&
            name != ".."
    }

    private fun sanitize(raw: String): String {
        val name = raw
            .substringAfterLast('\\')
            .substringAfterLast('/')
            .replace('\u0000', '_')
            .trim()

        return if (validName(name)) {
            name
        } else {
            "file"
        }
    }
}
