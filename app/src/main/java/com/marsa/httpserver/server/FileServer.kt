package com.marsa.httpserver.server

import android.content.Context
import android.net.Uri
import android.text.Html
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.content.PartData
import io.ktor.http.content.forEachPart
import io.ktor.http.content.streamProvider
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

/** Server HTTP: login PIN, API file manager, YouTube search, dan halaman web dari assets/web. */
class FileServer(
    private val ctx: Context,
    private val store: SafStore,
    private val pin: String,
    private val ytKey: String
) {
    private class Fails {
        var count = 0
        var lockUntil = 0L
    }

    private val fails = ConcurrentHashMap<String, Fails>()
    private val sessions = ConcurrentHashMap<String, Long>()
    private val ytCache = ConcurrentHashMap<String, Pair<Long, String>>()

    fun start(port: Int): ApplicationEngine {
        val engine = embeddedServer(
            CIO,
            port = port,
            host = "0.0.0.0",
            configure = { connectionIdleTimeoutSeconds = 120 }
        ) { module() }
        engine.start(wait = false)
        return engine
    }

    // ---------- routing ----------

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
                    val sisa = (f.lockUntil - now) / 1000 + 1
                    call.fail(HttpStatusCode.TooManyRequests, "Terlalu banyak percobaan. Coba lagi $sisa detik.")
                    return@post
                }
                val entered = call.receiveParameters()["pin"].orEmpty()
                if (entered == pin) {
                    f.count = 0
                    f.lockUntil = 0L
                    sessions.entries.removeIf { now - it.value > 86_400_000L }
                    val sid = newSid()
                    sessions[sid] = now
                    call.response.cookies.append(
                        "msid", sid,
                        path = "/", httpOnly = true, maxAge = 86400L,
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
                    val valid = sid != null &&
                        (sessions[sid]?.let { System.currentTimeMillis() - it < 86_400_000L } ?: false)
                    if (!valid) {
                        call.fail(HttpStatusCode.Unauthorized, "unauthorized")
                        finish()
                    }
                }

                get("/list") {
                    val path = call.qp("path")
                    val dir = onIo { store.resolve(path) }
                    if (dir == null || !dir.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Folder tidak ditemukan")
                        return@get
                    }
                    val kids = onIo { store.children(dir) }
                    val base = store.normalize(path)
                    val arr = JSONArray()
                    for (e in kids) arr.put(itemJson(e, join(base, e.name)))
                    call.respondJson(JSONObject().put("path", base).put("items", arr))
                }

                get("/search") {
                    val q = call.qp("q").trim()
                    if (q.isEmpty()) {
                        call.respondJson(JSONObject().put("items", JSONArray()))
                        return@get
                    }
                    val res = onIo { store.search(q) }
                    val arr = JSONArray()
                    for ((p, e) in res) arr.put(itemJson(e, p))
                    call.respondJson(JSONObject().put("items", arr))
                }

                get("/yt/search") {
                    if (ytKey.isBlank()) {
                        call.fail(HttpStatusCode.BadGateway, "API key YouTube belum diisi di aplikasi")
                        return@get
                    }
                    val q = call.qp("q").trim()
                    if (q.isEmpty()) {
                        call.respondJson(JSONObject().put("items", JSONArray()))
                        return@get
                    }
                    try {
                        val (code, body) = onIo { ytSearch(q) }
                        if (code == 200) call.respondText(body, ContentType.Application.Json)
                        else call.fail(HttpStatusCode.BadGateway, body)
                    } catch (e: Exception) {
                        call.fail(HttpStatusCode.BadGateway, "HP server tidak bisa menjangkau YouTube (cek internet)")
                    }
                }

                get("/file") {
                    serveFile(call, call.qp("path"), call.qp("dl") == "1")
                }

                get("/thumb") {
                    val e = onIo { store.resolve(call.qp("path")) }
                    if (e == null || e.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Tidak ada")
                        return@get
                    }
                    val mime = store.effectiveMime(e)
                    val video = mime.startsWith("video/")
                    if (!video && !mime.startsWith("image/")) {
                        call.fail(HttpStatusCode.NotFound, "Bukan media")
                        return@get
                    }
                    val bytes = Thumbs.make(ctx, store.uri(e), video)
                    if (bytes == null) {
                        call.fail(HttpStatusCode.NotFound, "Thumbnail gagal")
                        return@get
                    }
                    call.response.header(HttpHeaders.CacheControl, "private, max-age=3600")
                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }

                post("/upload") {
                    val dir = onIo { store.resolve(call.qp("path")) }
                    if (dir == null || !dir.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Folder tujuan tidak ada")
                        return@post
                    }
                    var saved = 0
                    var failed = 0
                    call.receiveMultipart().forEachPart { part ->
                        try {
                            if (part is PartData.FileItem) {
                                val name = sanitize(part.originalFileName ?: "file")
                                val ok = onIo { saveUpload(dir, name, part) }
                                if (ok) saved++ else failed++
                            }
                        } finally {
                            part.dispose()
                        }
                    }
                    if (saved == 0) {
                        call.fail(HttpStatusCode.InternalServerError, "Upload gagal disimpan")
                    } else {
                        call.respondJson(JSONObject().put("ok", true).put("saved", saved).put("failed", failed))
                    }
                }

                post("/mkdir") {
                    val dir = onIo { store.resolve(call.qp("path")) }
                    val name = call.qp("name").trim()
                    if (dir == null || !dir.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Folder tidak ada")
                        return@post
                    }
                    if (!validName(name)) {
                        call.fail(HttpStatusCode.BadRequest, "Nama tidak valid")
                        return@post
                    }
                    val created = onIo {
                        if (store.children(dir).any { it.name == name }) null else store.mkdir(dir, name)
                    }
                    if (created == null) call.fail(HttpStatusCode.Conflict, "Nama sudah dipakai atau gagal dibuat")
                    else call.respondJson(JSONObject().put("ok", true))
                }

                post("/rename") {
                    val path = call.qp("path")
                    val name = call.qp("name").trim()
                    val segs = store.segments(path)
                    if (segs == null || segs.isEmpty() || !validName(name)) {
                        call.fail(HttpStatusCode.BadRequest, "Permintaan tidak valid")
                        return@post
                    }
                    val result = onIo {
                        val e = store.resolve(path)
                        val parent = store.resolve(segs.dropLast(1).joinToString("/"))
                        when {
                            e == null || parent == null -> 404
                            store.children(parent).any { it.name == name } -> 409
                            store.rename(e, name) -> 200
                            else -> 500
                        }
                    }
                    when (result) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
                        404 -> call.fail(HttpStatusCode.NotFound, "Item tidak ditemukan")
                        409 -> call.fail(HttpStatusCode.Conflict, "Nama sudah dipakai")
                        else -> call.fail(HttpStatusCode.InternalServerError, "Gagal ganti nama")
                    }
                }

                post("/delete") {
                    val path = call.qp("path")
                    val segs = store.segments(path)
                    if (segs == null || segs.isEmpty()) {
                        call.fail(HttpStatusCode.BadRequest, "Tidak boleh menghapus folder utama")
                        return@post
                    }
                    val result = onIo {
                        val e = store.resolve(path)
                        when {
                            e == null -> 404
                            store.delete(e) -> 200
                            else -> 500
                        }
                    }
                    when (result) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
                        404 -> call.fail(HttpStatusCode.NotFound, "Item tidak ditemukan")
                        else -> call.fail(HttpStatusCode.InternalServerError, "Gagal menghapus")
                    }
                }
            }
        }
    }

    // ---------- upload ----------

    private fun saveUpload(dir: SafStore.Entry, name: String, part: PartData.FileItem): Boolean {
        val unique = store.uniqueName(dir, name)
        val created = store.createFile(dir, unique, guessMime(unique)) ?: return false
        return try {
            val out = ctx.contentResolver.openOutputStream(store.uri(created), "wt")
                ?: throw IllegalStateException("Tidak bisa membuka file tujuan")
            out.use { o ->
                part.streamProvider().use { i -> i.copyTo(o, 64 * 1024) }
                o.flush()
            }
            true
        } catch (e: Exception) {
            store.delete(created)
            false
        }
    }

    // ---------- streaming file + HTTP Range ----------

    private suspend fun serveFile(call: ApplicationCall, path: String, download: Boolean) {
        val e = onIo { store.resolve(path) }
        if (e == null || e.isDir) {
            call.fail(HttpStatusCode.NotFound, "File tidak ditemukan")
            return
        }
        val uri = store.uri(e)
        var total = e.size
        if (total < 0L) {
            total = onIo {
                try {
                    ctx.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
                } catch (ex: Exception) {
                    -1L
                }
            }
        }
        if (total < 0L) {
            call.fail(HttpStatusCode.InternalServerError, "Ukuran file tidak diketahui")
            return
        }

        var start = 0L
        var end = total - 1L
        var partial = false
        val rh = call.request.headers[HttpHeaders.Range]
        if (rh != null && rh.startsWith("bytes=") && total > 0L) {
            val spec = rh.removePrefix("bytes=").substringBefore(',').trim()
            val a = spec.substringBefore('-')
            val b = spec.substringAfter('-', "")
            try {
                if (a.isEmpty()) {
                    start = maxOf(0L, total - b.toLong())
                } else {
                    start = a.toLong()
                    if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1L)
                }
                if (start < 0L || start > end || start >= total) {
                    call.response.header(HttpHeaders.ContentRange, "bytes */$total")
                    call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
                    return
                }
                partial = true
            } catch (ex: NumberFormatException) {
                start = 0L
                end = total - 1L
                partial = false
            }
        }

        val ct = try {
            ContentType.parse(store.effectiveMime(e))
        } catch (ex: Exception) {
            ContentType.Application.OctetStream
        }
        call.response.header(HttpHeaders.AcceptRanges, "bytes")
        if (download) {
            val ascii = e.name.map { if (it.code in 32..126 && it != '"' && it != '\\') it else '_' }.joinToString("")
            val enc = URLEncoder.encode(e.name, "UTF-8").replace("+", "%20")
            call.response.header(
                HttpHeaders.ContentDisposition,
                "attachment; filename=\"$ascii\"; filename*=UTF-8''$enc"
            )
        }

        val length = if (total == 0L) 0L else end - start + 1L
        val rangeStart = start
        val rangeEnd = end
        val isPartial = partial
        val size = total

        call.respond(object : OutgoingContent.WriteChannelContent() {
            override val contentType: ContentType? = ct
            override val contentLength: Long? = length
            override val status: HttpStatusCode? =
                if (isPartial) HttpStatusCode.PartialContent else HttpStatusCode.OK
            override val headers: Headers =
                if (isPartial) headersOf(HttpHeaders.ContentRange, "bytes $rangeStart-$rangeEnd/$size")
                else Headers.Empty

            override suspend fun writeTo(channel: ByteWriteChannel) {
                copyRange(uri, rangeStart, length, channel)
            }
        })
    }

    private suspend fun copyRange(uri: Uri, start: Long, length: Long, channel: ByteWriteChannel) {
        if (length <= 0L) return
        val input = ctx.contentResolver.openInputStream(uri) ?: return
        input.use { s ->
            onIo { skipFully(s, start) }
            val buf = ByteArray(64 * 1024)
            var left = length
            while (left > 0L) {
                val n = onIo { s.read(buf, 0, minOf(buf.size.toLong(), left).toInt()) }
                if (n < 0) break
                if (n == 0) continue
                channel.writeFully(buf, 0, n)
                left -= n
            }
        }
    }

    private fun skipFully(s: InputStream, count: Long) {
        var rem = count
        while (rem > 0L) {
            val k = s.skip(rem)
            if (k > 0L) {
                rem -= k
            } else {
                if (s.read() == -1) break
                rem--
            }
        }
    }

    // ---------- YouTube (proxy pencarian) ----------

    private fun ytSearch(q: String): Pair<Int, String> {
        val key = q.lowercase()
        val hit = ytCache[key]
        if (hit != null && System.currentTimeMillis() - hit.first < 600_000L) return 200 to hit.second

        val api = "https://www.googleapis.com/youtube/v3/search?part=snippet&type=video" +
            "&videoEmbeddable=true&maxResults=24&q=" + URLEncoder.encode(q, "UTF-8") +
            "&key=" + URLEncoder.encode(ytKey, "UTF-8")
        val c = URL(api).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 10000
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code != 200) {
                val msg = try {
                    JSONObject(body).getJSONObject("error").getString("message")
                } catch (e: Exception) {
                    "YouTube error $code"
                }
                return code to msg
            }
            val arr = JSONArray()
            val items = JSONObject(body).optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val o = items.getJSONObject(i)
                val id = o.getJSONObject("id").optString("videoId")
                if (id.isEmpty()) continue
                val sn = o.getJSONObject("snippet")
                val th = sn.getJSONObject("thumbnails")
                val thumb = (th.optJSONObject("medium") ?: th.optJSONObject("default"))
                    ?.optString("url").orEmpty()
                arr.put(
                    JSONObject()
                        .put("id", id)
                        .put("title", Html.fromHtml(sn.optString("title"), Html.FROM_HTML_MODE_LEGACY).toString())
                        .put("channel", sn.optString("channelTitle"))
                        .put("thumb", thumb)
                )
            }
            val out = JSONObject().put("items", arr).toString()
            ytCache[key] = System.currentTimeMillis() to out
            return 200 to out
        } finally {
            c.disconnect()
        }
    }

    // ---------- helper ----------

    private suspend fun <T> onIo(block: () -> T): T = withContext(Dispatchers.IO) { block() }

    private fun newSid(): String {
        val b = ByteArray(24)
        SecureRandom().nextBytes(b)
        return b.joinToString("") { "%02x".format(it) }
    }

    private fun ApplicationCall.qp(name: String): String = request.queryParameters[name].orEmpty()

    private suspend fun ApplicationCall.asset(name: String, type: ContentType) {
        val bytes = try {
            onIo { ctx.assets.open("web/$name").use { it.readBytes() } }
        } catch (e: Exception) {
            fail(HttpStatusCode.NotFound, "Asset tidak ditemukan")
            return
        }
        response.header(HttpHeaders.CacheControl, "no-cache")
        respondBytes(bytes, type)
    }

    private suspend fun ApplicationCall.respondJson(o: JSONObject) =
        respondText(o.toString(), ContentType.Application.Json, HttpStatusCode.OK)

    private suspend fun ApplicationCall.fail(status: HttpStatusCode, msg: String) =
        respondText(msg, ContentType.Text.Plain, status)

    private fun itemJson(e: SafStore.Entry, path: String): JSONObject =
        JSONObject()
            .put("name", e.name)
            .put("path", path)
            .put("dir", e.isDir)
            .put("size", e.size)
            .put("mod", e.modified)
            .put("mime", if (e.isDir) "" else store.effectiveMime(e))

    private fun join(base: String, name: String) = if (base.isEmpty()) name else "$base/$name"

    private fun validName(n: String) =
        n.isNotBlank() && n.length <= 200 && !n.contains('/') && !n.contains('\\') && n != "." && n != ".."

    private fun sanitize(raw: String): String {
        val n = raw.substringAfterLast('\\').substringAfterLast('/').replace('\u0000', '_').trim()
        return if (validName(n)) n else "file"
    }
}