package dev.utmity.titanime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.file.Files

class HaasModelPolicyTest {
    @Test
    fun variantsArePinnedWithSizeAndHash() {
        assertEquals(2, HaasModelPolicy.variants.size)
        for (variant in HaasModelPolicy.variants) {
            assertTrue(variant.bytes > 100_000_000L)
            assertTrue(variant.sha256.matches(Regex("[0-9a-f]{64}")))
            assertEquals(variant, HaasModelPolicy.variantOfSize(variant.bytes))
        }
        assertNull(HaasModelPolicy.variantOfSize(12345L))
    }

    @Test
    fun importRejectsMismatchedContentAndLeavesNoFile() {
        val dir = Files.createTempDirectory("haas-test").toFile()
        try {
            val result = HaasModelPolicy.importModel(dir, ByteArrayInputStream(ByteArray(1024)))
            assertNull(result)
            assertNull(HaasModelPolicy.installed(dir))
            val leftovers = HaasModelPolicy.modelDir(dir).listFiles().orEmpty()
            assertTrue(leftovers.isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun installedPrefersQ4WhenBothPresent() {
        val dir = Files.createTempDirectory("haas-test").toFile()
        try {
            val modelDir = HaasModelPolicy.modelDir(dir).apply { mkdirs() }
            for (variant in HaasModelPolicy.variants) {
                // Sparse file with the pinned length; installed() checks size only,
                // full hash verification happens at import time.
                java.io.RandomAccessFile(java.io.File(modelDir, variant.filename), "rw").use {
                    it.setLength(variant.bytes)
                }
            }
            assertEquals("v1.5-q4", HaasModelPolicy.installed(dir)?.first?.id)
        } finally {
            dir.deleteRecursively()
        }
    }
}
