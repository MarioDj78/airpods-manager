package it.mariodelucia.podsmanager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (Prefs(context).startOnBoot) {
            try {
                PodsService.start(context)
            } catch (_: Exception) {
                // Il sistema può rifiutare l'avvio in background: verrà avviato aprendo l'app.
            }
        }
    }
}
