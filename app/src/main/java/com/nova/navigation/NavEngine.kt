package com.nova.navigation

import com.mapbox.geojson.Point
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Follows a route: snaps GPS fixes to the road, tracks the current step and the distance left.
 * No Android code here, so it can be reasoned about and tested on its own.
 */
class NavEngine(val route: Routing.RouteInfo) {
    private val n = route.points.size
    private val cum = DoubleArray(n)
    val totalM: Double
    private val stepEnd = DoubleArray(route.steps.size)

    var along = 0.0
        private set
    private var lastSeg = 0

    class Fix(val snapped: Point, val bearing: Double, val offRouteM: Double)

    init {
        for (i in 1 until n) cum[i] = cum[i - 1] + dist(route.points[i - 1], route.points[i])
        totalM = if (n > 0) cum[n - 1] else 0.0
        var s = 0.0
        route.steps.forEachIndexed { i, st -> s += st.distance; stepEnd[i] = s }
    }

    /** Snaps a GPS fix to the route. Progress never goes backwards by more than a few metres. */
    fun update(lon: Double, lat: Double, allowBack: Boolean = false): Fix {
        var best = Double.MAX_VALUE
        var bestSeg = lastSeg
        var bestT = 0.0
        fun scan(from: Int, to: Int) {
            for (i in from..to) {
                val (d, t) = project(lon, lat, route.points[i], route.points[i + 1])
                if (d < best) { best = d; bestSeg = i; bestT = t }
            }
        }
        if (n >= 2) {
            scan(max(0, lastSeg - (if (allowBack) 80 else 3)), min(n - 2, lastSeg + 300))
            if (best > 80.0) scan(0, n - 2)   // jumped or rejoined: look everywhere once
        }
        val segLen = if (n >= 2) cum[bestSeg + 1] - cum[bestSeg] else 0.0
        val proj = if (n >= 2) cum[bestSeg] + bestT * segLen else 0.0
        if (best < 60.0 && (allowBack || proj >= along - 15.0)) {
            if (allowBack || proj > along) along = proj
            lastSeg = bestSeg
        }
        return fixAt(best)
    }

    /** Moves forward without a GPS fix (short gaps in tunnels or between buildings). */
    fun advance(m: Double) {
        along = min(totalM, along + m)
        while (lastSeg < n - 2 && cum[lastSeg + 1] < along) lastSeg++
    }

    fun currentFix(): Fix = fixAt(0.0)

    /** Jumps to a distance along the route (rewind in the simulation). */
    fun seek(a: Double) {
        along = a.coerceIn(0.0, totalM)
        lastSeg = 0
        while (lastSeg < n - 2 && cum[lastSeg + 1] < along) lastSeg++
    }

    /** Heading of the route just before this point (degrees). */
    fun headingBefore(a: Double, span: Double = 40.0): Double = bearing(pointAt(a - span), pointAt(a - 5.0))

    /** Signed turn of the route line at this point: positive = right, negative = left (-180..180). */
    fun signedBendAt(a: Double, span: Double = 40.0): Double {
        val b1 = bearing(pointAt(a - span), pointAt(a - 5.0))
        val b2 = bearing(pointAt(a + 5.0), pointAt(a + span))
        return ((b2 - b1) % 360.0 + 540.0) % 360.0 - 180.0
    }

    /** How much the route line really bends within [span] m either side of a point (degrees, 0-180). */
    fun bendAt(a: Double, span: Double = 60.0): Double {
        if (n < 2) return 180.0
        val b1 = bearing(pointAt(a - span), pointAt(a - 5.0))
        val b2 = bearing(pointAt(a + 5.0), pointAt(a + span))
        return Math.abs(((b2 - b1) % 360.0 + 540.0) % 360.0 - 180.0)
    }

    private fun fixAt(off: Double): Fix {
        if (n < 2) return Fix(route.points.firstOrNull() ?: Point.fromLngLat(0.0, 0.0), 0.0, off)
        var i = lastSeg
        while (i < n - 2 && cum[i + 1] < along) i++
        val segLen = max(cum[i + 1] - cum[i], 0.01)
        val t = ((along - cum[i]) / segLen).coerceIn(0.0, 1.0)
        val a = route.points[i]
        val b = route.points[i + 1]
        val p = Point.fromLngLat(a.longitude() + (b.longitude() - a.longitude()) * t, a.latitude() + (b.latitude() - a.latitude()) * t)
        return Fix(p, bearing(a, b), off)
    }

    /** Position and heading on the route at a given distance, without moving the engine (used for smooth drawing). */
    fun fixAtAlong(a: Double): Fix {
        if (n < 2) return currentFix()
        val d = a.coerceIn(0.0, totalM)
        var i = lastSeg.coerceIn(0, n - 2)
        while (i > 0 && cum[i] > d) i--
        while (i < n - 2 && cum[i + 1] < d) i++
        val segLen = max(cum[i + 1] - cum[i], 0.01)
        val t = ((d - cum[i]) / segLen).coerceIn(0.0, 1.0)
        val p0 = route.points[i]
        val p1 = route.points[i + 1]
        val p = Point.fromLngLat(p0.longitude() + (p1.longitude() - p0.longitude()) * t, p0.latitude() + (p1.latitude() - p0.latitude()) * t)
        return Fix(p, bearing(p0, p1), 0.0)
    }

