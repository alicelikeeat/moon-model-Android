package com.moonmodel.studio

import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.filament.Engine
import com.google.android.filament.gltfio.AssetLoader
import com.google.android.filament.gltfio.ResourceLoader
import com.google.android.filament.gltfio.UbershaderProvider
import com.google.android.filament.utils.Utils
import com.google.android.filament.EntityManager
import com.moonmodel.studio.core.scene.GlbExporter
import com.moonmodel.studio.core.scene.SceneLoader
import com.moonmodel.studio.data.AndroidImageCodec
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class FilamentAndUiTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun appLaunchesToLibrary() {
        compose.onNodeWithTag("import").assertExists()
    }

    /** 渲染用的 GLB（Draco + WebP 解压后、WebP 转 PNG）能被 Filament gltfio 加载。 */
    @Test
    fun filamentLoadsRenderGlb() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val f = File(ctx.cacheDir, "fox.glb")
        InstrumentationRegistry.getInstrumentation().context.assets.open("fixtures/tripo-style-draco-webp.glb").use { i -> f.outputStream().use { i.copyTo(it) } }
        val bytes = GlbExporter.export(SceneLoader.load(f), GlbExporter.Options(imageTransform = { AndroidImageCodec.forRendering(it) }, indexNames = true)).first
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            Utils.init()
            val engine = Engine.create()
            val materials = UbershaderProvider(engine)
            val loader = AssetLoader(engine, materials, EntityManager.get())
            val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).put(bytes).also { it.rewind() }
            val asset = loader.createAsset(buffer)
            assertNotNull(asset)
            val resources = ResourceLoader(engine)
            resources.loadResources(asset!!)
            assertTrue(asset.entities.isNotEmpty())
            assertTrue(asset.getFirstEntityByName("${GlbExporter.INDEX_PREFIX}0") != 0)
            assertTrue(asset.instance.animator.animationCount == 3)
            resources.destroy()
            loader.destroyAsset(asset)
            loader.destroy()
            materials.destroyMaterials()
            materials.destroy()
            engine.destroy()
        }
    }
}
