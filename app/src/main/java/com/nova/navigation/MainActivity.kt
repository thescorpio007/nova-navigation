package com.nova.navigation

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.MapLoadingErrorCallback
import com.mapbox.maps.MapView
import com.mapbox.common.MapboxOptions
import com.mapbox.maps.Style
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.locationcomponent.OnIndicatorPositionChangedListener
import com.mapbox.maps.plugin.locationcomponent.createDefault2DPuck
import com.mapbox.maps.plugin.locationcomponent.location

/** Stage 1: full-screen map, your GPS position, and a Settings button. */
class MainActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private var mapView: MapView? = null
    private var follow = true

    private val positionListener = OnIndicatorPositionChangedListener { point: Point ->
        if (follow) {
            mapView?.mapboxMap?.setCamera(CameraOptions.Builder().center(point).zoom(16.0).build())
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var polling = false
    private var asking = false
    private var lastStatusPush = 0L
    private val answered = HashSet<String>()

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            pollRelay()
            handler.postDelayed(this, 60_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        root = FrameLayout(this)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        polling = true
        handler.postDelayed(pollTask, 5_000)
        // Daily update check
        if (System.currentTimeMillis() - Prefs.lastUpdateCheck(this) > 24L * 3600 * 1000) {
            UpdateFlow.run(this, manual = false)
        }
    }

    override fun onPause() {
        super.onPause()
        polling = false
        handler.removeCallbacks(pollTask)
    }

    override fun onStop() {
        super.onStop()
        kotlin.concurrent.thread { DownloadStore.exportAll(applicationContext) }
    }

    /** Claude connector: checked once a minute, only while the app is open. */
    private fun pollRelay() {
        if (Prefs.relayToken(this).isEmpty()) return
        kotlin.concurrent.thread {
            val now = System.currentTimeMillis()
            if (now - lastStatusPush > 3600_000) {
                lastStatusPush = now
                Relay.pushStatus(applicationContext)
            }
            val next = Relay.pending(applicationContext).firstOrNull { it.id !in answered }
            if (next != null) runOnUiThread { askAboutRequest(next) }
        }
    }

    private fun askAboutRequest(p: Relay.PendingRequest) {
        if (asking || isFinishing) return
        asking = true
        var decided = false
        fun finish(ok: Boolean) {
            if (decided) return
            decided = true
            asking = false
            answered.add(p.id)
            kotlin.concurrent.thread { Relay.respond(applicationContext, p, ok) }
        }
        val dlg = androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle("Claude test request")
            .setMessage("Claude asks for: ${p.tool}\n\nNothing personal is sent (no tokens, positions or trips).")
            .setCancelable(false)
            .setPositiveButton("Accept") { _, _ -> finish(true) }
            .setNegativeButton("No") { _, _ -> finish(false) }
            .create()
        dlg.show()
        // No answer = No, after 2 minutes.
        handler.postDelayed({ if (!decided) { dlg.dismiss(); finish(false) } }, 120_000)
    }

    override fun onStart() {
        super.onStart()
        buildScreen()
    }

    private fun buildScreen() {
        try {
            buildScreenInner()
        } catch (e: Throwable) {
            // The app must survive any map problem: log it, show a plain message, offer a retry.
            NovaLog.error("MAP", "Could not build the map screen", e)
            root.removeAllViews()
            mapView = null
            message("The map could not start.\nThe problem was recorded in Settings › Issues & history.\n\nTap to retry.")
            root.setOnClickListener { root.setOnClickListener(null); buildScreen() }
            addSettingsButton()
        }
    }

    private fun buildScreenInner() {
        root.removeAllViews()
        mapView = null

        NovaLog.takeLastCrash()?.let {
            NovaLog.warn("RECOVERED", "The app closed unexpectedly last time: $it")
            android.widget.Toast.makeText(this, "Nova recovered from an unexpected close. See Issues & history.", android.widget.Toast.LENGTH_LONG).show()
        }

        val token = Prefs.mapboxToken(this)
        if (Prefs.provider(this) != Prefs.MAPBOX) {
            message("This map provider arrives in stage 5.\nChoose Mapbox in Settings for now.")
        } else if (token.isEmpty()) {
            message("Enter your Mapbox public token in Settings to show the map.")
        } else {
            MapboxOptions.accessToken = token
            val mv = MapView(this)
            mapView = mv
            root.addView(mv, FrameLayout.LayoutParams(-1, -1))
            mv.mapboxMap.subscribeMapLoadingError(MapLoadingErrorCallback { err ->
                NovaLog.error("MAP", "Map loading error: ${err.type} ${err.message}")
            })
            mv.mapboxMap.loadStyle(Style.MAPBOX_STREETS) {
                NovaLog.info("MAP", "Style loaded")
            }
            askLocation()
        }
        addSettingsButton()
    }

    private fun message(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            textSize = 18f
            gravity = Gravity.CENTER
            setPadding(48, 48, 48, 48)
        }
        root.addView(tv, FrameLayout.LayoutParams(-1, -1))
    }

    private fun addSettingsButton() {
        val b = TextView(this).apply {
            text = "⚙"
            textSize = 26f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC1A73E8"))
            gravity = Gravity.CENTER
            setOnClickListener { startActivity(Intent(this@MainActivity, SettingsActivity::class.java)) }
        }
        val lp = FrameLayout.LayoutParams(140, 140, Gravity.TOP or Gravity.END)
        lp.setMargins(0, 120, 32, 0)
        root.addView(b, lp)

        val recenter = TextView(this).apply {
            text = "◎"
            textSize = 26f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#CC1A73E8"))
            gravity = Gravity.CENTER
            visibility = if (mapView != null) View.VISIBLE else View.GONE
            setOnClickListener { follow = true }
        }
        val lp2 = FrameLayout.LayoutParams(140, 140, Gravity.BOTTOM or Gravity.END)
        lp2.setMargins(0, 0, 32, 160)
        root.addView(recenter, lp2)
    }

    private fun askLocation() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            showPosition()
        } else {
            ActivityCompat.requestPermissions(
                this,
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                1
            )
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, perms, results)
        if (code == 1 && results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) showPosition()
    }

    private fun showPosition() {
        val mv = mapView ?: return
        mv.location.updateSettings {
            enabled = true
            pulsingEnabled = true
            locationPuck = createDefault2DPuck(withBearing = true)
        }
        mv.location.addOnIndicatorPositionChangedListener(positionListener)
        mv.gestures.addOnMoveListener(object : com.mapbox.maps.plugin.gestures.OnMoveListener {
            override fun onMoveBegin(detector: com.mapbox.android.gestures.MoveGestureDetector) { follow = false }
            override fun onMove(detector: com.mapbox.android.gestures.MoveGestureDetector) = false
            override fun onMoveEnd(detector: com.mapbox.android.gestures.MoveGestureDetector) {}
        })
    }
}
