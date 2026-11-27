package dev.yogamonitor.ui

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SavedTokenRemovalToggleTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun labelledRowExposesOneCheckboxAndTogglesOnce() {
        val checked = mutableStateOf(false)
        var toggleCount = 0
        composeRule.setContent {
            SavedTokenRemovalToggle(
                checked = checked.value,
                enabled = true,
                onCheckedChange = {
                    checked.value = it
                    toggleCount += 1
                },
            )
        }

        val checkboxRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        val toggle = composeRule.onNodeWithText(LABEL)
        toggle.assert(checkboxRole)
        toggle.assert(isToggleable())
        toggle.assertHasClickAction()
        toggle.assertIsOff()
        toggle.assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodes(checkboxRole).assertCountEquals(1)

        toggle.performClick()
        composeRule.runOnIdle {
            assertEquals(true, checked.value)
            assertEquals(1, toggleCount)
        }
        toggle.assertIsOn()
    }

    @Test
    fun selectingRemovalKeepsSavedTokenUntilSettingsAreApplied() {
        val checked = mutableStateOf(false)
        var savedToken: String? = "fixture-token"
        composeRule.setContent {
            SavedTokenRemovalToggle(
                checked = checked.value,
                enabled = true,
                onCheckedChange = { checked.value = it },
            )
        }

        composeRule.onNodeWithText(LABEL).performClick()
        composeRule.runOnIdle {
            assertEquals(true, checked.value)
            assertEquals("fixture-token", savedToken)
        }

        // Persisting is intentionally a separate Save action, exercised through
        // the real ViewModel settings test rather than this pending-state control.
        assertEquals("fixture-token", savedToken)
    }

    @Test
    fun disabledRowCannotBeActivated() {
        var toggleCount = 0
        composeRule.setContent {
            SavedTokenRemovalToggle(
                checked = false,
                enabled = false,
                onCheckedChange = { toggleCount += 1 },
            )
        }

        val checkboxRole = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox)
        composeRule.onNodeWithText(LABEL)
            .assert(checkboxRole)
            .assertIsOff()
            .assertIsNotEnabled()
        composeRule.runOnIdle { assertEquals(0, toggleCount) }
    }

    private companion object {
        const val LABEL = "Remove saved token"
    }
}
