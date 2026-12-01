package com.moonmodel.studio.ui.video

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.moonmodel.studio.core.math.Vec3
import com.moonmodel.studio.core.motion.BodyFrame
import com.moonmodel.studio.core.motion.BodyPoint
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext

/**
 * 从视频逐帧识别 3D 人体姿态（MediaPipe Pose Landmarker 的 world landmarks，在设备上运行，不联网）。
 * 对应 iOS VideoPoseExtractor（Apple Vision 3D 人体姿态）。
 */
object PoseExtractor {
    const val MODEL = "pose_landmarker_full.task"

    class Result(val frames: List<BodyFrame?>, val times: List<Double>, val image: List<Map<BodyPoint, Pair<Float, Float>>?>, val width: Int, val height: Int) {
        val detectedRatio: Double get() = if (frames.isEmpty()) 0.0 else frames.count { it != null }.toDouble() / frames.size
    }

    class ExtractException(message: String) : Exception(message)

    // MediaPipe 33 点 → Moon Studio 15 点（左右都是人物自己的左右，与 Vision 相同）
    private const val NOSE = 0
    private const val EAR_L = 7; private const val EAR_R = 8
    private const val SH_L = 11; private const val SH_R = 12
    private const val EL_L = 13; private const val EL_R = 14
    private const val WR_L = 15; private const val WR_R = 16
    private const val HIP_L = 23; private const val HIP_R = 24
    private const val KN_L = 25; private const val KN_R = 26
    private const val AN_L = 27; private const val AN_R = 28

    fun duration(context: Context, uri: Uri): Double {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
        } catch (_: Exception) { 0.0 } finally { r.release() }
    }

    fun thumbnail(context: Context, uri: Uri, time: Double): Bitmap? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            frame(r, time, 480)
        } catch (_: Exception) { null } finally { r.release() }
    }

    private fun frame(r: MediaMetadataRetriever, t: Double, maxEdge: Int): Bitmap? {
        val us = (t * 1_000_000).toLong()
        return if (Build.VERSION.SDK_INT >= 27) r.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST, maxEdge, maxEdge)
        else r.getFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST)
    }

    /** 在 [start, end] 内按 fps 采样并识别。 */
    suspend fun extract(context: Context, uri: Uri, start: Double, end: Double, fps: Double, progress: (Double) -> Unit): Result {
        val landmarker = try {
            PoseLandmarker.createFromOptions(
                context,
                PoseLandmarker.PoseLandmarkerOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                    .setRunningMode(RunningMode.VIDEO)
                    .setNumPoses(1)
                    .setMinPoseDetectionConfidence(0.5f)
                    .setMinPosePresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .build(),
            )
        } catch (e: Exception) {
            throw ExtractException("无法启动姿态识别（${e.message}） / Pose detection failed to start (${e.message})")
        }
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, uri)
            val count = maxOf(2, Math.round((end - start) * fps).toInt() + 1)
            val times = (0 until count).map { start + it / fps }.filter { it <= end + 1e-6 }
            val frames = ArrayList<BodyFrame?>()
            val image = ArrayList<Map<BodyPoint, Pair<Float, Float>>?>()
            var w = 0; var h = 0
            var hip0: Pair<Float, Float>? = null
            var pxPerMeter = 0f
            for ((i, t) in times.withIndex()) {
                coroutineContext.ensureActive()
                val bmp = frame(retriever, t, 960)
                if (bmp == null) { frames.add(null); image.add(null); continue }
                w = bmp.width; h = bmp.height
                val result = landmarker.detectForVideo(BitmapImageBuilder(bmp).build(), Math.round((t - start) * 1000) + i.toLong())
                val world = result.worldLandmarks().firstOrNull()
                val norm = result.landmarks().firstOrNull()
                if (world == null || norm == null || world.size < 33) { frames.add(null); image.add(null); progress((i + 1.0) / times.size); continue }
                fun wp(k: Int) = Vec3(world[k].x(), world[k].y(), world[k].z())
                fun mid(a: Vec3, b: Vec3) = (a + b) / 2f
                fun np(k: Int) = Pair(norm[k].x() * bmp.width, norm[k].y() * bmp.height)
                fun visible(k: Int) = norm[k].visibility().orElse(1f) > 0.3f
                // world landmarks 以髋中点为原点：用画面里髋中点的位移估计身体在画面平面内的移动（冲刺 / 跳起）
                val hipPx = Pair((np(HIP_L).first + np(HIP_R).first) / 2, (np(HIP_L).second + np(HIP_R).second) / 2)
                if (hip0 == null) {
                    hip0 = hipPx
                    val legWorld = (wp(HIP_L) - wp(KN_L)).length() + (wp(KN_L) - wp(AN_L)).length()
                    val legPx = dist(np(HIP_L), np(KN_L)) + dist(np(KN_L), np(AN_L))
                    pxPerMeter = if (legWorld > 0.1f) legPx / legWorld else 0f
                }
                val offset = if (pxPerMeter > 1f) Vec3((hipPx.first - hip0!!.first) / pxPerMeter, (hipPx.second - hip0!!.second) / pxPerMeter, 0f) else Vec3.ZERO
                fun p(k: Int) = wp(k) + offset
                val f = LinkedHashMap<BodyPoint, Vec3>()
                f[BodyPoint.root] = mid(p(HIP_L), p(HIP_R))
                f[BodyPoint.neck] = mid(p(SH_L), p(SH_R))
                f[BodyPoint.head] = if (visible(EAR_L) || visible(EAR_R)) mid(p(EAR_L), p(EAR_R)) else p(NOSE)
                val map = listOf(
                    BodyPoint.shoulderL to SH_L, BodyPoint.elbowL to EL_L, BodyPoint.wristL to WR_L,
                    BodyPoint.shoulderR to SH_R, BodyPoint.elbowR to EL_R, BodyPoint.wristR to WR_R,
                    BodyPoint.hipL to HIP_L, BodyPoint.kneeL to KN_L, BodyPoint.ankleL to AN_L,
                    BodyPoint.hipR to HIP_R, BodyPoint.kneeR to KN_R, BodyPoint.ankleR to AN_R,
                )
                val img = HashMap<BodyPoint, Pair<Float, Float>>()
                for ((bp, k) in map) {
                    img[bp] = np(k)
                    if (visible(k) || bp.name.startsWith("hip") || bp.name.startsWith("shoulder")) f[bp] = p(k)
                }
                frames.add(f)
                image.add(img)
                progress((i + 1.0) / times.size)
            }
            if (frames.none { it != null }) {
                throw ExtractException("视频里没有识别到人。请用全身入镜、光线充足的视频，侧面或 45° 角最好。 / No person found. Use a well-lit, full-body clip, ideally from the side or 45°.")
            }
            return Result(frames, times.map { it - start }, image, w, h)
        } finally {
            retriever.release()
            landmarker.close()
        }
    }

    private fun dist(a: Pair<Float, Float>, b: Pair<Float, Float>) = kotlin.math.hypot(a.first - b.first, a.second - b.second)
}
