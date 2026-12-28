package com.wearos.ancsbridge.ui

import android.Manifest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupPermissionsTest {

    @Test
    fun `advertising permission is not required to start the app service`() {
        assertTrue(STARTUP_REQUIRED_PERMISSIONS.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(STARTUP_REQUIRED_PERMISSIONS.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(STARTUP_REQUIRED_PERMISSIONS.contains(Manifest.permission.POST_NOTIFICATIONS))
        assertFalse(STARTUP_REQUIRED_PERMISSIONS.contains(Manifest.permission.BLUETOOTH_ADVERTISE))
    }

    @Test
    fun `refusing notifications does not stop calls, refusing Bluetooth does`() {
        assertTrue(canStartService(emptyList()))
        assertTrue(canStartService(listOf(Manifest.permission.POST_NOTIFICATIONS)))
        assertFalse(canStartService(listOf(Manifest.permission.BLUETOOTH_CONNECT)))
        assertFalse(canStartService(listOf(Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.BLUETOOTH_SCAN)))
    }
}
