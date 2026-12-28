package com.wearos.ancsbridge.ui

import android.app.Application
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ActivityScenario
import com.wearos.ancsbridge.AncsApplication
import com.wearos.ancsbridge.ancs.AncsService
import com.wearos.ancsbridge.update.UpdateMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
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

    @get:Rule
    val compose = createEmptyComposeRule()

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
    fun `the notification about a new version opens the update page`() {
        (app as AncsApplication).setUpdateMode(UpdateMode.OFF) // 測試時不要真的連上 GitHub
        val tap = Intent(app, MainActivity::class.java).setAction(MainActivity.ACTION_SHOW_UPDATE)
        ActivityScenario.launch<MainActivity>(tap).use {
            compose.onNodeWithText("檢查更新").assertIsDisplayed()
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
