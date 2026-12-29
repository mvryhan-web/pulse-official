package app.deepsyq.pulse.settings

import android.graphics.Color
import android.os.Bundle
import android.widget.Button
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import app.deepsyq.pulse.BuildConfig
import app.deepsyq.pulse.R
import app.deepsyq.pulse.notifications.PulseNotificationManager
import app.deepsyq.pulse.offline.PulseOfflineStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class NativeSettingsActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.parseColor("#0A0A0D")
        window.navigationBarColor = Color.parseColor("#0A0A0D")
        setContentView(R.layout.activity_native_settings)

        val store = PulseOfflineStore(this)
        val tvStats = findViewById<TextView>(R.id.tvSettingsCacheStats)
        val refreshStats = {
            val st = store.getStats()
            tvStats.text = "${st.count} tracks saved (${st.usedMB} MB / ${st.maxMB} MB private cache)"
        }
        refreshStats()

        bindSwitch(R.id.swBgPlayback, "bg_playback", true)
        bindSwitch(R.id.swNotifAll, "notif_enabled", true)
        bindSwitch(R.id.swNotifDm, "notif_dm", true)
        bindSwitch(R.id.swNotifCharts, "notif_charts", true)
        bindSwitch(R.id.swNotifRewards, "notif_rewards", true)

        findViewById<Button>(R.id.btnTestAndroidNotif).setOnClickListener {
            val ok = PulseNotificationManager.sendTestNotification(this)
            Toast.makeText(
                this,
                if (ok) "System notification sent" else "Grant Notification permission in Android Settings",
                Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<Button>(R.id.btnVerifyOfflineRights).setOnClickListener {
            CoroutineScope(Dispatchers.IO).launch {
                val (checked, pruned) = store.syncRightsWithServer(BuildConfig.PULSE_ORIGIN)
                withContext(Dispatchers.Main) {
                    refreshStats()
                    Toast.makeText(this@NativeSettingsActivity, "Rights verified ($checked checked, $pruned pruned)", Toast.LENGTH_SHORT).show()
                }
            }
        }

        findViewById<Button>(R.id.btnBackSettings).setOnClickListener { finish() }
    }

    private fun bindSwitch(id: Int, prefKey: String, def: Boolean) {
        val sw = findViewById<Switch>(id)
        sw.isChecked = PulseNotificationManager.getPref(this, prefKey, def)
        sw.setOnCheckedChangeListener { _, checked ->
            PulseNotificationManager.setPref(this, prefKey, checked)
        }
    }
}
