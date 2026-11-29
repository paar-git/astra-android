package com.paar.astra.tools

import java.net.URLEncoder
import java.text.Normalizer
import java.util.Locale

/**
 * One visible label on the foreground screen as the accessibility service sees it. Pure data so
 * the matching rules below are unit-tested without Android.
 */
data class ScreenItem(
    val label: String,
    /** The node itself or one of its ancestors can be clicked. */
    val clickable: Boolean,
    /** A text field (e.g. the search box): never a "result" to tap. */
    val editable: Boolean = false,
)

/** Matching rules for tap_text, screen_text and the Spotify/Waze helpers. */
object ScreenMatch {
    const val MAX_SCREEN_ITEMS = 60
    const val MAX_SCREEN_CHARS = 4096
    const val MAX_HINT_LABELS = 15
    private const val MAX_LABEL_CHARS = 120

    /** Lower-case, no Hebrew niqqud / Latin accents, collapsed whitespace, no bidi marks. */
    fun normalize(s: String): String {
        val decomposed = Normalizer.normalize(s, Normalizer.Form.NFD)
        return decomposed
            .replace(COMBINING, "")
            .replace(BIDI, "")
            .lowercase(Locale.ROOT)
            .replace(SPACES, " ")
            .trim()
    }

    /**
     * Index of the best item for [query]: exact label, then label starting with it, then label
     * containing it, then a short label the query contains (e.g. "press OK" -> "OK").
     * Clickable items win over plain text at the same rank; ties go to the earlier (upper) item.
     */
    fun best(query: String, items: List<ScreenItem>): Int? {
        val q = normalize(query)
        if (q.isEmpty()) return null
        fun rank(item: ScreenItem): Int? {
            val l = normalize(item.label)
            if (l.isEmpty()) return null
            val base = when {
                l == q -> 0
                l.startsWith(q) -> 2
                l.contains(q) -> 4
                l.length >= 2 && Regex("(?U)(^|\\W)" +Regex.escape(l) + "($|\\W)").containsMatchIn(q) -> 6
                else -> return null
            }
            return base + if (item.clickable) 0 else 1
        }
        return items.indices.mapNotNull { i -> rank(items[i])?.let { i to it } }.minByOrNull { it.second }?.first
    }

    /** Deduplicated labels in screen order, capped at [maxItems] and [maxChars] in total. */
    fun visibleLabels(items: List<ScreenItem>, maxItems: Int = MAX_SCREEN_ITEMS, maxChars: Int = MAX_SCREEN_CHARS): List<String> {
        val seen = HashSet<String>()
        val out = ArrayList<String>()
        var total = 0
        for (item in items) {
            val label = item.label.replace(SPACES, " ").trim().let { if (it.length > MAX_LABEL_CHARS) it.take(MAX_LABEL_CHARS - 1) + "…" else it }
            if (label.isEmpty() || !seen.add(normalize(label))) continue
            if (out.size >= maxItems || total + label.length > maxChars) break
            out += label
            total += label.length + 3 // " | " separator
        }
        return out
    }

    private val COMBINING = Regex("\\p{Mn}+")
    private val BIDI = Regex("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069]")
    private val SPACES = Regex("\\s+")
}

/** What the Spotify fallback taps on the search results screen. */
object SpotifyPick {
    private val PLAY = listOf("play", "הפעל", "הפעלה", "נגן")
    private val SONG_MARKERS = listOf("song", "שיר")

    /**
     * 1. a "Play" / "הפעל" button, 2. a row marked as a song ("Song • Artist") — its title is the
     * item just before the marker, 3. the first non-editable item that contains the query.
     */
    fun choose(query: String, items: List<ScreenItem>): Int? {
        val play = items.indexOfFirst { item ->
            val l = ScreenMatch.normalize(item.label)
            item.clickable && !item.editable && PLAY.any { l == it || l.startsWith("$it ") }
        }
        if (play >= 0) return play
        val song = items.indexOfFirst { item ->
            val l = ScreenMatch.normalize(item.label)
            !item.editable && SONG_MARKERS.any { l == it || l.startsWith("$it •") || l.startsWith("$it ·") || l.startsWith("$it -") }
        }
        if (song >= 0) return if (song > 0 && !items[song - 1].editable) song - 1 else song
        val q = ScreenMatch.normalize(query)
        val hit = items.indexOfFirst { !it.editable && q.isNotEmpty() && ScreenMatch.normalize(it.label).contains(q) }
        return hit.takeIf { it >= 0 }
    }
}

/** Waze's own confirmation buttons for starting a route. */
object WazePick {
    private val GO = listOf("go", "go now", "drive", "start", "יאללה", "סע", "נסיעה", "יוצאים", "צא לדרך", "התחל")

    fun goButton(items: List<ScreenItem>): Int? =
        items.indexOfFirst { item -> item.clickable && !item.editable && ScreenMatch.normalize(item.label) in GO }.takeIf { it >= 0 }
}

/** Deep links for the navigation apps (pure, so encoding is unit-tested). */
object NavLinks {
    fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** waze:// when Waze is installed (opens it directly), the universal https link otherwise. */
    fun waze(destination: String, installed: Boolean): String =
        (if (installed) "waze://" else "https://waze.com/ul") + "?q=" + encode(destination) + "&navigate=yes"

    fun googleMaps(destination: String, walking: Boolean): String =
        "google.navigation:q=" + encode(destination) + "&mode=" + if (walking) "w" else "d"

    fun spotifySearch(query: String): String = "spotify:search:" + encode(query)
}

/** Apps Astra must never close or tap inside. */
object AppGuard {
    private const val SYSTEM_UI = "com.android.systemui"
    private val VEHICLE_HINTS = listOf("hvac", "climate", "aircon", "canbus", "can_bus", "vehicle", "carcontrol", "car.control")

    /** close_app refuses Astra herself, system UI, the Android core and any launcher. */
    fun mayClose(pkg: String, ownPackage: String, launchers: Set<String>): Boolean =
        pkg != ownPackage && pkg != "android" && !pkg.startsWith(SYSTEM_UI) && pkg !in launchers

    /**
     * tap_text only works inside the multimedia system's own apps: never in system UI (on some
     * head units the climate bar lives there) or anything that looks like a vehicle-control app.
     */
    fun mayTap(pkg: String?): Boolean {
        if (pkg == null) return false
        val p = pkg.lowercase(Locale.ROOT)
        return !p.startsWith(SYSTEM_UI) && VEHICLE_HINTS.none { p.contains(it) }
    }
}

/** Screen brightness: percent to the 0-255 system value, never fully dark (car safety). */
object BrightnessMath {
    const val MIN_SETTING = 10
    const val MAX_SETTING = 255

    fun toSetting(percent: Int): Int {
        val raw = (percent.coerceIn(0, 100) * MAX_SETTING + 50) / 100
        return raw.coerceIn(MIN_SETTING, MAX_SETTING)
    }

    fun toPercent(setting: Int): Int = ((setting.coerceIn(0, MAX_SETTING) * 100 + MAX_SETTING / 2) / MAX_SETTING)
}
