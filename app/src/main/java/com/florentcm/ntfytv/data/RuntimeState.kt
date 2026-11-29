package com.florentcm.ntfytv.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

object RuntimeState {
    private const val MAX_HISTORY = 30

    private val _serviceRunning = MutableStateFlow(false)
    val serviceRunning: StateFlow<Boolean> = _serviceRunning.asStateFlow()

    private val _topicStatuses = MutableStateFlow<Map<String, TopicStatus>>(emptyMap())
    val topicStatuses: StateFlow<Map<String, TopicStatus>> = _topicStatuses.asStateFlow()

    private val _recentMessages = MutableStateFlow<List<NtfyMessage>>(emptyList())
    val recentMessages: StateFlow<List<NtfyMessage>> = _recentMessages.asStateFlow()

    fun setServiceRunning(running: Boolean) {
        _serviceRunning.value = running
        if (!running) {
            _topicStatuses.value = emptyMap()
        }
    }

    fun updateTopicStatus(status: TopicStatus) {
        _topicStatuses.update { current ->
            current + (status.subscriptionId to status)
        }
    }

    fun pruneStatuses(activeIds: Set<String>) {
        _topicStatuses.update { current ->
            current.filterKeys { it in activeIds }
        }
    }

    fun recordMessage(message: NtfyMessage) {
        _recentMessages.update { current ->
            (listOf(message) + current).take(MAX_HISTORY)
        }
    }
}
