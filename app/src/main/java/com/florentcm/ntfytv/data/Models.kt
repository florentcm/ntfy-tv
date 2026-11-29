package com.florentcm.ntfytv.data

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

enum class AuthType {
    NONE,
    BEARER,
    BASIC;

    companion object {
        fun fromString(value: String?): AuthType {
            return values().firstOrNull { it.name.equals(value, ignoreCase = true) } ?: NONE
        }
    }
}

enum class OverlayPosition(val label: String) {
    TOP_RIGHT("Top Right"),
    TOP_LEFT("Top Left"),
    BOTTOM_RIGHT("Bottom Right"),
    BOTTOM_LEFT("Bottom Left");

    companion object {
        fun fromString(value: String?): OverlayPosition {
            return values().firstOrNull { it.name.equals(value, ignoreCase = true) } ?: TOP_RIGHT
        }
    }
}

data class TopicSubscription(
    val id: String = UUID.randomUUID().toString(),
    val serverUrl: String = DEFAULT_SERVER_URL,
    val topic: String = "",
    val authType: AuthType = AuthType.NONE,
    val token: String = "",
    val username: String = "",
    val password: String = "",
    val enabled: Boolean = true
) {
    fun normalizedServerUrl(): String {
        val trimmed = serverUrl.trim().trimEnd('/')
        if (trimmed.isEmpty()) return DEFAULT_SERVER_URL
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    fun streamUrl(): String {
        val cleanTopic = topic.trim().trimStart('/')
        return "${normalizedServerUrl()}/$cleanTopic/json"
    }

    fun toJson(maskSecrets: Boolean = false): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("serverUrl", normalizedServerUrl())
            put("topic", topic.trim())
            put("authType", authType.name)
            put("token", if (maskSecrets && token.isNotEmpty()) "••••••••" else token)
            put("username", username)
            put("password", if (maskSecrets && password.isNotEmpty()) "••••••••" else password)
            put("enabled", enabled)
        }
    }

    companion object {
        const val DEFAULT_SERVER_URL = "https://ntfy.sh"

        fun fromJson(obj: JSONObject): TopicSubscription {
            return TopicSubscription(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                serverUrl = obj.optString("serverUrl", DEFAULT_SERVER_URL).ifBlank { DEFAULT_SERVER_URL },
                topic = obj.optString("topic", "").trim(),
                authType = AuthType.fromString(obj.optString("authType")),
                token = obj.optString("token", ""),
                username = obj.optString("username", ""),
                password = obj.optString("password", ""),
                enabled = obj.optBoolean("enabled", true)
            )
        }
    }
}

data class OverlaySettings(
    val position: OverlayPosition = OverlayPosition.TOP_RIGHT,
    val durationSeconds: Int = 8,
    val minPriority: Int = 1,
    val maxVisible: Int = 3,
    val autoStartOnBoot: Boolean = true
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("position", position.name)
            put("durationSeconds", durationSeconds.coerceIn(3, 30))
            put("minPriority", minPriority.coerceIn(1, 5))
            put("maxVisible", maxVisible.coerceIn(1, 5))
            put("autoStartOnBoot", autoStartOnBoot)
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): OverlaySettings {
            return OverlaySettings(
                position = OverlayPosition.fromString(obj.optString("position")),
                durationSeconds = obj.optInt("durationSeconds", 8).coerceIn(3, 30),
                minPriority = obj.optInt("minPriority", 1).coerceIn(1, 5),
                maxVisible = obj.optInt("maxVisible", 3).coerceIn(1, 5),
                autoStartOnBoot = obj.optBoolean("autoStartOnBoot", true)
            )
        }
    }
}

data class NtfyMessage(
    val id: String,
    val timeEpochSec: Long,
    val topic: String,
    val title: String,
    val message: String,
    val priority: Int = 3,
    val tags: List<String> = emptyList(),
    val serverUrl: String = TopicSubscription.DEFAULT_SERVER_URL
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("id", id)
            put("time", timeEpochSec)
            put("topic", topic)
            put("title", title)
            put("message", message)
            put("priority", priority)
            put("tags", JSONArray(tags))
            put("serverUrl", serverUrl)
        }
    }
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR
}

data class TopicStatus(
    val subscriptionId: String,
    val state: ConnectionState,
    val detail: String = ""
) {
    fun toJson(): JSONObject {
        return JSONObject().apply {
            put("subscriptionId", subscriptionId)
            put("state", state.name)
            put("detail", detail)
        }
    }
}

sealed class NtfyStreamEvent {
    object Open : NtfyStreamEvent()
    object Keepalive : NtfyStreamEvent()
    data class Message(val data: NtfyMessage) : NtfyStreamEvent()
    object Ignored : NtfyStreamEvent()
}

object NtfyEventParser {
    fun parseLine(line: String, fallbackTopic: String, serverUrl: String): NtfyStreamEvent {
        val trimmed = line.trim()
        if (trimmed.isEmpty()) return NtfyStreamEvent.Ignored

        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return NtfyStreamEvent.Ignored
        return when (json.optString("event")) {
            "open" -> NtfyStreamEvent.Open
            "keepalive" -> NtfyStreamEvent.Keepalive
            "message" -> {
                val id = json.optString("id").ifBlank { UUID.randomUUID().toString() }
                val time = json.optLong("time", System.currentTimeMillis() / 1000L)
                val topic = json.optString("topic").ifBlank { fallbackTopic }
                val title = json.optString("title", "").ifBlank { topic }
                val message = json.optString("message", "")
                val priority = json.optInt("priority", 3).coerceIn(1, 5)
                val tagsJson = json.optJSONArray("tags")
                val tags = mutableListOf<String>()
                if (tagsJson != null) {
                    for (i in 0 until tagsJson.length()) {
                        val t = tagsJson.optString(i).trim()
                        if (t.isNotEmpty()) tags.add(t)
                    }
                }
                NtfyStreamEvent.Message(
                    NtfyMessage(
                        id = id,
                        timeEpochSec = time,
                        topic = topic,
                        title = title,
                        message = message,
                        priority = priority,
                        tags = tags,
                        serverUrl = serverUrl
                    )
                )
            }
            else -> NtfyStreamEvent.Ignored
        }
    }
}
