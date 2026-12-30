package page.sharath.aato.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppCatalogHelperTest {
    private val sampleApps = listOf(
        SurfaceDriver.AppInfo("com.whatsapp", "WhatsApp"),
        SurfaceDriver.AppInfo("com.whatsapp", "WhatsApp Duplicate"),
        SurfaceDriver.AppInfo("com.whatsapp.w4b", "WhatsApp Business"),
        SurfaceDriver.AppInfo("com.android.settings", "Settings"),
        SurfaceDriver.AppInfo("com.google.android.apps.maps", "Google Maps"),
        SurfaceDriver.AppInfo("com.bank.secret", "Secret Bank"),
    )

    @Test
    fun deduplicatesFiltersBlockedAndSortsAlphabeticallyWhenQueryBlank() {
        val res = AppCatalogHelper.filterAndRank(
            apps = sampleApps,
            query = null,
            isBlocked = { it == "com.bank.secret" },
        )
        assertEquals(
            listOf("Google Maps", "Settings", "WhatsApp", "WhatsApp Business"),
            res.map { it.label },
        )
    }

    @Test
    fun ranksExactPrefixContainsCompactAndPackageMatches() {
        val exact = AppCatalogHelper.filterAndRank(sampleApps, "whatsapp")
        assertEquals(listOf("com.whatsapp", "com.whatsapp.w4b"), exact.map { it.packageName })

        val compact = AppCatalogHelper.filterAndRank(sampleApps, "googlemaps")
        assertEquals(listOf("com.google.android.apps.maps"), compact.map { it.packageName })

        val byPkg = AppCatalogHelper.filterAndRank(sampleApps, "w4b")
        assertEquals(listOf("com.whatsapp.w4b"), byPkg.map { it.packageName })
    }
}
