package dev.yogamonitor.data

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NodeExporterSettingsStoreTest {
    @Test
    fun selectorPairPersistsAcrossStoreRecreationReplacementAndClearing() = runBlocking {
        val name = "stage13a4-${UUID.randomUUID()}"
        val appContext = InstrumentationRegistry.getInstrumentation().targetContext
        val backing = appContext.getSharedPreferences(name, Context.MODE_PRIVATE)
        val isolated = object : ContextWrapper(appContext) {
            override fun getSharedPreferences(fileName: String, mode: Int): SharedPreferences = backing
        }
        try {
            SettingsStore(isolated).save(
                "", RefreshInterval.MANUAL, null, false,
                "fixture_node_a", "fixture-a:9100", null, null,
            )
            assertEquals(
                PiHoleTargetSelector("fixture_node_a", "fixture-a:9100"),
                SettingsStore(isolated).read().nodeExporterSelector,
            )

            SettingsStore(isolated).save(
                "", RefreshInterval.MANUAL, null, false,
                "fixture_node_b", "fixture-b:9100", null, null,
            )
            assertEquals(
                PiHoleTargetSelector("fixture_node_b", "fixture-b:9100"),
                SettingsStore(isolated).read().nodeExporterSelector,
            )

            SettingsStore(isolated).save(
                "", RefreshInterval.MANUAL, null, false,
                "", "", null, null,
            )
            assertNull(SettingsStore(isolated).read().nodeExporterSelector)
        } finally {
            backing.edit().clear().commit()
        }
    }
}
