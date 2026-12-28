package com.wearos.ancsbridge.ui

import android.app.Application
import androidx.test.core.app.ActivityScenario
import com.wearos.ancsbridge.ancs.AncsService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = WATCH)
class MainActivityTest {

    private val app: Application = RuntimeEnvironment.getApplication()
    private fun startedAction() = shadowOf(app).nextStartedService?.action

    @Test
    fun `turning the screen off and on does not undo Disconnect`() {
        shadowOf(app).grantPermissions(*STARTUP_REQUIRED_PERMISSIONS.toTypedArray())
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(AncsService.ACTION_START, startedAction())

            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            assertNull("the service was started again", startedAction())
        }
    }

    @Test
    fun `granting the permission in system settings starts the service on return`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertNull(startedAction())

            scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            shadowOf(app).grantPermissions(*STARTUP_REQUIRED_PERMISSIONS.toTypedArray())
            scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            assertEquals(AncsService.ACTION_START, startedAction())
        }
    }
}
