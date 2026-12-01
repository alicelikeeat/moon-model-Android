package com.moonmodel.studio.core.nativebridge

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * libmoonnative 的 JNI 入口（native/jni/moon_jni.cpp）。
 * Android 上由 System.loadLibrary 加载；JVM 测试用系统属性 moon.native.lib 指向宿主机构建的 .so。
 */
object MoonNative {
    @Volatile private var loaded = false
    private var loadError: Throwable? = null

    @Synchronized
    fun ensureLoaded() {
        if (loaded) return
        loadError?.let { throw IllegalStateException("libmoonnative 加载失败 / failed to load libmoonnative: ${it.message}", it) }
        try {
            val path = System.getProperty("moon.native.lib")
            if (path != null) System.load(path) else System.loadLibrary("moonnative")
            check(nativeVersion() == 1) { "libmoonnative version mismatch" }
            loaded = true
        } catch (t: Throwable) {
            loadError = t
            throw IllegalStateException("libmoonnative 加载失败 / failed to load libmoonnative: ${t.message}", t)
        }
    }

    val isAvailable: Boolean get() = runCatching { ensureLoaded() }.isSuccess

    @JvmStatic private external fun nativeVersion(): Int
    @JvmStatic private external fun nativeDracoDecode(data: ByteArray, uniqueIds: IntArray): ByteArray
    @JvmStatic private external fun nativeMeshoptDecode(data: ByteArray, count: Int, stride: Int, mode: Int, filter: Int): ByteArray
    @JvmStatic private external fun nativeFbxLoad(path: String): ByteArray

    class DracoAttribute(val uniqueId: Int, val components: Int, val dataType: Int, val values: FloatArray)
    class DracoMesh(val vertexCount: Int, val indices: IntArray, val attributes: Map<Int, DracoAttribute>)

    fun dracoDecode(data: ByteArray, uniqueIds: IntArray): DracoMesh {
        ensureLoaded()
        val b = ByteBuffer.wrap(nativeDracoDecode(data, uniqueIds)).order(ByteOrder.LITTLE_ENDIAN)
        val vc = b.int
        val ic = b.int
        val ac = b.int
        val indices = IntArray(ic) { b.int }
        val attrs = LinkedHashMap<Int, DracoAttribute>()
        repeat(ac) {
            val id = b.int
            val comps = b.int
            val type = b.int
            val values = FloatArray(vc * comps) { b.float }
            if (comps > 0) attrs[id] = DracoAttribute(id, comps, type, values)
        }
        return DracoMesh(vc, indices, attrs)
    }

    /** mode: 0 ATTRIBUTES, 1 TRIANGLES, 2 INDICES；filter: 0 NONE, 1 OCTAHEDRAL, 2 QUATERNION, 3 EXPONENTIAL */
    fun meshoptDecode(data: ByteArray, count: Int, stride: Int, mode: Int, filter: Int): ByteArray {
        ensureLoaded()
        return nativeMeshoptDecode(data, count, stride, mode, filter)
    }

    fun fbxLoad(path: String): ByteArray {
        ensureLoaded()
        return nativeFbxLoad(path)
    }
}
