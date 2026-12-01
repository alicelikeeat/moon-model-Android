package com.moonmodel.studio

import android.app.Application
import com.google.android.filament.utils.Utils
import com.moonmodel.studio.data.AppContainer

class MoonStudioApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        // Filament + gltfio + filament-utils 的原生库
        Utils.init()
        container = AppContainer(this)
    }
}
