package dev.utmity.titanime

import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/**
 * Pinned Haas-ja-v1.5 quantized model variants (Apache-2.0, Studio Yebisu).
 * The model is never bundled or downloaded by the IME: the user imports the
 * .safetensors file through the settings screen and it is accepted only when
 * both size and SHA-256 match a pinned variant, so a truncated or substituted
 * file can never reach the native engine.
 */
internal object HaasModelPolicy {
    internal data class Variant(
        val id: String,
        val title: String,
        val filename: String,
        val bytes: Long,
        val sha256: String,
    )

    val variants = listOf(
        Variant(
            id = "v1.5-ternary",
            title = "三値版 v1.5（168MiB）",
            filename = "haas-ja-v1.5-ternary.safetensors",
            bytes = 176_211_094L,
            sha256 = "7336e3c5430803d504587f0365b16488f444116f6c6b8f087c57ceb62f0ab1c7",
        ),
        Variant(
            id = "v1.5-q4",
            title = "4ビット版 v1.5（323MiB）",
            filename = "haas-ja-v1.5-q4.safetensors",
            bytes = 338_528_822L,
            sha256 = "559901173f1b651fea2d6c776d3eef2b1b69a857b7a31cb7043a38c05c62443f",
        ),
    )

    fun variantOfSize(bytes: Long): Variant? = variants.firstOrNull { it.bytes == bytes }

    fun modelDir(filesDir: File): File = File(filesDir, "haas-model")

    fun installedFile(filesDir: File, variant: Variant): File? =
        File(modelDir(filesDir), variant.filename).takeIf { it.isFile && it.length() == variant.bytes }

    /** First installed variant, preferring the higher-accuracy q4 build. */
    fun installed(filesDir: File): Pair<Variant, File>? =
        variants.asReversed().firstNotNullOfOrNull { variant ->
            installedFile(filesDir, variant)?.let { variant to it }
        }

    /**
     * Copies [input] into internal storage while hashing it. The copy lands in
     * a temporary file first and is only promoted to the variant filename when
     * size and SHA-256 both match; on any mismatch the temporary file is
     * removed and null is returned.
     */
    fun importModel(filesDir: File, input: InputStream): Variant? {
        val dir = modelDir(filesDir)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val temp = File(dir, "import.tmp")
        val digest = MessageDigest.getInstance("SHA-256")
        var total = 0L
        try {
            temp.outputStream().use { out ->
                val buffer = ByteArray(1 shl 20)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    if (total > variants.maxOf { it.bytes }) return null
                    digest.update(buffer, 0, read)
                    out.write(buffer, 0, read)
                }
            }
        } catch (_: Exception) {
            temp.delete()
            return null
        }
        val hash = digest.digest().joinToString("") { "%02x".format(it) }
        val variant = variants.firstOrNull { it.bytes == total && it.sha256 == hash }
        if (variant == null) {
            temp.delete()
            return null
        }
        val target = File(dir, variant.filename)
        if (target.exists()) target.delete()
        if (!temp.renameTo(target)) {
            temp.delete()
            return null
        }
        return variant
    }
}
