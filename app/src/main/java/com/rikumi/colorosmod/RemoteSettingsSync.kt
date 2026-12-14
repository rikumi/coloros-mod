package com.rikumi.colorosmod

import android.content.Context
import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

object RemoteSettingsSync {
    private const val TAG = "ColorOSMod"
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "colorosmod-remote-settings").apply { isDaemon = true }
    }
    private val queued = AtomicBoolean(false)
    private val providerListenerRegistered = AtomicBoolean(false)

    @JvmStatic
    fun ensureRegistered(context: Context) {
        val appContext = context.applicationContext ?: context
        if (MainActivity.xposedServices.isNotEmpty()) {
            scheduleSync(appContext)
            return
        }
        if (!providerListenerRegistered.compareAndSet(false, true)) return
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    MainActivity.xposedServices.add(service)
                    scheduleSync(appContext, service)
                }

                override fun onServiceDied(service: XposedService) {
                    MainActivity.xposedServices.remove(service)
                }
            })
        }.onFailure {
            providerListenerRegistered.set(false)
            Log.w(TAG, "RemoteSettingsSync registerListener failed: $it")
        }
    }

    @JvmStatic
    fun scheduleSync(context: Context) {
        val appContext = context.applicationContext ?: context
        if (MainActivity.xposedServices.isEmpty()) return
        if (!queued.compareAndSet(false, true)) return
        executor.execute {
            queued.set(false)
            val snapshot = SettingsProvider.readCurrentSnapshot(appContext) ?: return@execute
            for (service in MainActivity.xposedServices) {
                syncSnapshot(service, snapshot)
            }
        }
    }

    @JvmStatic
    fun scheduleSync(context: Context, service: XposedService) {
        val appContext = context.applicationContext ?: context
        executor.execute {
            val snapshot = SettingsProvider.readCurrentSnapshot(appContext) ?: return@execute
            syncSnapshot(service, snapshot)
        }
    }

    private fun syncSnapshot(service: XposedService, snapshot: Map<String, Int>) {
        runCatching {
            val remote = service.getRemotePreferences(SettingsProvider.PREF_NAME)
            val existing = remote.all
            if (snapshotsEqual(existing, snapshot)) return
            val editor = remote.edit().clear()
            for ((key, value) in snapshot) {
                editor.putInt(key, value)
            }
            if (!editor.commit()) {
                Log.w(TAG, "RemoteSettingsSync commit returned false")
            }
        }.onFailure {
            Log.w(TAG, "RemoteSettingsSync failed: $it")
        }
    }

    internal fun snapshotsEqual(existing: Map<String, *>?, snapshot: Map<String, Int>): Boolean {
        if (existing == null || existing.size != snapshot.size) return false
        for ((key, value) in snapshot) {
            val raw = existing[key]
            val existingInt = when (raw) {
                is Number -> raw.toInt()
                is Boolean -> if (raw) 1 else 0
                else -> return false
            }
            if (existingInt != value) return false
        }
        return true
    }
}
