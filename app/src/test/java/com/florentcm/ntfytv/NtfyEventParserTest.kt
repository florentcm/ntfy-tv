package com.florentcm.ntfytv

import com.florentcm.ntfytv.data.AuthType
import com.florentcm.ntfytv.data.NtfyEventParser
import com.florentcm.ntfytv.data.NtfyStreamEvent
import com.florentcm.ntfytv.data.OverlayPosition
import com.florentcm.ntfytv.data.OverlaySettings
import com.florentcm.ntfytv.data.TopicSubscription
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NtfyEventParserTest {

    @Test
    fun parsesOpenAndKeepaliveEvents() {
        val open = NtfyEventParser.parseLine(
            """{"id":"1","time":1700000000,"event":"open","topic":"home"}""",
            fallbackTopic = "home",
            serverUrl = "https://ntfy.sh"
        )
        assertTrue(open is NtfyStreamEvent.Open)

        val keepalive = NtfyEventParser.parseLine(
            """{"id":"2","time":1700000030,"event":"keepalive","topic":"home"}""",
            fallbackTopic = "home",
            serverUrl = "https://ntfy.sh"
        )
        assertTrue(keepalive is NtfyStreamEvent.Keepalive)
    }

    @Test
    fun parsesMessageEventWithPriorityAndTags() {
        val line = """{"id":"abc123","time":1700000100,"event":"message","topic":"doorbell","title":"Front Door","message":"Motion detected","priority":5,"tags":["warning","camera"]}"""
        val event = NtfyEventParser.parseLine(line, "doorbell", "https://ntfy.sh")
        assertTrue(event is NtfyStreamEvent.Message)
        val msg = (event as NtfyStreamEvent.Message).data
        assertEquals("abc123", msg.id)
        assertEquals("doorbell", msg.topic)
        assertEquals("Front Door", msg.title)
        assertEquals("Motion detected", msg.message)
        assertEquals(5, msg.priority)
        assertEquals(listOf("warning", "camera"), msg.tags)
    }

    @Test
    fun ignoresBlankOrMalformedLines() {
        assertTrue(NtfyEventParser.parseLine("   ", "t", "https://ntfy.sh") is NtfyStreamEvent.Ignored)
        assertTrue(NtfyEventParser.parseLine("not-json", "t", "https://ntfy.sh") is NtfyStreamEvent.Ignored)
    }

    @Test
    fun normalizesServerUrlAndStreamUrl() {
        val sub = TopicSubscription(
            serverUrl = "ntfy.example.com/",
            topic = "/alerts",
            authType = AuthType.BEARER,
            token = "tk_secret"
        )
        assertEquals("https://ntfy.example.com", sub.normalizedServerUrl())
        assertEquals("https://ntfy.example.com/alerts/json", sub.streamUrl())
        assertEquals("••••••••", sub.toJson(maskSecrets = true).getString("token"))
    }

    @Test
    fun clampsOverlaySettings() {
        val raw = OverlaySettings(
            position = OverlayPosition.BOTTOM_LEFT,
            durationSeconds = 999,
            minPriority = 0,
            maxVisible = 10,
            autoStartOnBoot = false
        ).toJson()
        val parsed = OverlaySettings.fromJson(raw)
        assertEquals(OverlayPosition.BOTTOM_LEFT, parsed.position)
        assertEquals(30, parsed.durationSeconds)
        assertEquals(1, parsed.minPriority)
        assertEquals(5, parsed.maxVisible)
        assertEquals(false, parsed.autoStartOnBoot)
    }
}
