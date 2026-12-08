package com.safestep.app

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * FootPilot — walking navigation.
 *
 * No account, no API key:
 *  - the destination comes from the map (a tap) or OpenStreetMap search;
 *  - the walking route comes from the free OSRM walking service;
 *  - the position comes from the phone's own GPS.
 *
 * Behaviour, as agreed:
 *   straight ahead          -> no vibration
 *   turn coming up (< 40 m) -> one short buzz on that side + voice
 *   turn now (< 12 m)       -> long buzzes on that side + voice
 *   off route               -> recalculating pattern + voice
 *   arrived                 -> long-short-long on both + voice
 */
class FootPilot(
    private val context: Context,
    private val prefs: Prefs,
    private val cb: Callback
) {

    interface Callback {
        fun navBuzz(code: String, ttlMs: Int)
        fun navSay(text: String)

        /** Answers a button the wearer tapped, even before Connect. */
        fun navSayNow(text: String)
        fun navStatus(text: String)
        fun navRoute(geoJson: String)
        fun navClear()

        /** Centre the map here (used by "Where am I?"). */
        fun navPoint(lat: Double, lng: Double, name: String)

        /** The walk is over: anything needed only while walking can stop. */
        fun navFinished()
    }

    private data class NavStep(
        val instruction: String,
        val side: Int,        // -1 = left, 0 = straight, 1 = right
        val endLat: Double,
        val endLng: Double,
        val distanceM: Int
    )

    private companion object {
        /** Ring one: the wearer's own locality. */
        const val LOCAL_KM = 30.0

        /** Ring two: the same or a neighbouring state. */
        const val STATE_KM = 300.0

        /** Farther than this is said out loud and never started on its own. */
        const val FAR_KM = 40.0
    }

    private val main = Handler(Looper.getMainLooper())
    private val lm: LocationManager? =
        context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager

    private var steps: ArrayList<NavStep> = ArrayList()
    private var destination: String = ""
    private var destLat: Double = 0.0
    private var destLng: Double = 0.0
    private var totalMeters: Int = 0
    private var stepIndex: Int = 0
    private var announcedApproach: Boolean = false
    private var announcedAt20: Boolean = false
    private var announcedAt10: Boolean = false
    private var navigating: Boolean = false
    private var lastRecalcAt: Long = 0L
    private var lastAnnouncedBucket: Int = -1
    private var lastFix: Location? = null
    private var awaitingWhere = false

    /** The route line itself, so "off the road" is not confused with "far from a turn". */
    private var routePoints: MutableList<DoubleArray> = ArrayList()

    /** Which way the phone is facing, from the compass while a walk is running. */
    private var headingDeg: Float? = null

    /** The last fix was old: wait for a real one before asking for a route. */
    private var awaitingFirstFix = false

    /** Times of the last heading hints, so they are not repeated every second. */
    private var lastHeadingHintAt = 0L
    private var lastStraightHintAt = 0L

    /** Distance to the corner at the last fix, to notice walking past it. */
    private var lastDistToStep = -1f

    /** Standing still: the last time the wearer actually moved. */
    private var lastMoveAt: Long = 0L
    private var lastMoveLat: Double = 0.0
    private var lastMoveLng: Double = 0.0

    /** The last time the next turn was repeated while standing still. */
    private var lastStillReminderAt: Long = 0L

    /** The last time the "turn in 10 metres" warning was said. */
    private var lastNearAt: Long = 0L

    fun isNavigating(): Boolean = navigating

    /**
     * The compass, in degrees from north, while a walk is running.
     *
     * It lets the spoken guidance follow the way the phone (and so the map
     * pointer) is really facing, not just the distance to the next corner.
     */
    fun setHeading(degrees: Float) {
        headingDeg = ((degrees % 360f) + 360f) % 360f
    }

    fun destinationName(): String = destination

    fun hasDestination(): Boolean = destination.isNotBlank() && (destLat != 0.0 || destLng != 0.0)

    fun loadSavedDestination() {
        destination = prefs.getString(Prefs.DESTINATION, "")
        destLat = prefs.getString(Prefs.DEST_LAT, "0").toDoubleOrNull() ?: 0.0
        destLng = prefs.getString(Prefs.DEST_LNG, "0").toDoubleOrNull() ?: 0.0
    }

    /**
     * A place chosen on the map, or found from a spoken name.
     *
     * [startAfter] is the "navigate to …" case: the walk begins as soon as
     * the place is on the map, with no second instruction needed.
     */
    fun setDestination(
        name: String,
        lat: Double,
        lng: Double,
        startAfter: Boolean = false,
        announce: Boolean = true
    ) {
        destination = name.trim().ifBlank { "your destination" }
        destLat = lat
        destLng = lng
        prefs.setString(Prefs.DESTINATION, destination)
        prefs.setString(Prefs.DEST_LAT, lat.toString())
        prefs.setString(Prefs.DEST_LNG, lng.toString())
        cb.navStatus("Destination: $destination")
        if (announce && !startAfter) {
            cb.navSay(
                "Destination set to $destination. Tap start walking, or say, start walking."
            )
        }
    }

    /** Spoken destination: OpenStreetMap finds the place, free of charge. */
    fun searchDestination(query: String, startAfter: Boolean = false) {
        val text = query.trim()
        if (text.isBlank()) return
        cb.navStatus("Looking for $text near you…")
        Thread {
            val found = geocode(text)
            main.post {
                if (found == null) {
                    cb.navStatus("I could not find $text. Try the map instead.")
                    cb.navSay(
                        "I could not find $text anywhere near you. " +
                            "Tap the map to choose the place."
                    )
                } else {
                    val far = found.km >= FAR_KM
                    setDestination(
                        found.name, found.lat, found.lng,
                        startAfter && !far, announce = !far
                    )
                    if (far) {
                        // Never walk to another town by accident: say how far it
                        // is, and wait for a clear "start walking".
                        cb.navStatus("${found.name} — ${distanceWords(found.km)} away")
                        cb.navSay(
                            "The nearest $text I found is ${found.name}, " +
                                "${distanceWords(found.km)} away. " +
                                "Say, start walking, if that is the place."
                        )
                    } else if (startAfter) {
                        start()
                    }
                }
            }
        }.start()
    }

    /** A place the search found, with how far it is from the wearer. */
    private data class Found(
        val name: String,
        val lat: Double,
        val lng: Double,
        val km: Double
    )

    /**
     * The same name exists in many places — every town has a bus stand, and
     * some names repeat in other states. The wearer always means the one close
     * by, so the search looks in rings around them and only widens when
     * nothing at all is found:
     *
     *   1. the same locality — about 30 km around the wearer;
     *   2. own or neighbouring state — about 300 km;
     *   3. anywhere — and even then the nearest match wins, never the first.
     */
    private fun geocode(text: String): Found? {
        val here = lastFix ?: currentLocation()
        val lat0 = here?.latitude
        val lng0 = here?.longitude
        if (lat0 != null && lng0 != null) {
            foundNear(text, lat0, lng0, LOCAL_KM)?.let { return it }
            Thread.sleep(1100L)   // the free search service allows one call a second
            foundNear(text, lat0, lng0, STATE_KM)?.let { return it }
            Thread.sleep(1100L)
        }
        val anywhere = foundNear(text, lat0, lng0, 0.0)
        if (anywhere != null) return anywhere
        // Hindi or Bangla words may find nothing in that script. The same
        // place is still in OpenStreetMap under its English name, so the
        // search is tried once more in English before giving up.
        if (I18n.apiCode() != "en") return foundNear(text, lat0, lng0, 0.0, "en")
        return null
    }

    /**
     * One search, nearest match first. [radiusKm] of 0 asks anywhere; otherwise
     * only places inside that many kilometres of the wearer are looked at.
     */
    private fun foundNear(
        text: String,
        lat0: Double?,
        lng0: Double?,
        radiusKm: Double,
        language: String = I18n.apiCode()
    ): Found? {
        return try {
            val url = StringBuilder(
                "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=15" +
                    "&addressdetails=1&accept-language=$language&q=" +
                    URLEncoder.encode(text, "UTF-8")
            )
            if (lat0 != null && lng0 != null && radiusKm > 0) {
                val dLat = radiusKm / 111.0
                val dLng = dLat / max(0.25, cos(Math.toRadians(lat0)))
                url.append("&viewbox=")
                    .append(lng0 - dLng).append(',').append(lat0 + dLat).append(',')
                    .append(lng0 + dLng).append(',').append(lat0 - dLat)
                    .append("&bounded=1")
            }
            val conn = URL(url.toString()).openConnection() as HttpURLConnection
            conn.connectTimeout = 12000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", "SafeStep/1.5 (Android walking aid)")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val list = org.json.JSONArray(body)
            var best: Found? = null
            for (i in 0 until list.length()) {
                val one = list.getJSONObject(i)
                val lat = one.optString("lat").toDoubleOrNull() ?: continue
                val lng = one.optString("lon").toDoubleOrNull() ?: continue
                val km = if (lat0 != null && lng0 != null) {
                    metresBetween(lat0, lng0, lat, lng) / 1000.0
                } else 0.0
                if (best == null || km < best.km) best = Found(nameOf(one), lat, lng, km)
            }
            best
        } catch (e: Exception) {
            null
        }
    }

    private fun nameOf(one: JSONObject): String {
        val full = one.optString("display_name")
        val short = full.split(",").take(3).joinToString(", ").trim()
        return short.ifBlank { one.optString("name", "your destination") }
    }

    private fun metresBetween(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = Math.sin(dLat / 2) * Math.sin(dLat / 2) +
            Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) *
            Math.sin(dLng / 2) * Math.sin(dLng / 2)
        return 6371000.0 * 2 * Math.atan2(sqrt(a), sqrt(1 - a))
    }

    private fun distanceWords(km: Double): String = when {
        km < 1.0 -> "less than a kilometre"
        km < 10.0 -> "about ${String.format(Locale.US, "%.1f", km)} kilometres"
        else -> "about ${km.roundToInt()} kilometres"
    }

    // ---------------------------------------------------------
    //  Start / stop
    // ---------------------------------------------------------
    fun start() {
        if (!hasDestination()) {
            cb.navStatus("Tap the map to choose where to go")
            cb.navSay("Choose where to go on the map first.")
            return
        }

        val fix = currentLocation()
        if (fix == null) {
            cb.navStatus("No GPS yet. Go outdoors and try again")
            cb.navSay("I cannot find your location yet. Go outdoors and try again.")
            return
        }

        navigating = true
        steps = ArrayList()
        routePoints = ArrayList()
        stepIndex = 0
        announcedApproach = false
        announcedAt20 = false
        announcedAt10 = false
        lastAnnouncedBucket = -1
        lastRecalcAt = 0L
        lastMoveAt = System.currentTimeMillis()
        lastMoveLat = 0.0
        lastMoveLng = 0.0
        lastStillReminderAt = 0L
        lastNearAt = 0L
        lastHeadingHintAt = 0L
        lastStraightHintAt = 0L
        lastDistToStep = -1f

        startLocationUpdates()

        // The phone's "last known" position can be hours old. A route built
        // from it would start somewhere else and the walk would begin "off
        // the route". Wait for one real fix first.
        awaitingFirstFix =
            System.currentTimeMillis() - fix.time > 60_000L || fix.accuracy > 200f
        if (awaitingFirstFix) {
            cb.navStatus("Finding your exact position…")
            cb.navSay("Finding your exact position. One moment.")
            main.postDelayed({
                if (awaitingFirstFix) {
                    awaitingFirstFix = false
                    navigating = false
                    stopLocationUpdates()
                    cb.navStatus("No GPS yet. Go outdoors and try again")
                    cb.navSay("I still cannot find your position. Go outdoors and try again.")
                }
            }, 20_000L)
            return
        }

        cb.navStatus("Finding a walking route…")
        requestRoute(fix, false)
    }

    fun stop() {
        if (!navigating) {
            cb.navStatus("Navigation is already stopped")
            return
        }
        navigating = false
        awaitingFirstFix = false
        steps = ArrayList()
        routePoints = ArrayList()
        stepIndex = 0
        lastDistToStep = -1f
        stopLocationUpdates()
        cb.navClear()
        cb.navStatus("Navigation stopped")
    }

    /** "Cancel destination": the walk stops and no place is chosen any more. */
    fun clearDestination() {
        if (navigating) stop()
        destination = ""
        destLat = 0.0
        destLng = 0.0
        steps = ArrayList()
        stepIndex = 0
        prefs.setString(Prefs.DESTINATION, "")
        prefs.setString(Prefs.DEST_LAT, "0")
        prefs.setString(Prefs.DEST_LNG, "0")
        cb.navClear()
        cb.navStatus("No place chosen yet")
    }

    /**
     * Say exactly where the wearer is: the road/area from OpenStreetMap, the
     * GPS accuracy, and, if a walk is running, what comes next.
     */
    fun whereAmI() {
        val loc = lastFix ?: currentLocation()
        if (loc == null) {
            cb.navStatus("Finding your exact location…")
            cb.navSayNow("Looking for your location. Go outdoors if this takes a while.")
            awaitingWhere = true
            startLocationUpdates()
            // Do not wait forever if the phone has no fix at all.
            main.postDelayed({
                if (awaitingWhere) {
                    awaitingWhere = false
                    cb.navStatus("No GPS yet. Go outside and try again")
                    cb.navSayNow("I cannot find your location yet. Go outside and try again.")
                    if (!navigating) stopLocationUpdates()
                }
            }, 15000L)
            return
        }
        reportWhere(loc)
    }

    private fun reportWhere(loc: Location) {
        awaitingWhere = false
        lastFix = loc
        // A single "where am I" must not leave the GPS awake for ever.
        if (!navigating) stopLocationUpdates()
        val lat = loc.latitude
        val lng = loc.longitude
        cb.navPoint(lat, lng, "You are here")

        var next = ""
        if (navigating && stepIndex < steps.size) {
            val target = steps[stepIndex]
            val d = FloatArray(1)
            Location.distanceBetween(lat, lng, target.endLat, target.endLng, d)
            val dist = d[0]
            next = " Next: ${target.instruction.lowercase()}, ${dist.roundToInt()} metres. " +
                "About ${remainingMeters(dist)} metres in total."
        }

        Thread {
            val address = reverseGeocode(lat, lng)
            main.post {
                val where = address
                    ?: "latitude ${String.format(Locale.US, "%.5f", lat)}, longitude ${String.format(Locale.US, "%.5f", lng)}"
                val accuracy = loc.accuracy.roundToInt()
                val near = if (accuracy > 0) " Accurate to about $accuracy metres." else ""
                val text = "You are at $where.$near$next"
                cb.navStatus("You are at $where")
                cb.navSayNow(text)
            }
        }.start()
    }

    /**
     * "Where should I go?" — the place that was chosen, how far it still is,
     * and, if a walk is running, what comes next. One sentence, spoken.
     */
    fun whereShouldIGo() {
        if (!hasDestination()) {
            cb.navStatus("No place chosen yet")
            cb.navSayNow(
                "No place is chosen yet. Tap the map, or say, take me to, and then " +
                    "the name of the place."
            )
            return
        }

        val here = lastFix ?: currentLocation()
        if (here == null) {
            cb.navStatus("No GPS yet. Go outdoors and try again")
            cb.navSayNow("I cannot find where you are yet. Go outdoors and try again.")
            return
        }

        if (destLat == 0.0 && destLng == 0.0) {
            cb.navSayNow(
                "Your place is $destination, but I do not have it on the map yet. " +
                    "Say it again, or tap the map."
            )
            return
        }

        val d = FloatArray(1)
        Location.distanceBetween(here.latitude, here.longitude, destLat, destLng, d)
        val metres = d[0].roundToInt()
        val distanceText = if (metres >= 1000) {
            "about ${String.format(Locale.US, "%.1f", metres / 1000f)} kilometres"
        } else {
            "$metres metres"
        }

        var next = ""
        if (navigating && stepIndex < steps.size) {
            val target = steps[stepIndex]
            val t = FloatArray(1)
            Location.distanceBetween(
                here.latitude, here.longitude, target.endLat, target.endLng, t
            )
            next = " First, ${target.instruction.lowercase()} in ${t[0].roundToInt()} metres."
        }

        cb.navStatus("$distanceText to $destination")
        cb.navSayNow("$destination is $distanceText from here.$next")
    }

    /** The street or area name for a point, free from OpenStreetMap. */
    private fun reverseGeocode(lat: Double, lng: Double): String? {
        return try {
            val url = URL(
                "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=18" +
                    "&accept-language=${I18n.apiCode()}&lat=$lat&lon=$lng"
            )
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 10000
            conn.setRequestProperty("User-Agent", "SafeStep/0.5 (Android walking aid)")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val obj = JSONObject(body)
            val name = obj.optString("display_name", "")
            name.split(",").take(3).joinToString(", ").trim().ifBlank { null }
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------
    //  Route from the free OSRM walking service
    // ---------------------------------------------------------
    private fun requestRoute(origin: Location, recalc: Boolean) {
        val urlText = "https://router.project-osrm.org/route/v1/foot/" +
            "${origin.longitude},${origin.latitude};$destLng,$destLat" +
            "?overview=full&geometries=geojson&steps=true"

        Thread {
            val body: String
            try {
                val conn = URL(urlText).openConnection() as HttpURLConnection
                conn.connectTimeout = 15000
                conn.readTimeout = 25000
                conn.setRequestProperty("User-Agent", "SafeStep/0.4 (Android walking aid)")
                body = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
            } catch (e: Exception) {
                main.post {
                    cb.navStatus("No internet for the route")
                    cb.navSay("I could not reach the route service. Check your internet.")
                }
                return@Thread
            }

            try {
                val root = JSONObject(body)
                if (root.optString("code") != "Ok") {
                    main.post {
                        navigating = false
                        stopLocationUpdates()
                        cb.navStatus("No walking route found")
                        cb.navSay("I could not find a walking route there. Try a closer place.")
                    }
                    return@Thread
                }

                val route = root.getJSONArray("routes").getJSONObject(0)
                val total = route.getDouble("distance").roundToInt()
                val minutes = (route.getDouble("duration") / 60.0).roundToInt().coerceAtLeast(1)
                val geoJson = route.getJSONObject("geometry").toString()
                // The whole line, in order: lat, lng. This is what tells a
                // walker who stepped two metres to the side from one who has
                // really wandered away from the road.
                val line = ArrayList<DoubleArray>()
                runCatching {
                    val c = route.getJSONObject("geometry").getJSONArray("coordinates")
                    for (i in 0 until c.length()) {
                        val p = c.getJSONArray(i)
                        line.add(doubleArrayOf(p.getDouble(1), p.getDouble(0)))
                    }
                }
                val arr = route.getJSONArray("legs").getJSONObject(0).getJSONArray("steps")

                val parsed = ArrayList<NavStep>()
                for (i in 0 until arr.length()) {
                    val s = arr.getJSONObject(i)
                    val man = s.optJSONObject("maneuver")
                    val type = man?.optString("type") ?: "continue"
                    if (type == "arrive") continue

                    val modifier = man?.optString("modifier") ?: ""
                    val road = s.optString("name").trim()
                    val side = sideOf(modifier)
                    val text = textOf(type, modifier, road)

                    var endLat = man?.optJSONArray("location")?.optDouble(1) ?: destLat
                    var endLng = man?.optJSONArray("location")?.optDouble(0) ?: destLng
                    val geom = s.optJSONObject("geometry")
                    if (geom != null) {
                        val c = geom.optJSONArray("coordinates")
                        if (c != null && c.length() > 0) {
                            val last = c.getJSONArray(c.length() - 1)
                            endLng = last.getDouble(0)
                            endLat = last.getDouble(1)
                        }
                    }

                    parsed.add(
                        NavStep(
                            instruction = text,
                            side = side,
                            endLat = endLat,
                            endLng = endLng,
                            distanceM = s.optDouble("distance", 0.0).roundToInt()
                        )
                    )
                }

                main.post {
                    if (!navigating && !recalc) return@post
                    steps = parsed
                    routePoints = line
                    awaitingFirstFix = false
                    totalMeters = total
                    stepIndex = 0
                    announcedApproach = false
                    lastAnnouncedBucket = -1
                    lastDistToStep = -1f
                    lastHeadingHintAt = 0L
                    lastStraightHintAt = 0L
                    cb.navRoute(geoJson)
                    cb.navStatus("Route ready: $total metres, about $minutes minutes")
                    if (recalc) {
                        cb.navSay("New route ready. Continue.")
                    } else {
                        // The first thing the wearer needs is the first thing
                        // the map pointer will do: straight on, or which way
                        // the very first turn goes and how far it is.
                        val first = parsed.firstOrNull()
                        val opening = when {
                            first == null -> "Walk straight until you feel a buzz."
                            first.side < 0 ->
                                "In ${roundToTen(first.distanceM.toFloat())} metres, turn left."
                            first.side > 0 ->
                                "In ${roundToTen(first.distanceM.toFloat())} metres, turn right."
                            first.distanceM > 10 ->
                                "Walk straight for ${roundToTen(first.distanceM.toFloat())} metres."
                            else -> "Walk straight until you feel a buzz."
                        }
                        cb.navSay(
                            "Route ready. $total metres, about $minutes minutes. $opening"
                        )
                    }
                }
            } catch (e: Exception) {
                main.post {
                    navigating = false
                    stopLocationUpdates()
                    cb.navStatus("Could not read the route")
                    cb.navSay("I could not read the route. Please try again.")
                }
            }
        }.start()
    }

    private fun sideOf(modifier: String): Int {
        val m = modifier.lowercase()
        return when {
            m.contains("left") -> -1
            m.contains("right") -> 1
            else -> 0
        }
    }

    private fun textOf(type: String, modifier: String, road: String): String {
        val onto = if (road.isNotBlank()) " onto $road" else ""
        val m = modifier.lowercase()
        return when (type.lowercase()) {
            "depart" -> "Start walking"
            "turn", "end of road", "fork", "on ramp", "off ramp", "merge" -> when {
                m.contains("left") -> "Turn left$onto"
                m.contains("right") -> "Turn right$onto"
                else -> "Continue straight$onto"
            }
            "roundabout", "rotary" -> "Take the roundabout"
            "new name", "continue", "straight", "notification" -> "Continue straight$onto"
            else -> "Continue straight$onto"
        }
    }

    // ---------------------------------------------------------
    //  GPS
    // ---------------------------------------------------------
    @SuppressLint("MissingPermission")
    private fun currentLocation(): Location? {
        val m = lm ?: return null
        return try {
            val gps = m.getLastKnownLocation(LocationManager.GPS_PROVIDER)
            val network = m.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
            val passive = m.getLastKnownLocation(LocationManager.PASSIVE_PROVIDER)
            listOfNotNull(gps, network, passive).maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        val m = lm ?: return
        try {
            if (m.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                m.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER, 1000L, 1f,
                    locationListener, Looper.getMainLooper()
                )
            }
            if (m.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                m.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER, 2000L, 3f,
                    locationListener, Looper.getMainLooper()
                )
            }
        } catch (e: SecurityException) {
            cb.navStatus("Location permission is needed for navigation")
        }
    }

    private fun stopLocationUpdates() {
        try {
            lm?.removeUpdates(locationListener)
        } catch (e: Exception) {
            // nothing to do
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleFix(location)
        }

        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    // ---------------------------------------------------------
    //  Guidance
    // ---------------------------------------------------------
    private fun handleFix(loc: Location) {
        lastFix = loc
        if (awaitingWhere) {
            reportWhere(loc)
            return
        }
        // The route was waiting for a real fix: now there is one.
        if (awaitingFirstFix && navigating) {
            awaitingFirstFix = false
            cb.navStatus("Finding a walking route…")
            requestRoute(loc, false)
            return
        }
        if (!navigating || steps.isEmpty()) return
        if (stepIndex >= steps.size) {
            arrived()
            return
        }

        val now = System.currentTimeMillis()
        // Moving or standing still, from the GPS itself, so a fix that keeps
        // arriving with the same coordinates still counts as standing still.
        if (lastMoveLat == 0.0 && lastMoveLng == 0.0) {
            lastMoveLat = loc.latitude
            lastMoveLng = loc.longitude
            lastMoveAt = now
        } else {
            val moved = FloatArray(1)
            Location.distanceBetween(
                lastMoveLat, lastMoveLng, loc.latitude, loc.longitude, moved
            )
            if (moved[0] >= 3f) {
                lastMoveLat = loc.latitude
                lastMoveLng = loc.longitude
                lastMoveAt = now
            }
        }

        val target = steps[stepIndex]
        val d = FloatArray(1)
        Location.distanceBetween(loc.latitude, loc.longitude, target.endLat, target.endLng, d)
        val dist = d[0]
        val side = when {
            target.side < 0 -> "left"
            target.side > 0 -> "right"
            else -> ""
        }

        // Clearly away from the road we were told to walk: rebuild the route.
        //
        // This used to compare the distance to the NEXT TURN, so every
        // straight stretch longer than 150 metres looked like being lost and
        // the app recalculated over and over. The route line itself is the
        // only honest answer to "am I still on the way?"
        val offRoute = distanceToRoute(loc.latitude, loc.longitude)
        if (offRoute > 60.0 && routePoints.size > 1) {
            if (now - lastRecalcAt > 20000) {
                lastRecalcAt = now
                cb.navBuzz("Y", 2500)
                cb.navStatus("Off route. Recalculating")
                guide("You are off the route. Finding a new way.")
                requestRoute(loc, true)
            }
            return
        }

        // Standing in one place for five seconds: say the next turn again,
        // with how far away it is, so nobody has to guess which way to go.
        val stillFor = now - lastMoveAt
        if (target.side != 0 && stillFor >= 5000 && dist >= 12f &&
            now - lastStillReminderAt >= 5000
        ) {
            lastStillReminderAt = now
            val metres = roundToTen(dist)
            cb.navBuzz(if (target.side < 0) "AL" else "AR", 700)
            guide("Still here. Turn $side after $metres metres.")
        }

        // Which way the route wants the wearer to go, compared with the way
        // the phone is really pointing. This is what makes the spoken turn
        // follow the turning pointer on the map instead of only counting the
        // distance down to the next corner.
        val routeBearing = FloatArray(1)
        Location.distanceBetween(
            loc.latitude, loc.longitude, target.endLat, target.endLng, routeBearing
        )
        val facing = headingDeg
            ?: if (loc.hasBearing() && loc.speed > 0.6f) loc.bearing else null
        val moving = now - lastMoveAt < 6000L
        if (facing != null && moving) {
            val diff = wrap180(routeBearing[0] - facing)
            // Only near a corner: far away the bearing to the turn point is
            // not the direction of the road, and a bend would be mistaken
            // for a turn.
            if (dist in 15f..120f && abs(diff) > 55f && now - lastHeadingHintAt > 15000L) {
                lastHeadingHintAt = now
                cb.navBuzz(if (diff > 0) "AR" else "AL", 500)
                guide(
                    if (diff > 0) "Turn right to stay on the route."
                    else "Turn left to stay on the route."
                )
            } else if (abs(diff) < 25f && dist > 60f &&
                now - lastStraightHintAt > 45000L
            ) {
                lastStraightHintAt = now
                guide("Go straight for ${roundToTen(dist)} metres.")
            }
        }

        // Walked past the corner without turning: a GPS jump can skip the
        // "turn now" distance, and then the old code asked for the same turn
        // for ever. Only when the turn point is genuinely behind the wearer,
        // so one bad fix cannot skip a real instruction.
        val turnBehind = facing != null &&
            abs(wrap180(routeBearing[0] - facing)) > 110f
        if (lastDistToStep in 0f..14f && dist > 30f && moving && turnBehind) {
            stepIndex++
            lastDistToStep = -1f
            announcedApproach = false
            announcedAt20 = false
            announcedAt10 = false
            lastNearAt = 0L
            if (stepIndex >= steps.size) {
                arrived()
            } else {
                cb.navStatus("Next: ${steps[stepIndex].instruction}")
                guide("Missed the turn. Next, ${steps[stepIndex].instruction.lowercase()}.")
            }
            return
        }
        lastDistToStep = dist

        // The early warning, one short buzz on the side of the turn.
        if (target.side != 0 && !announcedApproach && dist < 40f && dist >= 16f &&
            prefs.getBool(Prefs.NAV_TURN_AHEAD, true)
        ) {
            announcedApproach = true
            cb.navBuzz(if (target.side < 0) "AL" else "AR", 600)
            guide("Turn $side in ${roundToTen(dist)} metres.")
        }

        // At about 20 metres: one short buzz on the side and a voice hint.
        if (target.side != 0 && !announcedAt20 && dist < 22f && dist >= 18f) {
            announcedAt20 = true
            cb.navBuzz(if (target.side < 0) "AL" else "AR", 700)
            guide("Turn $side in about 20 metres.")
        }

        // At about 10 metres: a longer buzz on the side and a clear voice hint.
        if (target.side != 0 && !announcedAt10 && dist < 12f && dist >= 8f) {
            announcedAt10 = true
            cb.navBuzz(if (target.side < 0) "AL" else "AR", 1200)
            guide("Turn $side in about 10 metres.")
        }

        // Getting close: say it once more, clearly, at about ten metres.
        if (target.side != 0 && dist < 16f && now - lastNearAt > 4000) {
            lastNearAt = now
            cb.navBuzz(if (target.side < 0) "AL" else "AR", 900)
            guide("Turn $side in ${roundToTen(dist)} metres.")
        }

        // The turn itself.
        if (dist < 12f) {
            when {
                target.side < 0 -> {
                    cb.navBuzz("L", 1600)
                    guide("Turn left now.")
                }
                target.side > 0 -> {
                    cb.navBuzz("R", 1600)
                    guide("Turn right now.")
                }
                else -> guide("Keep going straight.")
            }
            stepIndex++
            lastDistToStep = -1f
            announcedApproach = false
            announcedAt20 = false
            announcedAt10 = false
            lastNearAt = 0L
            if (stepIndex >= steps.size) {
                arrived()
            } else {
                val next = steps[stepIndex]
                val nextDist = FloatArray(1)
                Location.distanceBetween(
                    loc.latitude, loc.longitude, next.endLat, next.endLng, nextDist
                )
                cb.navStatus("Next: ${next.instruction}")
                // A blind walker should not have to ask what comes after the
                // corner: say it while the turn is being made.
                guide(
                    "Next, ${next.instruction.lowercase()} in " +
                        "${roundToTen(nextDist[0])} metres."
                )
            }
            return
        }

        // Optional distance announcements, off unless the user turns them on.
        if (prefs.getBool(Prefs.VOICE_DISTANCE, false)) {
            val remaining = remainingMeters(dist)
            val bucket = (remaining / 200) * 200
            if (bucket >= 200 && bucket != lastAnnouncedBucket) {
                lastAnnouncedBucket = bucket
                guide("About $bucket metres to go.")
            }
        }
    }

    /**
     * Turn-by-turn words, obeying the FootPilot "read turns aloud" switch.
     *
     * Warnings about a route that could not be loaded still use [cb.navSay]
     * directly: a silent failure would leave a blind walker guessing.
     */
    private fun guide(text: String) {
        if (prefs.getBool(Prefs.VOICE_NAV, true)) cb.navSay(text)
    }

    /** The shortest way round the circle, so 350° to 10° is 20°, not 340°. */
    private fun wrap180(degrees: Float): Float {
        var d = degrees % 360f
        if (d > 180f) d -= 360f
        if (d < -180f) d += 360f
        return d
    }

    /** Metres from a point to the nearest part of the route line. */
    private fun distanceToRoute(lat: Double, lng: Double): Double {
        if (routePoints.size < 2) return 0.0
        var best = Double.MAX_VALUE
        for (i in 0 until routePoints.size - 1) {
            val d = metresToSegment(lat, lng, routePoints[i], routePoints[i + 1])
            if (d < best) best = d
        }
        return if (best == Double.MAX_VALUE) 0.0 else best
    }

    /** Flat point-to-segment distance: exact enough at walking scale. */
    private fun metresToSegment(
        lat: Double, lng: Double, a: DoubleArray, b: DoubleArray
    ): Double {
        val k = 111_320.0
        val cosLat = max(0.05, cos(Math.toRadians(lat)))
        val ax = (a[1] - lng) * k * cosLat
        val ay = (a[0] - lat) * k
        val bx = (b[1] - lng) * k * cosLat
        val by = (b[0] - lat) * k
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        val t = if (len2 <= 0.0) 0.0 else ((-ax) * dx + (-ay) * dy) / len2
        val clamped = t.coerceIn(0.0, 1.0)
        val px = ax + clamped * dx
        val py = ay + clamped * dy
        return sqrt(px * px + py * py)
    }

    /** 38 m is said as "40 metres", 12 m as "10 metres": easier to hold on to. */
    private fun roundToTen(metres: Float): Int {
        val ten = (metres / 10f).roundToInt() * 10
        return ten.coerceAtLeast(10)
    }

    private fun remainingMeters(distToNextTurn: Float): Int {
        var sum = distToNextTurn.toInt()
        for (i in stepIndex + 1 until steps.size) sum += steps[i].distanceM
        return sum
    }

    private fun arrived() {
        if (!navigating) return
        navigating = false
        stopLocationUpdates()
        routePoints = ArrayList()
        lastDistToStep = -1f
        cb.navStatus("You have arrived")
        cb.navBuzz("Z", 3000)
        guide("You have reached your destination.")
        // The walk is over: put the map back the way it was found, so it does
        // not keep turning with the phone while the wearer stands still.
        cb.navClear()
        cb.navFinished()
    }
}
