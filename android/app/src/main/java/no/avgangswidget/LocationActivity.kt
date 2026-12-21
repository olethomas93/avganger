package no.avgangswidget

import android.appwidget.AppWidgetManager
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch

/**
 * Usynlig aktivitet som åpnes fra ↻ i en «nærmeste holdeplasser»-widget:
 * henter fersk posisjon (mens appen er i bruk), lagrer den og oppdaterer widgeten.
 */
class LocationActivity : AppCompatActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID

    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) locate()
        else {
            Toast.makeText(this, R.string.location_denied, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (LocationHelper.hasPermission(this)) locate() else permission.launch(LocationHelper.PERMISSIONS)
    }

    private fun locate() {
        if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) WidgetRenderer.showRefreshing(this, widgetId, getString(R.string.finding_position))
        lifecycleScope.launch {
            val loc = LocationHelper.current(this@LocationActivity)
            if (loc == null) Toast.makeText(this@LocationActivity, R.string.location_unavailable, Toast.LENGTH_LONG).show()
            LocationHelper.remember(this@LocationActivity, loc)
            RefreshWorker.refreshNow(this@LocationActivity,
                if (widgetId != AppWidgetManager.INVALID_APPWIDGET_ID) intArrayOf(widgetId) else null)
            finish()
        }
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }
}
