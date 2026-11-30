package com.dror.wifianalyzer

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.bottomnavigation.BottomNavigationView

class MainActivity : AppCompatActivity() {

    lateinit var prefs: Prefs
        private set
    lateinit var scanner: WifiScanner
        private set
    lateinit var store: SurveyStore
        private set

    private lateinit var channels: ChannelsPage
    private lateinit var networks: NetworksPage
    private lateinit var heatmap: HeatmapPage
    private lateinit var pages: List<View>
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var bannerBox: View
    private lateinit var bannerText: TextView
    private lateinit var bannerAction: Button
    private lateinit var bannerClose: Button
    private lateinit var status: TextView

    private val handler = Handler(Looper.getMainLooper())
    private var isResumedNow = false
    private var permanentlyDenied = false
    private var bannerKind: Banner? = null

    private enum class Banner { PERMISSION, WIFI_OFF, LOCATION_OFF, THROTTLE }

    val pickPlan = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        heatmap.onPlanPicked(uri)
    }

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (!hasPermissions()) {
            permanentlyDenied = !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_FINE_LOCATION)
        } else if (isResumedNow) {
            startScanning()
        }
        updateBanner()
    }

    private val scanListener: (Boolean) -> Unit = { onScanResults() }

    private val ticker = object : Runnable {
        override fun run() {
            scanner.intervalMs = if (scanner.throttled) 30_000L else 6_000L
            updateStatus()
            updateBanner()
            heatmap.tick()
            handler.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val root = findViewById<View>(R.id.root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(b.left, b.top, b.right, b.bottom)
            WindowInsetsCompat.CONSUMED
        }
        setSupportActionBar(findViewById<MaterialToolbar>(R.id.toolbar))

        prefs = Prefs(this)
        scanner = WifiScanner(this)
        store = SurveyStore(this)

        bannerBox = findViewById(R.id.bannerBox)
        bannerText = findViewById(R.id.bannerText)
        bannerAction = findViewById(R.id.bannerAction)
        bannerClose = findViewById(R.id.bannerClose)
        status = findViewById(R.id.status)
        bannerAction.setOnClickListener { onBannerAction() }
        bannerClose.setOnClickListener {
            prefs.hideThrottleHint = true
            updateBanner()
        }

        val pageChannels = findViewById<View>(R.id.pageChannels)
        val pageNetworks = findViewById<View>(R.id.pageNetworks)
        val pageHeatmap = findViewById<View>(R.id.pageHeatmap)
        pages = listOf(pageChannels, pageNetworks, pageHeatmap)
        channels = ChannelsPage(this, pageChannels)
        networks = NetworksPage(this, pageNetworks)
        heatmap = HeatmapPage(this, pageHeatmap)

        bottomNav = findViewById(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            showTab(
                when (item.itemId) {
                    R.id.nav_networks -> 1
                    R.id.nav_heatmap -> 2
                    else -> 0
                },
            )
            true
        }
        bottomNav.selectedItemId = when (prefs.tab) {
            1 -> R.id.nav_networks
            2 -> R.id.nav_heatmap
            else -> R.id.nav_channels
        }
        showTab(prefs.tab.coerceIn(0, 2))

        refreshAll()
        if (!hasPermissions()) permLauncher.launch(requiredPermissions())
    }

    override fun onResume() {
        super.onResume()
        isResumedNow = true
        if (hasPermissions()) startScanning()
        updateBanner()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        isResumedNow = false
        handler.removeCallbacks(ticker)
        scanner.removeListener(scanListener)
        scanner.stop()
        heatmap.onPause()
    }

    private fun startScanning() {
        scanner.addListener(scanListener)
        scanner.start()
    }

    private fun showTab(i: Int) {
        pages.forEachIndexed { idx, v -> v.isVisible = idx == i }
        prefs.tab = i
    }

    private fun onScanResults() {
        refreshAll()
        maybeAskSsid()
    }

    fun refreshAll() {
        channels.refresh()
        networks.refresh()
        heatmap.refresh()
        updateStatus()
    }

    // ---------------------------------------------------------------- permissions

    private fun requiredPermissions(): Array<String> {
        val list = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) list += Manifest.permission.NEARBY_WIFI_DEVICES
        return list.toTypedArray()
    }

    private fun granted(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

    private fun hasPermissions(): Boolean =
        granted(Manifest.permission.ACCESS_FINE_LOCATION) &&
            (Build.VERSION.SDK_INT < 33 || granted(Manifest.permission.NEARBY_WIFI_DEVICES))

    @Suppress("DEPRECATION")
    private fun locationOn(): Boolean = try {
        if (Build.VERSION.SDK_INT >= 28) {
            getSystemService(LocationManager::class.java)?.isLocationEnabled ?: true
        } else {
            Settings.Secure.getInt(contentResolver, Settings.Secure.LOCATION_MODE, 0) != 0
        }
    } catch (_: Exception) {
        true
    }

    // ---------------------------------------------------------------- banner + status

    private fun updateBanner() {
        val kind = when {
            !hasPermissions() -> Banner.PERMISSION
            scanner.wifi?.isWifiEnabled == false -> Banner.WIFI_OFF
            !locationOn() -> Banner.LOCATION_OFF
            scanner.throttled && !prefs.hideThrottleHint -> Banner.THROTTLE
            else -> null
        }
        if (kind == bannerKind) return
        bannerKind = kind
        bannerBox.isVisible = kind != null
        bannerClose.isVisible = kind == Banner.THROTTLE
        when (kind) {
            Banner.PERMISSION -> {
                bannerText.text = "Wi-Fi scanning needs the precise Location permission" +
                    (if (Build.VERSION.SDK_INT >= 33) " and Nearby devices." else ".")
                bannerAction.text = "Allow"
            }
            Banner.WIFI_OFF -> {
                bannerText.text = "Wi-Fi is off."
                bannerAction.text = "Turn on"
            }
            Banner.LOCATION_OFF -> {
                bannerText.text = "Location is off. Android needs it on to show Wi-Fi scan results."
                bannerAction.text = "Turn on"
            }
            Banner.THROTTLE -> {
                bannerText.text = "Android allows only 4 scans per 2 minutes. For live updates turn off " +
                    "\"Wi-Fi scan throttling\" in Developer options."
                bannerAction.text = "Open"
            }
            null -> {}
        }
    }

    private fun onBannerAction() {
        when (bannerKind) {
            Banner.PERMISSION ->
                if (permanentlyDenied) {
                    open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                } else {
                    permLauncher.launch(requiredPermissions())
                }
            Banner.WIFI_OFF -> open(
                Intent(if (Build.VERSION.SDK_INT >= 29) Settings.Panel.ACTION_WIFI else Settings.ACTION_WIFI_SETTINGS),
            )
            Banner.LOCATION_OFF -> open(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))
            Banner.THROTTLE -> openDeveloperOptions()
            null -> {}
        }
    }

    private fun open(i: Intent): Boolean = try {
        startActivity(i)
        true
    } catch (_: Exception) {
        false
    }

    private fun openDeveloperOptions() {
        val enabled = try {
            Settings.Global.getInt(contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) != 0
        } catch (_: Exception) {
            true
        }
        if (!enabled || !open(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))) {
            AlertDialog.Builder(this)
                .setTitle("Developer options are hidden")
                .setMessage(
                    "Turn them on first: Settings → About phone → Software information → tap \"Build number\" 7 times. " +
                        "Then open Settings → Developer options and turn off \"Wi-Fi scan throttling\".",
                )
                .setPositiveButton("OK", null)
                .show()
        }
    }

    private fun updateStatus() {
        if (!hasPermissions()) {
            status.text = ""
            return
        }
        val my = prefs.mySsids.sorted().joinToString(", ").ifEmpty { "not set" }
        val t = scanner.resultsTimeMs
        val age = if (t > 0) ((System.currentTimeMillis() - t) / 1000).coerceAtLeast(0) else -1
        status.text = buildString {
            append("My networks: $my · ${scanner.networks.size} access points")
            if (age >= 0) append(" · updated ${if (age < 90) "$age s" else "${age / 60} min"} ago")
        }
    }

    // ---------------------------------------------------------------- my network

    private fun maybeAskSsid() {
        if (prefs.mySsids.isNotEmpty() || prefs.askedSsid) return
        if (scanner.networks.none { it.ssid.isNotEmpty() }) return
        prefs.askedSsid = true
        showSsidPicker()
    }

    /** Multi-select list of the networks around, with the user's current choice ticked. */
    private fun showSsidPicker() {
        val current = prefs.mySsids
        val connected = scanner.currentLink()?.ssid ?: ""
        val levels = scanner.networks.filter { it.ssid.isNotEmpty() }
            .groupBy { it.ssid }
            .mapValues { (_, list) -> list.maxOf { it.level } }
        // Connected first, then my networks, then the rest by signal; keep chosen ones even if not seen now.
        val names = (levels.keys + current).distinct().sortedWith(
            compareBy<String>({ it != connected }, { it !in current }, { -(levels[it] ?: -200) }),
        )
        val labels = names.map { ssid ->
            val lvl = levels[ssid]?.let { "  ($it dBm)" } ?: "  (not seen now)"
            ssid + lvl + if (ssid == connected) "  · connected" else ""
        }
        val checked = BooleanArray(names.size) { names[it] in current }
        AlertDialog.Builder(this)
            .setTitle("Which networks are yours?")
            .setMultiChoiceItems(labels.toTypedArray(), checked) { _, which, isChecked -> checked[which] = isChecked }
            .setPositiveButton("Save") { _, _ ->
                setMySsids(names.filterIndexed { i, _ -> checked[i] }.toSet())
            }
            .setNeutralButton("Type a name…") { _, _ ->
                typeSsid(names.filterIndexed { i, _ -> checked[i] }.toSet())
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun typeSsid(keep: Set<String>) {
        val input = EditText(this).apply { setHint("Network name (SSID)") }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(this).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(input)
        }
        AlertDialog.Builder(this)
            .setTitle("Add a network")
            .setView(box)
            .setPositiveButton("Add") { _, _ ->
                val name = input.text.toString().trim()
                setMySsids(if (name.isEmpty()) keep else keep + name)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun setMySsids(ssids: Set<String>) {
        prefs.mySsids = ssids
        refreshAll()
    }

    // ---------------------------------------------------------------- menu

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        menu.findItem(R.id.action_us)?.isChecked = prefs.usChannels
        return super.onPrepareOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_ssid -> showSsidPicker()
            R.id.action_scan -> if (!scanner.requestScan()) {
                Toast.makeText(this, "Android refused the scan (limit: 4 per 2 minutes). Showing the latest results.", Toast.LENGTH_LONG).show()
            }
            R.id.action_us -> {
                prefs.usChannels = !prefs.usChannels
                item.isChecked = prefs.usChannels
                refreshAll()
            }
            R.id.action_throttle -> openDeveloperOptions()
            R.id.action_help -> showHelp()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun showHelp() {
        AlertDialog.Builder(this)
            .setTitle("How to use")
            .setMessage(
                "Channels: each hump is one access point. Height = signal strength (dBm), width = channel width. " +
                    "Your networks are the thick amber ones (★). The green area is the recommended channel.\n\n" +
                    "The recommendation adds up how much of the other networks' signal falls on each channel " +
                    "(strong neighbours count much more than weak ones) and picks the quietest one.\n\n" +
                    "Heat map: create a survey with a floor plan picture or a blank grid. Stand somewhere, tap that spot, " +
                    "press Measure here. When the phone is connected to your network it averages the link signal for " +
                    "5 seconds; otherwise it averages up to 3 scans. Green = strong, red = weak.\n\n" +
                    "dBm guide: -30 to -55 excellent, -55 to -65 good, -65 to -72 fair, below -75 weak.\n\n" +
                    "Android allows apps only 4 Wi-Fi scans per 2 minutes. Turn off \"Wi-Fi scan throttling\" " +
                    "in Developer options for live updates.",
            )
            .setPositiveButton("OK", null)
            .show()
    }
}
