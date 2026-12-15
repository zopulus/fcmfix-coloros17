package io.github.zopulus.ffc

import io.github.zopulus.ffc.util.ConfigSchema.*
import io.github.zopulus.ffc.util.ConfigSnapshot
import io.github.zopulus.ffc.util.ConfigCodec
import io.github.zopulus.ffc.util.ConfigFile
import io.github.zopulus.ffc.util.ConfigSaveQueue
import io.github.zopulus.ffc.util.ConfigPersistence
import io.github.zopulus.ffc.util.FcmApps
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.github.zopulus.ffc.stats.PushEventStore
import io.github.zopulus.ffc.stats.StatisticsSnapshot
import io.github.zopulus.ffc.stats.observePushStatistics
import io.github.zopulus.ffc.ui.AppIcons
import io.github.zopulus.ffc.ui.AppListRefresh
import io.github.zopulus.ffc.ui.AppUpdateChecker
import io.github.zopulus.ffc.ui.AppUpdateInfo
import io.github.zopulus.ffc.ui.FcmfixInterface
import io.github.zopulus.ffc.ui.InterfaceStyle
import io.github.zopulus.ffc.ui.MainTab
import io.github.zopulus.ffc.ui.UpdateCheckResult
import io.github.zopulus.ffc.util.IceboxUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.text.Collator
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

private const val TAG = "fcmfix-ui"
private const val AMBIENT_REFRESH_RATE_IDLE_MS = 3_000L

internal interface InteractiveRefreshRateHost {
    fun notifyInteractiveMotion()
}

internal fun Context.notifyInteractiveMotionForRefreshRate() {
    var cursor: Context? = this
    while (cursor != null) {
        if (cursor is InteractiveRefreshRateHost) {
            cursor.notifyInteractiveMotion()
            return
        }
        cursor = (cursor as? ContextWrapper)?.baseContext
    }
}

data class FcmfixConfig(
    val allowedPackages: Set<String> = emptySet(),
    val disableAutoCleanNotification: Boolean = false,
    val includeIceBoxDisabledApps: Boolean = false,
    val adaptiveWifiHeartbeat: Boolean = defaultValue(KEY_ADAPTIVE_WIFI_HEARTBEAT),
    val autoAllowNewApps: Boolean = defaultValue(KEY_AUTO_ALLOW_NEW_APPS),
    val installEvents: Set<String> = emptySet()
)

class InstalledApp(val packageName: String, val label: String)

data class FcmfixUiState(
    val config: FcmfixConfig = FcmfixConfig(),
    val xposedConnected: Boolean = false,
    val failedHooks: List<String> = emptyList(),
    val appsLoading: Boolean = true,
    val appsLoadFailed: Boolean = false
)

/** Optimistic configuration and scanned app list survive Activity recreation. */
private object ConfigMemory {
    var latestRevision = 0L
    var editGeneration = 0L
    var initialized = false
    // Accessed only by the serial configuration writer.
    var lastReloadRevision = -1L
    val configRefreshQueued = AtomicBoolean()
    val serviceConnectedPending = AtomicBoolean()
    val mainHandler = Handler(Looper.getMainLooper())
    val state = mutableStateOf(FcmfixUiState())
    val installedApps = mutableStateOf<List<InstalledApp>>(emptyList())
    val statistics = mutableStateOf(StatisticsSnapshot())
    val appListRefresh = AppListRefresh()
    var lastChangedSequence = 0
    var lastLocale: Locale? = null
    var startupUpdateChecked = false
    val isCheckingUpdate = mutableStateOf(false)
    val availableUpdate = mutableStateOf<AppUpdateInfo?>(null)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    var activeToast: Toast? = null

    fun showSingleToast(appContext: Context, text: String) {
        activeToast?.cancel()
        activeToast = Toast.makeText(appContext, text, Toast.LENGTH_SHORT).also(Toast::show)
    }
}

class MainActivity : ComponentActivity(), InteractiveRefreshRateHost {
    private var lastInteractiveUptimeMs = 0L
    private var isTouchActive = false
    private var isPeakRefreshActive = false

