package com.sos.relay

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.*
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.*

class MainActivity : Activity() {
    private val service = "com.sos.relay"
    private val myName = UUID.randomUUID().toString().take(8)
    private val peers = mutableSetOf<String>()
    private val client by lazy { Nearby.getConnectionsClient(this) }
    private val prefs by lazy { getSharedPreferences("sos", MODE_PRIVATE) }
    private var location: Location? = null
    private lateinit var status: TextView
    private lateinit var list: LinearLayout

    private val gps = object : LocationListener {
        override fun onLocationChanged(l: Location) { location = l }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Needed on old Android")
        override fun onStatusChanged(provider: String?, s: Int, extras: Bundle?) {}
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        buildScreen()
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) wanted += listOf(Manifest.permission.BLUETOOTH_ADVERTISE,
            Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.NEARBY_WIFI_DEVICES
        requestPermissions(wanted.toTypedArray(), 1)
    }

    private fun buildScreen() {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 40, 40, 40)
        }
        fun label(t: String, size: Float = 16f) = TextView(this).apply {
            text = t; textSize = size; setTextColor(Color.WHITE); box.addView(this)
        }
        fun field(h: String, key: String) = EditText(this).apply {
            hint = h; setText(prefs.getString(key, "")); setTextColor(Color.WHITE)
            setHintTextColor(Color.LTGRAY); box.addView(this)
        }
        fun button(t: String, action: () -> Unit) = Button(this).apply {
            text = t; setOnClickListener { action() }; box.addView(this)
        }
        label("SOS Relay", 34f)
        box.addView(RadarView(this), LinearLayout.LayoutParams(-1, 300))
        status = label("Starting...")
        val name = field("Your name", "name")
        val phone = field("Send to, e.g. +919876543210", "phone")
        val message = field("Message", "message")
        button("SEND SOS") {
            val to = phone.text.toString().replace(" ", "")
            val who = name.text.toString().trim()
            val body = message.text.toString().trim().ifEmpty { "I am in danger. Please help." }
            if (who.isEmpty() || !to.matches(Regex("\\+\\d{8,15}"))) {
                toast("Enter your name and number with country code")
            } else {
                prefs.edit().putString("name", who).putString("phone", to)
                    .putString("message", body).apply()
                val where = location?.let { "https://maps.google.com/?q=${it.latitude},${it.longitude}" }
                    ?: "unknown"
                val sos = JSONObject().put("id", UUID.randomUUID().toString()).put("to", to)
                    .put("text", "SOS from $who: ${body.take(300)} Location: $where")
                save(sos)
                peers.forEach { send(it, sos) }
                toast("Saved. It will pass to nearby phones.")
            }
        }
        button("Past earthquakes near me") { quakes() }
        label("Messages (use Send SMS when this phone has signal)")
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(list)
        setContentView(ScrollView(this).apply {
            setBackgroundColor(Color.rgb(8, 38, 58)); addView(box)
        })
        showMessages()
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()

    private fun messages(): List<JSONObject> {
        val a = JSONArray(prefs.getString("list", "[]"))
        return (0 until a.length()).map { a.getJSONObject(it) }
    }

    private fun save(sos: JSONObject) {
        val all = (listOf(sos) + messages()).take(50)
        prefs.edit().putString("list", JSONArray(all).toString()).apply()
        showMessages()
    }

    private fun showMessages() {
        list.removeAllViews()
        messages().forEach { m ->
            list.addView(TextView(this).apply {
                text = "To ${m.getString("to")}\n${m.getString("text")}"
                setTextColor(Color.WHITE); setPadding(0, 30, 0, 0)
            })
            list.addView(Button(this).apply {
                text = "Send SMS"
                setOnClickListener {
                    val i = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + m.getString("to")))
                        .putExtra("sms_body", m.getString("text"))
                    try { startActivity(i) } catch (e: Exception) { toast("No SMS app found") }
                }
            })
        }
    }

    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (r.isEmpty() || r.any { it != PackageManager.PERMISSION_GRANTED }) {
            status.text = "Allow all permissions in Settings, then reopen the app."
            return
        }
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        try {
            location = manager.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 10000L, 10f, gps)
        } catch (e: SecurityException) { toast("Location not allowed") }
        catch (e: IllegalArgumentException) { toast("No GPS on this phone") }
        startRelay()
    }

    private fun startRelay() {
        val strategy = Strategy.P2P_CLUSTER
        client.startAdvertising(myName, service, connection,
            AdvertisingOptions.Builder().setStrategy(strategy).build())
            .addOnFailureListener { status.text = "Turn on Bluetooth, Wi-Fi and Location, then reopen." }
        client.startDiscovery(service, discovery,
            DiscoveryOptions.Builder().setStrategy(strategy).build())
            .addOnSuccessListener { status.text = "Searching for nearby phones..." }
            .addOnFailureListener { status.text = "Turn on Bluetooth, Wi-Fi and Location, then reopen." }
    }

    private val discovery = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            // Only one side asks, so two phones do not collide.
            if (myName < info.endpointName) client.requestConnection(myName, id, connection)
        }
        override fun onEndpointLost(id: String) {}
    }

    private val connection = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            client.acceptConnection(id, payloads)
        }
        override fun onConnectionResult(id: String, result: ConnectionResolution) {
            if (result.status.isSuccess) {
                peers.add(id)
                messages().forEach { send(id, it) }
                status.text = "Connected phones: ${peers.size}"
            }
        }
        override fun onDisconnected(id: String) {
            peers.remove(id)
            status.text = "Connected phones: ${peers.size}"
        }
    }

    private fun send(id: String, sos: JSONObject) {
        client.sendPayload(id, Payload.fromBytes(sos.toString().toByteArray()))
    }

    private val payloads = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, payload: Payload) {
            val bytes = payload.asBytes() ?: return
            try {
                val sos = JSONObject(String(bytes))
                val key = sos.getString("id")
                val valid = sos.getString("to").matches(Regex("\\+\\d{8,15}")) &&
                    sos.getString("text").length <= 600
                if (!valid || messages().any { it.getString("id") == key }) return
                save(sos)
                toast("SOS received from a nearby phone")
                peers.filter { it != id }.forEach { send(it, sos) }
            } catch (e: org.json.JSONException) { toast("Ignored a damaged message") }
        }
        override fun onPayloadTransferUpdate(id: String, update: PayloadTransferUpdate) {}
    }

    private fun quakes() {
        val here = location ?: return toast("Waiting for GPS")
        try {
            val rows = assets.open("database.csv").bufferedReader().readLines()
                .map { it.replace("\"", "").split(",") }
            val head = rows.first()
            val la = head.indexOf("Latitude")
            val lo = head.indexOf("Longitude")
            val mg = head.indexOf("Magnitude")
            val near = rows.drop(1).filter {
                val out = FloatArray(1)
                Location.distanceBetween(here.latitude, here.longitude,
                    it[la].toDouble(), it[lo].toDouble(), out)
                out[0] <= 500000
            }
            val top = near.maxOfOrNull { it[mg].toDouble() }
            toast(if (top == null) "None recorded within 500 km"
                  else "${near.size} within 500 km, strongest magnitude $top")
        } catch (e: Exception) { toast("Add the Kaggle database.csv to assets") }
    }

    override fun onDestroy() {
        client.stopAllEndpoints()
        client.stopAdvertising()
        client.stopDiscovery()
        (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(gps)
        super.onDestroy()
    }
}
