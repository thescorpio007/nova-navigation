package com.mapbox.maps

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.mapbox.android.gestures.MoveGestureDetector
import com.mapbox.common.MapboxOptions
import com.mapbox.geojson.Feature
import com.mapbox.geojson.LineString
import com.mapbox.geojson.MultiLineString
import com.mapbox.geojson.Point
import com.mapbox.maps.extension.style.layers.generated.CircleLayer
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.RasterLayer
import com.mapbox.maps.extension.style.layers.generated.SymbolLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.RasterSource
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

/** Nova Lite: the drawing surface of the simple map. Flat map, no OpenGL: tiles first, then lines, circles and pins. */
internal class LiteCanvas(ctx: Context, private val mv: MapView) : View(ctx) {
    var style: Style? = null
        private set

    private val dens = ctx.resources.displayMetrics.density
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop.toFloat()
    private val retina = dens >= 1.5f

    // camera: centre as web-mercator fractions (0..1), zoom with 512 px world at zoom 0
    private var cx = 0.5
    private var cy = 0.5
    private var zoom = 2.0
    private var bearing = 0.0
    private var pitch = 0.0
    private var pad = EdgeInsets(0.0, 0.0, 0.0, 0.0)

    // per-frame values
    private var W = 1.0
    private var wx0 = 0.0
    private var wy0 = 0.0
    private var sx0 = 0.0
    private var sy0 = 0.0
    private var cosB = 1.0
    private var sinB = 0.0
    private var outX = 0f
    private var outY = 0f

    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
    private val tmpPath = Path()
    private val dst = RectF()
    private val src = Rect()
    private var frameUrls = HashSet<String>()
    private var baseFails = 0
    private var baseOsm = false
    private val detector = MoveGestureDetector()

    init {
        TileLoader.init(ctx)
        setWillNotDraw(false)
    }

    // ---------------------------------------------------------------- camera

    private fun mercX(lon: Double) = (lon + 180.0) / 360.0
    private fun mercY(lat: Double): Double {
        val l = lat.coerceIn(-85.05, 85.05)
        return 0.5 - ln(tan(PI / 4 + l * PI / 360.0)) / (2 * PI)
    }
    private fun lonOf(x: Double) = x * 360.0 - 180.0
    private fun latOf(y: Double) = atan(sinh(PI * (1 - 2 * y))) * 180.0 / PI

    fun cameraState(): CameraState = CameraState(Point.fromLngLat(lonOf(cx), latOf(cy)), pad, zoom, bearing, pitch)

    fun applyCamera(o: CameraOptions) {
        o.center?.let { cx = mercX(it.longitude()); cy = mercY(it.latitude()) }
        o.zoom?.let { zoom = it.coerceIn(0.0, 22.0) }
        o.bearing?.let { bearing = it }
        o.pitch?.let { pitch = it }
        o.padding?.let { pad = it }
        invalidate()
    }

    fun setStyle(st: Style) {
        style = st
        baseFails = 0
        baseOsm = false
        st.onChanged = { invalidate() }
        invalidate()
    }

    private fun prepare() {
        W = 512.0 * 2.0.pow(zoom) * dens
        wx0 = cx * W
        wy0 = cy * W
        sx0 = (pad.left + (width - pad.right)) / 2.0
        sy0 = (pad.top + (height - pad.bottom)) / 2.0
        val b = Math.toRadians(bearing)
        cosB = cos(b)
        sinB = sin(b)
    }

    private fun project(lon: Double, lat: Double) {
        val dx = mercX(lon) * W - wx0
        val dy = mercY(lat) * W - wy0
        outX = (sx0 + dx * cosB + dy * sinB).toFloat()
        outY = (sy0 - dx * sinB + dy * cosB).toFloat()
    }

    private fun unprojectWorld(x: Double, y: Double, out: DoubleArray) {
        val ux = x - sx0
        val uy = y - sy0
        out[0] = wx0 + ux * cosB - uy * sinB
        out[1] = wy0 + ux * sinB + uy * cosB
    }

