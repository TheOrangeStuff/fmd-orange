package de.nulide.findmydevice.devices

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import de.nulide.findmydevice.data.FmdLocation
import de.nulide.findmydevice.data.Settings
import de.nulide.findmydevice.data.SettingsRepository
import de.nulide.findmydevice.net.FMD_SERVER_PROTO_V2
import de.nulide.findmydevice.net.FmdServerApiV2RepoSpec
import de.nulide.findmydevice.net.FmdServerApiV2Repository
import de.nulide.findmydevice.services.EventStreamService
import de.nulide.findmydevice.ui.MainActivity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Runs against a real server: pass its address as the instrumentation argument "serverUrl".
 * This phone's own account plays the lost phone, and the test links to it like another phone would.
 */
@RunWith(AndroidJUnit4::class)
class LinkedDeviceEndToEndTest {

    private val context: Context = InstrumentationRegistry.getInstrumentation().targetContext

    private suspend fun waitUntil(what: String, condition: suspend () -> Boolean) {
        try {
            withTimeout(30_000) { while (!condition()) delay(500) }
        } catch (e: Exception) {
            throw AssertionError("Timed out waiting until $what", e)
        }
    }

    @Test
    fun findAndControlTheOtherPhone() = runBlocking {
        val url = InstrumentationRegistry.getArguments().getString("serverUrl")
        assumeTrue("no serverUrl given", url != null)

        val name = "lost-pixel"
        val password = "correct-horse-battery" // only for the throwaway test server
        val settings = SettingsRepository.getInstance(context)
        settings.set(Settings.SET_FMDSERVER_URL, url!!)

        // Register the lost phone
        val api = FmdServerApiV2Repository.getInstance(FmdServerApiV2RepoSpec(context))
        val registered = CompletableDeferred<String?>()
        api.register(name, password, "test-token",
            { registered.complete(null) }, { registered.complete("${it.statusCode} ${it.message} ${it.body}") })
        assertEquals(null, withTimeout(60_000) { registered.await() })
        settings.set(Settings.SET_FMD_CRYPT_PROTO, FMD_SERVER_PROTO_V2)

        // It uploads its records
        val now = System.currentTimeMillis()
        for (i in 0..5) {
            api.sendLocation(
                FmdLocation(52.5163 + i * 0.0006, 13.3777 + i * 0.001, 12f, 34.0, 90f, 1.4f, "fused", 80 - i, now - (5 - i) * 600_000L)
            )
            delay(20) // so that no two records are made in the same millisecond
        }
        api.sendStatus(DeviceStatus.collect(context))

        // Another phone links to it. A wrong password must not work.
        assertTrue(runCatching { LinkedDeviceClient.link(context, name, "wrong-password") }.isFailure)
        LinkedDeviceClient.link(context, name, password)
        val client = LinkedDeviceClient(context, name)

        waitUntil("all locations are readable") { client.getLocations().size == 6 }
        assertEquals(52.5193, client.getLocations(limit = 1).single().lat, 1e-9)
        waitUntil("the status is readable") { client.getLatestStatus() != null }
        val status = client.getLatestStatus()
        assertNotNull(status)
        assertTrue(status!!.battery in 0..100)
        assertTrue(status.storageTotalBytes > 0)

        // An expired session must recover by itself
        LinkedDeviceRepository.getInstance(context).update(name) { it.copy(accessToken = "expired") }
        assertEquals(6, client.getLocations().size)

        // Commands arrive through the event stream
        assertFalse(client.isOnline())
        val ui = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(ui)
        EventStreamService.ensureRunning(context)
        waitUntil("the phone is online") { client.isOnline() }

        fun lastCommand() = (settings.get(Settings.SET_FMDSERVER_LAST_CMD_MILLIS) as Number).toLong()
        delay(3_000) // past the wake-up on connect, so that this really tests a pushed one
        val before = lastCommand()
        client.sendCommand("locate stop")
        val sent = System.currentTimeMillis()
        waitUntil("the command was received") { lastCommand() > before }
        assertTrue("took ${System.currentTimeMillis() - sent} ms", System.currentTimeMillis() - sent < 10_000)

        // Pictures for a human to look at
        delay(8_000)
        screenshot("devices")
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input swipe 500 1500 500 300 300").close()
        delay(2_000)
        screenshot("devices_scrolled")
    }

    private fun screenshot(name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), "$name.png").outputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
    }
}
