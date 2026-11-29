package com.p2m.bodyscan

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class BodyScanApp : Application() {
    override fun onCreate() {
        super.onCreate()
        com.p2m.bodyscan.human.HumanProvider.init(assets)
        // Parse the 8 MB human model once, in the background, so the Result screen does not pay for it.
        Thread({ runCatching { com.p2m.bodyscan.human.HumanProvider.body() } }, "human-warmup").apply { priority = Thread.MIN_PRIORITY }.start()
        if (applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            val dir = getExternalFilesDir(null)
            com.p2m.bodyscan.human.HumanAvatar.textureDump = { argb, size ->
                runCatching {
                    val bmp = android.graphics.Bitmap.createBitmap(argb, size, size, android.graphics.Bitmap.Config.ARGB_8888)
                    java.io.File(dir, "human_tex.png").outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
                }
            }
        }
    }
}