    fun pixelFor(p: Point): ScreenCoordinate {
        prepare()
        project(p.longitude(), p.latitude())
        return ScreenCoordinate(outX.toDouble(), outY.toDouble())
    }

    fun pointAt(x: Double, y: Double): Point {
        prepare()
        val o = DoubleArray(2)
        unprojectWorld(x, y, o)
        return Point.fromLngLat(lonOf(o[0] / W), latOf((o[1] / W).coerceIn(0.0001, 0.9999)))
    }

    // ---------------------------------------------------------------- drawing

    private class TileSrc(val id: String, val urls: List<String>, val maxZ: Int, val opaque: Boolean)

    private fun baseSource(st: Style): TileSrc? {
        val token = MapboxOptions.accessToken
        val uri = st.baseUri
        if (!baseOsm && uri.startsWith("mapbox://styles/") && token.isNotBlank()) {
            val path = uri.removePrefix("mapbox://styles/")
            val url = "https://api.mapbox.com/styles/v1/$path/tiles/256/{z}/{x}/{y}${if (retina) "@2x" else ""}?access_token=$token"
            return TileSrc("lite-base", listOf(url), 22, true)
        }
        if (uri.startsWith("{")) return null
        return TileSrc("lite-base", listOf("https://tile.openstreetmap.org/{z}/{x}/{y}.png"), 19, true)
    }

    // build 161: the base of a Nova offline map or an empty background is a style written as text ("{...}")
    private fun novaKind(st: Style): Int = if (!st.baseUri.startsWith("{")) 0 else if (st.baseUri.contains("protomaps")) 1 else 2
    private fun novaNight(st: Style): Boolean = st.baseUri.contains("#1f1f1f") || st.baseUri.contains("#10151C")
    private var frameKeys = HashSet<String>()

