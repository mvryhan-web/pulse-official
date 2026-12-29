package app.deepsyq.pulse

import android.app.Application
import app.deepsyq.pulse.notifications.PulseNotificationManager
import app.deepsyq.pulse.notifications.PulseSyncWorker

class PulseApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PulseNotificationManager.ensureChannels(this)
        PulseSyncWorker.schedule(this)
    }
}
