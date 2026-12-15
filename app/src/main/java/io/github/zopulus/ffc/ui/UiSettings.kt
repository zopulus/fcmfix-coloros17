package io.github.zopulus.ffc.ui

import android.os.Build
import android.system.Os
import android.system.OsConstants
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.github.zopulus.ffc.FcmfixConfig
import io.github.zopulus.ffc.InstalledApp
import io.github.zopulus.ffc.R
import androidx.compose.ui.res.stringResource

internal enum class InterfaceStyle(val preferenceValue: String, val title: Int) {
    COUI("coui", R.string.settings_style_coui),
    MD3("md3", R.string.settings_style_md3);

    companion object {
        fun fromPreference(value: String?): InterfaceStyle =
            entries.firstOrNull { it.preferenceValue == value } ?: COUI
    }
}

internal enum class MainTab(@StringRes val title: Int) {
    HOME(R.string.nav_home),
    STATISTICS(R.string.nav_statistics),
    APPS(R.string.nav_apps),
    SETTINGS(R.string.nav_settings)
}

internal data class SettingGroup(
    val title: Int,
    val items: List<SettingEntry>,
    val includeInterfaceStyle: Boolean = false,
)

internal data class SettingEntry(
    @DrawableRes val icon: Int,
    val title: Int,
    val summary: Int,
    val checked: Boolean,
    val onCheckedChange: (Boolean) -> Unit,
    val infoTopic: InfoTopic? = null,
)

internal enum class SettingConfirmation(
    val title: Int,
    val message: Int,
    val action: Int
) {
    HIDE_ICON(R.string.settings_hide_confirm, R.string.settings_hide_confirm_hint, R.string.action_hide);

    fun confirm(onLauncherIconHiddenChange: (Boolean) -> Unit) {
        when (this) {
            HIDE_ICON -> onLauncherIconHiddenChange(true)
        }
    }
}

internal fun settingsGroups(
    config: FcmfixConfig,
    launcherIconHidden: Boolean,
    onConfigChange: (FcmfixConfig) -> Unit,
    onLauncherIconHiddenChange: (Boolean) -> Unit,
    onConfirm: (SettingConfirmation) -> Unit
): List<SettingGroup> = listOf(
    SettingGroup(R.string.settings_notifications, listOf(
        SettingEntry(
            R.drawable.ic_shield, R.string.settings_new_apps, R.string.settings_new_apps_hint,
            checked = config.autoAllowNewApps,
            onCheckedChange = { onConfigChange(config.copy(autoAllowNewApps = it)) }
        ),
        SettingEntry(
            R.drawable.ic_notifications_active, R.string.settings_keep_notifications,
            R.string.settings_keep_notifications_hint,
            checked = config.disableAutoCleanNotification,
            onCheckedChange = { onConfigChange(config.copy(disableAutoCleanNotification = it)) }
        ),
        SettingEntry(
            R.drawable.ic_ac_unit, R.string.settings_frozen, R.string.settings_frozen_hint,
            checked = config.includeIceBoxDisabledApps,
            onCheckedChange = { onConfigChange(config.copy(includeIceBoxDisabledApps = it)) }
        ),
        SettingEntry(
            R.drawable.ic_wifi_heartbeat, R.string.settings_wifi_heartbeat, R.string.settings_wifi_heartbeat_hint,
            checked = config.adaptiveWifiHeartbeat,
            onCheckedChange = { onConfigChange(config.copy(adaptiveWifiHeartbeat = it)) },
            infoTopic = InfoTopic.WIFI_HEARTBEAT,
        )
    )),
    SettingGroup(
        title = R.string.settings_other,
        items = listOf(
            SettingEntry(
                R.drawable.ic_visibility_off, R.string.settings_hide_launcher, R.string.settings_hide_launcher_hint,
                checked = launcherIconHidden,
                onCheckedChange = { hidden ->
                    if (hidden) onConfirm(SettingConfirmation.HIDE_ICON) else onLauncherIconHiddenChange(false)
                }
            )
        ),
        includeInterfaceStyle = true,
    )
)

