package de.nulide.findmydevice.devices

import de.nulide.findmydevice.data.FmdLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceAlertsTest {
    private val now = 1_800_000_000_000L
    private val home = Place("Home", 52.0, 13.0, 150)

    private fun status(battery: Int = 80, charging: Boolean = false, sim: String = "a", date: Long = now) =
        DeviceStatus(
            date, battery, charging, null, false, "wifi", null, null, null, sim, 1, 2, 0,
            "normal", false, true, true, "Pixel", "17", null, "1.0.0",
        )

    private fun location(lat: Double, accuracy: Float? = 10f, time: Long = now) =
        FmdLocation(lat, 13.0, accuracy, provider = "fused", batteryLevel = 80, timeMillis = time)

    @Test
    fun lowBatteryIsReportedOnceUntilRecovered() {
        val (s1, a1) = evaluateAlerts(AlertState(), status(15), null, emptyList(), now)
        assertEquals(listOf(DeviceAlert.LowBattery(15)), a1)
        val (s2, a2) = evaluateAlerts(s1, status(10), null, emptyList(), now)
        assertTrue(a2.isEmpty())
        val (s3, _) = evaluateAlerts(s2, status(12, charging = true), null, emptyList(), now)
        val (_, a4) = evaluateAlerts(s3, status(9), null, emptyList(), now)
        assertEquals(listOf(DeviceAlert.LowBattery(9)), a4)
    }

    @Test
    fun simChangeIgnoresFirstSightAndUnknown() {
        val (s1, a1) = evaluateAlerts(AlertState(), status(sim = "a"), null, emptyList(), now)
        assertTrue(a1.isEmpty())
        val (s2, a2) = evaluateAlerts(s1, status(sim = SIM_UNKNOWN), null, emptyList(), now)
        assertTrue(a2.isEmpty())
        val (s3, a3) = evaluateAlerts(s2, status(sim = SIM_ABSENT), null, emptyList(), now)
        assertEquals(listOf(DeviceAlert.SimChanged), a3)
        assertTrue(evaluateAlerts(s3, status(sim = SIM_ABSENT), null, emptyList(), now).second.isEmpty())
    }

    @Test
    fun silentUsesTheNewestRecord() {
        val old = now - SILENT_AFTER_MILLIS - 1
        assertTrue(evaluateAlerts(AlertState(), null, null, emptyList(), now).second.isEmpty())
        assertTrue(
            evaluateAlerts(AlertState(), status(date = old), location(52.0), emptyList(), now).second.isEmpty()
        )
        val (s, a) = evaluateAlerts(AlertState(), status(date = old), null, emptyList(), now)
        assertEquals(listOf(DeviceAlert.Silent(old)), a)
        assertTrue(evaluateAlerts(s, status(date = old), null, emptyList(), now).second.isEmpty())
    }

    @Test
    fun placesReportOnlyRealTransitions() {
        fun step(state: AlertState, loc: FmdLocation) = evaluateAlerts(state, null, loc, listOf(home), now)

        val (s1, a1) = step(AlertState(), location(52.0)) // first sight is no arrival
        assertTrue(a1.isEmpty())
        val (s2, a2) = step(s1, location(52.0015)) // 167 m: within the margin
        assertTrue(a2.isEmpty())
        val (s3, a3) = step(s2, location(52.02, accuracy = 1500f)) // too inaccurate
        assertTrue(a3.isEmpty())
        val (s4, a4) = step(s3, location(52.02))
        assertEquals(listOf(DeviceAlert.Left("Home")), a4)
        val (_, a5) = step(s4, location(52.0005))
        assertEquals(listOf(DeviceAlert.Arrived("Home")), a5)
    }

    @Test
    fun distanceIsPlausible() {
        assertEquals(878_000.0, distanceMeters(52.52, 13.405, 48.8566, 2.3522), 2_000.0) // Berlin-Paris
    }
}
