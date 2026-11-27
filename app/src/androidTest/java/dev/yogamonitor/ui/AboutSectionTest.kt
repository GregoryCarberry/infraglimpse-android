package dev.yogamonitor.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test

class AboutSectionTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exposesPublicIdentityAndBuildVersion() {
        composeRule.setContent { MaterialTheme { AboutSection() } }

        composeRule.onNodeWithText("About").assertIsDisplayed()
        composeRule.onNodeWithText("InfraGlimpse").assertIsDisplayed()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val versionName = context.packageManager
            .getPackageInfo(context.packageName, 0)
            .versionName
        composeRule.onNodeWithText("Version $versionName").assertIsDisplayed()
        composeRule.onNodeWithText(
            "A lightweight Android application for monitoring infrastructure through Grafana.",
        ).assertIsDisplayed()
    }
}
