package io.github.zopulus.ffc.ui

internal enum class AppFilter { ALL, ALLOWED, DISABLED }

/** Freeze grouping for a visit, and filter membership until the next selection. */
internal class AppListSnapshot(private val allowed: Set<String>) {
    fun includes(packageName: String, filter: AppFilter): Boolean = when (filter) {
        AppFilter.ALL -> true
        AppFilter.ALLOWED -> packageName in allowed
        AppFilter.DISABLED -> packageName !in allowed
    }

    /** Keep the caller's locale-aware name order within each group in a single pass. */
    fun <T> groupedAndFiltered(
        apps: List<T>,
        filterSnapshot: AppListSnapshot,
        filter: AppFilter,
        packageName: (T) -> String,
    ): List<T> {
        if (apps.isEmpty()) return emptyList()
        return buildList(apps.size) {
            for (app in apps) {
                val pkg = packageName(app)
                if (pkg in allowed && filterSnapshot.includes(pkg, filter)) add(app)
            }
            for (app in apps) {
                val pkg = packageName(app)
                if (pkg !in allowed && filterSnapshot.includes(pkg, filter)) add(app)
            }
        }
    }
}

/** Follow initial/external loads until the user edits this visit; preserve positions afterward. */
internal class AppListSession {
    data class Snapshots(val order: AppListSnapshot, val filter: AppListSnapshot)
    private var userEdited = false
    private var ordering: AppListSnapshot? = null
    private var filtering: AppListSnapshot? = null
    private var cachedSnapshots: Snapshots? = null
    private var lastAllowed: Set<String>? = null
    private var lastFilter: AppFilter? = null

    fun onUserEdit() { userEdited = true }

    fun snapshots(allowed: Set<String>, filter: AppFilter): Snapshots {
        val loaded = ordering == null || !userEdited && lastAllowed != allowed
        val filterChanged = loaded || filtering == null || lastFilter != filter
        if (!loaded && !filterChanged) {
            cachedSnapshots?.let { return it }
        }
        val snapshot = if (loaded || filterChanged) AppListSnapshot(allowed.toSet()) else null
        if (loaded) {
            lastAllowed = allowed
            ordering = snapshot
        }
        if (filterChanged) {
            filtering = snapshot
            lastFilter = filter
        }
        return Snapshots(requireNotNull(ordering), requireNotNull(filtering)).also {
            cachedSnapshots = it
        }
    }
}
