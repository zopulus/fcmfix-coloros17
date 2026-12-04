package io.github.zopulus.ffc

import android.content.Context
import android.util.Log
import io.github.zopulus.ffc.util.ConfigSnapshot
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.concurrent.ConcurrentHashMap

internal object ModuleService : XposedServiceHelper.OnServiceListener {
    // Published by the configuration writer and consulted by provider requests.
    @Volatile
    var remoteOnlyEdit: ConfigSnapshot? = null
    val connection = MutableStateFlow<XposedService?>(null)
    val failedHooks = MutableStateFlow<List<String>>(emptyList())
    private val failedHooksByProcess = ConcurrentHashMap<String, List<String>>()
    private var appContext: Context? = null
    private var listenerRegistered = false

    @JvmStatic
    fun reportHookHealth(processName: String?, failures: List<String>?) {
        val scope = processName?.takeIf { it.isNotBlank() } ?: return
        val prefix = if (scope == "android") "system" else scope.substringAfterLast('.')
        val tagged = failures.orEmpty().filter { it.isNotBlank() }.map { "[$prefix] $it" }
        if (tagged.isEmpty()) {
            failedHooksByProcess.remove(scope)
        } else {
            failedHooksByProcess[scope] = tagged
        }
        failedHooks.value = failedHooksByProcess.entries
            .sortedBy { it.key }
            .flatMap { it.value }
    }

    @Synchronized fun bindXposedService(context: Context) {
        appContext = context.applicationContext
        if (listenerRegistered) return
        try {
            XposedServiceHelper.registerListener(this)
            listenerRegistered = true
        } catch (error: Throwable) {
            Log.e("fcmfix", "Could not connect to the Xposed service", error)
        }
    }

    fun scheduleBackgroundSync() {
        appContext?.let { MainActivity.synchronizeConfig(it) }
    }

    override fun onServiceBind(service: XposedService) {
        if (connection.value === service) return
        connection.value = service
        appContext?.let { MainActivity.synchronizeConfig(it, notifyServiceConnected = true) }
    }

    override fun onServiceDied(service: XposedService) {
        connection.compareAndSet(service, null)
    }
}