    private fun drawNova(c: Canvas, night0: Boolean) {
        val night = night0 && !com.nova.navigation.Prefs.offlineDay(context)
        NovaVector.prepare(context)
        if (!NovaVector.any) return
        val bsz = (512 * min(dens, 1.5f)).toInt()
        var n = floor(zoom).toInt() + 1
        n = n.coerceIn(0, NovaVector.maxZ + 2)
        val count = 1 shl n
        val ts = W / count
        val o = DoubleArray(2)
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (p in arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(width.toDouble(), 0.0), doubleArrayOf(0.0, height.toDouble()), doubleArrayOf(width.toDouble(), height.toDouble()))) {
            unprojectWorld(p[0], p[1], o)
            if (o[0] < minX) minX = o[0]; if (o[0] > maxX) maxX = o[0]
            if (o[1] < minY) minY = o[1]; if (o[1] > maxY) maxY = o[1]
        }
        val tx0 = floor(minX / ts).toInt().coerceAtLeast(0)
        val tx1 = floor(maxX / ts).toInt().coerceAtMost(count - 1)
        val ty0 = floor(minY / ts).toInt().coerceAtLeast(0)
        val ty1 = floor(maxY / ts).toInt().coerceAtMost(count - 1)
        if ((tx1 - tx0 + 1) * (ty1 - ty0 + 1) > 120) return
        tilePaint.alpha = 255
        c.save()
        c.translate(sx0.toFloat(), sy0.toFloat())
        c.rotate((-bearing).toFloat())
        for (ty in ty0..ty1) for (tx in tx0..tx1) {
            val key = NovaVector.key(n, tx, ty, night, bsz)
            frameKeys.add(key)
            dst.set((tx * ts - wx0).toFloat() - 0.5f, (ty * ts - wy0).toFloat() - 0.5f, ((tx + 1) * ts - wx0).toFloat() + 0.5f, ((ty + 1) * ts - wy0).toFloat() + 0.5f)
            val bm = NovaVector.cached(key)
            if (bm != null) {
                c.drawBitmap(bm, null, dst, tilePaint)
            } else {
                NovaVector.request(context, n, tx, ty, night, bsz) { invalidate() }
                for (k in 1..3) {
                    if (n - k < 0) break
                    val ax = tx shr k
                    val ay = ty shr k
                    val pb = NovaVector.cached(NovaVector.key(n - k, ax, ay, night, bsz)) ?: continue
                    val part = pb.width / (1 shl k)
                    val sxp = (tx - (ax shl k)) * part
                    val syp = (ty - (ay shl k)) * part
                    src.set(sxp, syp, sxp + part, syp + part)
                    c.drawBitmap(pb, src, dst, tilePaint)
                    break
                }
            }
        }
        c.restore()
    }

    private fun isDark(st: Style) = st.baseUri.contains("dark")

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val st = style
        if (width <= 0 || height <= 0) return
        prepare()
        frameUrls = HashSet()
        frameKeys = HashSet()
        val nk0 = if (st == null) 0 else novaKind(st)
        canvas.drawColor(
            if (st != null && nk0 == 1) (if (novaNight(st)) 0xFF1F1F1F.toInt() else 0xFFE2DFDA.toInt())
            else if (st != null && nk0 == 2) (if (novaNight(st)) 0xFF10151C.toInt() else 0xFFECE8E0.toInt())
            else if (st != null && isDark(st)) 0xFF1B1F24.toInt() else 0xFFE9E7E2.toInt())
        if (st == null) return
        try {
            val hasOwnBase = st.layers.any { it is RasterLayer && it.sourceId == "nova-base-src" }
            if (nk0 == 1) drawNova(canvas, novaNight(st))
            else if (nk0 == 0 && !hasOwnBase) baseSource(st)?.let { drawTiles(canvas, it, 1f) }
            for (l in ArrayList(st.layers)) {
                if (!l.visible) continue
                if (l.minZ != null && zoom < l.minZ!!) continue
                if (l.maxZ != null && zoom >= l.maxZ!!) continue
                when (l) {
                    is RasterLayer -> {
                        val rs = st.sources[l.sourceId] as? RasterSource
                        if (rs != null && rs.tilesList.isNotEmpty()) drawTiles(canvas, TileSrc(rs.sourceId, rs.tilesList, rs.maxZ.toInt(), false), l.alpha.toFloat())
                    }
                    is LineLayer -> drawLines(canvas, l, st)
                    is CircleLayer -> drawCircles(canvas, l, st)
                    is SymbolLayer -> drawSymbols(canvas, l, st)
                    else -> {}
                }
            }
        } catch (e: Throwable) {
            com.nova.navigation.NovaLog.warn("MAP", "Draw failed: ${e.javaClass.simpleName} ${e.message}")
        }
        TileLoader.wanted = frameUrls
        NovaVector.wanted = frameKeys
        drawAttribution(canvas, st)
        drawScale(canvas)
    }

    private fun tileUrl(urls: List<String>, z: Int, x: Int, y: Int): String =
        urls[(x + y) % urls.size].replace("{z}", z.toString()).replace("{x}", x.toString()).replace("{y}", y.toString())

    private fun drawTiles(c: Canvas, s: TileSrc, alpha: Float) {
        var n = floor(zoom).toInt() + 1
        n = n.coerceIn(0, s.maxZ)
        val count = 1 shl n
        val ts = W / count
        val o = DoubleArray(2)
        var minX = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
        for (p in arrayOf(doubleArrayOf(0.0, 0.0), doubleArrayOf(width.toDouble(), 0.0), doubleArrayOf(0.0, height.toDouble()), doubleArrayOf(width.toDouble(), height.toDouble()))) {
            unprojectWorld(p[0], p[1], o)
            if (o[0] < minX) minX = o[0]; if (o[0] > maxX) maxX = o[0]
            if (o[1] < minY) minY = o[1]; if (o[1] > maxY) maxY = o[1]
        }
        val tx0 = floor(minX / ts).toInt().coerceAtLeast(0)
        val tx1 = floor(maxX / ts).toInt().coerceAtMost(count - 1)
        val ty0 = floor(minY / ts).toInt().coerceAtLeast(0)
        val ty1 = floor(maxY / ts).toInt().coerceAtMost(count - 1)
        if ((tx1 - tx0 + 1) * (ty1 - ty0 + 1) > 150) return
        tilePaint.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        c.save()
        c.translate(sx0.toFloat(), sy0.toFloat())
        c.rotate((-bearing).toFloat())
        for (ty in ty0..ty1) for (tx in tx0..tx1) {
            val url = tileUrl(s.urls, n, tx, ty)
            frameUrls.add(url)
            dst.set((tx * ts - wx0).toFloat() - 0.5f, (ty * ts - wy0).toFloat() - 0.5f, ((tx + 1) * ts - wx0).toFloat() + 0.5f, ((ty + 1) * ts - wy0).toFloat() + 0.5f)
            val bm = TileLoader.cached(url)
            if (bm != null) {
                c.drawBitmap(bm, null, dst, tilePaint)
            } else {
                TileLoader.request(url, s.opaque, { invalidate() }, { msg -> tileFailed(s.id, msg) })
                for (k in 1..3) {
                    if (n - k < 0) break
                    val ax = tx shr k
                    val ay = ty shr k
                    val up = tileUrl(s.urls, n - k, ax, ay)
                    val pb = TileLoader.cached(up) ?: continue
                    val part = pb.width / (1 shl k)
                    val sxp = (tx - (ax shl k)) * part
                    val syp = (ty - (ay shl k)) * part
                    src.set(sxp, syp, sxp + part, syp + part)
                    c.drawBitmap(pb, src, dst, tilePaint)
                    break
                }
            }
        }
        c.restore()
    }

    private fun tileFailed(sourceId: String, msg: String) {
        if (sourceId == "lite-base") {
            baseFails++
            if (baseFails == 6 && !baseOsm && style?.baseUri?.startsWith("mapbox://") == true) {
                baseOsm = true
                com.nova.navigation.NovaLog.warn("MAP", "The Mapbox map pictures keep failing: Nova Lite shows OpenStreetMap")
                invalidate()
            }
        }
        mv.mapboxMap.reportError(MapLoadingErrorType.TILE, msg, sourceId)
    }

    private fun features(st: Style, id: String): List<Feature> = (st.sources[id] as? GeoJsonSource)?.features ?: emptyList()

    private fun drawLines(c: Canvas, l: LineLayer, st: Style) {
        val fs = features(st, l.sourceId)
        if (fs.isEmpty()) return
        tmpPath.reset()
        var any = false
        for (f in fs) {
            when (val g = f.geometry()) {
                is LineString -> any = addLine(g.coordinates()) || any
                is MultiLineString -> for (part in g.coordinates()) any = addLine(part) || any
                else -> {}
            }
        }
        if (!any) return
        linePaint.color = l.color
        linePaint.alpha = (l.alpha * 255).toInt().coerceIn(0, 255)
        linePaint.strokeWidth = (l.widthPx * dens).toFloat()
        linePaint.strokeCap = when (l.cap) { LineCap.ROUND -> Paint.Cap.ROUND; LineCap.SQUARE -> Paint.Cap.SQUARE; else -> Paint.Cap.BUTT }
        linePaint.strokeJoin = when (l.join) { LineJoin.ROUND -> Paint.Join.ROUND; LineJoin.BEVEL -> Paint.Join.BEVEL; else -> Paint.Join.MITER }
        c.drawPath(tmpPath, linePaint)
    }

    private fun addLine(pts: List<Point>): Boolean {
        if (pts.size < 2) return false
        // Only the part near the screen is added to the path: a route of hundreds of kilometres has coordinates millions of pixels away,
        // and some chips (the car box) draw nothing at all when a path is that large.
        val mx = width * 0.6f + 80f
        val my = height * 0.6f + 80f
        val minX = -mx; val maxX = width + mx; val minY = -my; val maxY = height + my
        var lx = 0f; var ly = 0f
        var have = false          // a previous point exists
        var open = false          // the path is continued from the previous point
        var added = false
        for (i in pts.indices) {
            val p = pts[i]
            project(p.longitude(), p.latitude())
            val x = outX; val y = outY
            if (!have) { have = true; lx = x; ly = y; continue }
            val last = i == pts.size - 1
            // segment from (lx,ly) to (x,y): skip it when both ends are beyond the same side of the screen box
            val out = (lx < minX && x < minX) || (lx > maxX && x > maxX) || (ly < minY && y < minY) || (ly > maxY && y > maxY)
            if (out) { open = false; lx = x; ly = y; continue }
            if (!last && Math.abs(x - lx) + Math.abs(y - ly) < 1.5f) continue
            if (!open) { tmpPath.moveTo(lx, ly); open = true }
            tmpPath.lineTo(x, y); added = true
            lx = x; ly = y
        }
        return added
    }

    private fun drawCircles(c: Canvas, l: CircleLayer, st: Style) {
        for (f in features(st, l.sourceId)) {
            val g = f.geometry() as? Point ?: continue
            project(g.longitude(), g.latitude())
            if (outX < -60 || outY < -60 || outX > width + 60 || outY > height + 60) continue
            val r = (l.radius * dens).toFloat()
            if (l.opacity > 0.0) {
                fillPaint.color = l.fill
                fillPaint.alpha = (l.opacity * 255).toInt().coerceIn(0, 255)
                c.drawCircle(outX, outY, r, fillPaint)
            }
            if (l.strokePx > 0.0) {
                linePaint.color = l.strokeCol
                linePaint.alpha = (l.strokeAlpha * 255).toInt().coerceIn(0, 255)
                linePaint.strokeWidth = (l.strokePx * dens).toFloat()
                linePaint.strokeCap = Paint.Cap.BUTT
                c.drawCircle(outX, outY, r, linePaint)
            }
        }
    }

    private fun drawSymbols(c: Canvas, l: SymbolLayer, st: Style) {
        val fs = features(st, l.sourceId)
        if (fs.isEmpty()) return
        val placed = if (l.allowOverlap) null else ArrayList<RectF>()
        for (f in fs) {
            val g = f.geometry() as? Point ?: continue
            project(g.longitude(), g.latitude())
            if (outX < -120 || outY < -120 || outX > width + 120 || outY > height + 120) continue
            val name = l.imageName ?: l.imageExpr?.eval?.invoke(f.properties())
            var drew = false
            if (name != null) {
                val bm = st.bitmapFor(name)
                if (bm != null) {
                    val w = (bm.width * l.iconScale * dens).toFloat()
                    val h = (bm.height * l.iconScale * dens).toFloat()
                    val r = RectF(outX - w / 2, outY - h / 2, outX + w / 2, outY + h / 2)
                    if (placed == null || placed.none { RectF.intersects(it, r) }) {
                        placed?.add(r)
                        c.drawBitmap(bm, null, r, bitmapPaint)
                        drew = true
                    }
                }
            }
            val t = l.text
            if (t != null && (drew || name == null)) {
                val px = (l.textPx * dens).toFloat()
                textPaint.textSize = px
                val tx = outX + (l.textOff.getOrElse(0) { 0.0 } * px).toFloat()
                val ty = outY + (l.textOff.getOrElse(1) { 0.0 } * px).toFloat() + px * 0.35f
                if (l.haloPx > 0.0) {
                    textPaint.style = Paint.Style.STROKE
                    textPaint.strokeWidth = (l.haloPx * 2 * dens).toFloat()
                    textPaint.color = l.haloCol
                    c.drawText(t, tx, ty, textPaint)
                }
                textPaint.style = Paint.Style.FILL
                textPaint.color = l.textCol
                c.drawText(t, tx, ty, textPaint)
            }
        }
    }

    private fun drawAttribution(c: Canvas, st: Style) {
        val txt = if (!baseOsm && st.baseUri.startsWith("mapbox://") && MapboxOptions.accessToken.isNotBlank()) "© Mapbox © OpenStreetMap" else if (st.baseUri.startsWith("{")) (if (st.baseUri.contains("protomaps")) "© OpenStreetMap · Protomaps" else "") else "© OpenStreetMap contributors"
        textPaint.textSize = 10f * dens
        textPaint.textAlign = Paint.Align.RIGHT
        textPaint.style = Paint.Style.STROKE
        textPaint.strokeWidth = 3f * dens
        textPaint.color = Color.WHITE
        c.drawText(txt, width - 6f * dens, height - 4f * dens, textPaint)
        textPaint.style = Paint.Style.FILL
        textPaint.color = 0xFF444444.toInt()
        c.drawText(txt, width - 6f * dens, height - 4f * dens, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    private fun drawScale(c: Canvas) {
        val sb = mv.scalebarPlugin.settings
        if (!sb.enabled) return
        val lat = latOf(cy)
        val mPerPx = 40075016.686 * cos(Math.toRadians(lat)) / W
        val maxPx = (width * sb.ratio.coerceIn(0.1f, 0.9f)).toDouble().coerceAtMost(220.0 * dens)
        val maxM = mPerPx * maxPx
        val steps = doubleArrayOf(1.0, 2.0, 5.0, 10.0, 20.0, 50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 20000.0, 50000.0, 100000.0, 200000.0, 500000.0, 1000000.0, 2000000.0)
        var pick = steps[0]
        for (s in steps) if (s <= maxM) pick = s
        val px = (pick / mPerPx).toFloat()
        val left = if ((sb.position and Gravity.START) != 0 || (sb.position and Gravity.LEFT) != 0) sb.marginLeft else width - sb.marginRight - px
        val bottom = if ((sb.position and Gravity.VERTICAL_GRAVITY_MASK) == Gravity.BOTTOM) height - sb.marginBottom else sb.marginTop + 14f * dens
        val label = if (pick >= 1000) "${(pick / 1000).toLong()} km" else "${pick.toLong()} m"
        linePaint.strokeCap = Paint.Cap.BUTT
        for (pass in 0..1) {
            linePaint.color = if (pass == 0) Color.WHITE else 0xFF222222.toInt()
            linePaint.alpha = 255
            linePaint.strokeWidth = (if (pass == 0) 4f else 2f) * dens
            c.drawLine(left, bottom, left + px, bottom, linePaint)
            c.drawLine(left, bottom - 5f * dens, left, bottom, linePaint)
            c.drawLine(left + px, bottom - 5f * dens, left + px, bottom, linePaint)
        }
        textPaint.textSize = 11f * dens
        textPaint.textAlign = Paint.Align.LEFT
        textPaint.style = Paint.Style.STROKE
        textPaint.strokeWidth = 3f * dens
        textPaint.color = Color.WHITE
        c.drawText(label, left + 2f * dens, bottom - 7f * dens, textPaint)
        textPaint.style = Paint.Style.FILL
        textPaint.color = 0xFF222222.toInt()
        c.drawText(label, left + 2f * dens, bottom - 7f * dens, textPaint)
        textPaint.textAlign = Paint.Align.CENTER
    }

    // ---------------------------------------------------------------- queries

    fun query(box: ScreenBox, layerIds: List<String>?): List<QueriedRenderedFeature> {
        val st = style ?: return emptyList()
        prepare()
        val out = ArrayList<QueriedRenderedFeature>()
        for (l in st.layers) {
            if (l !is SymbolLayer) continue
            if (layerIds != null && !layerIds.contains(l.layerId)) continue
            for (f in features(st, l.sourceId)) {
                val g = f.geometry() as? Point ?: continue
                project(g.longitude(), g.latitude())
                if (outX >= box.min.x && outX <= box.max.x && outY >= box.min.y && outY <= box.max.y) out.add(QueriedRenderedFeature(QueriedFeature(f)))
            }
        }
        return out
    }

    // ---------------------------------------------------------------- touch

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var moving = false
    private var pinching = false
    private var longFired = false
    private var lastDist = 0f
    private var lastMidX = 0f
    private var lastMidY = 0f

    private val longRun = Runnable {
        if (!moving && !pinching) {
            longFired = true
            val p = pointAt(downX.toDouble(), downY.toDouble())
            for (l in ArrayList(mv.mapboxMap.longClickListeners)) if (l.onMapLongClick(p)) break
        }
    }

    private fun panBy(dx: Float, dy: Float) {
        prepare()
        val wdx = dx * cosB - dy * sinB
        val wdy = dx * sinB + dy * cosB
        cx -= wdx / W
        cy = (cy - wdy / W).coerceIn(0.0001, 0.9999)
        if (cx < 0) cx += 1.0
        if (cx > 1) cx -= 1.0
        invalidate()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val gp = mv.gesturesPlugin
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                downX = e.x; downY = e.y; lastX = e.x; lastY = e.y
                moving = false; pinching = false; longFired = false
                removeCallbacks(longRun)
                postDelayed(longRun, 550)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (e.pointerCount == 2) {
                    pinching = true
                    removeCallbacks(longRun)
                    lastDist = dist(e)
                    lastMidX = (e.getX(0) + e.getX(1)) / 2f
                    lastMidY = (e.getY(0) + e.getY(1)) / 2f
                    if (!moving) { moving = true; for (l in ArrayList(gp.moveListeners)) l.onMoveBegin(detector) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (pinching && e.pointerCount >= 2) {
                    val d = dist(e)
                    val mx = (e.getX(0) + e.getX(1)) / 2f
                    val my = (e.getY(0) + e.getY(1)) / 2f
                    if (lastDist > 10f && d > 10f) {
                        val geo = pointAt(lastMidX.toDouble(), lastMidY.toDouble())
                        zoom = (zoom + ln((d / lastDist).toDouble()) / ln(2.0)).coerceIn(2.0, 20.0)
                        prepare()
                        val back = pixelFor(geo)
                        panBy((mx - back.x).toFloat(), (my - back.y).toFloat())
                    }
                    lastDist = d; lastMidX = mx; lastMidY = my
                    for (l in ArrayList(gp.moveListeners)) l.onMove(detector)
                } else if (!pinching) {
                    val dx = e.x - lastX
                    val dy = e.y - lastY
                    if (!moving && (Math.abs(e.x - downX) > slop || Math.abs(e.y - downY) > slop)) {
                        moving = true
                        removeCallbacks(longRun)
                        for (l in ArrayList(gp.moveListeners)) l.onMoveBegin(detector)
                    }
                    if (moving) {
                        panBy(dx, dy)
                        for (l in ArrayList(gp.moveListeners)) l.onMove(detector)
                    }
                    lastX = e.x; lastY = e.y
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (e.pointerCount == 2) {
                    pinching = false
                    val keep = if (e.actionIndex == 0) 1 else 0
                    lastX = e.getX(keep); lastY = e.getY(keep)
                }
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longRun)
                if (moving) {
                    moving = false
                    for (l in ArrayList(gp.moveListeners)) l.onMoveEnd(detector)
                } else if (!pinching && !longFired) {
                    val p = pointAt(e.x.toDouble(), e.y.toDouble())
                    for (l in ArrayList(mv.mapboxMap.clickListeners)) if (l.onMapClick(p)) break
                    performClick()
                }
                pinching = false
            }
            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longRun)
                if (moving) { moving = false; for (l in ArrayList(gp.moveListeners)) l.onMoveEnd(detector) }
                pinching = false
            }
        }
        return true
    }

    override fun performClick(): Boolean { return super.performClick() }

    private fun dist(e: MotionEvent): Float {
        val dx = e.getX(0) - e.getX(1)
        val dy = e.getY(0) - e.getY(1)
        return sqrt(dx * dx + dy * dy)
    }
}
