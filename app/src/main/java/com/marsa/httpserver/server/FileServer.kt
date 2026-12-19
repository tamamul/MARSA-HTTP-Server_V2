package com.marsa.httpserver.server

import android.content.Context
import android.net.Uri
import android.text.Html
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.server.application.*
import io.ktor.server.cio.CIO
import io.ktor.server.engine.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

class FileServer(
    private val ctx: Context,
    private val store: SafStore,
    private val pin: String,
    private val ytKey: String
) {
    private class Fails { var count = 0; var lockUntil = 0L }

    private val ytCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val fails = ConcurrentHashMap<String, Fails>()
    private val sessions = ConcurrentHashMap<String, Long>()

    fun start(port: Int): ApplicationEngine = embeddedServer(
        CIO, port = port, host = "0.0.0.0",
        configure = { connectionIdleTimeoutSeconds = 120 }
    ) { module() }.apply { start(wait = false) }

    private fun newSid(): String = ByteArray(24)
        .also { SecureRandom().nextBytes(it) }
        .joinToString("") { "%02x".format(it) }

    private fun ytSearch(q: String): Pair<Int, String> {
        val key = q.lowercase()
        ytCache[key]?.takeIf { System.currentTimeMillis() - it.first < 600_000L }?.let { return 200 to it.second }

        val api = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video" +
            "&videoEmbeddable=true&maxResults=24&q=${URLEncoder.encode(q, "UTF-8")}" +
            "&key=${URLEncoder.encode(ytKey, "UTF-8")}"
        val c = (URL(api).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 10000
        }
        return try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code != 200) {
                val msg = runCatching { JSONObject(body).getJSONObject("error").getString("message") }
                    .getOrDefault("YouTube error $code")
                return code to msg
            }
            val arr = JSONArray()
            val items = JSONObject(body).optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val id = o.getJSONObject("id").optString("videoId").ifEmpty { continue }
                val sn = o.getJSONObject("snippet")
                val th = sn.getJSONObject("thumbnails")
                val thumb = (th.optJSONObject("medium") ?: th.optJSONObject("default"))?.optString("url").orEmpty()
                arr.put(
                    JSONObject()
                        .put("id", id)
                        .put("title", Html.fromHtml(sn.optString("title"), Html.FROM_HTML_MODE_LEGACY).toString())
                        .put("channel", sn.optString("channelTitle"))
                        .put("thumb", thumb)
                )
            }
            JSONObject().put("items", arr).toString().also { ytCache[key] = System.currentTimeMillis() to it }
                .let { 200 to it }
        } finally {
            c.disconnect()
        }
    }

    private fun Application.module() {
        routing {
            get("/") { call.asset("index.html", ContentType.Text.Html.withCharset(Charsets.UTF_8)) }
            get("/app.css") { call.asset("app.css", ContentType.Text.CSS.withCharset(Charsets.UTF_8)) }
            get("/app.js") { call.asset("app.js", ContentType.Application.JavaScript.withCharset(Charsets.UTF_8)) }

            post("/login") {
                val ip = call.request.local.remoteHost
                val now = System.currentTimeMillis()
                val f = fails.getOrPut(ip) { Fails() }
                if (now < f.lockUntil) {
                    return@post call.fail(HttpStatusCode.TooManyRequests, "Terlalu banyak percobaan. Coba lagi ${(f.lockUntil - now) / 1000 + 1} detik.")
                }
                if ((call.receiveParameters()["pin"].orEmpty()) == pin) {
                    f.count = 0
                    val sid = newSid()
                    sessions[sid] = now
                    call.response.cookies.append(
                        "msid", sid, path = "/", httpOnly = true, maxAge = 86400L,
                        extensions = mapOf("SameSite" to "Lax")
                    )
                    call.respondJson(JSONObject().put("ok", true))
                } else {
                    f.count++
                    if (f.count % 5 == 0) f.lockUntil = now + 60_000L * (f.count / 5)
                    call.fail(HttpStatusCode.Unauthorized, "PIN salah")
                }
            }

            route("/api") {
                intercept(ApplicationCallPipeline.Plugins) {
                    val sid = call.request.cookies["msid"]
                    val ok = sid != null && (sessions[sid]?.let { System.currentTimeMillis() - it < 86_400_000L } ?: false)
                    if (!ok) {
                        call.fail(HttpStatusCode.Unauthorized, "unauthorized")
                        finish()
                    }
                }

                get("/list") {
                    val path = call.qp("path")
                    val dir = io { store.resolve(path) }?.takeIf { it.isDir }
                        ?: return@get call.fail(HttpStatusCode.NotFound, "Folder tidak ditemukan")
                    val kids = io { store.children(dir) }
                    val base = store.normalize(path)
                    val arr = JSONArray().apply { kids.forEach { put(itemJson(it, join(base, it.name))) } }
                    call.respondJson(JSONObject().put("path", base).put("items", arr))
                }

                get("/search") {
                    val q = call.qp("q").trim()
                    if (q.isEmpty()) return@get call.respondJson(JSONObject().put("items", JSONArray()))
                    val res = io { store.search(q) }
                    val arr = JSONArray().apply { res.forEach { (p, e) -> put(itemJson(e, p)) } }
                    call.respondJson(JSONObject().put("items", arr))
                }

                get("/yt/search") {
                    if (ytKey.isBlank()) return@get call.fail(HttpStatusCode.BadGateway, "API key YouTube belum diisi di aplikasi")
                    val q = call.qp("q").trim()
                    if (q.isEmpty()) return@get call.respondJson(JSONObject().put("items", JSONArray()))
                    try {
                        val (code, body) = io { ytSearch(q) }
                        if (code == 200) call.respondText(body, ContentType.Application.Json)
                        else call.fail(HttpStatusCode.BadGateway, body)
                    } catch (_: Exception) {
                        call.fail(HttpStatusCode.BadGateway, "HP server tidak bisa menjangkau YouTube (cek internet)")
                    }
                }

                get("/file") { serveFile(call, call.qp("path"), call.qp("dl") == "1") }

                get("/thumb") {
                    val e = io { store.resolve(call.qp("path")) }?.takeIf { !it.isDir }
                        ?: return@get call.fail(HttpStatusCode.NotFound, "Tidak ada")
                    val mime = store.effectiveMime(e)
                    val video = mime.startsWith("video/")
                    if (!video && !mime.startsWith("image/")) return@get call.fail(HttpStatusCode.NotFound, "Bukan media")
                    val bytes = Thumbs.make(ctx, store.uri(e), video)
                        ?: return@get call.fail(HttpStatusCode.NotFound, "Thumbnail gagal")
                    call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }

                post("/upload") {
                    val dir = io { store.resolve(call.qp("path")) }?.takeIf { it.isDir }
                        ?: return@post call.fail(HttpStatusCode.NotFound, "Folder tujuan tidak ada")
                    var saved = 0
                    var failed = 0

                    call.receiveMultipart().forEachPart { part ->
                        try {
                            if (part is PartData.FileItem) {
                                val name = sanitize(part.originalFileName ?: "file")
                                val created = io {
                                    val unique = store.uniqueName(dir, name)
                                    store.createFile(dir, unique, guessMime(unique))
                                }
                                if (created == null) {
                                    failed++
                                } else {
                                    val ok = try {
                                        val ch = part.provider()
                                        val out = io { ctx.contentResolver.openOutputStream(store.uri(created), "w") }
                                            ?: throw IllegalStateException("Tidak bisa membuka file")
                                        out.use { output ->
                                            val buf = ByteArray(64 * 1024)
                                            while (true) {
                                                val read = ch.readAvailable(buf)
                                                if (read == -1) break
                                                if (read > 0) io { output.write(buf, 0, read) }
                                            }
                                            io { output.flush() }
                                        }
                                        true
                                    } catch (_: Exception) {
                                        io { store.delete(created) }
                                        false
                                    }
                                    if (ok) saved++ else failed++
                                }
                            }
                        } finally {
                            part.dispose()
                        }
                    }

                    if (saved == 0) call.fail(HttpStatusCode.InternalServerError, "Upload gagal disimpan")
                    else call.respondJson(JSONObject().put("ok", true).put("saved", saved).put("failed", failed))
                }

                post("/mkdir") {
                    val dir = io { store.resolve(call.qp("path")) }?.takeIf { it.isDir }
                        ?: return@post call.fail(HttpStatusCode.NotFound, "Folder tidak ada")
                    val name = call.qp("name").trim()
                    if (!validName(name)) return@post call.fail(HttpStatusCode.BadRequest, "Nama tidak valid")
                    val ok = io { if (store.children(dir).any { it.name == name }) null else store.mkdir(dir, name) }
                    if (ok == null) call.fail(HttpStatusCode.Conflict, "Nama sudah dipakai atau gagal dibuat")
                    else call.respondJson(JSONObject().put("ok", true))
                }

                post("/rename") {
                    val path = call.qp("path")
                    val name = call.qp("name").trim()
                    val segs = store.segments(path)?.takeIf { it.isNotEmpty() }
                    if (segs == null || !validName(name)) return@post call.fail(HttpStatusCode.BadRequest, "Permintaan tidak valid")
                    when (io {
                        val e = store.resolve(path)
                        val parent = store.resolve(segs.dropLast(1).joinToString("/"))
                        when {
                            e == null || parent == null -> 404
                            store.children(parent).any { it.name == name } -> 409
                            store.rename(e, name) -> 200
                            else -> 500
                        }
                    }) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
                        404 -> call.fail(HttpStatusCode.NotFound, "Item tidak ditemukan")
                        409 -> call.fail(HttpStatusCode.Conflict, "Nama sudah dipakai")
                        else -> call.fail(HttpStatusCode.InternalServerError, "Gagal ganti nama")
                    }
                }

                post("/delete") {
                    val path = call.qp("path")
                    val segs = store.segments(path)?.takeIf { it.isNotEmpty() }
                        ?: return@post call.fail(HttpStatusCode.BadRequest, "Tidak boleh menghapus folder utama")
                    when (io {
                        val e = store.resolve(path)
                        when {
                            e == null -> 404
                            store.delete(e) -> 200
                            else -> 500
                        }
                    }) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
                        404 -> call.fail(HttpStatusCode.NotFound, "Item tidak ditemukan")
                        else -> call.fail(HttpStatusCode.InternalServerError, "Gagal menghapus")
                    }
                }
            }
        }
    }

    private suspend fun serveFile(call: ApplicationCall, path: String, download: Boolean) {
        val e = io { store.resolve(path) }?.takeIf { !it.isDir }
            ?: return call.fail(HttpStatusCode.NotFound, "File tidak ditemukan")
        val uri = store.uri(e)
        val total = if (e.size >= 0) e.size else io {
            runCatching { ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L }.getOrDefault(-1L)
        }
        if (total < 0) return call.fail(HttpStatusCode.InternalServerError, "Ukuran file tidak diketahui")

        var start = 0L
        var end = total - 1
        var partial = false
        val rh = call.request.headers[HttpHeaders.Range]
        if (rh != null && rh.startsWith("bytes=") && total > 0) {
            val spec = rh.removePrefix("bytes=").substringBefore(',').trim()
            val a = spec.substringBefore('-')
            val b = spec.substringAfter('-', "")
            try {
                if (a.isEmpty()) {
                    start = maxOf(0L, total - b.toLong())
                } else {
                    start = a.toLong()
                    if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1)
                }
                if (start > end || start >= total) {
                    call.response.header(HttpHeaders.ContentRange, "bytes */$total")
                    return call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
                }
                partial = true
            } catch (_: NumberFormatException) {
                start = 0L
                end = total - 1
                partial = false
            }
        }

        val ct = runCatching { ContentType.parse(store.effectiveMime(e)) }.getOrDefault(ContentType.Application.OctetStream)
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        if (download) {
            val ascii = e.name.map { if (it.code in 32..126 && it != '"' && it != '\') it else '_' }.joinToString("")
            val enc = URLEncoder.encode(e.name, "UTF-8").replace("+", "%20")
            call.response.header(HttpHeaders.ContentDisposition, "attachment; filename="$ascii"; filename*=UTF-8''$enc")
        }

        val length = if (total == 0L) 0L else end - start + 1
        val rangeStart = start
        val isPartial = partial
        val rangeEnd = end
        call.respond(object : OutgoingContent.WriteChannelContent() {
            override val contentType = ct
            override val contentLength = length
            override val status = if (isPartial) HttpStatusCode.PartialContent else HttpStatusCode.OK
            override val headers = if (isPartial) headersOf(HttpHeaders.ContentRange, "bytes $rangeStart-$rangeEnd/$total") else Headers.Empty
            override suspend fun writeTo(channel: ByteWriteChannel) = copyRange(uri, rangeStart, length, channel)
        })
    }

    private suspend fun copyRange(uri: Uri, start: Long, length: Long, ch: ByteWriteChannel) {
        if (length <= 0L) return
        val ins = io { ctx.contentResolver.openInputStream(uri) } ?: return
        ins.use { s ->
            io { skipFully(s, start) }
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0) {
                val n = io { s.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) }
                if (n < 0) break
                ch.writeFully(buf, 0, n)
                left -= n
            }
        }
    }

    private fun skipFully(s: InputStream, count: Long) {
        var rem = count
        while (rem > 0) {
            val k = s.skip(rem)
            if (k > 0) rem -= k else if (s.read() == -1) break else rem--
        }
    }

    private suspend fun <T> io(block: suspend () -> T): T = withContext(Dispatchers.IO) { block() }
    private fun ApplicationCall.qp(name: String): String = request.queryParameters[name].orEmpty()

    private suspend fun ApplicationCall.asset(name: String, type: ContentType) {
        val bytes = io { ctx.assets.open("web/$name").use { it.readBytes() } }
        response.header(HttpHeaders.CacheControl, "no-cache")
        respondBytes(bytes, type)
    }

    private suspend fun ApplicationCall.respondJson(o: Any) =
        respondText(o.toString(), ContentType.Application.Json, HttpStatusCode.OK)

    private suspend fun ApplicationCall.fail(status: HttpStatusCode, msg: String) =
        respondText(msg, ContentType.Text.Plain, status)

    private fun itemJson(e: SafStore.Entry, path: String): JSONObject = JSONObject()
        .put("name", e.name)
        .put("path", path)
        .put("dir", e.isDir)
        .put("size", e.size)
        .put("mod", e.modified)
        .put("mime", if (e.isDir) "" else store.effectiveMime(e))

    private fun join(base: String, name: String) = if (base.isEmpty()) name else "$base/$name"
    private fun validName(n: String) = n.isNotBlank() && n.length <= 200 && '/' !in n && '\' !in n && n != "." && n != ".."
    private fun sanitize(raw: String) = raw.substringAfterLast('\').substringAfterLast('/').replace(' ', '_').trim().let { if (validName(it)) it else "file" }
}
