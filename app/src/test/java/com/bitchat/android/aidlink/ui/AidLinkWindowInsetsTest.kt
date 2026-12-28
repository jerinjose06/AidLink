package com.bitchat.android.aidlink.ui

import android.app.Application
import android.content.ComponentName
import android.graphics.Rect
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.bitchat.android.aidlink.ui.simple.SimpleStrings
import com.bitchat.android.aidlink.ui.simple.SimpleTopBar
import org.junit.Assert.assertTrue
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
class AidLinkWindowInsetsTest {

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
    fun `top bar content starts below status bar and cutout and bottom bar ends above nav bar`() {
        lateinit var hostView: View
        composeRule.setContent {
            hostView = LocalView.current
            Scaffold(
                modifier = Modifier.fillMaxSize().testTag("root_scaffold"),
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                topBar = {
                    SimpleTopBar(
                        nearbyPeersCount = 2,
                        onTitleLongPress = {},
                        onSettingsClick = {}
                    )
                },
                bottomBar = {
                    NavigationBar(
                        windowInsets = WindowInsets.navigationBars
                            .union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                        modifier = Modifier.testTag("aidlink_bottom_bar")
                    ) {
                        NavigationBarItem(
                            selected = true,
                            onClick = {},
                            icon = { Text("📢") },
                            label = { Text(SimpleStrings.TAB_REQUESTS) },
                            modifier = Modifier.testTag("tab_requests")
                        )
                        NavigationBarItem(
                            selected = false,
                            onClick = {},
                            icon = { Text("🗺️") },
                            label = { Text(SimpleStrings.TAB_MAP) },
                            modifier = Modifier.testTag("tab_map")
                        )
                    }
                }
            ) { innerPadding ->
                Box(modifier = Modifier.fillMaxSize())
            }
        }

        val statusBarPx = 48
        val navBarPx = 64
        val leftCutoutPx = 24

        composeRule.runOnUiThread {
            val cutout = DisplayCutoutCompat(
                Insets.of(leftCutoutPx, statusBarPx, 0, 0),
                Rect(0, 0, leftCutoutPx, statusBarPx),
                null,
                null,
                null,
                Insets.NONE
            )
            val simulated = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBarPx, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, navBarPx))
                .setDisplayCutout(cutout)
                .build()
            ViewCompat.dispatchApplyWindowInsets(hostView, simulated)
        }
        composeRule.waitForIdle()

        val density = composeRule.density
        val rootBounds = composeRule.onNodeWithTag("root_scaffold").getUnclippedBoundsInRoot()
        val topRowBounds = composeRule.onNodeWithTag("top_bar_content_row").getUnclippedBoundsInRoot()
        val tabBounds = composeRule.onNodeWithTag("tab_requests").getUnclippedBoundsInRoot()

        with(density) {
            val topPx = topRowBounds.top.toPx()
            val leftPx = topRowBounds.left.toPx()
            val tabBottomPx = tabBounds.bottom.toPx()
            val rootBottomPx = rootBounds.bottom.toPx()

            assertTrue(
                "Top bar content ($topPx px) must start below status bar ($statusBarPx px)",
                topPx >= statusBarPx.toFloat() - 1f
            )
            assertTrue(
                "Top bar content ($leftPx px) must clear left cutout ($leftCutoutPx px)",
                leftPx >= leftCutoutPx.toFloat() - 1f
            )
            assertTrue(
                "Bottom tab ($tabBottomPx px) must end above navigation bar (${rootBottomPx - navBarPx} px)",
                tabBottomPx <= (rootBottomPx - navBarPx) + 1f
            )
        }
    }

    @Test
    fun `large font on narrow screen keeps nearby pill and settings button visible without colliding with title`() {
        composeRule.setContent {
            val currentDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = currentDensity.density, fontScale = 1.6f)
            ) {
                Box(modifier = Modifier.width(260.dp)) {
                    SimpleTopBar(
                        nearbyPeersCount = 3,
                        onTitleLongPress = {},
                        onSettingsClick = {}
                    )
                }
            }
        }

        composeRule.onNodeWithTag("app_title_text").assertIsDisplayed()
        composeRule.onNodeWithTag("top_bar_nearby_phones").assertIsDisplayed()
        composeRule.onNodeWithTag("top_bar_settings_button").assertIsDisplayed()

        val titleBounds = composeRule.onNodeWithTag("app_title_text").getUnclippedBoundsInRoot()
        val pillBounds = composeRule.onNodeWithTag("top_bar_nearby_phones").getUnclippedBoundsInRoot()
        assertTrue(
            "Title right (${titleBounds.right}) must not overlap nearby pill left (${pillBounds.left})",
            titleBounds.right <= pillBounds.left
        )
    }
}
