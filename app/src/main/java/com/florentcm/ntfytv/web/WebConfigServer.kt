package com.florentcm.ntfytv.web

import android.content.Context
import android.provider.Settings
import com.florentcm.ntfytv.data.AuthType
import com.florentcm.ntfytv.data.ConfigStore
import com.florentcm.ntfytv.data.OverlaySettings
import com.florentcm.ntfytv.data.RuntimeState
import com.florentcm.ntfytv.data.TopicSubscription
import com.florentcm.ntfytv.service.NtfyService
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class WebConfigServer(
    private val context: Context,
    private val port: Int = DEFAULT_PORT
) {
    private val configStore = ConfigStore.getInstance(context)
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private val executor = Executors.newCachedThreadPool()

    private val indexHtmlBytes: ByteArray by lazy {
        context.assets.open("web/index.html").use { it.readBytes() }
    }

    fun start(): Boolean {
        if (!running.compareAndSet(false, true)) return true
        return try {
            val socket = ServerSocket(port)
            serverSocket = socket
            executor.execute { acceptLoop(socket) }
            true
        } catch (_: Exception) {
            running.set(false)
            false
        }
    }

    fun stop() {
        running.set(false)
        runCatching { serverSocket?.close() }
        serverSocket = null
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed) {
            try {
                val client = socket.accept()
                executor.execute { handleClient(client) }
            } catch (_: Exception) {
                if (!running.get()) break
            }
        }
    }

    private fun handleClient(client: Socket) {
        client.use { sock ->
            sock.soTimeout = 5000
            val input = BufferedInputStream(sock.getInputStream())
            val output = sock.getOutputStream()

            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val rawPath = parts[1].substringBefore("?")

            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon > 0) {
                    headers[line.substring(0, colon).trim().lowercase()] =
                        line.substring(colon + 1).trim()
                }
            }

            val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
            val bodyBytes = if (contentLength > 0) readExact(input, contentLength) else ByteArray(0)
            val bodyStr = String(bodyBytes, StandardCharsets.UTF_8)

            try {
                route(method, rawPath, bodyStr, output)
            } catch (e: Exception) {
                val errJson = JSONObject().put("error", e.message ?: "Internal error").toString()
                writeResponse(output, 500, "Internal Server Error", "application/json", errJson.toByteArray())
            }
        }
    }

    private fun route(method: String, path: String, body: String, output: OutputStream) {
        when {
            method == "GET" && (path == "/" || path == "/index.html") -> {
                writeResponse(output, 200, "OK", "text/html; charset=utf-8", indexHtmlBytes)
            }

            method == "GET" && path == "/api/state" -> {
                val stateJson = buildStateJson().toString().toByteArray(StandardCharsets.UTF_8)
                writeResponse(output, 200, "OK", "application/json; charset=utf-8", stateJson)
            }

            method == "POST" && path == "/api/subscriptions" -> {
                val json = JSONObject(body)
                val topic = json.optString("topic", "").trim()
                if (topic.isEmpty()) {
                    writeJsonError(output, 400, "Topic is required")
                    return
                }
                val id = json.optString("id").ifBlank { UUID.randomUUID().toString() }
                val existing = configStore.getSubscriptions().firstOrNull { it.id == id }

                val incomingToken = json.optString("token", "")
                val incomingPassword = json.optString("password", "")
                val authType = AuthType.fromString(json.optString("authType"))

                val sub = TopicSubscription(
                    id = id,
                    serverUrl = json.optString("serverUrl", TopicSubscription.DEFAULT_SERVER_URL),
                    topic = topic,
                    authType = authType,
                    token = if (incomingToken.isEmpty() && existing != null) existing.token else incomingToken,
                    username = json.optString("username", ""),
                    password = if (incomingPassword.isEmpty() && existing != null) existing.password else incomingPassword,
                    enabled = json.optBoolean("enabled", true)
                )
                configStore.upsertSubscription(sub)
                if (RuntimeState.serviceRunning.value) {
                    NtfyService.reload(context)
                } else if (sub.enabled) {
                    NtfyService.start(context)
                }
                writeResponse(
                    output,
                    200,
                    "OK",
                    "application/json; charset=utf-8",
                    sub.toJson(maskSecrets = true).toString().toByteArray(StandardCharsets.UTF_8)
                )
            }

            method == "DELETE" && path.startsWith("/api/subscriptions/") -> {
                val rawId = path.removePrefix("/api/subscriptions/")
                val id = URLDecoder.decode(rawId, "UTF-8")
                configStore.deleteSubscription(id)
                if (RuntimeState.serviceRunning.value) {
                    NtfyService.reload(context)
                }
                writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""".toByteArray())
            }

            method == "POST" && path == "/api/settings" -> {
                val json = JSONObject(body)
                val settings = OverlaySettings.fromJson(json)
                configStore.updateSettings(settings)
                writeResponse(
                    output,
                    200,
                    "OK",
                    "application/json; charset=utf-8",
                    settings.toJson().toString().toByteArray(StandardCharsets.UTF_8)
                )
            }

            method == "POST" && path == "/api/test" -> {
                val priority = runCatching { JSONObject(body).optInt("priority", 3) }.getOrDefault(3)
                NtfyService.sendTest(context, priority.coerceIn(1, 5))
                writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""".toByteArray())
            }

            method == "POST" && path == "/api/service" -> {
                val action = runCatching { JSONObject(body).optString("action") }.getOrDefault("")
                when (action) {
                    "start" -> NtfyService.start(context)
                    "stop" -> NtfyService.stop(context)
                    "reload" -> NtfyService.reload(context)
                }
                writeResponse(output, 200, "OK", "application/json; charset=utf-8", """{"ok":true}""".toByteArray())
            }

            else -> {
                writeJsonError(output, 404, "Not found")
            }
        }
    }

    private fun buildStateJson(): JSONObject {
        val subsArray = JSONArray()
        configStore.getSubscriptions().forEach { subsArray.put(it.toJson(maskSecrets = true)) }

        val statusesArray = JSONArray()
        RuntimeState.topicStatuses.value.values.forEach { statusesArray.put(it.toJson()) }

        val msgsArray = JSONArray()
        RuntimeState.recentMessages.value.forEach { msgsArray.put(it.toJson()) }

        return JSONObject().apply {
            put("serviceRunning", RuntimeState.serviceRunning.value)
            put("canDrawOverlays", Settings.canDrawOverlays(context))
            put("subscriptions", subsArray)
            put("statuses", statusesArray)
            put("settings", configStore.getSettings().toJson())
            put("recentMessages", msgsArray)
        }
    }

    private fun writeJsonError(output: OutputStream, status: Int, message: String) {
        val bytes = JSONObject().put("error", message).toString().toByteArray(StandardCharsets.UTF_8)
        writeResponse(output, status, if (status == 400) "Bad Request" else "Not Found", "application/json", bytes)
    }

    private fun writeResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: ByteArray
    ) {
        val header = buildString {
            append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(body.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(header.toByteArray(StandardCharsets.US_ASCII))
        output.write(body)
        output.flush()
    }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        var prev = -1
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (out.size() == 0) null else out.toString("UTF-8")
            }
            if (b == '\n'.code) {
                val bytes = out.toByteArray()
                val len = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                return String(bytes, 0, len, StandardCharsets.UTF_8)
            }
            out.write(b)
            prev = b
        }
    }

    private fun readExact(input: BufferedInputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val read = input.read(buf, offset, length - offset)
            if (read == -1) break
            offset += read
        }
        return if (offset == length) buf else buf.copyOf(offset)
    }

    companion object {
        const val DEFAULT_PORT = 8765
        private const val MAX_BODY_BYTES = 64 * 1024
    }
}
