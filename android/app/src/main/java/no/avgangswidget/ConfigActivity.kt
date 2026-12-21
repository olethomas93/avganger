package no.avgangswidget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Filter
import android.widget.Filterable
import com.google.android.material.textfield.MaterialAutoCompleteTextView
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.DynamicColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Oppsett av en widget:
 *  1) søk og velg holdeplass
 *  2) velg antall avganger og hvilke linjer/retninger (ingen valgt = alle)
 */
class ConfigActivity : AppCompatActivity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var searchJob: Job? = null

    private var stops: List<EnturApi.Stop> = emptyList()
    private var choices: List<EnturApi.LineChoice> = emptyList()
    private val selected = mutableSetOf<Int>()
    private var selectedStop: EnturApi.Stop? = null
    private var count = Store.DEFAULT_COUNT

    // «Nærmeste holdeplasser»-modus
    private var nearestMode = false
    private var maxStops = 2
    private var radius = 600
    private var onlyBus = false

    // «Reise hjem»-modus
    private var homeMode = false
    private var home: EnturApi.Place? = null
    private var addressJob: Job? = null
    private var suppressAddressSearch = false
    private val placeAdapter = PlaceAdapter()

    /** Hva som skal vises etter at posisjonstillatelsen er gitt. */
    private var afterPermission: () -> Unit = {}
    private val locationPermission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.any { it }) afterPermission()
        else Toast.makeText(this, R.string.location_denied, Toast.LENGTH_LONG).show()
    }

    private fun withLocation(action: () -> Unit) {
        if (LocationHelper.hasPermission(this)) action()
        else { afterPermission = action; locationPermission.launch(LocationHelper.PERMISSIONS) }
    }

    private lateinit var toolbar: MaterialToolbar
    private lateinit var progress: LinearProgressIndicator
    private lateinit var searchPanel: View
    private lateinit var searchMessage: TextView
    private lateinit var stopList: ListView
    private lateinit var linePanel: View
    private lateinit var lineList: android.widget.LinearLayout
    private lateinit var header: View
    private lateinit var linesMessage: TextView
    private lateinit var clearButton: MaterialButton
    private val lineAdapter = LineAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        DynamicColors.applyToActivityIfAvailable(this)
        super.onCreate(savedInstanceState)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Avbryt plassering av widgeten hvis brukeren går ut uten å lagre.
        setResult(RESULT_CANCELED, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        setContentView(R.layout.activity_config)

        toolbar = findViewById(R.id.toolbar)
        progress = findViewById(R.id.progress)
        searchPanel = findViewById(R.id.search_panel)
        searchMessage = findViewById(R.id.search_message)
        stopList = findViewById(R.id.stop_list)
        linePanel = findViewById(R.id.line_panel)
        lineList = findViewById(R.id.line_list)

        header = layoutInflater.inflate(R.layout.config_header, lineList, false)
        linesMessage = header.findViewById(R.id.lines_message)
        clearButton = header.findViewById(R.id.clear)
        lineList.addView(header)
        clearButton.setOnClickListener { selected.clear(); renderLines(); updateClearButton() }

        val slider = header.findViewById<Slider>(R.id.count_slider)
        slider.valueTo = Store.MAX_COUNT.toFloat()
        slider.addOnChangeListener { _, value, _ -> setCount(value.toInt()) }

        val stopsSlider = header.findViewById<Slider>(R.id.stops_slider)
        stopsSlider.addOnChangeListener { _, value, _ -> setMaxStops(value.toInt()) }
        val radiusSlider = header.findViewById<Slider>(R.id.radius_slider)
        radiusSlider.addOnChangeListener { _, value, _ -> setRadius(value.toInt()) }
        val onlyBusSwitch = header.findViewById<MaterialSwitch>(R.id.only_bus)
        onlyBusSwitch.setOnCheckedChangeListener { _, checked -> onlyBus = checked }
        setMaxStops(maxStops)
        setRadius(radius)

        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            showLauncherHelp()
            return
        }

        findViewById<TextView>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = onSearchChanged(s?.toString().orEmpty())
        })
        stopList.adapter = StopAdapter()
        stopList.setOnItemClickListener { _, _, pos, _ -> selectStop(stops[pos]) }
        findViewById<View>(R.id.near_card).setOnClickListener { withLocation { showNearest(null) } }
        findViewById<View>(R.id.home_card).setOnClickListener { withLocation { showHome(null) } }
        setupAddressInput()
        findViewById<MaterialButton>(R.id.save).setOnClickListener { save() }
        toolbar.setNavigationOnClickListener { showSearch() }

        // Ved omkonfigurering: start direkte på steg 2 med eksisterende valg.
        val existing = Store.loadConfig(this, widgetId)
        if (existing != null) {
            toolbar.title = "Endre widget"
            slider.value = existing.count.toFloat()
            if (existing.isHome) {
                showHome(existing)
            } else if (existing.isNearest) {
                stopsSlider.value = existing.maxStops.coerceIn(1, 5).toFloat()
                radiusSlider.value = (existing.radius / 100 * 100).coerceIn(200, 2000).toFloat()
                onlyBusSwitch.isChecked = existing.onlyBus
                showNearest(existing)
            } else {
                selectStop(EnturApi.Stop(existing.stopId, existing.stopName, null), existing.selections)
            }
        } else {
            slider.value = Store.DEFAULT_COUNT.toFloat()
        }
        setCount(slider.value.toInt())
    }

    // ---------- Steg 1: holdeplass ----------

    private fun onSearchChanged(text: String) {
        searchJob?.cancel()
        if (text.trim().length < 2) {
            stops = emptyList()
            (stopList.adapter as BaseAdapter).notifyDataSetChanged()
            searchMessage.text = getString(R.string.search_help)
            searchMessage.visibility = View.VISIBLE
            return
        }
        searchJob = lifecycleScope.launch {
            delay(300) // vent til brukeren har sluttet å skrive
            progress.visibility = View.VISIBLE
            try {
                stops = withContext(Dispatchers.IO) { EnturApi.searchStops(text.trim()) }
                searchMessage.text = getString(R.string.no_stops)
                searchMessage.visibility = if (stops.isEmpty()) View.VISIBLE else View.GONE
            } catch (e: Exception) {
                stops = emptyList()
                searchMessage.text = getString(R.string.error_prefix, e.message ?: e.javaClass.simpleName)
                searchMessage.visibility = View.VISIBLE
            } finally {
                progress.visibility = View.INVISIBLE
            }
            (stopList.adapter as BaseAdapter).notifyDataSetChanged()
        }
    }

    private inner class StopAdapter : BaseAdapter() {
        override fun getCount() = stops.size
        override fun getItem(position: Int) = stops[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_stop, parent, false)
            val s = stops[position]
            v.findViewById<TextView>(R.id.name).text = s.name
            v.findViewById<TextView>(R.id.locality).text = s.locality.orEmpty()
            return v
        }
    }

    // ---------- Steg 2: antall + linjer ----------

    private fun selectStop(stop: EnturApi.Stop, preselected: List<Store.Selection> = emptyList()) {
        selectedStop = stop
        nearestMode = false
        homeMode = false
        header.findViewById<View>(R.id.home_settings).visibility = View.GONE
        header.findViewById<View>(R.id.nearest_settings).visibility = View.GONE
        header.findViewById<View>(R.id.lines_section).visibility = View.VISIBLE
        setCount(count)
        searchPanel.visibility = View.GONE
        linePanel.visibility = View.VISIBLE
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        header.findViewById<TextView>(R.id.stop_title).text = stop.name
        header.findViewById<TextView>(R.id.stop_sub).text = stop.locality.orEmpty()
        header.findViewById<TextView>(R.id.stop_sub).visibility = if (stop.locality == null) View.GONE else View.VISIBLE
        linesMessage.visibility = View.GONE
        choices = emptyList()
        selected.clear()
        renderLines()
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                choices = withContext(Dispatchers.IO) { EnturApi.lineChoices(stop.id) }
                choices.forEachIndexed { i, c ->
                    if (preselected.any { it.lineId == c.lineId && (it.quayId == null || it.quayId == c.quayId) }) selected += i
                }
                if (choices.isEmpty()) {
                    linesMessage.text = getString(R.string.no_lines)
                    linesMessage.visibility = View.VISIBLE
                }
            } catch (e: Exception) {
                linesMessage.text = getString(R.string.error_prefix, e.message ?: e.javaClass.simpleName)
                linesMessage.visibility = View.VISIBLE
            } finally {
                progress.visibility = View.INVISIBLE
            }
            renderLines()
            updateClearButton()
        }
    }

    private fun setCount(n: Int) {
        count = n
        header.findViewById<TextView>(R.id.count_value).text = n.toString()
        header.findViewById<TextView>(R.id.count_title).setText(if (homeMode) R.string.count_trips_title else R.string.count_title)
        header.findViewById<TextView>(R.id.count_help).text = when {
            homeMode && n == 1 -> getString(R.string.count_trips_one)
            homeMode -> getString(R.string.count_trips_many, n)
            nearestMode && n == 1 -> getString(R.string.count_one_per_stop)
            nearestMode -> getString(R.string.count_many_per_stop, n)
            n == 1 -> getString(R.string.count_one)
            else -> getString(R.string.count_many, n)
        }
    }

    private fun setMaxStops(n: Int) {
        maxStops = n
        header.findViewById<TextView>(R.id.stops_value).text = n.toString()
    }

    private fun setRadius(m: Int) {
        radius = m
        header.findViewById<TextView>(R.id.radius_value).text =
            if (m < 1000) "$m m" else String.format(java.util.Locale("nb", "NO"), "%.1f km", m / 1000.0)
    }

    /** Steg 2 for «nærmeste holdeplasser»: innstillinger i stedet for linjevalg. */
    private fun showNearest(existing: Store.Config?) {
        nearestMode = true
        homeMode = false
        header.findViewById<View>(R.id.home_settings).visibility = View.GONE
        selectedStop = null
        choices = emptyList()
        selected.clear()
        renderLines()
        searchPanel.visibility = View.GONE
        linePanel.visibility = View.VISIBLE
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        header.findViewById<TextView>(R.id.stop_title).text = getString(R.string.nearest_title)
        header.findViewById<TextView>(R.id.stop_sub).apply { text = getString(R.string.nearest_sub); visibility = View.VISIBLE }
        header.findViewById<View>(R.id.nearest_settings).visibility = View.VISIBLE
        header.findViewById<View>(R.id.lines_section).visibility = View.GONE
        linesMessage.visibility = View.GONE
        clearButton.visibility = View.GONE
        if (existing == null) header.findViewById<Slider>(R.id.count_slider).value = 3f
        setCount(count)

        // Hent posisjonen nå, så widgeten har noe å vise med en gang.
        val info = header.findViewById<TextView>(R.id.position_info)
        info.text = getString(R.string.position_searching)
        progress.visibility = View.VISIBLE
        lifecycleScope.launch {
            val loc = LocationHelper.current(this@ConfigActivity)
            LocationHelper.remember(this@ConfigActivity, loc)
            info.text = getString(if (loc != null) R.string.position_found else R.string.location_unavailable)
            progress.visibility = View.INVISIBLE
        }
    }

    /** Steg 2 for «reise hjem»: hjemadresse og antall reiser. */
    private fun showHome(existing: Store.Config?) {
        homeMode = true
        nearestMode = false
        selectedStop = null
        choices = emptyList()
        selected.clear()
        renderLines()
        searchPanel.visibility = View.GONE
        linePanel.visibility = View.VISIBLE
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material)
        header.findViewById<TextView>(R.id.stop_title).text = getString(R.string.home_title)
        header.findViewById<TextView>(R.id.stop_sub).apply { text = getString(R.string.home_sub); visibility = View.VISIBLE }
        header.findViewById<View>(R.id.home_settings).visibility = View.VISIBLE
        header.findViewById<View>(R.id.nearest_settings).visibility = View.GONE
        header.findViewById<View>(R.id.lines_section).visibility = View.GONE
        linesMessage.visibility = View.GONE
        clearButton.visibility = View.GONE
        if (existing == null) header.findViewById<Slider>(R.id.count_slider).value = 3f
        setCount(count)

        setHome(existing?.home ?: Store.loadLastHome(this))

        // Hent posisjonen nå, så widgeten har noe å vise med en gang.
        lifecycleScope.launch {
            LocationHelper.remember(this@ConfigActivity, LocationHelper.current(this@ConfigActivity))
        }
    }

    private fun setHome(place: EnturApi.Place?) {
        home = place
        val status = header.findViewById<TextView>(R.id.home_status)
        if (place != null) {
            suppressAddressSearch = true
            header.findViewById<MaterialAutoCompleteTextView>(R.id.home_input).setText(place.label, false)
            suppressAddressSearch = false
            status.text = getString(R.string.home_selected, place.label)
        } else {
            status.text = getString(R.string.home_help)
        }
    }

    private fun setupAddressInput() {
        val input = header.findViewById<MaterialAutoCompleteTextView>(R.id.home_input)
        input.setAdapter(placeAdapter)
        input.setOnItemClickListener { _, _, pos, _ -> placeAdapter.items.getOrNull(pos)?.let(::setHome) }
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (suppressAddressSearch) return
                home = null
                header.findViewById<TextView>(R.id.home_status).text = getString(R.string.home_help)
                val text = s?.toString()?.trim().orEmpty()
                addressJob?.cancel()
                if (text.length < 3) return
                addressJob = lifecycleScope.launch {
                    delay(300)
                    try {
                        placeAdapter.items = withContext(Dispatchers.IO) { EnturApi.searchAddresses(text) }
                        placeAdapter.notifyDataSetChanged()
                        if (placeAdapter.items.isNotEmpty() && input.hasFocus()) input.showDropDown()
                    } catch (e: Exception) {
                        header.findViewById<TextView>(R.id.home_status).text =
                            getString(R.string.error_prefix, e.message ?: e.javaClass.simpleName)
                    }
                }
            }
        })
    }

    /** Forslagsliste for adresser. Filtrerer ikke selv: Entur har allerede sortert treffene. */
    private inner class PlaceAdapter : BaseAdapter(), Filterable {
        var items: List<EnturApi.Place> = emptyList()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position].label
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context)
                .inflate(android.R.layout.simple_list_item_1, parent, false)
            (v as TextView).text = items[position].label
            return v
        }
        override fun getFilter() = object : Filter() {
            override fun performFiltering(constraint: CharSequence?) =
                FilterResults().apply { values = items; count = items.size }
            override fun publishResults(constraint: CharSequence?, results: FilterResults?) = notifyDataSetChanged()
        }
    }

    private fun toggleLine(i: Int) {
        if (i !in choices.indices) return
        if (!selected.add(i)) selected.remove(i)
        renderLines()
        updateClearButton()
    }

    private fun updateClearButton() {
        clearButton.visibility = if (selected.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Tegner linjekortene under innstillingene (første barn er innstillingene). */
    private fun renderLines() {
        while (lineList.childCount > 1) lineList.removeViewAt(1)
        for (i in choices.indices) lineList.addView(lineAdapter.getView(i, null, lineList))
    }

    private inner class LineAdapter : BaseAdapter() {
        override fun getCount() = choices.size
        override fun getItem(position: Int) = choices[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: LayoutInflater.from(parent.context).inflate(R.layout.item_line, parent, false)
            val c = choices[position]
            val checked = position in selected

            val badge = v.findViewById<TextView>(R.id.badge)
            badge.text = LineColors.label(c.publicCode, c.mode)
            badge.setTextColor(LineColors.text(c.textColor))
            badge.background = GradientDrawable().apply {
                cornerRadius = 8 * resources.displayMetrics.density
                setColor(LineColors.background(c.color, c.mode))
            }
            v.findViewById<TextView>(R.id.dest).text =
                if (c.destinations.isEmpty()) getString(R.string.no_departures_day)
                else "→ " + c.destinations.take(3).joinToString(" / ")
            v.findViewById<TextView>(R.id.quay).text = c.quayCode?.let { "${LineColors.quayLabel(c.mode)} $it" } ?: "${LineColors.quayLabel(c.mode)} ukjent"
            v.findViewById<MaterialCheckBox>(R.id.check).isChecked = checked
            (v as MaterialCardView).isChecked = checked
            // Kortet fanger trykket selv, så avkrysning må håndteres her (ikke via ListView).
            v.setOnClickListener { toggleLine(position) }
            return v
        }
    }

    private fun showSearch() {
        if (selectedStop == null && !nearestMode && !homeMode) return
        selectedStop = null
        nearestMode = false
        homeMode = false
        linePanel.visibility = View.GONE
        searchPanel.visibility = View.VISIBLE
        toolbar.navigationIcon = null
    }

    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        if ((selectedStop != null || nearestMode || homeMode) && widgetId != AppWidgetManager.INVALID_APPWIDGET_ID && Store.loadConfig(this, widgetId) == null) {
            showSearch()
        } else {
            super.onBackPressed()
        }
    }

    private fun save() {
        if (homeMode) {
            val h = home
            if (h == null) {
                Toast.makeText(this, R.string.choose_home_first, Toast.LENGTH_LONG).show()
                return
            }
            Store.saveLastHome(this, h)
            Store.saveConfig(this, widgetId, Store.Config("", getString(R.string.home_title), emptyList(), count,
                Store.MODE_HOME, home = h))
            finishSave()
            return
        }
        if (nearestMode) {
            Store.saveConfig(this, widgetId, Store.Config("", getString(R.string.nearest_title), emptyList(), count,
                Store.MODE_NEAREST, maxStops, radius, onlyBus))
            finishSave()
            return
        }
        val stop = selectedStop ?: return
        val selections = selected.sorted().map { i ->
            val c = choices[i]
            Store.Selection(c.lineId, c.quayId, "${c.publicCode} ${c.destinations.firstOrNull().orEmpty()}".trim())
        }
        Store.saveConfig(this, widgetId, Store.Config(stop.id, stop.name, selections, count))
        finishSave()
    }

    private fun finishSave() {
        WidgetRenderer.render(this, AppWidgetManager.getInstance(this), widgetId)
        RefreshWorker.schedulePeriodic(this)
        DepartureWidget.scheduleTick(this)
        RefreshWorker.refreshNow(this, intArrayOf(widgetId))

        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }

    // ---------- Åpnet fra app-skuffen ----------

    private fun showLauncherHelp() {
        toolbar.title = getString(R.string.launcher_title)
        findViewById<View>(R.id.search).let { (it.parent.parent as View).visibility = View.GONE }
        findViewById<View>(R.id.near_card).visibility = View.GONE
        findViewById<View>(R.id.home_card).visibility = View.GONE
        findViewById<View>(R.id.or_label).visibility = View.GONE
        searchMessage.text = getString(R.string.launcher_help)
        searchMessage.textSize = 16f
        val mgr = AppWidgetManager.getInstance(this)
        if (mgr.isRequestPinAppWidgetSupported) {
            val btn = MaterialButton(this).apply {
                text = "Legg widget på hjemskjermen"
                setOnClickListener {
                    mgr.requestPinAppWidget(ComponentName(this@ConfigActivity, DepartureWidget::class.java), null, null)
                }
            }
            (searchPanel as ViewGroup).addView(btn, 2,
                ViewGroup.MarginLayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    .apply { topMargin = (24 * resources.displayMetrics.density).toInt() })
        }
    }
}