    private val idleLtpoReleaseRunnable = object : Runnable {
        override fun run() {
            if (isTouchActive) return
            val elapsed = SystemClock.uptimeMillis() - lastInteractiveUptimeMs
            if (elapsed >= AMBIENT_REFRESH_RATE_IDLE_MS) {
                isPeakRefreshActive = false
                releasePreferredHighRefreshRateForLtpo()
            } else {
                ConfigMemory.mainHandler.postDelayed(this, (AMBIENT_REFRESH_RATE_IDLE_MS - elapsed).coerceAtLeast(100L))
            }
        }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (isPeakRefreshActive) applyPreferredHighRefreshRate()
        }
    }
    private val configObserver = object : ContentObserver(ConfigMemory.mainHandler) {
        override fun onChange(selfChange: Boolean) { synchronizeConfig(applicationContext) }
    }
    private var latestRevision: Long
        get() = ConfigMemory.latestRevision
        set(value) { ConfigMemory.latestRevision = value }
    private var editGeneration: Long
        get() = ConfigMemory.editGeneration
        set(value) { ConfigMemory.editGeneration = value }
    private val uiState = ConfigMemory.state
    private val installedApps = ConfigMemory.installedApps
    private var appsLoadingJob: Job? = null
    private var reconnectRefreshJob: Job? = null
    private val appListRefresh = ConfigMemory.appListRefresh
    private var packageChangesRegistered = false
    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // A replacement also broadcasts removal and addition. Reload after it finishes.
            if ((intent.action == Intent.ACTION_PACKAGE_REMOVED || intent.action == Intent.ACTION_PACKAGE_ADDED)
                && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
            ) return

            val changedPkg = intent.data?.schemeSpecificPart
            IceboxUtils.onPackageChanged(changedPkg)
            appListRefresh.invalidate(changedPkg)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) loadInstalledApps()
        }
    }
    private val launcherIconHidden = mutableStateOf(false)
    private val launcherAliasComponent by lazy {
        ComponentName(packageName, "$packageName.LauncherAlias")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        if (!ConfigMemory.initialized) {
            loadConfigFromLocalFile()
            ConfigMemory.initialized = true
        }
        initializeDefaultConfigIfNeeded()
        contentResolver.registerContentObserver("content://$packageName.provider/config".toUri(), false, configObserver)
        if (uiState.value.config.includeIceBoxDisabledApps) requestIceBoxPermissionIfNeeded()
        ModuleService.bindXposedService(this)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    ModuleService.connection.collect { service ->
                        uiState.value = uiState.value.copy(xposedConnected = service != null)
                        if (service != null) synchronizeConfig(applicationContext)
                    }
                }
                launch {
                    ModuleService.failedHooks.collect { failures ->
                        uiState.value = uiState.value.copy(failedHooks = failures)
                    }
                }
            }
        }

        val statistics = ConfigMemory.statistics
        registerPackageChanges()
        val interfacePreferences = getSharedPreferences("interface", MODE_PRIVATE)
        if (!ConfigMemory.startupUpdateChecked && interfacePreferences.getBoolean("auto_check_update", true)) {
            lifecycleScope.launch {
                delay(1_600L)
                if (!ConfigMemory.startupUpdateChecked && interfacePreferences.getBoolean("auto_check_update", true)) {
                    ConfigMemory.startupUpdateChecked = true
                    checkForAppUpdate(manual = false)
                }
            }
        }
        setContent {
            var style by remember {
                mutableStateOf(InterfaceStyle.fromPreference(interfacePreferences.getString("style", null)))
            }
            var autoCheckUpdate by remember {
                mutableStateOf(interfacePreferences.getBoolean("auto_check_update", true))
            }
            var initialTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
            if (initialTab == MainTab.HOME || initialTab == MainTab.STATISTICS) {
                LaunchedEffect(initialTab) {
                    val details = initialTab == MainTab.STATISTICS
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        applicationContext.observePushStatistics(details) {
                            applicationContext.sendBroadcast(
                                Intent(ACTION_REFRESH_STATISTICS).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                            )
                        }.collect { statistics.value = it }
                    }
                }
            }
            FcmfixInterface(
                style = style,
                initialTab = initialTab,
                onTabChange = { initialTab = it },
                onStyleChange = { selected ->
                    if (selected != style) {
                        interfacePreferences.edit { putString("style", selected.preferenceValue) }
                        initialTab = MainTab.SETTINGS
                        style = selected
                    }
                },
                state = uiState.value,
                apps = installedApps.value,
                statistics = statistics.value,
                versionName = BuildConfig.VERSION_NAME,
                versionCode = BuildConfig.VERSION_CODE,
                launcherIconHidden = launcherIconHidden.value,
                isCheckingUpdate = ConfigMemory.isCheckingUpdate.value,
                autoCheckUpdate = autoCheckUpdate,
                availableUpdate = ConfigMemory.availableUpdate.value,
                onConfigChange = ::updateConfig,
                onLauncherIconHiddenChange = ::setLauncherIconHidden,
                onOpenDiagnostics = ::openGmsDiagnostics,
                onReloadApps = { loadInstalledApps(forceRefresh = true) },
                onReconnectFcm = ::reconnectFcm,
                onClearStatistics = ::clearStatistics,
                onCheckUpdate = { checkForAppUpdate(manual = true) },
                onAutoCheckUpdateChange = { enabled ->
                    autoCheckUpdate = enabled
                    interfacePreferences.edit { putBoolean("auto_check_update", enabled) }
                },
                onDismissUpdate = { ConfigMemory.availableUpdate.value = null },
            )
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        when (ev?.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                isTouchActive = true
                ConfigMemory.mainHandler.removeCallbacks(idleLtpoReleaseRunnable)
                boostPeakRefreshAndScheduleIdle()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isTouchActive = false
                lastInteractiveUptimeMs = SystemClock.uptimeMillis()
                ConfigMemory.mainHandler.removeCallbacks(idleLtpoReleaseRunnable)
                if (isResumedAndActive()) {
                    ConfigMemory.mainHandler.postDelayed(idleLtpoReleaseRunnable, AMBIENT_REFRESH_RATE_IDLE_MS)
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) boostPeakRefreshAndScheduleIdle(forceReassert = true)
    }

    override fun onResume() {
        super.onResume()
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.registerDisplayListener(displayListener, ConfigMemory.mainHandler)
        boostPeakRefreshAndScheduleIdle(forceReassert = true)
        launcherIconHidden.value = packageManager.getComponentEnabledSetting(launcherAliasComponent) ==
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        syncMissedPackageChanges()
        loadInstalledApps()
    }

    override fun onPause() {
        isTouchActive = false
        if (isPeakRefreshActive) releasePreferredHighRefreshRateForLtpo()
        isPeakRefreshActive = false
        ConfigMemory.mainHandler.removeCallbacks(idleLtpoReleaseRunnable)
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)
            ?.unregisterDisplayListener(displayListener)
        super.onPause()
    }

    private fun syncMissedPackageChanges() {
        val locale = Locale.getDefault()
        if (ConfigMemory.lastLocale != locale || !packageChangesRegistered) {
            appListRefresh.invalidate()
            ConfigMemory.lastLocale = locale
        }
        val lastSeq = ConfigMemory.lastChangedSequence
        runCatching {
            val delta = packageManager.getChangedPackages(lastSeq)
            if (delta != null) {
                ConfigMemory.lastChangedSequence = delta.sequenceNumber
                delta.packageNames.forEach { pkg ->
                    IceboxUtils.onPackageChanged(pkg)
                    appListRefresh.invalidate(pkg)
                }
            }
        }.onFailure {
            IceboxUtils.onPackageChanged(null)
            appListRefresh.invalidate()
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
            && !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        ) {
            if (appsLoadingJob?.isActive == true) appListRefresh.invalidate()
            appsLoadingJob?.cancel()
            appsLoadingJob = null
            ConfigMemory.statistics.value = StatisticsSnapshot()
            AppIcons.clear()
        }
    }

    private fun registerPackageChanges() {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        try {
            registerReceiver(packageChangeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            packageChangesRegistered = true
        } catch (error: RuntimeException) {
            Log.w(TAG, "Package-change monitoring unavailable; refreshing on resume", error)
        }
    }

    override fun onDestroy() {
        ConfigMemory.mainHandler.removeCallbacks(idleLtpoReleaseRunnable)
        if (appsLoadingJob?.isActive == true) appListRefresh.invalidate()
        if (packageChangesRegistered) unregisterReceiver(packageChangeReceiver)
        contentResolver.unregisterContentObserver(configObserver)
        super.onDestroy()
    }

    private fun setLauncherIconHidden(hidden: Boolean) {
        try {
            packageManager.setComponentEnabledSetting(
                launcherAliasComponent,
                if (hidden) PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                else PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            launcherIconHidden.value = hidden
        } catch (error: Throwable) {
            showSingleToast(getString(R.string.settings_launcher_toggle_failed))
            Log.e(TAG, "Could not change launcher icon visibility", error)
        }
    }

    private fun requestIceBoxPermissionIfNeeded() {
        try {
            if (!IceboxUtils.isIceBoxInstalled(this)) return
            if (ContextCompat.checkSelfPermission(this, IceboxUtils.SDK_PERMISSION)
                != PackageManager.PERMISSION_GRANTED
            ) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(IceboxUtils.SDK_PERMISSION),
                    IceboxUtils.REQUEST_CODE
                )
            }
        } catch (error: Throwable) {
            Log.w(TAG, "Icebox permission request unavailable", error)
        }
    }

    private fun initializeDefaultConfigIfNeeded() {
        val appContext = applicationContext
        // Queue before service synchronization and user edits. Revision zero allows
        // any newer remote configuration to replace the initial defaults.
        ConfigSaveQueue.submit {
            try {
                if (ConfigFile.initializeIfMissing(appContext, FcmfixConfig().toJson()
                        .put("revision", 0L).put("bootstrapDefaults", true))) {
                    appContext.sendBroadcast(
                        Intent(ACTION_UPDATE_CONFIG).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                    )
                }
            } catch (error: Exception) {
                Log.e(TAG, "Could not initialize default configuration", error)
                ConfigMemory.mainHandler.post {
                    showSingleToast(appContext.getString(R.string.settings_default_save_failed))
                }
            }
        }
    }

    private fun updateConfig(config: FcmfixConfig) {
        val previous = uiState.value.config
        if (config == previous) return
        if (config.includeIceBoxDisabledApps && !previous.includeIceBoxDisabledApps) requestIceBoxPermissionIfNeeded()
        editGeneration++
        val generation = editGeneration
        latestRevision = maxOf(latestRevision + 1, System.currentTimeMillis())
        val revision = latestRevision
        uiState.value = uiState.value.copy(config = config)
        val appContext = applicationContext
        val local = localStore(appContext)
        ConfigSaveQueue.submit {
            val result = runCatching {
                ConfigPersistence.save(
                    local, RemoteConfigStore(ModuleService.connection.value), previous.toJson(), config.toJson(),
                    revision, System.currentTimeMillis(), ModuleService.remoteOnlyEdit?.let(ConfigCodec::toJson)
                )
            }.onFailure { Log.e(TAG, "Could not prepare configuration save", it) }.getOrNull()
            result?.localFailure?.let { Log.w(TAG, "Local configuration save failed", it) }
            if (result == null || !result.localSaved && !result.remoteSaved) {
                ConfigMemory.mainHandler.post {
                    showSingleToast(appContext.getString(R.string.settings_save_failed))
                    if (generation == ConfigMemory.editGeneration) {
                        ConfigMemory.state.value = ConfigMemory.state.value.copy(config = previous)
                        synchronizeConfig(appContext)
                    }
                }
            } else {
                val saved = result.config
                val snapshot = ConfigCodec.fromJson(saved)
                ModuleService.remoteOnlyEdit = if (result.localSaved) null else snapshot
                val persistedConfig = configFromSnapshot(snapshot)
                val persistedRevision = saved.getLong("revision")
                ConfigMemory.mainHandler.post {
                    ConfigMemory.latestRevision = maxOf(ConfigMemory.latestRevision, persistedRevision)
                    if (generation == ConfigMemory.editGeneration) {
                        ConfigMemory.state.value = ConfigMemory.state.value.copy(config = persistedConfig)
                    }
                }
                appContext.sendBroadcast(
                    Intent(ACTION_UPDATE_CONFIG).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                )
                ConfigMemory.lastReloadRevision = persistedRevision
            }
        }
    }

    companion object {
        private fun localStore(appContext: Context) = object : ConfigPersistence.Store {
            override fun read(): JSONObject = ConfigFile.read(appContext)
            override fun write(json: JSONObject) { ConfigFile.write(appContext, json) }
        }

        private fun configFromSnapshot(snapshot: ConfigSnapshot) = FcmfixConfig(
            allowedPackages = snapshot.allowList.toSet(),
            disableAutoCleanNotification = snapshot.options.getValue(KEY_DISABLE_AUTO_CLEAN_NOTIFICATION),
            includeIceBoxDisabledApps = snapshot.options.getValue(KEY_INCLUDE_ICEBOX_DISABLED_APP),
            adaptiveWifiHeartbeat = snapshot.options.getValue(KEY_ADAPTIVE_WIFI_HEARTBEAT),
            autoAllowNewApps = snapshot.options.getValue(KEY_AUTO_ALLOW_NEW_APPS),
            installEvents = snapshot.installEvents.toSet()
        )

        internal fun synchronizeConfig(appContext: Context, notifyServiceConnected: Boolean = false) {
            if (notifyServiceConnected) ConfigMemory.serviceConnectedPending.set(true)
            if (!ConfigMemory.configRefreshQueued.compareAndSet(false, true)) return
            val generation = ConfigMemory.editGeneration
            val local = localStore(appContext)
            ConfigSaveQueue.submit {
                // Coalesce waiting reads, but allow a new refresh once this read starts.
                ConfigMemory.configRefreshQueued.set(false)
                val serviceConnected = ConfigMemory.serviceConnectedPending.getAndSet(false)
                try {
                    // Read when this queued task actually executes, after earlier edits finish.
                    val service = ModuleService.connection.value
                    val remote = RemoteConfigStore(service)
                    val memory = ModuleService.remoteOnlyEdit?.let(ConfigCodec::toJson)
                    val saved = ConfigPersistence.synchronize(local, remote, memory, System.currentTimeMillis())
                    if (saved != null) {
                        val snapshot = ConfigCodec.fromJson(saved)
                        val config = configFromSnapshot(snapshot)
                        if (serviceConnected || remote.changed || snapshot.revision != ConfigMemory.lastReloadRevision) {
                            appContext.sendBroadcast(
                                Intent(ACTION_UPDATE_CONFIG)
                                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                                    .apply { if (serviceConnected) putExtra(EXTRA_SERVICE_CONNECTED, true) }
                            )
                            ConfigMemory.lastReloadRevision = snapshot.revision
                        }
                        ConfigMemory.mainHandler.post {
                            if (generation == ConfigMemory.editGeneration) {
                                ConfigMemory.latestRevision = maxOf(ConfigMemory.latestRevision, snapshot.revision)
                                ConfigMemory.state.value = ConfigMemory.state.value.copy(config = config)
                            }
                        }
                    } else if (serviceConnected) {
                        appContext.sendBroadcast(
                            Intent(ACTION_UPDATE_CONFIG)
                                .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                                .putExtra(EXTRA_SERVICE_CONNECTED, true)
                        )
                    }
                } catch (error: Throwable) { Log.w(TAG, "Config synchronization unavailable", error) }
            }
        }
    }

    private fun loadConfigFromLocalFile() {
        try {
            val json = ConfigFile.read(this)
            val config = configFromSnapshot(ConfigCodec.fromJson(json))
            latestRevision = json.optLong("revision", 0)
            ConfigMemory.lastReloadRevision = latestRevision
            uiState.value = uiState.value.copy(config = config)
        } catch (error: Throwable) {
            Log.i(TAG, "Using default configuration", error)
        }
    }

    private fun loadInstalledApps(forceRefresh: Boolean = false) {
        if (forceRefresh || uiState.value.appsLoadFailed) appListRefresh.invalidate()
        if (appsLoadingJob?.isActive == true) return
        val first = appListRefresh.take() ?: return

        uiState.value = uiState.value.copy(appsLoading = true, appsLoadFailed = false)
        appsLoadingJob = lifecycleScope.launch {
            var request: AppListRefresh.Request? = first
            while (request != null) {
                val scan = request
                val previous = installedApps.value
                val result = withContext(Dispatchers.IO) {
                    runCatching { queryInstalledApps(scan, previous) }
                }
                request = if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    appListRefresh.take()?.let { if (result.isFailure) AppListRefresh.Request.All else it }
                } else null

                result.onSuccess { apps -> installedApps.value = apps }
                    .onFailure { error -> Log.e(TAG, "Could not read installed applications", error) }
                uiState.value = uiState.value.copy(
                    appsLoading = request != null,
                    appsLoadFailed = request == null && result.isFailure,
                )
            }
        }
    }

    private fun FcmfixConfig.toJson() = JSONObject()
        .put("allowList", JSONArray(allowedPackages.sorted()))
        .put(KEY_INSTALL_EVENTS, JSONArray(installEvents.toList()))
        .put(KEY_AUTO_ALLOW_NEW_APPS, autoAllowNewApps)
        .put(KEY_DISABLE_AUTO_CLEAN_NOTIFICATION, disableAutoCleanNotification)
        .put(KEY_INCLUDE_ICEBOX_DISABLED_APP, includeIceBoxDisabledApps)
        .put(KEY_ADAPTIVE_WIFI_HEARTBEAT, adaptiveWifiHeartbeat)

    private fun queryInstalledApps(request: AppListRefresh.Request, previous: List<InstalledApp>): List<InstalledApp> {
        val apps = when (request) {
            AppListRefresh.Request.All -> FcmApps.queryInstalledFcmApps(packageManager).values.map(::readApp)
            is AppListRefresh.Request.Changed -> {
                val updated = previous.filterNotTo(mutableListOf()) { it.packageName in request.packages }
                for (name in request.packages) {
                    FcmApps.findInstalledFcmApp(packageManager, name)?.let { updated.add(readApp(it)) }
                }
                updated
            }
        }
        val collator = Collator.getInstance(Locale.getDefault())
        return apps.sortedWith(compareBy(collator, InstalledApp::label).thenBy(InstalledApp::packageName))
    }

    private fun readApp(app: ApplicationInfo): InstalledApp {
        val label = try {
            app.loadLabel(packageManager).toString()
        } catch (_: RuntimeException) {
            app.packageName
        }
        return InstalledApp(app.packageName, label)
    }

    private fun openGmsDiagnostics() {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            component = ComponentName(
                "com.google.android.gms",
                "com.google.android.gms.gcm.GcmDiagnostics"
            )
            setPackage("com.google.android.gms")
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        try {
            startActivity(intent)
        } catch (error: Throwable) {
            showSingleToast(getString(R.string.home_diagnostics_unavailable))
            Log.w(TAG, "GMS diagnostics activity unavailable", error)
        }
    }

    private fun reconnectFcm() {
        val appContext = applicationContext
        appContext.sendOrderedBroadcast(
            Intent(ACTION_RECONNECT_FCM).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY),
            "$packageName.permission.CONFIG",
            object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (resultCode == RESULT_OK) return
                    // Fallback when APK was updated without rebooting yet.
                    for (action in arrayOf(
                        "com.google.android.intent.action.GCM_RECONNECT",
                        "com.google.android.gms.gcm.ACTION_HEARTBEAT_NOW",
                    )) {
                        runCatching {
                            appContext.sendBroadcast(
                                Intent(action)
                                    .setPackage("com.google.android.gms")
                                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                            )
                        }
                    }
                    reconnectRefreshJob?.cancel()
                    reconnectRefreshJob = lifecycleScope.launch {
                        delay(800L)
                        appContext.sendBroadcast(
                            Intent(ACTION_REFRESH_STATISTICS).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                        )
                        delay(2_200L)
                        appContext.sendBroadcast(
                            Intent(ACTION_REFRESH_STATISTICS).addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                        )
                    }
                }
            },
            ConfigMemory.mainHandler,
            RESULT_CANCELED,
            null,
            null,
        )
    }

    private fun clearStatistics() {
        val appContext = applicationContext
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { PushEventStore.get(appContext).clear() }
            } catch (error: android.database.SQLException) {
                Log.w(TAG, "Could not clear statistics", error)
                showSingleToast(getString(R.string.stats_clear_failed))
                return@launch
            }
            appContext.sendBroadcast(
                Intent(ACTION_REFRESH_STATISTICS)
                    .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY)
                    .putExtra("resetCache", true)
            )
            showSingleToast(getString(R.string.stats_cleared))
        }
    }

    private fun checkForAppUpdate(manual: Boolean) {
        if (ConfigMemory.isCheckingUpdate.value) return
        ConfigMemory.isCheckingUpdate.value = true
        val appContext = applicationContext
        ConfigMemory.appScope.launch {
            val result = try {
                AppUpdateChecker.checkLatestRelease()
            } finally {
                ConfigMemory.isCheckingUpdate.value = false
            }
            when (result) {
                is UpdateCheckResult.UpdateAvailable -> ConfigMemory.availableUpdate.value = result.info
                UpdateCheckResult.UpToDate -> if (manual) {
                    ConfigMemory.showSingleToast(appContext, appContext.getString(R.string.about_up_to_date))
                }
                UpdateCheckResult.NoReleaseYet -> if (manual) {
                    ConfigMemory.showSingleToast(appContext, appContext.getString(R.string.about_no_release))
                }
                is UpdateCheckResult.Failed -> if (manual) {
                    ConfigMemory.showSingleToast(appContext, appContext.getString(R.string.about_check_failed, result.message))
                }
            }
        }
    }

    private fun showSingleToast(text: String) {
        ConfigMemory.showSingleToast(applicationContext, text)
    }

    private fun isResumedAndActive(): Boolean =
        !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    override fun notifyInteractiveMotion() {
        boostPeakRefreshAndScheduleIdle()
    }

    private fun boostPeakRefreshAndScheduleIdle(forceReassert: Boolean = false) {
        if (!isResumedAndActive()) return
        val now = SystemClock.uptimeMillis()
        lastInteractiveUptimeMs = now
        if (!isPeakRefreshActive || forceReassert) {
            isPeakRefreshActive = true
            applyPreferredHighRefreshRate()
        }
        if (!isTouchActive && !ConfigMemory.mainHandler.hasCallbacks(idleLtpoReleaseRunnable)) {
            ConfigMemory.mainHandler.postDelayed(idleLtpoReleaseRunnable, AMBIENT_REFRESH_RATE_IDLE_MS)
        }
    }

    private fun releasePreferredHighRefreshRateForLtpo() {
        if (isFinishing || isDestroyed) return
        val attrs = window.attributes
        if (attrs.preferredRefreshRate != 0f || attrs.preferredDisplayModeId != 0) {
            attrs.preferredRefreshRate = 0f
            attrs.preferredDisplayModeId = 0
            window.attributes = attrs
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.decorView.applyFrameRateRecursive(View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT)
        }
    }

    private fun applyPreferredHighRefreshRate() {
        val dm = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = window.decorView.display ?: dm?.getDisplay(Display.DEFAULT_DISPLAY)
        val currentMode = display?.mode
        val allModes = display?.supportedModes
        var maxRateSameRes = 0f
        var bestModeSameRes: Display.Mode? = null
        var maxRateAny = 0f
        var bestModeAny: Display.Mode? = null
        if (!allModes.isNullOrEmpty()) {
            val w = currentMode?.physicalWidth ?: -1
            val h = currentMode?.physicalHeight ?: -1
            for (mode in allModes) {
                val rate = mode.refreshRate
                if (!rate.isFinite() || rate <= 0f) continue
                if (rate > maxRateAny) {
                    maxRateAny = rate
                    bestModeAny = mode
                }
                if (w > 0 && h > 0 && mode.physicalWidth == w && mode.physicalHeight == h && rate > maxRateSameRes) {
                    maxRateSameRes = rate
                    bestModeSameRes = mode
                }
            }
        }
        val chosen = bestModeSameRes ?: bestModeAny
        val rate = chosen?.refreshRate ?: display?.refreshRate?.takeIf { it.isFinite() && it > 0f } ?: 0f
        val modeId = chosen?.modeId ?: 0
        val attrs = window.attributes
        if (attrs.preferredRefreshRate != rate || attrs.preferredDisplayModeId != modeId) {
            attrs.preferredRefreshRate = rate
            attrs.preferredDisplayModeId = modeId
            window.attributes = attrs
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            window.decorView.applyFrameRateRecursive(
                if (rate > 0f) rate else View.REQUESTED_FRAME_RATE_CATEGORY_HIGH
            )
        }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
    private fun View.applyFrameRateRecursive(targetFrameRate: Float) {
        val current = requestedFrameRate
        if (current != targetFrameRate && !(current.isNaN() && targetFrameRate.isNaN())) {
            requestedFrameRate = targetFrameRate
        }
        if (this is ViewGroup) {
            for (i in 0 until childCount) {
                getChildAt(i)?.applyFrameRateRecursive(targetFrameRate)
            }
        }
    }
}
