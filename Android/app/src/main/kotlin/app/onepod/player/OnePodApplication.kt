package app.onepod.player

import android.app.Application
import app.onepod.core.Pictures

class OnePodApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        Pictures.installed = AndroidPictures
    }
}