    fun stepIndex(): Int {
        for (i in stepEnd.indices) if (along < stepEnd[i]) return i
        return max(0, stepEnd.size - 1)
    }

    /** True near a roundabout, ramp, fork or merge (before, inside or just after): fixes wander most there. */
    fun nearComplexJunction(): Boolean {
        val st = route.steps
        if (st.isEmpty()) return false
        val i = stepIndex()
        fun complex(k: Int): Boolean {
            val x = st.getOrNull(k) ?: return false
            return x.isRoundabout || x.type == "fork" || x.type == "off ramp" || x.type == "on ramp" || x.type == "merge" ||
                x.type == "exit roundabout" || x.type == "exit rotary" || x.modifier.contains("slight")
        }
        if (complex(i)) return true
        if (complex(i + 1) && remainingInStep() < 300.0) return true
        if (i > 0 && complex(i - 1)) return true
        return false
    }

    fun remainingInStep(): Double {
        if (stepEnd.isEmpty()) return 0.0
        return max(0.0, stepEnd[stepIndex()] - along)
    }

    /** Speed limit of the road you are on in km/h, or -1 when unknown. */
    fun speedLimitKmh(): Double {
        val m = route.maxSpeed
        return if (lastSeg in m.indices) m[lastSeg] else -1.0
    }

    /** Distance along the route of a point that lies on it (within maxOffM), or null. */
    fun alongOf(p: Point, maxOffM: Double = 25.0): Double? {
        var best = Double.MAX_VALUE
        var res = 0.0
        for (i in 0 until n - 1) {
            val (d, t) = project(p.longitude(), p.latitude(), route.points[i], route.points[i + 1])
            if (d < best) { best = d; res = cum[i] + t * (cum[i + 1] - cum[i]) }
        }
        return if (best <= maxOffM) res else null
    }

    /** Distance along the route where step i ends (where the next manoeuvre happens). */
    fun stepEndAlong(i: Int): Double = if (i in stepEnd.indices) stepEnd[i] else totalM

    /** Distance along the route of the route point with this index. */
    fun alongOfIndex(i: Int): Double = if (i in 0 until n) cum[i] else totalM

    /** The point on the route m metres from its start. */
    fun pointAt(m: Double): Point {
        if (n < 2) return route.points.firstOrNull() ?: Point.fromLngLat(0.0, 0.0)
        val d = m.coerceIn(0.0, totalM)
        var i = 0
        while (i < n - 2 && cum[i + 1] < d) i++
        val segLen = max(cum[i + 1] - cum[i], 0.01)
        val t = ((d - cum[i]) / segLen).coerceIn(0.0, 1.0)
        val a = route.points[i]
        val b = route.points[i + 1]
        return Point.fromLngLat(a.longitude() + (b.longitude() - a.longitude()) * t, a.latitude() + (b.latitude() - a.latitude()) * t)
    }

    /** The part of the route still ahead (for the overview). */
    fun remainingPoints(): List<Point> =
        if (n < 2) route.points else listOf(currentFix().snapped) + route.points.subList(min(n - 1, lastSeg + 1), n)

    fun remainingRoute(): Double = max(0.0, totalM - along)

    fun remainingSeconds(): Double = if (totalM > 0) route.durationS * remainingRoute() / totalM else 0.0

    companion object {
        fun dist(a: Point, b: Point): Double {
            val lat = Math.toRadians((a.latitude() + b.latitude()) / 2)
            val dx = Math.toRadians(b.longitude() - a.longitude()) * cos(lat) * 6371000.0
            val dy = Math.toRadians(b.latitude() - a.latitude()) * 6371000.0
            return hypot(dx, dy)
        }

        fun bearing(a: Point, b: Point): Double {
            val lat = Math.toRadians((a.latitude() + b.latitude()) / 2)
            val dx = Math.toRadians(b.longitude() - a.longitude()) * cos(lat)
            val dy = Math.toRadians(b.latitude() - a.latitude())
            val deg = Math.toDegrees(atan2(dx, dy))
            return (deg + 360.0) % 360.0
        }

        /** Distance in metres from the point to the segment, and where on the segment (0..1). */
        fun project(lon: Double, lat: Double, a: Point, b: Point): Pair<Double, Double> {
            val k = cos(Math.toRadians(lat))
            val ax = (a.longitude() - lon) * k * 111320.0
            val ay = (a.latitude() - lat) * 110540.0
            val bx = (b.longitude() - lon) * k * 111320.0
            val by = (b.latitude() - lat) * 110540.0
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 < 1e-9) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            return sqrt(px * px + py * py) to t
        }
    }
}
