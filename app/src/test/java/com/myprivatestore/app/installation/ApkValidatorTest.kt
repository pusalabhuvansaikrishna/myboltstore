package com.myprivatestore.app.installation

import com.myprivatestore.app.TestFixtures.SHA_A
import com.myprivatestore.app.download.Sha256
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkValidatorTest {

    private val content = "test".toByteArray()
    private val sha = Sha256.toHex(Sha256.of(content))
    private val cert = "c".repeat(64)

    private fun meta(pkg: String = "com.gpsmock.app", code: Long = 2, minSdk: Int = 24, signers: Set<String> = setOf(cert), debuggable: Boolean = false) =
        ApkMetadata(pkg, code, "1.1.0", minSdk, signers, debuggable, debugCertificate = false)

    private fun expect(size: Long? = 4, sha256: String? = sha, pkg: String? = "com.gpsmock.app", code: Long? = 2, pin: String? = null) =
        ApkExpectations(size, sha256, pkg, code, pin)

    private fun validate(
        e: ApkExpectations = expect(),
        m: ApkMetadata? = meta(),
        installed: InstalledPackage? = null,
        size: Long = 4,
        deviceSdk: Int = 34,
    ) = ApkValidator.validate(e, size, Sha256.of(content), m, installed, deviceSdk)

    private fun reason(r: ApkValidationResult) = (r as ApkValidationResult.Invalid).reason

    @Test
    fun `valid apk passes`() {
        val r = validate()
        assertTrue(r is ApkValidationResult.Valid)
        assertTrue((r as ApkValidationResult.Valid).warnings.isEmpty())
    }

    @Test
    fun `size, hash and parse failures are rejected`() {
        assertTrue(reason(validate(size = 0)).contains("empty"))
        assertTrue(reason(validate(size = 5)).contains("bytes"))
        assertTrue(reason(validate(expect(sha256 = SHA_A))).contains("SHA-256"))
        assertTrue(reason(validate(m = null)).contains("parse"))
    }

    @Test
    fun `missing checksum is allowed with a warning`() {
        val r = validate(expect(sha256 = null)) as ApkValidationResult.Valid
        assertTrue(r.warnings.any { it.contains("checksum") })
    }

    @Test
    fun `package, version and sdk must match`() {
        assertTrue(reason(validate(m = meta(pkg = "com.other"))).contains("package name"))
        assertTrue(reason(validate(m = meta(code = 3))).contains("versionCode"))
        assertTrue(reason(validate(m = meta(minSdk = 35))).contains("API 35"))
        // Undeclared package/version are learned from the APK instead.
        assertTrue(validate(expect(pkg = null, code = null), m = meta(pkg = "com.other", code = 9)) is ApkValidationResult.Valid)
    }

    @Test
    fun `unsigned and wrongly pinned apks are rejected`() {
        assertTrue(reason(validate(m = meta(signers = emptySet()))).contains("not signed"))
        assertTrue(reason(validate(expect(pin = "d".repeat(64)))).contains("pinned"))
        assertTrue(validate(expect(pin = cert)) is ApkValidationResult.Valid)
    }

    @Test
    fun `updates need a higher version and the same signer`() {
        assertTrue(validate(installed = InstalledPackage(1, "1.0", setOf(cert))) is ApkValidationResult.Valid)
        assertTrue(reason(validate(installed = InstalledPackage(2, "1.1.0", setOf(cert)))).contains("already installed"))
        assertTrue(reason(validate(installed = InstalledPackage(3, "1.2", setOf(cert)))).contains("Downgrades"))
        assertTrue(reason(validate(installed = InstalledPackage(1, "1.0", setOf("e".repeat(64))))).contains("different key"))
    }

    @Test
    fun `debug builds produce warnings`() {
        val r = validate(m = meta(debuggable = true)) as ApkValidationResult.Valid
        assertEquals(1, r.warnings.size)
    }
}
