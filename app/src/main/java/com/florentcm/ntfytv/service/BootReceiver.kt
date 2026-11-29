package com.florentcm.ntfytv.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.florentcm.ntfytv.data.ConfigStore

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action == Intent.ACTION_BOOT_COMPLETED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        ) {
            val store = ConfigStore.getInstance(context)
            val settings = store.getSettings()
            val hasEnabledTopics = store.getSubscriptions().any { it.enabled && it.topic.isNotBlank() }
            if (settings.autoStartOnBoot && hasEnabledTopics) {
                NtfyService.start(context)
            }
        }
    }
}
