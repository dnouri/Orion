package com.stellarorion.strategy.ui.screens

import com.stellarorion.strategy.domain.model.StarSystem
import com.stellarorion.strategy.domain.model.StarSpectralClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SystemInspectorTagsTest {
    @Test
    fun unsurveyedPlaceholderDoesNotInventASpectralClass() {
        val placeholder = StarSystem(
            id = "unknown",
            name = "Uncharted Sector 1",
            x = 0.1f,
            y = 0.2f,
            planets = emptyList()
        )
        assertEquals(StarSpectralClass.YELLOW_G, placeholder.spectralClass)
        assertFalse(systemInspectorTags(placeholder, isExplored = false, isLive = false).contains("YELLOW_G"))
        assertEquals(
            listOf("YELLOW_G"),
            systemInspectorTags(placeholder, isExplored = true, isLive = true)
        )
    }
}
