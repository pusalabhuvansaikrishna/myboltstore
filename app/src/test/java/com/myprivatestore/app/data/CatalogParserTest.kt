package com.myprivatestore.app.data

import com.myprivatestore.app.TestFixtures.appJson
import com.myprivatestore.app.TestFixtures.catalogJson
import com.myprivatestore.app.model.Visibility
import com.myprivatestore.app.network.GitHubError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CatalogParserTest {

    @Test
    fun `valid catalog is parsed with defaults`() {
        val catalog = CatalogParser.parse(catalogJson(appJson()))
        val app = catalog.apps.single()
        assertEquals("geox", app.id)
        assertEquals("octo-org/geox", app.repository.toString())
        assertEquals(Visibility.PUBLIC, app.visibility)
        assertEquals("Tools", app.category)
        assertNull(app.packageName)
        assertFalse(app.includePrereleases)
        assertFalse(catalog.isPartial)
    }

    @Test
    fun `optional fields are validated and normalised`() {
        val extra = """, "packageName": "com.gpsmock.app", "iconUrl": "https://raw.githubusercontent.com/o/r/main/i.png",
            "order": 3, "includePrereleases": true, "apkAssetPattern": ".*-release\\.apk",
            "signingCertificateSha256": "AB:${"CD:".repeat(29)}EF:01" """
        val app = CatalogParser.parse(catalogJson(appJson(visibility = "PRIVATE", extra = extra))).apps.single()
        assertEquals("com.gpsmock.app", app.packageName)
        assertEquals(Visibility.PRIVATE, app.visibility)
        assertEquals(3, app.order)
        assertTrue(app.includePrereleases)
        assertEquals(64, app.signingCertificateSha256!!.length)
        assertEquals(app.signingCertificateSha256, app.signingCertificateSha256!!.lowercase())
    }

    @Test
    fun `apps are sorted by order then name`() {
        val a = appJson(id = "a", repo = "a", extra = """, "order": 5""").replace("GeoX", "Zeta")
        val b = appJson(id = "b", repo = "b", extra = """, "order": 5""").replace("GeoX", "Alpha")
        val c = appJson(id = "c", repo = "c", extra = """, "order": 1""")
        assertEquals(listOf("c", "b", "a"), CatalogParser.parse(catalogJson(a, b, c)).apps.map { it.id })
    }

    @Test
    fun `invalid entries are rejected individually`() {
        val bad = listOf(
            appJson(id = "no owner", owner = ""),
            appJson(id = "x1", owner = "-bad-"),
            appJson(id = "x2", repo = "has space"),
            appJson(id = "x3", visibility = "secret"),
            appJson(id = "x4", extra = """, "iconUrl": "https://evil.example.com/i.png""""),
            appJson(id = "x5", extra = """, "iconPath": "../secrets.png""""),
            appJson(id = "x6", extra = """, "apkAssetPattern": "([""""),
            appJson(id = "x7", extra = """, "packageName": "nodots""""),
            appJson(id = "x8", extra = """, "signingCertificateSha256": "abc""""),
            "42",
        )
        val catalog = CatalogParser.parse(catalogJson(appJson(id = "ok"), *bad.toTypedArray()))
        assertEquals(listOf("ok"), catalog.apps.map { it.id })
        assertEquals(bad.size, catalog.invalidEntries.size)
    }

    @Test
    fun `duplicate ids and package names reject every duplicate`() {
        val catalog = CatalogParser.parse(
            catalogJson(
                appJson(id = "dup"), appJson(id = "DUP", repo = "other"),
                appJson(id = "p1", extra = """, "packageName": "com.a.b""""), appJson(id = "p2", extra = """, "packageName": "com.a.b""""),
                appJson(id = "unique"),
            )
        )
        assertEquals(listOf("unique"), catalog.apps.map { it.id })
        assertEquals(4, catalog.invalidEntries.size)
    }

    @Test
    fun `whole-catalog problems throw`() {
        expectCatalogError { CatalogParser.parse("not json") }
        expectCatalogError { CatalogParser.parse("""{"apps":[]}""") }
        expectCatalogError { CatalogParser.parse("""{"schemaVersion":2}""") }
        expectCatalogError { CatalogParser.parse(catalogJson(schemaVersion = "1")) }
        try {
            CatalogParser.parse(catalogJson(schemaVersion = "3"))
            fail()
        } catch (e: GitHubError.UnsupportedSchema) {
            assertEquals(3, e.found)
        }
        expectCatalogError { CatalogParser.parse(ByteArray((CatalogParser.MAX_CATALOG_BYTES + 1).toInt())) }
    }

    @Test
    fun `empty catalog is valid and unknown fields are ignored`() {
        val catalog = CatalogParser.parse("""{"schemaVersion":2,"apps":[],"future":{"x":1}}""")
        assertTrue(catalog.isEmpty)
        assertEquals(CatalogParser.DEFAULT_STORE_NAME, catalog.storeName)
    }

    @Test
    fun `repository paths reject traversal and urls`() {
        assertTrue(CatalogParser.isValidRepoPath("icons/app.png"))
        assertFalse(CatalogParser.isValidRepoPath("../x"))
        assertFalse(CatalogParser.isValidRepoPath("/abs"))
        assertFalse(CatalogParser.isValidRepoPath("https://x/y"))
        assertFalse(CatalogParser.isValidRepoPath("a//b"))
        assertFalse(CatalogParser.isValidRepoPath(""))
    }

    @Test
    fun `catalog source parsing`() {
        assertEquals("octo/bolt", CatalogSource.of("octo/bolt", "")!!.repo.toString())
        assertEquals("catalog.json", CatalogSource.of("octo/bolt", "")!!.path)
        assertEquals("octo/bolt", CatalogSource.of("https://github.com/octo/bolt/", "c.json")!!.repo.toString())
        assertNull(CatalogSource.of("octo", "catalog.json"))
        assertNull(CatalogSource.of("octo/bolt", "../x.json"))
    }

    private fun expectCatalogError(block: () -> Unit) {
        try {
            block()
            fail("Expected a catalog error")
        } catch (e: GitHubError) {
            assertEquals(GitHubError.Kind.CATALOG, e.kind)
        }
    }
}
