package com.florentcm.ntfytv.ntfy

import android.util.Base64
import com.florentcm.ntfytv.data.AuthType
import com.florentcm.ntfytv.data.ConnectionState
import com.florentcm.ntfytv.data.NtfyEventParser
import com.florentcm.ntfytv.data.NtfyMessage
import com.florentcm.ntfytv.data.NtfyStreamEvent
import com.florentcm.ntfytv.data.TopicStatus
import com.florentcm.ntfytv.data.TopicSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class NtfyStreamClient {

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // Long-lived streaming response
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun streamTopic(
        subscription: TopicSubscription,
        onStatus: (TopicStatus) -> Unit,
        onMessage: (NtfyMessage) -> Unit
    ) {
        var backoffMs = INITIAL_BACKOFF_MS

        while (currentCoroutineContext().isActive) {
            onStatus(
                TopicStatus(
                    subscriptionId = subscription.id,
                    state = ConnectionState.CONNECTING,
                    detail = "Connecting..."
                )
            )

            val request = buildRequest(subscription)
            val call = client.newCall(request)

            try {
                withContext(Dispatchers.IO) {
                    call.execute().use { response ->
                        if (!response.isSuccessful) {
                            val code = response.code
                            val reason = when (code) {
                                401, 403 -> "Auth failed (HTTP $code)"
                                404 -> "Topic/server not found (HTTP 404)"
                                else -> "HTTP $code ${response.message}"
                            }
                            onStatus(
                                TopicStatus(
                                    subscriptionId = subscription.id,
                                    state = ConnectionState.ERROR,
                                    detail = reason
                                )
                            )
                            return@use
                        }

                        val body = response.body ?: run {
                            onStatus(
                                TopicStatus(
                                    subscriptionId = subscription.id,
                                    state = ConnectionState.ERROR,
                                    detail = "Empty response body"
                                )
                            )
                            return@use
                        }

                        backoffMs = INITIAL_BACKOFF_MS
                        val reader = body.charStream().buffered()

                        while (currentCoroutineContext().isActive) {
                            val line = reader.readLine() ?: break
                            when (
                                val event = NtfyEventParser.parseLine(
                                    line = line,
                                    fallbackTopic = subscription.topic,
                                    serverUrl = subscription.normalizedServerUrl()
                                )
                            ) {
                                is NtfyStreamEvent.Open -> {
                                    onStatus(
                                        TopicStatus(
                                            subscriptionId = subscription.id,
                                            state = ConnectionState.CONNECTED,
                                            detail = "Connected"
                                        )
                                    )
                                }

                                is NtfyStreamEvent.Keepalive -> {
                                    // Stream is healthy
                                }

                                is NtfyStreamEvent.Message -> {
                                    onMessage(event.data)
                                }

                                is NtfyStreamEvent.Ignored -> Unit
                            }
                        }
                    }
                }
            } catch (e: CancellationException) {
                call.cancel()
                onStatus(
                    TopicStatus(
                        subscriptionId = subscription.id,
                        state = ConnectionState.DISCONNECTED,
                        detail = "Stopped"
                    )
                )
                throw e
            } catch (e: IOException) {
                if (!currentCoroutineContext().isActive) break
                onStatus(
                    TopicStatus(
                        subscriptionId = subscription.id,
                        state = ConnectionState.ERROR,
                        detail = e.message?.take(60) ?: "Network error"
                    )
                )
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                onStatus(
                    TopicStatus(
                        subscriptionId = subscription.id,
                        state = ConnectionState.ERROR,
                        detail = e.message?.take(60) ?: "Stream error"
                    )
                )
            } finally {
                call.cancel()
            }

            if (!currentCoroutineContext().isActive) break
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    private fun buildRequest(subscription: TopicSubscription): Request {
        val builder = Request.Builder()
            .url(subscription.streamUrl())
            .header("Accept", "application/x-ndjson")
            .header("User-Agent", "ntfy-tv/1.0")

        when (subscription.authType) {
            AuthType.BEARER -> {
                if (subscription.token.isNotBlank()) {
                    builder.header("Authorization", "Bearer ${subscription.token.trim()}")
                }
            }

            AuthType.BASIC -> {
                if (subscription.username.isNotBlank() || subscription.password.isNotBlank()) {
                    val raw = "${subscription.username}:${subscription.password}"
                    val encoded = Base64.encodeToString(
                        raw.toByteArray(StandardCharsets.UTF_8),
                        Base64.NO_WRAP
                    )
                    builder.header("Authorization", "Basic $encoded")
                }
            }

            AuthType.NONE -> Unit
        }

        return builder.build()
    }

    companion object {
        private const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L
    }
}
