package com.paar.astra.road

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.paar.astra.data.ApiResult
import com.paar.astra.data.AstraApi
import com.paar.astra.data.AstraJson
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Synthetic positions only: round numbers, nobody's location. */
private val FIX = RoadLocation(lat = 31.5, lng = 34.75, ageMs = 900, accuracyM = 8.0, headingDeg = 10.0, speedMps = 20.0)

class RoadCheckTest {
    private lateinit var server: MockWebServer
    private var located = 0
    private var allowed = true
    private var fix: RoadFix = RoadFix.Found(FIX)
    private lateinit var check: RoadCheck

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        val api = AstraApi(server.url("/"), tokenProvider = { "secret-token" })
        check = RoadCheck({ api }, { allowed }) { located++; fix }
    }

    @After
    fun tearDown() = server.shutdown()

    private fun answer(status: String, spoken: String) =
        server.enqueue(MockResponse().setHeader("Content-Type", "application/json").setBody("""{"status":"$status","spoken":"$spoken","lang":"en"}"""))

    private fun sent() = AstraJson.parseToJsonElement(server.takeRequest().also { assertEquals("/api/road-check", it.path) }.body.readUtf8()).jsonObject

    @Test
    fun withoutASourceTheLocationIsNeverTouched() = runTest {
        answer("no_source", "I don't have a source")
        allowed = false
        assertEquals(RoadOutcome.Answer("I don't have a source"), check.run(RoadCheckRequest("en")))
        assertEquals(0, located)
        assertEquals(1, server.requestCount)
        assertTrue(sent()["location"].let { it == null || it is JsonNull })
    }

    @Test
    fun oneFixIsTakenOnlyWhenTheServerNeedsIt() = runTest {
        answer("need_location", "x")
        answer("no_reports", "nothing in this source")
        assertEquals(RoadOutcome.Answer("nothing in this source"), check.run(RoadCheckRequest("he", "police")))
        assertEquals(1, located)
        sent()
        val second = sent()
        assertEquals("he", second["lang"]!!.jsonPrimitive.content)
        assertEquals("police", second["focus"]!!.jsonPrimitive.content)
        val location = second["location"]!!.jsonObject
        assertEquals(setOf("lat", "lng", "ageMs", "accuracyM", "headingDeg", "speedMps"), location.keys)
        assertEquals("900", location["ageMs"]!!.jsonPrimitive.content)
    }

    @Test
    fun missingPermissionLocationOffAndNoFixAreAllSaidDifferently() = runTest {
        allowed = false
        answer("need_location", "x")
        assertEquals(RoadOutcome.NeedsPermission, check.run(RoadCheckRequest("en")))
        assertEquals(0, located)
        allowed = true
        for ((given, expected) in listOf(RoadFix.Off to RoadOutcome.LocationOff, RoadFix.None to RoadOutcome.NoFix)) {
            fix = given
            answer("need_location", "x")
            assertEquals(expected, check.run(RoadCheckRequest("en")))
        }
        assertEquals(3, server.requestCount) // no location, so nothing more was sent
    }

    @Test
    fun aServerWithoutTheEndpointIsAnErrorNotAnAllClear() = runTest {
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"Not found"}"""))
        val r = check.run(RoadCheckRequest("en")) as RoadOutcome.Error
        assertEquals(ApiResult.Kind.NotAvailable, r.failure.kind)
    }

    @Test
    fun aLocationIsNeverPrinted() {
        assertFalse("$FIX ${RoadCheckRequest("en", location = FIX)}".contains("31.5"))
    }
}

class RoadPhraseTest {
    @Test
    fun requestsInBothLanguages() {
        for (t in listOf("Check the road", "VOID, check the road ahead", "hey void check my route please", "road check", "Any police ahead?", "Are there any accidents on my way?", "is there police on the road"))
            assertEquals(t, "en", RoadPhrase.parse(t)?.lang)
        for (t in listOf("תבדוק את הדרך", "בדוק את הכביש", "וויד, תבדוק לי את הדרך", "בדיקת דרך", "יש משטרה בדרך?", "יש תאונות בהמשך"))
            assertEquals(t, "he", RoadPhrase.parse(t)?.lang)
        assertEquals("police", RoadPhrase.parse("any police ahead?")!!.focus)
        assertEquals("police", RoadPhrase.parse("יש שוטרים בכביש?")!!.focus)
        assertEquals("all", RoadPhrase.parse("check the road")!!.focus)
        assertNull(RoadPhrase.parse("check the road")!!.location)
    }

    @Test
    fun ordinaryConversationNeverReadsTheLocation() {
        for (t in listOf(
            "remind me to check the road tomorrow", "play Road to Nowhere", "what is a road check", "tell me about police in London",
            "don't check the road", "police", "the police are on the road and I'm angry", "אל תבדוק את הדרך", "ספר לי על משטרת ישראל", "תזכיר לי לבדוק את הדרך מחר", "",
        )) assertNull(t, RoadPhrase.parse(t))
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class OneShotLocationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(LocationManager::class.java)

    @Test
    fun onlyInTheForegroundWithPermissionAndLocationOn() = runTest {
        assertEquals(RoadFix.None, OneShotLocation.take(context) { true }) // no permission
        shadowOf(context as Application).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(manager).setLocationEnabled(false)
        assertEquals(RoadFix.Off, OneShotLocation.take(context) { true })
        shadowOf(manager).setLocationEnabled(true)
        assertEquals(RoadFix.None, OneShotLocation.take(context) { false }) // not on the screen
        assertTrue(shadowOf(manager).getLocationRequests(LocationManager.GPS_PROVIDER).isEmpty())
    }

    @Test
    fun gpsFirstAndOnlyEnabledProviders() {
        val all = listOf("network", "gps", "fused", "passive")
        assertEquals(listOf("gps", "fused", "network"), OneShotLocation.providers(all, precise = true, sdk = 34))
        assertEquals(listOf("gps", "network"), OneShotLocation.providers(all, precise = true, sdk = 28))
        assertEquals(listOf("network"), OneShotLocation.providers(all, precise = false, sdk = 28))
        assertEquals(listOf("gps"), OneShotLocation.providers(listOf("gps"), precise = true, sdk = 34)) // a car unit
        assertTrue(OneShotLocation.providers(emptyList(), precise = true, sdk = 34).isEmpty())
    }

    @Test
    fun ageComesFromTheMonotonicClockAndUnmeasuredValuesAreLeftOut() {
        val bare = Location("gps").apply { latitude = 31.5; longitude = 34.75; elapsedRealtimeNanos = 5_000_000_000; time = 0 }
        assertEquals(RoadLocation(31.5, 34.75, ageMs = 2_000), bare.forRoadCheck(7_000_000_000))
        val full = Location(bare).apply { accuracy = 8f; bearing = 90f; speed = 20f }
        assertEquals(RoadLocation(31.5, 34.75, 2_000, 8.0, 90.0, 20.0), full.forRoadCheck(7_000_000_000))
    }

    @Test
    fun theAppCanNeverReadLocationInTheBackground() {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS or PackageManager.GET_SERVICES)
        val asked = info.requestedPermissions!!.toList()
        assertTrue(Manifest.permission.ACCESS_FINE_LOCATION in asked)
        assertFalse(Manifest.permission.ACCESS_BACKGROUND_LOCATION in asked)
        assertFalse("android.permission.FOREGROUND_SERVICE_LOCATION" in asked)
        assertNotNull(info.services)
    }
}
