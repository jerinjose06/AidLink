package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.bitchat.android.aidlink.ui.simple.DeviceMapEntry
import com.bitchat.android.aidlink.ui.simple.MapScreen
import com.bitchat.android.aidlink.ui.simple.MapState
import com.bitchat.android.aidlink.ui.simple.SimpleStrings
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MapScreenTest {

    private val composeRule = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(composeRule)

    @Test
    fun `shows location sharing off notice when sharing disabled`() {
        composeRule.setContent {
            MapScreen(
                mapState = MapState(null, emptyList(), emptySet()),
                locationSharingEnabled = false,
                hasApproxLocationOnly = false,
                mapTilesDir = null
            )
        }
        composeRule.onNodeWithText(SimpleStrings.MAP_LOCATION_SHARING_OFF).assertIsDisplayed()
        composeRule.onNodeWithText(SimpleStrings.MAP_PRIVACY_NOTICE).assertIsDisplayed()
    }

    @Test
    fun `shows approximate location warning when only coarse permission granted`() {
        composeRule.setContent {
            MapScreen(
                mapState = MapState(null, emptyList(), emptySet()),
                locationSharingEnabled = true,
                hasApproxLocationOnly = true,
                mapTilesDir = null
            )
        }
        composeRule.onNodeWithText(SimpleStrings.MAP_APPROX_LOCATION_WARNING).assertIsDisplayed()
        composeRule.onNodeWithText(SimpleStrings.MAP_NO_DEVICES).assertIsDisplayed()
    }

    @Test
    fun `shows legend with direct and multi-hop labels and fit-all button when devices exist`() {
        val nowSec = System.currentTimeMillis() / 1000L
        val devices = listOf(
            DeviceMapEntry("a", "camp-a", "Camp A", 10.0, -1.0, 20f, nowSec, true, false),
            DeviceMapEntry("c", "camp-c", "Camp C", 10.0, 1.0, 20f, nowSec, true, false)
        )
        composeRule.setContent {
            MapScreen(
                mapState = MapState(null, devices, setOf("a" to "c")),
                locationSharingEnabled = true,
                hasApproxLocationOnly = false,
                mapTilesDir = null
            )
        }
        composeRule.onNodeWithText("— direct link").assertIsDisplayed()
        composeRule.onNodeWithText("- - via another phone").assertIsDisplayed()
        composeRule.onNodeWithText("N ↑  |  ${SimpleStrings.MAP_NO_TILES}").assertIsDisplayed()
    }
}
