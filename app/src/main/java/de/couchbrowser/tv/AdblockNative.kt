package de.couchbrowser.tv

/** Thin JNI surface. The native methods match `adblock-jni/src/lib.rs`. */
internal object AdblockNative {

    val available: Boolean = try {
        System.loadLibrary("adblock_jni")
        true
    } catch (_: Throwable) {
        false
    }

    @JvmStatic
    external fun nativeBuild(
        listPaths: Array<String>,
        resourcesPath: String,
        cachePath: String
    ): Long

    @JvmStatic
    external fun nativeLoad(cachePath: String, resourcesPath: String): Long

    @JvmStatic
    external fun nativeFree(handle: Long)

    @JvmStatic
    external fun nativeCheck(
        handle: Long,
        url: String,
        sourceUrl: String,
        requestType: String,
        method: String
    ): String

    @JvmStatic
    external fun nativeCosmetic(handle: Long, url: String): String

    @JvmStatic
    external fun nativeHiddenSelectors(
        handle: Long,
        classes: Array<String>,
        ids: Array<String>,
        exceptions: Array<String>
    ): String
}
