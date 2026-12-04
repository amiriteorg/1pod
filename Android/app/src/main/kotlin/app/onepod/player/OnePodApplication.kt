package app.onepod.player

import android.app.Application
import app.onepod.core.Pictures

/**
 * The app. Its AppModel lives as long as the process, because the Activity and PlaybackService
 * share it: sound goes on with the screen off and the Activity gone, and the notification and the
 * lock screen talk to the same model the wheel does.
 */
class OnePodApplication : Application() {
    lateinit var model: AppModel
        private set

    override fun onCreate() {
        super.onCreate()
        Pictures.installed = AndroidPictures
        model = AppModel(this)
    }
}