@Composable
internal fun rememberAllowedCount(apps: List<InstalledApp>, allowed: Set<String>): Int =
    remember(apps, allowed) { apps.count { it.packageName in allowed } }

internal data class SystemSummary(
    val systemVersion: String,
    val device: String,
    val architecture: String,
)

private val cachedDeviceName: String by lazy {
    val manufacturer = Build.MANUFACTURER.orEmpty().trim()
    val model = Build.MODEL.orEmpty().trim()
    if (model.startsWith(manufacturer, ignoreCase = true)) model
    else listOf(manufacturer, model).filter(String::isNotBlank).joinToString(" ")
}

private val cachedPageSizeKb: Long? by lazy {
    runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrNull()?.takeIf { it > 0 }?.div(1024)
}

@Composable
internal fun rememberSystemSummary(): SystemSummary {
    val unknown = stringResource(R.string.home_unknown)
    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: unknown
    val pageSizeKb = cachedPageSizeKb
    val architecture = if (pageSizeKb != null) {
        stringResource(R.string.home_abi_page_size, abi, pageSizeKb)
    } else {
        abi
    }
    return SystemSummary(
        systemVersion = stringResource(R.string.home_android_version, Build.VERSION.RELEASE, Build.VERSION.SDK_INT),
        device = cachedDeviceName.ifBlank { unknown },
        architecture = architecture,
    )
}

@Composable
internal fun visibleApps(
    apps: List<InstalledApp>,
    session: AppListSession,
    allowed: Set<String>,
    selectedFilter: AppFilter
): List<InstalledApp> {
    val (order, filter) = session.snapshots(allowed, selectedFilter)
    return remember(apps, order, filter, selectedFilter) {
        order.groupedAndFiltered(apps, filter, selectedFilter, InstalledApp::packageName)
    }
}

internal fun List<InstalledApp>.searchApps(query: String): List<InstalledApp> =
    if (query.isBlank()) this else filter {
        it.label.contains(query, ignoreCase = true) || it.packageName.contains(query, ignoreCase = true)
    }

internal fun FcmfixConfig.allowApps(apps: List<InstalledApp>): FcmfixConfig =
    copy(allowedPackages = allowedPackages + apps.map(InstalledApp::packageName))

internal fun FcmfixConfig.setAppAllowed(packageName: String, allowed: Boolean): FcmfixConfig =
    copy(allowedPackages = if (allowed) allowedPackages + packageName else allowedPackages - packageName)

internal data class EmptyAppsMessage(
    @StringRes val title: Int,
    @StringRes val hint: Int,
    val canReload: Boolean = false,
)

internal fun emptyAppsMessage(loadFailed: Boolean, hasQuery: Boolean, filter: AppFilter): EmptyAppsMessage =
    when {
        loadFailed -> EmptyAppsMessage(R.string.apps_load_failed, R.string.apps_load_failed_hint, canReload = true)
        hasQuery -> EmptyAppsMessage(R.string.apps_search_empty, R.string.apps_search_hint)
        filter == AppFilter.ALLOWED -> EmptyAppsMessage(R.string.apps_allowed_empty, R.string.apps_allowed_hint)
        filter == AppFilter.DISABLED -> EmptyAppsMessage(R.string.apps_disabled_empty, R.string.apps_disabled_hint)
        else -> EmptyAppsMessage(R.string.apps_all_empty, R.string.apps_all_hint, canReload = true)
    }

@Composable
internal fun appFilterLabel(filter: AppFilter): String = stringResource(when (filter) {
    AppFilter.ALL -> R.string.apps_all
    AppFilter.ALLOWED -> R.string.apps_allowed
    AppFilter.DISABLED -> R.string.apps_disabled
})
