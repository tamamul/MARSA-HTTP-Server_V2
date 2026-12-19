package com.marsa.httpserver.server

import android.content.Context
import android.net.Uri
import android.text.Html
import android.webkit.MimeTypeMap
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
    private class Fails {
        var count = 0
        var lockUntil = 0L
    }

    private val ytCache = ConcurrentHashMap<String, Pair<Long, String>>()
    private val fails = ConcurrentHashMap<String, Fails>()
    private val sessions = ConcurrentHashMap<String, Long>()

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

    private fun newSid(): String {
        val bytes = ByteArray(24)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun ytSearch(q: String): Pair<Int, String> {
        val key = q.lowercase()
        val cached = ytCache[key]

        if (cached != null &&
            System.currentTimeMillis() - cached.first < 600_000L
        ) {
            return 200 to cached.second
        }

        val api = "https://www.googleapis.com/youtube/v3/search" +
            "?part=snippet&type=video&videoEmbeddable=true&maxResults=24" +
            "&q=" + URLEncoder.encode(q, "UTF-8") +
            "&key=" + URLEncoder.encode(ytKey, "UTF-8")

        val connection = URL(api).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 10000

        try {
            val code = connection.responseCode

            val body = (
                if (code in 200..299) connection.inputStream
                else connection.errorStream
            )?.bufferedReader()?.use { it.readText() }.orEmpty()

            if (code != 200) {
                val msg = try {
                    JSONObject(body).getJSONObject("error")
                        .getString("message")
                } catch (e: Exception) {
                    "YouTube error $code"
                }

                return code to msg
            }

            val arr = JSONArray()
            val items = JSONObject(body).optJSONArray("items") ?: JSONArray()

            for (i in 0 until items.length()) {
                val obj = items.getJSONObject(i)
                val id = obj.getJSONObject("id").optString("videoId")

                if (id.isEmpty()) continue

                val snippet = obj.getJSONObject("snippet")
                val thumbnails = snippet.getJSONObject("thumbnails")

                val thumb = (
                    thumbnails.optJSONObject("medium")
                        ?: thumbnails.optJSONObject("default")
                )?.optString("url").orEmpty()

                arr.put(
                    JSONObject()
                        .put("id", id)
                        .put(
                            "title",
                            Html.fromHtml(
                                snippet.optString("title"),
                                Html.FROM_HTML_MODE_LEGACY
                            ).toString()
                        )
                        .put("channel", snippet.optString("channelTitle"))
                        .put("thumb", thumb)
                )
            }

            val result = JSONObject().put("items", arr).toString()
            ytCache[key] = System.currentTimeMillis() to result

            return 200 to result
        } finally {
            connection.disconnect()
        }
    }

    private fun Application.module() {
        routing {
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

            post("/login") {
                val ip = call.request.local.remoteHost
                val now = System.currentTimeMillis()
                val f = fails.getOrPut(ip) { Fails() }

                if (now < f.lockUntil) {
                    call.fail(
                        HttpStatusCode.TooManyRequests,
                        "Terlalu banyak percobaan. Coba lagi nanti."
                    )
                    return@post
                }

                val params = call.receiveParameters()
                val inputPin = params["pin"].orEmpty()

                if (inputPin == pin) {
                    f.count = 0
                    f.lockUntil = 0L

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

                    call.respondJson(JSONObject().put("ok", true))
                } else {
                    f.count++

                    if (f.count % 5 == 0) {
                        f.lockUntil = now + 60_000L * (f.count / 5)
                    }

                    call.fail(HttpStatusCode.Unauthorized, "PIN salah")
                }
            }

            route("/api") {
                intercept(ApplicationCallPipeline.Plugins) {
                    val sid = call.request.cookies["msid"]

                    val valid = sid != null &&
                        (sessions[sid]?.let {
                            System.currentTimeMillis() - it < 86_400_000L
                        } ?: false)

                    if (!valid) {
                        call.fail(HttpStatusCode.Unauthorized, "unauthorized")
                        finish()
                    }
                }

                get("/list") {
                    val path = call.qp("path")
                    val dir = io { store.resolve(path) }

                    if (dir == null || !dir.isDir) {
                        call.fail(
                            HttpStatusCode.NotFound,
                            "Folder tidak ditemukan"
                        )
                        return@get
                    }

                    val kids = io { store.children(dir) }
                    val base = store.normalize(path)
                    val arr = JSONArray()

                    for (entry in kids) {
                        arr.put(
                            itemJson(
                                entry.name,
                                join(base, entry.name),
                                entry.isDir,
                                entry.size,
                                entry.modified,
                                store.effectiveMime(entry)
                            )
                        )
                    }

                    call.respondJson(
                        JSONObject()
                            .put("path", base)
                            .put("items", arr)
                    )
                }

                get("/search") {
                    val q = call.qp("q").trim()

                    if (q.isEmpty()) {
                        call.respondJson(
                            JSONObject().put("items", JSONArray())
                        )
                        return@get
                    }

                    val results = io { store.search(q) }
                    val arr = JSONArray()

                    for ((path, entry) in results) {
                        arr.put(
                            itemJson(
                                entry.name,
                                path,
                                entry.isDir,
                                entry.size,
                                entry.modified,
                                store.effectiveMime(entry)
                            )
                        )
                    }

                    call.respondJson(JSONObject().put("items", arr))
                }

                get("/yt/search") {
                    if (ytKey.isBlank()) {
                        call.fail(
                            HttpStatusCode.BadGateway,
                            "API key YouTube belum diisi"
                        )
                        return@get
                    }

                    val q = call.qp("q").trim()

                    if (q.isEmpty()) {
                        call.respondJson(
                            JSONObject().put("items", JSONArray())
                        )
                        return@get
                    }

                    try {
                        val result = io { ytSearch(q) }

                        if (result.first == 200) {
                            call.respondText(
                                result.second,
                                ContentType.Application.Json
                            )
                        } else {
                            call.fail(HttpStatusCode.BadGateway, result.second)
                        }
                    } catch (e: Exception) {
                        call.fail(
                            HttpStatusCode.BadGateway,
                            "HP server tidak bisa menjangkau YouTube"
                        )
                    }
                }

                get("/file") {
                    serveFile(call, call.qp("path"), call.qp("dl") == "1")
                }

                get("/thumb") {
                    val entry = io { store.resolve(call.qp("path")) }

                    if (entry == null || entry.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Tidak ada")
                        return@get
                    }

                    val mime = store.effectiveMime(entry)
                    val video = mime.startsWith("video/")

                    if (!video && !mime.startsWith("image/")) {
                        call.fail(HttpStatusCode.NotFound, "Bukan media")
                        return@get
                    }

                    val bytes = io {
                        Thumbs.make(ctx, store.uri(entry), video)
                    }

                    if (bytes == null) {
                        call.fail(HttpStatusCode.NotFound, "Thumbnail gagal")
                        return@get
                    }

                    call.response.header(
                        HttpHeaders.CacheControl,
                        "private, max-age=3600"
                    )

                    call.respondBytes(bytes, ContentType.Image.JPEG)
                }

                post("/upload") {
                    val path = call.qp("path")
                    val dir = io { store.resolve(path) }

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

                                val created = io {
                                    val unique = store.uniqueName(dir, name)
                                    store.createFile(
                                        dir,
                                        unique,
                                        guessMime(unique)
                                    )
                                }

                                if (created == null) {
                                    failed++
                                } else {
                                    val success = try {
                                        val channel = part.provider()

                                        val output = io {
                                            ctx.contentResolver.openOutputStream(
                                                store.uri(created), "w"
                                            )
                                        } ?: throw IllegalStateException(
                                            "Tidak bisa membuka file"
                                        )

                                        output.use { stream ->
                                            val buffer = ByteArray(64 * 1024)

                                            while (true) {
                                                val count =
                                                    channel.readAvailable(buffer)

                                                if (count == -1) break
                                                if (count == 0) continue

                                                io {
                                                    stream.write(
                                                        buffer, 0, count
                                                    )
                                                }
                                            }

                                            io { stream.flush() }
                                        }

                                        true
                                    } catch (e: Exception) {
                                        io { store.delete(created) }
                                        false
                                    }

                                    if (success) saved++ else failed++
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

                post("/mkdir") {
                    val dir = io { store.resolve(call.qp("path")) }
                    val name = call.qp("name").trim()

                    if (dir == null || !dir.isDir) {
                        call.fail(HttpStatusCode.NotFound, "Folder tidak ada")
                        return@post
                    }

                    if (!validName(name)) {
                        call.fail(HttpStatusCode.BadRequest, "Nama tidak valid")
                        return@post
                    }

                    val result = io {
                        if (store.children(dir).any { it.name == name }) null
                        else store.mkdir(dir, name)
                    }

                    if (result == null) {
                        call.fail(
                            HttpStatusCode.Conflict,
                            "Nama sudah dipakai atau gagal dibuat"
                        )
                    } else {
                        call.respondJson(JSONObject().put("ok", true))
                    }
                }

                post("/rename") {
                    val path = call.qp("path")
                    val name = call.qp("name").trim()
                    val segments = store.segments(path)

                    if (segments == null || segments.isEmpty() ||
                        !validName(name)
                    ) {
                        call.fail(
                            HttpStatusCode.BadRequest,
                            "Permintaan tidak valid"
                        )
                        return@post
                    }

                    val result = io {
                        val entry = store.resolve(path)
                        val parent = store.resolve(
                            segments.dropLast(1).joinToString("/")
                        )

                        when {
                            entry == null || parent == null -> 404
                            store.children(parent).any { it.name == name } -> 409
                            store.rename(entry, name) -> 200
                            else -> 500
                        }
                    }

                    when (result) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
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

                post("/delete") {
                    val path = call.qp("path")
                    val segments = store.segments(path)

                    if (segments == null || segments.isEmpty()) {
                        call.fail(
                            HttpStatusCode.BadRequest,
                            "Tidak boleh menghapus folder utama"
                        )
                        return@post
                    }

                    val result = io {
                        val entry = store.resolve(path)

                        when {
                            entry == null -> 404
                            store.delete(entry) -> 200
                            else -> 500
                        }
                    }

                    when (result) {
                        200 -> call.respondJson(JSONObject().put("ok", true))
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