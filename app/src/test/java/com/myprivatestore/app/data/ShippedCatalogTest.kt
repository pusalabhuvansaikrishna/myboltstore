package com.myprivatestore.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The catalog.json committed at the repository root must always be fully valid. */
class ShippedCatalogTest {

    private fun shipped(): File =
        listOf(File("../catalog.json"), File("catalog.json")).firstOrNull { it.isFile }
            ?: error("catalog.json not found relative to ${File(".").absolutePath}")

    @Test
    fun `repository catalog parses without invalid entries`() {
        val catalog = CatalogParser.parse(shipped().readBytes())
        assertTrue("Invalid entries: ${catalog.invalidEntries}", catalog.invalidEntries.isEmpty())
        assertTrue("Warnings: ${catalog.warnings}", catalog.warnings.isEmpty())
        assertEquals(CatalogParser.SUPPORTED_SCHEMA_VERSION, catalog.schemaVersion)
        assertTrue(catalog.apps.isNotEmpty())
        catalog.apps.forEach { app ->
            app.iconPath?.let { path -> assertTrue("Missing icon $path", File(shipped().parentFile, path).isFile) }
        }
    }
}
