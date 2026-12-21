package dev.utmity.titanime

/**
 * JNI bridge to the vendored Haas speech engine (native/haas, Apache-2.0,
 * originally from Haas Voice v0.3.6 by Studio Yebisu). The library is built
 * by CI for arm64-v8a only; loading can fail on other ABIs or when the .so
 * was not packaged, so callers must go through [available] instead of
 * touching the external functions directly.
 */
internal object HaasNative {
    val available: Boolean = try {
        System.loadLibrary("haas_android")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    } catch (_: SecurityException) {
        false
    }

    external fun nativeLoadModel(path: String, threads: Int): String
    external fun nativeTranscribePcm16(pcm16: ShortArray): String
    external fun nativeGetRssMb(): Double
}
