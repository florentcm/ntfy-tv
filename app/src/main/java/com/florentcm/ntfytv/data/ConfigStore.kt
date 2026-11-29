package com.florentcm.ntfytv.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class ConfigStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _subscriptions = MutableStateFlow(loadSubscriptions())
    val subscriptions: StateFlow<List<TopicSubscription>> = _subscriptions.asStateFlow()

    private val _settings = MutableStateFlow(loadSettings())
    val settings: StateFlow<OverlaySettings> = _settings.asStateFlow()

    fun getSubscriptions(): List<TopicSubscription> = _subscriptions.value

    fun getSettings(): OverlaySettings = _settings.value

    @Synchronized
    fun upsertSubscription(subscription: TopicSubscription) {
        val current = _subscriptions.value.toMutableList()
        val index = current.indexOfFirst { it.id == subscription.id }
        if (index >= 0) {
            current[index] = subscription
        } else {
            current.add(subscription)
        }
        saveSubscriptions(current)
    }

    @Synchronized
    fun deleteSubscription(id: String): Boolean {
        val current = _subscriptions.value.toMutableList()
        val removed = current.removeAll { it.id == id }
        if (removed) {
            saveSubscriptions(current)
        }
        return removed
    }

    @Synchronized
    fun updateSettings(newSettings: OverlaySettings) {
        prefs.edit().putString(KEY_SETTINGS, newSettings.toJson().toString()).apply()
        _settings.value = newSettings
    }

    private fun saveSubscriptions(list: List<TopicSubscription>) {
        val array = JSONArray()
        list.forEach { array.put(it.toJson(maskSecrets = false)) }
        prefs.edit().putString(KEY_SUBSCRIPTIONS, array.toString()).apply()
        _subscriptions.value = list
    }

    private fun loadSubscriptions(): List<TopicSubscription> {
        val raw = prefs.getString(KEY_SUBSCRIPTIONS, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val sub = TopicSubscription.fromJson(obj)
                    if (sub.topic.isNotBlank()) add(sub)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun loadSettings(): OverlaySettings {
        val raw = prefs.getString(KEY_SETTINGS, null) ?: return OverlaySettings()
        return runCatching {
            OverlaySettings.fromJson(JSONObject(raw))
        }.getOrDefault(OverlaySettings())
    }

    companion object {
        private const val PREFS_NAME = "ntfy_tv_config"
        private const val KEY_SUBSCRIPTIONS = "subscriptions_json"
        private const val KEY_SETTINGS = "settings_json"

        @Volatile
        private var instance: ConfigStore? = null

        fun getInstance(context: Context): ConfigStore {
            return instance ?: synchronized(this) {
                instance ?: ConfigStore(context).also { instance = it }
            }
        }
    }
}
