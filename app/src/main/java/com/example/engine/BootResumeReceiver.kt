package com.example.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.example.SlipstreamApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Resumes interrupted transfers cleanly after device reboot or app update when
 * "Auto-Resume After Reboot" is enabled in Settings.
 */
class BootResumeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? SlipstreamApplication ?: return@launch
                val prefs = app.container.preferencesRepository.preferencesFlow.first()
                if (!prefs.autoResumeOnBoot) return@launch
                val resumable = app.container.downloadRepository.getBootResumableTasks()
                if (resumable.isNotEmpty()) {
                    DownloadForegroundService.startResumePending(context.applicationContext)
                }
            } catch (_: Exception) {
                // Swallow so boot broadcast never crashes process startup.
            } finally {
                pendingResult.finish()
            }
        }
    }
}
