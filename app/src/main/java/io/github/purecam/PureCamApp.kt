package io.github.purecam

import android.app.Application
import android.hardware.camera2.CameraManager
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.LensCatalog
import io.github.purecam.camera.LensSet

class PureCamApp : Application() {
    /** Only instrumented tests replace this, to imitate another phone's lenses. */
    var lensSource: (CameraManager) -> LensSet = LensCatalog::discover

    val engine: CameraEngine by lazy { CameraEngine(this, lensSource) }
}
