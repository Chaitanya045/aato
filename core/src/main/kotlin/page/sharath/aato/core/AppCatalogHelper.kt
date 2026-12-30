package page.sharath.aato.core

import java.util.Locale

/**
 * Pure-JVM filtering and ranking helper for installed launchable apps.
 * Used with [AndroidSurfaceDriver]'s in-memory app cache to avoid repeated PackageManager scans.
 */
object AppCatalogHelper {
    private val WHITESPACE_REGEX = Regex("\\s+")

    fun filterAndRank(
        apps: List<SurfaceDriver.AppInfo>,
        query: String?,
        isBlocked: (String) -> Boolean = { false },
    ): List<SurfaceDriver.AppInfo> {
        val allowed = apps
            .asSequence()
            .distinctBy { it.packageName }
            .filter { !isBlocked(it.packageName) }
            .toList()

        if (query.isNullOrBlank()) {
            return allowed.sortedBy { it.label.lowercase(Locale.ROOT) }
        }
        val q = query.trim().lowercase(Locale.ROOT)
        val qCompact = q.replace(WHITESPACE_REGEX, "")
        return allowed.mapNotNull { info ->
            val lbl = info.label.lowercase(Locale.ROOT)
            val lblCompact = lbl.replace(WHITESPACE_REGEX, "")
            val pkg = info.packageName.lowercase(Locale.ROOT)
            val rank = when {
                lbl == q || pkg == q -> 0
                lbl.startsWith(q) -> 1
                lbl.contains(q) -> 2
                qCompact.isNotEmpty() && lblCompact.contains(qCompact) -> 3
                pkg.contains(q) || (qCompact.isNotEmpty() && pkg.contains(qCompact)) -> 4
                else -> -1
            }
            if (rank >= 0) rank to info else null
        }.sortedWith(
            compareBy<Pair<Int, SurfaceDriver.AppInfo>> { it.first }
                .thenBy { it.second.label.length }
                .thenBy { it.second.label.lowercase(Locale.ROOT) },
        ).map { it.second }
    }
}
