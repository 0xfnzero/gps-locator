package com.gpsupdater.app

import android.annotation.SuppressLint
import android.location.LocationManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.swipeLeft
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailabilityLight
import com.google.android.gms.location.LocationServices
import com.google.android.gms.tasks.Tasks
import com.gpsupdater.app.location.MockLocationAccess
import com.gpsupdater.app.location.MockLocationPreferences
import com.gpsupdater.app.location.MockLocationService
import com.gpsupdater.app.routes.LocationDocumentCodec
import com.gpsupdater.app.routes.RouteRepository
import org.hamcrest.Matchers.containsString
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.osmdroid.views.MapView
import java.util.concurrent.TimeUnit
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class RouteReplayTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun savedGpxMovesGpsAndMapAndCanBeRecentered() {
        val route = LocationDocumentCodec.import(
            """<gpx version="1.1"><trk><name>GPX replay test</name><trkseg>
                <trkpt lat="31.2304" lon="121.4737"/>
                <trkpt lat="31.2504" lon="121.4737"/>
            </trkseg></trk></gpx>""",
        ).copy(id = "gpx-replay-test")
        val repository = RouteRepository(context)
        val savedRoutes = repository.all()
        val alreadyAllowed = MockLocationAccess.isEnabled(context)
        shell("pm grant ${context.packageName} android.permission.ACCESS_COARSE_LOCATION")
        shell("pm grant ${context.packageName} android.permission.ACCESS_FINE_LOCATION")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            try {
                if (!alreadyAllowed) shell("appops set ${context.packageName} android:mock_location allow")
                repository.save(route)
                onView(withId(R.id.routeButton)).perform(click())
                onView(withId(R.id.savedRoutesButton)).perform(click())
                onView(withText(containsString(route.name))).perform(click())
                onView(withText(R.string.start_route)).perform(click())

                val first = awaitPosition(scenario, route.id, 31.2304)
                val next = awaitPosition(scenario, route.id, first)
                if (GoogleApiAvailabilityLight.getInstance().isGooglePlayServicesAvailable(context) ==
                    ConnectionResult.SUCCESS
                ) {
                    assertFusedReplay(next)
                }
                onView(withId(R.id.map)).perform(swipeLeft())
                scenario.onActivity { activity ->
                    val center = activity.findViewById<MapView>(R.id.map).mapCenter
                    assertTrue("Map should have moved off the route", abs(center.longitude - 121.4737) > 0.0001)
                }
                onView(withId(R.id.myLocationButton)).perform(click())
                val recentered = awaitPosition(scenario, route.id, next)
                awaitPosition(scenario, route.id, recentered)
                onView(withId(R.id.stopButton)).perform(click())
            } finally {
                context.stopService(MockLocationService.stopIntent(context))
                instrumentation.waitForIdleSync()
                repository.replaceAll(savedRoutes)
                if (!alreadyAllowed) shell("appops set ${context.packageName} android:mock_location default")
            }
        }
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun assertFusedReplay(after: Double) {
        val client = LocationServices.getFusedLocationProviderClient(context)
        val manager = context.getSystemService(LocationManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 8_000
        var latitude = after
        var matches = 0
        while (SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(150)
            val fused = Tasks.await(client.lastLocation, 2, TimeUnit.SECONDS) ?: continue
            if (!fused.isFromMockProvider || fused.latitude <= latitude) continue
            val gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: continue
            if (gps.elapsedRealtimeNanos != fused.elapsedRealtimeNanos) continue
            assertTrue(abs(fused.latitude - gps.latitude) < 0.000001)
            assertTrue(abs(fused.longitude - gps.longitude) < 0.000001)
            assertTrue(abs(fused.speed - gps.speed) < 0.01f)
            latitude = fused.latitude
            if (++matches == 2) return
        }
        throw AssertionError("Expected two advancing Play services fixes matching GPS, got $matches")
    }

    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun awaitPosition(
        scenario: ActivityScenario<MainActivity>,
        routeId: String,
        after: Double,
    ): Double {
        val manager = context.getSystemService(LocationManager::class.java)
        val deadline = SystemClock.elapsedRealtime() + 5_000
        var matched = false
        var latitude = 0.0
        while (!matched && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(100)
            scenario.onActivity { activity ->
                if (MockLocationPreferences.activeRouteId(activity) != routeId) return@onActivity
                val gps = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER) ?: return@onActivity
                if (!gps.isFromMockProvider || gps.latitude <= after) return@onActivity
                latitude = gps.latitude
                val center = activity.findViewById<MapView>(R.id.map).mapCenter
                val lat = activity.findViewById<TextView>(R.id.latitudeInput).text.toString().toDouble()
                val lon = activity.findViewById<TextView>(R.id.longitudeInput).text.toString().toDouble()
                matched = abs(lat - latitude) < 0.000001 && abs(lon - gps.longitude) < 0.000001 &&
                    abs(center.latitude - latitude) < 0.00003 && abs(center.longitude - gps.longitude) < 0.00003
            }
        }
        assertTrue("Expected the map and inputs to track mock GPS past $after, last GPS latitude $latitude", matched)
        return latitude
    }

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(command),
        ).use { it.readBytes() }
    }
}
