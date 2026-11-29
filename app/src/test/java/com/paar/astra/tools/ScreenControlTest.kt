package com.paar.astra.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenControlTest {
    private fun item(label: String, clickable: Boolean = true, editable: Boolean = false) = ScreenItem(label, clickable, editable)

    @Test
    fun normalizeIgnoresCaseNiqqudAndBidiMarks() {
        assertEquals("play now", ScreenMatch.normalize("  PLAY\n  Now "))
        assertEquals("שלום", ScreenMatch.normalize("‏שָׁלוֹם"))
        assertEquals("cafe", ScreenMatch.normalize("Café"))
    }

    @Test
    fun bestPrefersExactThenPrefixThenContains() {
        val items = listOf(item("Playlists"), item("Play all"), item("Play"), item("Display"))
        assertEquals(2, ScreenMatch.best("play", items))
        assertEquals(1, ScreenMatch.best("play a", items))
        assertEquals(3, ScreenMatch.best("ispl", items))
        assertNull(ScreenMatch.best("stop", items))
        assertNull(ScreenMatch.best("  ", items))
    }

    @Test
    fun bestPrefersClickableAndUpperItems() {
        val items = listOf(item("OK", clickable = false), item("OK"), item("OK"))
        assertEquals(1, ScreenMatch.best("ok", items))
        // A short label inside a longer request, as a whole word only.
        assertEquals(1, ScreenMatch.best("press ok please", items))
        assertNull(ScreenMatch.best("bookkeeping", listOf(item("ok"))))
    }

    @Test
    fun bestMatchesHebrew() {
        val items = listOf(item("ביטול"), item("יאללה"), item("עוד אפשרויות"))
        assertEquals(1, ScreenMatch.best("יאללה", items))
        assertEquals(2, ScreenMatch.best("אפשרויות", items))
        assertEquals(1, ScreenMatch.best("תלחצי יאללה", items))
    }

    @Test
    fun visibleLabelsAreDedupedAndCapped() {
        val items = listOf(item("Home"), item("home"), item(" "), item("A\nB")) + (1..100).map { item("Item $it") }
        val labels = ScreenMatch.visibleLabels(items)
        assertEquals(listOf("Home", "A B", "Item 1"), labels.take(3))
        assertEquals(ScreenMatch.MAX_SCREEN_ITEMS, labels.size)
        val long = (1..100).map { item("x".repeat(100) + it) }
        assertTrue(ScreenMatch.visibleLabels(long).sumOf { it.length } <= ScreenMatch.MAX_SCREEN_CHARS)
        assertTrue(ScreenMatch.visibleLabels(listOf(item("y".repeat(500)))).single().length <= 120)
        assertEquals(15, ScreenMatch.visibleLabels(items, maxItems = ScreenMatch.MAX_HINT_LABELS).size)
    }

    @Test
    fun spotifyPicksPlayButtonFirst() {
        val items = listOf(item("Heartbeat", editable = true), item("Heartbeat"), item("Song • Childish Gambino", clickable = true), item("Play"))
        assertEquals(3, SpotifyPick.choose("Heartbeat", items))
        assertEquals(1, SpotifyPick.choose("Heartbeat", listOf(item("הפעל", clickable = false), item("הפעל"))))
    }

    @Test
    fun spotifyPicksSongRowTitle() {
        val items = listOf(
            item("Heartbeat", editable = true),
            item("Top result", clickable = false),
            item("Heartbeat"),
            item("Song • Childish Gambino"),
            item("Heartbeat (Remix)"),
        )
        assertEquals(2, SpotifyPick.choose("Heartbeat", items))
        assertEquals(1, SpotifyPick.choose("לב", listOf(item("לב", editable = true), item("פעימה"), item("שיר • אמן"))))
    }

    @Test
    fun spotifyFallsBackToFirstMatchingResultButNeverTheSearchBox() {
        val items = listOf(item("Heartbeat", editable = true), item("Recent searches", clickable = false), item("Heartbeat Live"))
        assertEquals(2, SpotifyPick.choose("heartbeat", items))
        assertNull(SpotifyPick.choose("heartbeat", listOf(item("Heartbeat", editable = true), item("Browse all"))))
    }

    @Test
    fun wazeGoButton() {
        assertEquals(1, WazePick.goButton(listOf(item("Routes"), item("Go"))))
        assertEquals(0, WazePick.goButton(listOf(item("יאללה"), item("Go", clickable = false))))
        assertEquals(1, WazePick.goButton(listOf(item("Go", editable = true), item("Drive"))))
        assertNull(WazePick.goButton(listOf(item("Google"), item("Going somewhere?"))))
    }

    @Test
    fun navigationLinksAreEncoded() {
        assertEquals("waze://?q=Dizengoff%2050%20Tel%20Aviv&navigate=yes", NavLinks.waze("Dizengoff 50 Tel Aviv", installed = true))
        assertEquals("https://waze.com/ul?q=a%26b%3Dc&navigate=yes", NavLinks.waze("a&b=c", installed = false))
        assertEquals("waze://?q=%D7%97%D7%99%D7%A4%D7%94&navigate=yes", NavLinks.waze("חיפה", installed = true))
        assertEquals("google.navigation:q=Tel%20Aviv&mode=d", NavLinks.googleMaps("Tel Aviv", walking = false))
        assertEquals("google.navigation:q=Home&mode=w", NavLinks.googleMaps("Home", walking = true))
        assertEquals("spotify:search:Heartbeat%20Childish%20Gambino", NavLinks.spotifySearch("Heartbeat Childish Gambino"))
        // Waze's universal link parses back to the same address.
        val parsed = okhttp3.HttpUrl.Companion.run { NavLinks.waze("רחוב הרצל 1, חיפה", installed = false).toHttpUrl() }
        assertEquals("רחוב הרצל 1, חיפה", parsed.queryParameter("q"))
        assertEquals("yes", parsed.queryParameter("navigate"))
    }

    @Test
    fun appGuardProtectsAstraLauncherAndSystemUi() {
        val launchers = setOf("com.android.launcher3", "com.vendor.carhome")
        assertTrue(AppGuard.mayClose("com.spotify.music", "com.paar.astra", launchers))
        assertFalse(AppGuard.mayClose("com.paar.astra", "com.paar.astra", launchers))
        assertFalse(AppGuard.mayClose("com.android.systemui", "com.paar.astra", launchers))
        assertFalse(AppGuard.mayClose("com.vendor.carhome", "com.paar.astra", launchers))
        assertFalse(AppGuard.mayClose("android", "com.paar.astra", launchers))
    }

    @Test
    fun appGuardNeverTapsVehicleControls() {
        assertTrue(AppGuard.mayTap("com.waze"))
        assertTrue(AppGuard.mayTap("com.spotify.music"))
        assertFalse(AppGuard.mayTap(null))
        assertFalse(AppGuard.mayTap("com.android.systemui"))
        assertFalse(AppGuard.mayTap("com.android.car.hvac"))
        assertFalse(AppGuard.mayTap("com.vendor.Climate"))
        assertFalse(AppGuard.mayTap("com.fyt.canbus"))
        assertFalse(AppGuard.mayTap("com.oem.vehicle.settings"))
    }

    @Test
    fun brightnessNeverFullyDark() {
        assertEquals(BrightnessMath.MIN_SETTING, BrightnessMath.toSetting(0))
        assertEquals(255, BrightnessMath.toSetting(100))
        assertEquals(128, BrightnessMath.toSetting(50))
        assertEquals(255, BrightnessMath.toSetting(300))
        assertEquals(100, BrightnessMath.toPercent(255))
        assertEquals(50, BrightnessMath.toPercent(128))
        for (p in 5..100) assertTrue(kotlin.math.abs(BrightnessMath.toPercent(BrightnessMath.toSetting(p)) - p) <= 1)
    }
}
