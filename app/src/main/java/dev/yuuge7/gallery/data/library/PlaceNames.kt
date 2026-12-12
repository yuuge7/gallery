package dev.yuuge7.gallery.data.library

import java.io.InputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Offline reverse geocoding: the nearest town of the bundled list (towns of 15,000 people or more,
 * from GeoNames, CC BY 4.0) to a photo's GPS position. No network, no Play services.
 *
 * Rows of the list: "lat \t lon \t name \t country \t population", gzip-compressed, in
 * assets/geo/cities.dat (not ".gz": the build would unpack that).
 */
class PlaceNames private constructor(
    private val lat: FloatArray,
    private val lon: FloatArray,
    private val names: Array<String>,
    private val population: IntArray,
) {
    /** Town indices per 1°×1° cell. */
    private val cells = HashMap<Int, IntArray>().also { map ->
        val lists = HashMap<Int, MutableList<Int>>()
        for (i in lat.indices) lists.getOrPut(cell(floor(lat[i]).toInt(), floor(lon[i]).toInt())) { ArrayList() } += i
        lists.forEach { (k, v) -> map[k] = v.toIntArray() }
    }

    val size: Int get() = names.size

    /**
     * "City, Country" for a position: the biggest town whose reach covers it (so a photo taken in a
     * city's district or suburb is named after the city), else the nearest town within [maxKm];
     * null at sea or far from any town.
     */
    fun nearest(latitude: Double, longitude: Double, maxKm: Double = MAX_KM): String? {
        if (latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
        if (latitude == 0.0 && longitude == 0.0) return null // "no fix" written as zeros
        val cy = floor(latitude).toInt()
        val cx = floor(longitude).toInt()
        var best = -1
        var bestKm = Double.MAX_VALUE
        var biggest = -1
        // 1° of latitude is ~111 km: two rings of cells cover MAX_KM except near the poles.
        for (dy in -2..2) for (dx in -2..2) {
            val x = ((cx + dx + 180).mod(360)) - 180
            val idx = cells[cell(cy + dy, x)] ?: continue
            for (i in idx) {
                val km = distanceKm(latitude, longitude, lat[i].toDouble(), lon[i].toDouble())
                if (km < bestKm) {
                    bestKm = km
                    best = i
                }
                if (km <= reachKm(population[i]) && (biggest < 0 || population[i] > population[biggest])) biggest = i
            }
        }
        if (biggest >= 0) return names[biggest]
        return if (best >= 0 && bestKm <= maxKm) names[best] else null
    }

    companion object {
        const val MAX_KM = 60.0

        /** How far a town's name reaches: ~6 km for a small town, ~24 km for a city of 2 million, at most 30. */
        fun reachKm(population: Int): Double = minOf(30.0, 2.0 + 1.5 * sqrt(population / 10_000.0))

        private fun cell(y: Int, x: Int) = (y + 90) * 400 + (x + 180)

        fun load(stream: InputStream): PlaceNames {
            val lat = ArrayList<Float>(40_000)
            val lon = ArrayList<Float>(40_000)
            val names = ArrayList<String>(40_000)
            val population = ArrayList<Int>(40_000)
            val input = java.io.BufferedInputStream(stream).apply { mark(2) }
            val gzip = input.read() == 0x1f && input.read() == 0x8b
            input.reset()
            (if (gzip) GZIPInputStream(input) else input).bufferedReader(Charsets.UTF_8).useLines { lines ->
                for (line in lines) {
                    val f = line.split('\t')
                    if (f.size < 4) continue
                    val a = f[0].toFloatOrNull() ?: continue
                    val b = f[1].toFloatOrNull() ?: continue
                    lat += a
                    lon += b
                    names += if (f[3].isBlank()) f[2] else "${f[2]}, ${f[3]}"
                    population += f.getOrNull(4)?.toIntOrNull() ?: 0
                }
            }
            return PlaceNames(lat.toFloatArray(), lon.toFloatArray(), names.toTypedArray(), population.toIntArray())
        }

        fun distanceKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val r = PI / 180
            val dLat = (lat2 - lat1) * r
            val dLon = (lon2 - lon1) * r
            val h = sin(dLat / 2).let { it * it } + cos(lat1 * r) * cos(lat2 * r) * sin(dLon / 2).let { it * it }
            return 2 * 6371.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }
    }
}
