package com.example.engine.physics

import com.example.engine.model.SimulationMode
import com.example.engine.model.SimulationParams
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * First-Principles 2D Saint-Venant Shallow Water Equations (SWE) Shoreline, Obstacle-Flow &
 * Two-Front Darcy Porous Wet-Sand Engine.
 *
 * 1. Baked 256x256 RGBA8 Coastal & Obstacle Map (`bakedCoastalBuffer`, unit 13):
 *    - R: Signed distance to exact shoreline (`seabed == 0`), range [-28m..+28m] mapped to [0..1]
 *    - G, B: Sub-grid outward obstacle normal near boulders/cobbles/pier pilings, smoothly blending
 *            to refracted inward surf propagation unit vector away from obstacles (`0.5 + 0.5 * dir`).
 *    - A: Sub-grid obstacle proximity/crown mask [0..1] (0 = open sand/ocean, >0 = obstacle deflection zone).
 *
 * 2. Real-Time 160x160 RGBA8 Dynamic SWE & Darcy Hydraulic-Head Map (`dynamicSwashBuffer`, unit 14):
 *    - R: Normalized hydrostatic free-surface elevation `eta = b + h` in `[ETA_MIN_M..ETA_MAX_M]` (extrapolated across wet/dry interface).
 *    - G: Hydraulic-jump, leading-edge swash, runup-impact & obstacle-impingement aerated foam [0..1].
 *    - B: Normalized subsurface Darcy phreatic head `eta_pore` in `[ETA_MIN_M..ETA_MAX_M]` (evaluated via van Genuchten retention).
 *    - A: Normalized fast-infiltrating surface-film head `eta_film` in `[ETA_MIN_M..ETA_MAX_M]`.
 *
 * 3. Real-Time 160x160 RGBA8 SWE Velocity, Rock Overtopping & Bore Map (`dynamicFlowBuffer`, unit 0 / 5):
 *    - R, G: Horizontal shallow-water velocity `(ux, uz)` encoded in `[-FLOW_VEL_SCALE..+FLOW_VEL_SCALE]`.
 *    - B: Rock/piling crown weir overtopping cascading sheet thickness [0..1].
 *    - A: Shock/hydraulic-jump breaking bore intensity (`-div(u) > 0, Fr > 0.65`) [0..1].
 */
class CoastalSwashField {

    companion object {
        const val BAKE_N = 256
        const val SWASH_N = 160

        const val DOMAIN_MIN_X = -96.0f
        const val DOMAIN_MAX_X = 96.0f
        const val DOMAIN_MIN_Z = -80.0f
        const val DOMAIN_MAX_Z = 56.0f

        const val DOMAIN_WIDTH = DOMAIN_MAX_X - DOMAIN_MIN_X   // 192m
        const val DOMAIN_DEPTH = DOMAIN_MAX_Z - DOMAIN_MIN_Z   // 136m
        const val SDF_RANGE_M = 28.0f

        const val SWASH_MAX_DEPTH_M = 1.80f
        const val SWASH_MAX_ELEV_M = SWASH_MAX_DEPTH_M
        const val ETA_MIN_M = -0.60f
        const val ETA_MAX_M = 1.80f
        const val ETA_SPAN_M = ETA_MAX_M - ETA_MIN_M           // 2.40m (~0.94cm 8-bit step)
        const val CAPILLARY_PORE_M = 0.110f                    // Medium-coarse coral sand Jurin air-entry capillary fringe (~11 cm)
        const val VG_PORE_N = 2.55f                            // van Genuchten pore-size distribution index (m = 1 - 1/n = 0.6078)
        const val CAPILLARY_FILM_M = 0.024f                    // Grain-surface drainage film capillary scale (~2.4 cm)
        const val VG_FILM_N = 2.65f                            // Surface film retention shape index (m = 0.6226)
        const val SAND_K_SAT_MS = 0.0060f                      // Hazen saturated hydraulic conductivity K_sat (~6.0 mm/s for coarse coral sand)
        const val SAND_SPECIFIC_YIELD = 0.30f                  // Drainable specific yield S_y (porosity ~0.40)
        const val GREEN_AMPT_FRONT_M = 0.040f                  // Initial Green-Ampt wetting front depth L_f (4 cm)
        const val FLOW_VEL_SCALE = 6.0f

        private const val GRAVITY = 9.81f
        private const val DX = DOMAIN_WIDTH / SWASH_N          // 1.20m
        private const val DZ = DOMAIN_DEPTH / SWASH_N          // 0.85m
        private const val INV_DX = 1.0f / DX
        private const val INV_DZ = 1.0f / DZ
        private const val MIN_CELL_D = 0.85f
        private const val DRY_EPS = 1.5e-3f
        private const val MAX_SPEED = 5.8f
        private const val SWE_FLOOR_M = -4.2f

        /**
         * Textbook van Genuchten (1980) soil water-retention curve S_e(z_above):
         * returns effective saturation [0..1] at height `zAboveHead` above the local phreatic surface.
         */
        fun vanGenuchtenSaturation(zAboveHead: Float, hCapillary: Float, nShape: Float = VG_PORE_N): Float {
            if (zAboveHead <= 0f) return 1f
            val ratio = (zAboveHead / max(hCapillary, 1e-4f)).toDouble()
            val m = 1.0 - 1.0 / nShape.toDouble()
            return (1.0 + ratio.pow(nShape.toDouble())).pow(-m).toFloat().coerceIn(0f, 1f)
        }

        /**
         * Textbook van Genuchten-Mualem (1980) unsaturated relative hydraulic permeability k_r(S_e):
         * k_r(S_e) = S_e^(1/2) * [1 - (1 - S_e^(1/m))^m]^2.
         * Naturally throttles drainage as water retreats into grain-to-grain pendular capillary bridges.
         */
        fun mualemRelativePermeability(se: Float, nShape: Float = VG_PORE_N): Float {
            val s = se.coerceIn(0f, 1f).toDouble()
            if (s <= 1e-5) return 0f
            if (s >= 0.9999) return 1f
            val m = 1.0 - 1.0 / nShape.toDouble()
            val inner = 1.0 - (1.0 - s.pow(1.0 / m)).coerceIn(0.0, 1.0).pow(m)
            return (sqrt(s) * inner * inner).toFloat().coerceIn(0f, 1f)
        }

        fun encodeHeadNorm(headMeters: Float): Float {
            return ((headMeters - ETA_MIN_M) / ETA_SPAN_M).coerceIn(0f, 1f)
        }

        fun decodeHeadMeters(norm01: Float): Float {
            return ETA_MIN_M + norm01.coerceIn(0f, 1f) * ETA_SPAN_M
        }
    }

    // Baked 256x256 coastal fields (CPU arrays preserve exact sampleBakedCoastal contract)
    val bakedSdfMeters = FloatArray(BAKE_N * BAKE_N)
    val bakedDirX = FloatArray(BAKE_N * BAKE_N)
    val bakedDirZ = FloatArray(BAKE_N * BAKE_N)
    val bakedShelter = FloatArray(BAKE_N * BAKE_N)
    val bakedObsProx = FloatArray(BAKE_N * BAKE_N)
    var bakedObstacles: List<CoastalObstacleFootprint> = emptyList()
        private set

    val bakedCoastalBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(BAKE_N * BAKE_N * 4).order(ByteOrder.nativeOrder())
    private val bakedCoastalBytes = ByteArray(BAKE_N * BAKE_N * 4)

    // Baked 256x256 RGBA16F bathymetry + gradient LUT: (seabedHeight, dH/dx, dH/dz, 1.0)
    val bakedBathymetryBuffer: ShortBuffer =
        ByteBuffer.allocateDirect(BAKE_N * BAKE_N * 4 * 2).order(ByteOrder.nativeOrder()).asShortBuffer()
    private val bakedBathymetryShorts = ShortArray(BAKE_N * BAKE_N * 4)

    // Static topography & obstacle bed on 128x128 SWE grid
    private val swashSeabed = FloatArray(SWASH_N * SWASH_N)
    private val swashObsCrown = FloatArray(SWASH_N * SWASH_N)
    private val swashEffBed = FloatArray(SWASH_N * SWASH_N)
    private val swashObsMask = FloatArray(SWASH_N * SWASH_N)
    private val swashManning = FloatArray(SWASH_N * SWASH_N)
    private val swashSlopeMag = FloatArray(SWASH_N * SWASH_N)
    private val swashBedGx = FloatArray(SWASH_N * SWASH_N)
    private val swashBedGz = FloatArray(SWASH_N * SWASH_N)
    private val swashSdf = FloatArray(SWASH_N * SWASH_N)
    private val swashDirX = FloatArray(SWASH_N * SWASH_N)
    private val swashDirZ = FloatArray(SWASH_N * SWASH_N)
    private val swashShelter = FloatArray(SWASH_N * SWASH_N)
    private val swashActive = BooleanArray(SWASH_N * SWASH_N)

    // Conserved 2D Saint-Venant shallow-water variables & double buffers
    val sweH = FloatArray(SWASH_N * SWASH_N)
    val sweHu = FloatArray(SWASH_N * SWASH_N)
    val sweHv = FloatArray(SWASH_N * SWASH_N)
    val sweUx = FloatArray(SWASH_N * SWASH_N)
    val sweUz = FloatArray(SWASH_N * SWASH_N)
    private val dH = FloatArray(SWASH_N * SWASH_N)
    private val dHu = FloatArray(SWASH_N * SWASH_N)
    private val dHv = FloatArray(SWASH_N * SWASH_N)
    private val prevH = FloatArray(SWASH_N * SWASH_N)
    private val prevFoam = FloatArray(SWASH_N * SWASH_N)
    private val prevWetSand = FloatArray(SWASH_N * SWASH_N)

    // Physical hydraulic-head state & wet-to-dry hydrostatic continuation buffers (meters)
    val poreHead = FloatArray(SWASH_N * SWASH_N)       // Darcy subsurface phreatic water-table elevation (m)
    val filmHead = FloatArray(SWASH_N * SWASH_N)       // Receding liquid drainage-film elevation (m)
    private val prevPoreHead = FloatArray(SWASH_N * SWASH_N)
    val extrapEta = FloatArray(SWASH_N * SWASH_N)      // Hydrostatically extrapolated water free-surface eta (m)
    val extrapPoreHead = FloatArray(SWASH_N * SWASH_N) // Extrapolated subsurface phreatic head (m)
    val extrapFilmHead = FloatArray(SWASH_N * SWASH_N) // Extrapolated surface drainage-film head (m)
    private val extrapTmp = FloatArray(SWASH_N * SWASH_N)
    private val extrapMaskA = BooleanArray(SWASH_N * SWASH_N)
    private val extrapMaskB = BooleanArray(SWASH_N * SWASH_N)

    // Public dynamic output grids
    val swashElev = FloatArray(SWASH_N * SWASH_N)     // normalized SWE water depth h / SWASH_MAX_DEPTH_M
    val swashFoam = FloatArray(SWASH_N * SWASH_N)     // aerated swash & hydraulic-jump foam
    val wetSand = FloatArray(SWASH_N * SWASH_N)       // Darcy-van Genuchten pore saturation S_p [0..1]
    val surfaceFilm = FloatArray(SWASH_N * SWASH_N)   // Darcy fast-draining liquid mirror film [0..1]
    val overtopSheet = FloatArray(SWASH_N * SWASH_N)  // cascading water veil overtopping rocks & pilings
    val breakerBore = FloatArray(SWASH_N * SWASH_N)   // physical hydraulic-jump bore convergence

    val dynamicSwashBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(SWASH_N * SWASH_N * 4).order(ByteOrder.nativeOrder())
    private val dynamicSwashBytes = ByteArray(SWASH_N * SWASH_N * 4)

    val dynamicFlowBuffer: ByteBuffer =
        ByteBuffer.allocateDirect(SWASH_N * SWASH_N * 4).order(ByteOrder.nativeOrder())
    private val dynamicFlowBytes = ByteArray(SWASH_N * SWASH_N * 4)

    private val scratchFft = FloatArray(4)
    private val scratchWake = FloatArray(3)
    private val scratchObs = FloatArray(4)

    @Volatile
    var bakedReady: Boolean = false
        private set

    @Volatile
    var bakedDirty: Boolean = true
        private set

    @Volatile
    var swashDirty: Boolean = true
        private set

    fun markBakedUploaded() {
        bakedDirty = false
    }

    fun markSwashUploaded() {
        swashDirty = false
    }

    fun resetDynamicState() {
        sweHu.fill(0f)
        sweHv.fill(0f)
        sweUx.fill(0f)
        sweUz.fill(0f)
        swashFoam.fill(0f)
        breakerBore.fill(0f)
        overtopSheet.fill(0f)
        for (i in sweH.indices) {
            // Exact lake-at-rest initial free surface eta = 0 wherever effective bed < 0
            val b = swashEffBed[i]
            val h0 = max(0f, -b)
            sweH[i] = h0
            prevH[i] = h0
            swashElev[i] = (h0 / SWASH_MAX_DEPTH_M).coerceIn(0f, 1f)
            // Lake-at-rest hydrostatic phreatic water table sits at mean sea level (0.0m);
            // surface drainage film starts below grain-surface capillary reach until waves wash the sand.
            val terr = swashSeabed[i]
            extrapEta[i] = 0f
            poreHead[i] = 0f
            extrapPoreHead[i] = 0f
            filmHead[i] = if (terr <= 0.01f) 0f else -0.18f
            extrapFilmHead[i] = filmHead[i]
            wetSand[i] = if (terr <= 0.01f) 1f else vanGenuchtenSaturation(terr - poreHead[i], CAPILLARY_PORE_M, VG_PORE_N)
            surfaceFilm[i] = if (terr <= 0.01f) 1f else 0f
        }
        packDynamicBuffers()
    }

    /**
     * Bakes the 256x256 shoreline SDF, refracted surf vectors, obstacle SDF/normals,
     * RGBA16F bathymetry LUT, and 128x128 SWE effective bed (terrain + boulders + cobbles + pier pilings).
     */
    fun bakeFromHeightfield(surface: WaterSurfaceField) {
        val n = BAKE_N
        val total = n * n
        val heights = FloatArray(total)
        val distSea = FloatArray(total) { 1e6f }
        val distLand = FloatArray(total) { 1e6f }

        val cellW = DOMAIN_WIDTH / n
        val cellD = DOMAIN_DEPTH / n
        val diagStep = sqrt(cellW * cellW + cellD * cellD)

        bakedObstacles = CoastalObstacleGeometry.buildDefaultObstacles(surface)

        // 1. Evaluate analytical archipelago seabed height on 256x256 grid
        for (iz in 0 until n) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / n) * DOMAIN_DEPTH
            val row = iz * n
            for (ix in 0 until n) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / n) * DOMAIN_WIDTH
                heights[row + ix] = surface.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
            }
        }

        // 2. Seed sub-cell exact shoreline zero-crossings
        for (iz in 0 until n) {
            val row = iz * n
            for (ix in 0 until n) {
                val idx = row + ix
                val h = heights[idx]
                val isSea = h <= 0f
                var minCross = 1e6f

                if (ix + 1 < n) {
                    val hn = heights[idx + 1]
                    if ((h <= 0f) != (hn <= 0f)) {
                        minCross = min(minCross, (abs(h) / max(abs(h - hn), 1e-4f)) * cellW)
                    }
                }
                if (ix > 0) {
                    val hn = heights[idx - 1]
                    if ((h <= 0f) != (hn <= 0f)) {
                        minCross = min(minCross, (abs(h) / max(abs(h - hn), 1e-4f)) * cellW)
                    }
                }
                if (iz + 1 < n) {
                    val hn = heights[idx + n]
                    if ((h <= 0f) != (hn <= 0f)) {
                        minCross = min(minCross, (abs(h) / max(abs(h - hn), 1e-4f)) * cellD)
                    }
                }
                if (iz > 0) {
                    val hn = heights[idx - n]
                    if ((h <= 0f) != (hn <= 0f)) {
                        minCross = min(minCross, (abs(h) / max(abs(h - hn), 1e-4f)) * cellD)
                    }
                }

                if (minCross < 1e5f) {
                    if (isSea) {
                        distSea[idx] = minCross
                        distLand[idx] = 0f
                    } else {
                        distLand[idx] = minCross
                        distSea[idx] = 0f
                    }
                } else {
                    if (isSea) distLand[idx] = 0f else distSea[idx] = 0f
                }
            }
        }

        // 3. 2-pass Chamfer Euclidean distance transform
        chamferSweep(distSea, n, cellW, cellD, diagStep)
        chamferSweep(distLand, n, cellW, cellD, diagStep)
        for (i in 0 until total) {
            bakedSdfMeters[i] = if (heights[i] <= 0f) distSea[i] else -distLand[i]
        }

        // 4. Smooth SDF gradient -> refracted inward surf unit vector
        val invTwoDx = 1f / (2f * cellW)
        val invTwoDz = 1f / (2f * cellD)
        val tmpGx = FloatArray(total)
        val tmpGz = FloatArray(total)
        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val idx = z0 + ix
                val gx = -(bakedSdfMeters[z0 + xp] - bakedSdfMeters[z0 + xm]) * invTwoDx
                val gz = -(bakedSdfMeters[zp + ix] - bakedSdfMeters[zm + ix]) * invTwoDz
                val len = sqrt(gx * gx + gz * gz)
                if (len > 1e-4f) {
                    tmpGx[idx] = gx / len
                    tmpGz[idx] = gz / len
                } else {
                    tmpGx[idx] = 0f
                    tmpGz[idx] = -1f
                }
            }
        }
        blurVectorField(tmpGx, tmpGz, bakedDirX, bakedDirZ, n)
        blurVectorField(bakedDirX, bakedDirZ, tmpGx, tmpGz, n)
        for (i in 0 until total) {
            val len = sqrt(tmpGx[i] * tmpGx[i] + tmpGz[i] * tmpGz[i]).coerceAtLeast(1e-4f)
            bakedDirX[i] = tmpGx[i] / len
            bakedDirZ[i] = tmpGz[i] / len
        }

        // 5. Bake sub-grid 256x256 obstacle deflection normals & proximity mask around boulders, cobbles & pier pilings
        val obsDist = FloatArray(total) { 1e5f }
        val obsNx = FloatArray(total)
        val obsNz = FloatArray(total)
        val obsHalo = 2.6f
        for (obs in bakedObstacles) {
            val maxR = max(obs.rx, obs.rz) + obsHalo
            val minIx = (((obs.x - maxR - DOMAIN_MIN_X) / DOMAIN_WIDTH) * n).toInt().coerceIn(0, n - 1)
            val maxIx = (((obs.x + maxR - DOMAIN_MIN_X) / DOMAIN_WIDTH) * n).toInt().coerceIn(0, n - 1)
            val minIz = (((obs.z - maxR - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * n).toInt().coerceIn(0, n - 1)
            val maxIz = (((obs.z + maxR - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * n).toInt().coerceIn(0, n - 1)
            for (iz in minIz..maxIz) {
                val z = DOMAIN_MIN_Z + ((iz + 0.5f) / n) * DOMAIN_DEPTH
                val row = iz * n
                for (ix in minIx..maxIx) {
                    val x = DOMAIN_MIN_X + ((ix + 0.5f) / n) * DOMAIN_WIDTH
                    CoastalObstacleGeometry.evalObstacleAt(obs, x, z, scratchObs)
                    val sd = scratchObs[0]
                    val idx = row + ix
                    if (sd < obsDist[idx]) {
                        obsDist[idx] = sd
                        obsNx[idx] = scratchObs[1]
                        obsNz[idx] = scratchObs[2]
                    }
                }
            }
        }

        // 6. Compute bay shelter & pack 256x256 RGBA8 GPU texture (R=SDF, GB=blended obsNormal/surfDir, A=obsProx)
        for (iz in 0 until n) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / n) * DOMAIN_DEPTH
            val row = iz * n
            for (ix in 0 until n) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / n) * DOMAIN_WIDTH
                val idx = row + ix
                val bx = x / 24.0f
                val bz = (z + 13.5f) / 14.5f
                val bayMask = exp(-(bx * bx + bz * bz))
                val outerExposure = smoothstep(14f, 44f, sqrt(x * x + (z + 14f) * (z + 14f)))
                bakedShelter[idx] = (1.0f - bayMask * 0.58f + outerExposure * 0.16f).coerceIn(0.32f, 1.0f)

                val prox = (1f - smoothstep(-0.15f, obsHalo, obsDist[idx])).coerceIn(0f, 1f)
                bakedObsProx[idx] = prox

                // Blend refracted surf dir -> exact outward obstacle normal inside deflection halo
                val useObs = smoothstep(0.05f, 0.35f, prox)
                var gx = bakedDirX[idx] * (1f - useObs) + obsNx[idx] * useObs
                var gz = bakedDirZ[idx] * (1f - useObs) + obsNz[idx] * useObs
                val gLen = sqrt(gx * gx + gz * gz).coerceAtLeast(1e-4f)
                gx /= gLen
                gz /= gLen

                val b = idx * 4
                val sdfNorm = ((bakedSdfMeters[idx] / SDF_RANGE_M) * 0.5f + 0.5f).coerceIn(0f, 1f)
                bakedCoastalBytes[b] = encodeUnit(sdfNorm)
                bakedCoastalBytes[b + 1] = encodeUnit(gx * 0.5f + 0.5f)
                bakedCoastalBytes[b + 2] = encodeUnit(gz * 0.5f + 0.5f)
                bakedCoastalBytes[b + 3] = encodeUnit(prox)
            }
        }

        bakedCoastalBuffer.clear()
        bakedCoastalBuffer.put(bakedCoastalBytes)
        bakedCoastalBuffer.position(0)

        // 7. Pack 256x256 RGBA16F bathymetry + gradient LUT
        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            val spanZ = if (iz == 0 || iz == n - 1) cellD else 2f * cellD
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val spanX = if (ix == 0 || ix == n - 1) cellW else 2f * cellW
                val idx = z0 + ix
                val dhDx = (heights[z0 + xp] - heights[z0 + xm]) / spanX
                val dhDz = (heights[zp + ix] - heights[zm + ix]) / spanZ
                val s = idx * 4
                bakedBathymetryShorts[s] = floatToHalf(heights[idx])
                bakedBathymetryShorts[s + 1] = floatToHalf(dhDx)
                bakedBathymetryShorts[s + 2] = floatToHalf(dhDz)
                bakedBathymetryShorts[s + 3] = HALF_ONE
            }
        }
        bakedBathymetryBuffer.clear()
        bakedBathymetryBuffer.put(bakedBathymetryShorts)
        bakedBathymetryBuffer.position(0)

        // 8. Build 128x128 SWE effective topography, obstacle domes, Manning roughness & bed slopes
        swashObsCrown.fill(Float.NEGATIVE_INFINITY)
        swashObsMask.fill(0f)
        for (iz in 0 until SWASH_N) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / SWASH_N) * DOMAIN_DEPTH
            val bZ = min(iz * 2, n - 1)
            val row = iz * SWASH_N
            for (ix in 0 until SWASH_N) {
                val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                val bX = min(ix * 2, n - 1)
                val sIdx = row + ix
                val bIdx = bZ * n + bX
                val terr = surface.getSeabedHeight(x, z, SimulationMode.COASTAL_SHORE)
                swashSeabed[sIdx] = terr
                swashEffBed[sIdx] = max(terr, SWE_FLOOR_M)
                swashManning[sIdx] = 0.022f // Smooth wet beach sand Manning n
                swashSdf[sIdx] = bakedSdfMeters[bIdx]
                swashDirX[sIdx] = bakedDirX[bIdx]
                swashDirZ[sIdx] = bakedDirZ[bIdx]
                swashShelter[sIdx] = bakedShelter[bIdx]
            }
        }

        // Rasterize boulders, cobbles, and pier pilings into SWE effective bed so flow piles up, splits & overtops!
        for (obs in bakedObstacles) {
            // Ensure thin pier pilings (r = 0.24m) register cleanly on the 1.25m SWE cell grid
            val effRx = max(obs.rx, if (obs.isVerticalWall) 0.58f else obs.rx)
            val effRz = max(obs.rz, if (obs.isVerticalWall) 0.58f else obs.rz)
            val searchR = max(effRx, effRz) + 1.5f
            val minIx = (((obs.x - searchR - DOMAIN_MIN_X) / DOMAIN_WIDTH) * SWASH_N).toInt().coerceIn(0, SWASH_N - 1)
            val maxIx = (((obs.x + searchR - DOMAIN_MIN_X) / DOMAIN_WIDTH) * SWASH_N).toInt().coerceIn(0, SWASH_N - 1)
            val minIz = (((obs.z - searchR - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * SWASH_N).toInt().coerceIn(0, SWASH_N - 1)
            val maxIz = (((obs.z + searchR - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * SWASH_N).toInt().coerceIn(0, SWASH_N - 1)
            val expandedObs = if (obs.isVerticalWall) obs.copy(rx = effRx, rz = effRz) else obs
            for (iz in minIz..maxIz) {
                val z = DOMAIN_MIN_Z + ((iz + 0.5f) / SWASH_N) * DOMAIN_DEPTH
                val row = iz * SWASH_N
                for (ix in minIx..maxIx) {
                    val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                    CoastalObstacleGeometry.evalObstacleAt(expandedObs, x, z, scratchObs)
                    val sd = scratchObs[0]
                    val domeH = scratchObs[3]
                    val sIdx = row + ix
                    if (domeH > swashObsCrown[sIdx]) {
                        swashObsCrown[sIdx] = domeH
                        if (domeH > swashEffBed[sIdx]) {
                            swashEffBed[sIdx] = domeH
                        }
                        swashManning[sIdx] = 0.038f // Rough volcanic basalt / barnacle timber
                    }
                    val prox = (1f - smoothstep(-0.2f, 1.35f, sd)).coerceIn(0f, 1f)
                    if (prox > swashObsMask[sIdx]) {
                        swashObsMask[sIdx] = prox
                    }
                }
            }
        }

        // Precompute terrain gradient vector & slope magnitude for inclined-bed gravity, impact aeration & Darcy drainage
        for (iz in 0 until SWASH_N) {
            val zm = max(iz - 1, 0) * SWASH_N
            val z0 = iz * SWASH_N
            val zp = min(iz + 1, SWASH_N - 1) * SWASH_N
            for (ix in 0 until SWASH_N) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, SWASH_N - 1)
                val gx = (swashSeabed[z0 + xp] - swashSeabed[z0 + xm]) * (0.5f * INV_DX)
                val gz = (swashSeabed[zp + ix] - swashSeabed[zm + ix]) * (0.5f * INV_DZ)
                val idx = z0 + ix
                swashBedGx[idx] = gx
                swashBedGz[idx] = gz
                swashSlopeMag[idx] = sqrt(gx * gx + gz * gz).coerceIn(0f, 2.2f)
            }
        }

        // Bake dilated active nearshore/foreshore mask (skip deep offshore sponge & dry upland hills in SWE loops)
        val rawActive = BooleanArray(SWASH_N * SWASH_N)
        for (i in rawActive.indices) {
            val terr = swashSeabed[i]
            rawActive[i] = (terr >= -3.85f && terr <= 3.15f) || swashObsMask[i] > 0.01f
        }
        swashActive.fill(false)
        for (iz in 0 until SWASH_N) {
            val z0 = max(iz - 2, 0)
            val z1 = min(iz + 2, SWASH_N - 1)
            val row = iz * SWASH_N
            for (ix in 0 until SWASH_N) {
                val x0 = max(ix - 2, 0)
                val x1 = min(ix + 2, SWASH_N - 1)
                var active = false
                outer@ for (nz in z0..z1) {
                    val nRow = nz * SWASH_N
                    for (nx in x0..x1) {
                        if (rawActive[nRow + nx]) {
                            active = true
                            break@outer
                        }
                    }
                }
                swashActive[row + ix] = active
            }
        }

        bakedReady = true
        bakedDirty = true
        resetDynamicState()
    }

    /**
     * Advances the 2D Audusse Hydrostatic-Reconstructed Saint-Venant Shallow Water Equations solver,
     * dynamic boat-to-shore fluid coupling, rock weir overtopping, and two-front Darcy porous wet sand.
     */
    fun step(
        dt: Float,
        simTime: Float,
        params: SimulationParams,
        surface: WaterSurfaceField,
        bodies: List<BuoyantBody> = emptyList()
    ) {
        if (!bakedReady) {
            bakeFromHeightfield(surface)
        }
        val safeDt = dt.coerceIn(0f, 0.08f)
        if (safeDt <= 1e-5f) return

        // Ensure live FFT spectrum is evaluated for this exact timestamp (zero redundant work per frame)
        surface.fftSpectrum.ensureStepped(simTime, params, safeDt)

        val total = SWASH_N * SWASH_N
        System.arraycopy(sweH, 0, prevH, 0, total)

        // 1. Offshore boundary forcing: drive live FFT swells + vessel wakes smoothly into the SWE domain
        val waveH = params.waveHeight.coerceIn(0.05f, 2.6f)
        val hasWake = surface.wakeField.hasOrigin
        // Responsive boundary relaxation so incoming ocean swells & boat wakes reach the surf zone with zero sluggish lag
        val relaxRate = (1f - exp(-safeDt * 24.0f)).coerceIn(0.12f, 0.94f)

        for (iz in 0 until SWASH_N) {
            val z = DOMAIN_MIN_Z + ((iz + 0.5f) / SWASH_N) * DOMAIN_DEPTH
            val row = iz * SWASH_N
            for (ix in 0 until SWASH_N) {
                val idx = row + ix
                val terr = swashSeabed[idx]
                // Fast skip for high dry inland hills/forest cells
                if (terr > 3.2f && sweH[idx] <= DRY_EPS) continue
                // Outer boundary & offshore sponge (depth > 1.55m) smoothly inject live FFT + vessel wake waves
                // while leaving the entire nearshore surf zone, obstacles & beach 100% free Saint-Venant SWE
                val isOuterEdge = ix == 0 || ix == SWASH_N - 1 || iz == 0 || iz == SWASH_N - 1
                if ((terr < -1.55f || isOuterEdge) && swashObsCrown[idx] < terr + 0.05f) {
                    val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                    val stillDepth = max(0f, -terr)
                    val shoalAtten = (0.14f + 0.86f * smoothstep(0f, 2.8f, stillDepth))
                    surface.fftSpectrum.sampleHeightSlopeFold(x, z, scratchFft, shoalAtten)
                    var etaTarget = scratchFft[0] * shoalAtten

                    // Couple live near-field PDE + far-trailing 3D Kelvin–Havelock wakes directly into coastal SWE!
                    var wakeUx = 0f
                    var wakeUz = 0f
                    var totalWakeEta = 0f
                    var totalWakeGx = 0f
                    var totalWakeGz = 0f
                    if (hasWake && surface.wakeField.sampleHeightAndSlopeWorld(x, z, scratchWake)) {
                        totalWakeEta += scratchWake[0]
                        totalWakeGx += scratchWake[1]
                        totalWakeGz += scratchWake[2]
                    }
                    if (surface.evaluateKelvinWake(x, z, simTime, params, scratchWake)) {
                        totalWakeEta += scratchWake[0]
                        totalWakeGx += scratchWake[1]
                        totalWakeGz += scratchWake[2]
                    }
                    if (abs(totalWakeEta) > 1e-4f || abs(totalWakeGx) > 1e-4f || abs(totalWakeGz) > 1e-4f) {
                        val wakeEta = totalWakeEta * shoalAtten
                        etaTarget += wakeEta
                        // Wave slope points opposite propagation direction -> push orbital momentum along wake crest
                        val cWake = sqrt(GRAVITY * max(stillDepth, 0.45f))
                        val wakeFactor = cWake / max(stillDepth, 0.9f)
                        wakeUx = -totalWakeGx * wakeFactor * 1.4f
                        wakeUz = -totalWakeGz * wakeFactor * 1.4f
                    }

                    // Smooth sponge blend: locked at outer boundary / depth > 3.15m, releasing to 100% free SWE by -1.55m
                    val spongeW = if (isOuterEdge && terr < -0.25f) {
                        0.94f
                    } else {
                        smoothstep(1.55f, 3.15f, stillDepth) * relaxRate
                    }
                    if (spongeW > 1e-4f) {
                        val bEff = swashEffBed[idx]
                        val effDepth = max(0.35f, -bEff)
                        // Miche/McCowan physical shallow-water wave height limit prevents unphysical breaking walls
                        val maxEta = 0.50f * effDepth
                        val clampedEta = etaTarget.coerceIn(-maxEta, maxEta)
                        val hTarget = max(0f, clampedEta - bEff)
                        // Zero-mean linear shallow-water wave flux Q = c * eta along refracted shoreward vector
                        // (using effDepth instead of hNew avoids artificial centripetal Stokes-drift sea-level rise)
                        val cLocal = sqrt(GRAVITY * effDepth)
                        val orbitalSpeed = ((clampedEta / max(effDepth, 1.5f)) * cLocal *
                            (0.58f + 0.28f * swashShelter[idx])).coerceIn(-0.48f * cLocal, 0.48f * cLocal)
                        val uTarget = (swashDirX[idx] * orbitalSpeed + wakeUx).coerceIn(-MAX_SPEED, MAX_SPEED)
                        val vTarget = (swashDirZ[idx] * orbitalSpeed + wakeUz).coerceIn(-MAX_SPEED, MAX_SPEED)

                        val hNew = sweH[idx] + (hTarget - sweH[idx]) * spongeW
                        sweH[idx] = hNew
                        sweHu[idx] = sweHu[idx] + (effDepth * uTarget - sweHu[idx]) * spongeW
                        sweHv[idx] = sweHv[idx] + (effDepth * vTarget - sweHv[idx]) * spongeW
                    }
                } else if (hasWake && terr < 0.35f && sweH[idx] > 0.04f) {
                    // Direct in-bay vessel wake injection inside shallow coastal water (< 1.35m depth)
                    val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                    if (surface.wakeField.sampleHeightAndSlopeWorld(x, z, scratchWake)) {
                        val wakeH = scratchWake[0]
                        if (abs(wakeH) > 0.015f) {
                            val inject = (safeDt * 2.2f).coerceAtMost(0.28f)
                            sweH[idx] = max(0f, sweH[idx] + wakeH * inject * 0.45f)
                            sweHu[idx] -= scratchWake[1] * sweH[idx] * GRAVITY * safeDt * 0.65f
                            sweHv[idx] -= scratchWake[2] * sweH[idx] * GRAVITY * safeDt * 0.65f
                        }
                    }
                }
            }
        }

        // 2. Live boat / floating body displacement momentum coupling inside the coastal SWE domain
        if (bodies.isNotEmpty()) {
            coupleBodiesIntoSwe(bodies, safeDt)
        }

        // 3. Exact 2D CFL substepping over active nearshore/foreshore cells only
        //    (avoids deep offshore cells inflating substeps into a CPU spiral while maintaining strict h >= 0 stability).
        var maxCflRate = 3.0f
        for (i in 0 until total) {
            if (!swashActive[i]) continue
            val h = sweH[i]
            if (h > DRY_EPS) {
                val invH = h / (h * h + 1e-4f)
                val u = abs((sweHu[i] * invH).coerceIn(-MAX_SPEED, MAX_SPEED))
                val v = abs((sweHv[i] * invH).coerceIn(-MAX_SPEED, MAX_SPEED))
                val c = sqrt(GRAVITY * h)
                val rate = (u + c) * INV_DX + (v + c) * INV_DZ
                if (rate > maxCflRate) maxCflRate = rate
            }
        }
        val cflDt = (0.42f / maxCflRate).coerceIn(0.008f, 0.028f)
        val subSteps = (kotlin.math.ceil((safeDt / cflDt).toDouble()).toInt()).coerceIn(1, 5)
        val subDt = safeDt / subSteps

        for (stepIdx in 0 until subSteps) {
            stepSweFiniteVolume(subDt)
        }

        // 4. Derive velocities, hydraulic-jump convergence bore, rock overtopping, foam, and Darcy wet sand
        updateDerivedFieldsAndDarcySand(safeDt, params, waveH)
        packDynamicBuffers()
    }

    private fun coupleBodiesIntoSwe(bodies: List<BuoyantBody>, dt: Float) {
        for (body in bodies) {
            if (body.isAirborne) continue
            if (body.x < DOMAIN_MIN_X + 2f || body.x > DOMAIN_MAX_X - 2f ||
                body.z < DOMAIN_MIN_Z + 2f || body.z > DOMAIN_MAX_Z - 2f
            ) continue
            val speed = sqrt(body.vx * body.vx + body.vz * body.vz)
            if (speed < 0.25f && abs(body.vy) < 0.25f) continue

            val r = max(body.halfLength, body.halfWidth).coerceIn(0.8f, 12.0f)
            val minIx = (((body.x - r - DOMAIN_MIN_X) / DOMAIN_WIDTH) * SWASH_N).toInt().coerceIn(1, SWASH_N - 2)
            val maxIx = (((body.x + r - DOMAIN_MIN_X) / DOMAIN_WIDTH) * SWASH_N).toInt().coerceIn(1, SWASH_N - 2)
            val minIz = (((body.z - r - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * SWASH_N).toInt().coerceIn(1, SWASH_N - 2)
            val maxIz = (((body.z + r - DOMAIN_MIN_Z) / DOMAIN_DEPTH) * SWASH_N).toInt().coerceIn(1, SWASH_N - 2)

            val sinY = sin(body.yaw)
            val cosY = cos(body.yaw)
            val hl = body.halfLength.coerceAtLeast(0.6f)
            val hw = body.halfWidth.coerceAtLeast(0.5f)
            val forceGain = (dt * 3.2f).coerceAtMost(0.35f)

            for (iz in minIz..maxIz) {
                val z = DOMAIN_MIN_Z + ((iz + 0.5f) / SWASH_N) * DOMAIN_DEPTH
                val dz = z - body.z
                val row = iz * SWASH_N
                for (ix in minIx..maxIx) {
                    val x = DOMAIN_MIN_X + ((ix + 0.5f) / SWASH_N) * DOMAIN_WIDTH
                    val dx = x - body.x
                    val localZ = dx * sinY + dz * cosY
                    val localX = dx * cosY - dz * sinY
                    val nx = localX / (hw * 1.35f)
                    val nz = localZ / (hl * 1.15f)
                    val r2 = nx * nx + nz * nz
                    if (r2 >= 1f) continue
                    val idx = row + ix
                    val h = sweH[idx]
                    if (h < 0.03f) continue
                    val w = (1f - r2) * forceGain
                    // Outward bow-parting + forward surge drag inside hull footprint
                    val outSign = if (localX >= 0f) 1f else -1f
                    val partX = cosY * outSign * speed * 0.45f
                    val partZ = -sinY * outSign * speed * 0.45f
                    sweHu[idx] += h * (body.vx * 0.40f + partX) * w
                    sweHv[idx] += h * (body.vz * 0.40f + partZ) * w
                }
            }
        }
    }

    /**
     * Single CFL-safe substep of Audusse et al. (2004) Hydrostatic-Reconstructed HLL Finite-Volume SWE
     * with exact lake-at-rest preservation, strict h >= 0 positivity, and semi-implicit Manning friction.
     */
    private fun stepSweFiniteVolume(dt: Float) {
        val n = SWASH_N
        val total = n * n
        dH.fill(0f)
        dHu.fill(0f)
        dHv.fill(0f)

        val dtInvDx = dt * INV_DX
        val dtInvDz = dt * INV_DZ

        // --- X-faces: (ix, iz) <-> (ix + 1, iz) ---
        for (iz in 1 until n - 1) {
            val row = iz * n
            for (ix in 0 until n - 1) {
                val iL = row + ix
                val iR = iL + 1
                if (!swashActive[iL] && !swashActive[iR]) continue
                val hL = sweH[iL]
                val hR = sweH[iR]
                if (hL < DRY_EPS && hR < DRY_EPS) continue

                val bL = swashEffBed[iL]
                val bR = swashEffBed[iR]
                val bStar = max(bL, bR)
                // Well-balanced 2nd-order TVD minmod free-surface reconstruction (exact lake-at-rest: slope == 0 when eta == const)
                var hLRec = hL
                var hRRec = hR
                if (hL > 0.03f && hR > 0.03f && ix > 0 && ix < n - 2) {
                    val etaL = bL + hL
                    val etaR = bR + hR
                    val dEtaC = etaR - etaL
                    if (sweH[iL - 1] > DRY_EPS) {
                        val dEtaL = etaL - (swashEffBed[iL - 1] + sweH[iL - 1])
                        val sL = minmod(dEtaL, dEtaC) * 0.38f
                        hLRec = (hL + sL).coerceIn(0f, hL * 1.65f)
                    }
                    if (sweH[iR + 1] > DRY_EPS) {
                        val dEtaR = (swashEffBed[iR + 1] + sweH[iR + 1]) - etaR
                        val sR = minmod(dEtaC, dEtaR) * 0.38f
                        hRRec = (hR - sR).coerceIn(0f, hR * 1.65f)
                    }
                }
                val hLs = max(0f, hLRec + bL - bStar)
                val hRs = max(0f, hRRec + bR - bStar)

                val fh: Float
                val fhu: Float
                val fhv: Float
                if (hLs < 1e-5f && hRs < 1e-5f) {
                    fh = 0f; fhu = 0f; fhv = 0f
                } else {
                    val invHL = if (hLs > 1e-5f && hL > DRY_EPS) hL / (hL * hL + 1.5e-4f) else 0f
                    val invHR = if (hRs > 1e-5f && hR > DRY_EPS) hR / (hR * hR + 1.5e-4f) else 0f
                    val uL = (sweHu[iL] * invHL).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val vL = (sweHv[iL] * invHL).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val uR = (sweHu[iR] * invHR).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val vR = (sweHv[iR] * invHR).coerceIn(-MAX_SPEED, MAX_SPEED)

                    val cL = sqrt(GRAVITY * hLs)
                    val cR = sqrt(GRAVITY * hRs)
                    val sL: Float
                    val sR: Float
                    if (hLs <= 1e-5f) {
                        sL = uR - 2f * cR
                        sR = uR + cR
                    } else if (hRs <= 1e-5f) {
                        sL = uL - cL
                        sR = uL + 2f * cL
                    } else {
                        sL = min(uL - cL, uR - cR)
                        sR = max(uL + cL, uR + cR)
                    }

                    val fHL = hLs * uL
                    val fHR = hRs * uR
                    val pL = 0.5f * GRAVITY * hLs * hLs
                    val pR = 0.5f * GRAVITY * hRs * hRs
                    val fHuL = fHL * uL + pL
                    val fHuR = fHR * uR + pR
                    val fHvL = fHL * vL
                    val fHvR = fHR * vR

                    if (sL >= 0f) {
                        fh = fHL; fhu = fHuL; fhv = fHvL
                    } else if (sR <= 0f) {
                        fh = fHR; fhu = fHuR; fhv = fHvR
                    } else {
                        val invDen = 1f / max(sR - sL, 1e-5f)
                        val sLR = sL * sR
                        fh = (sR * fHL - sL * fHR + sLR * (hRs - hLs)) * invDen
                        fhu = (sR * fHuL - sL * fHuR + sLR * (hRs * uR - hLs * uL)) * invDen
                        fhv = (sR * fHvL - sL * fHvR + sLR * (hRs * vR - hLs * vL)) * invDen
                    }
                }

                // Audusse-Bristeau well-balanced hydrostatic bed pressure correction using reconstructed face depths
                val corrL = 0.5f * GRAVITY * (hLRec * hLRec - hLs * hLs)
                val corrR = 0.5f * GRAVITY * (hRRec * hRRec - hRs * hRs)

                dH[iL] -= fh * dtInvDx
                dH[iR] += fh * dtInvDx
                dHu[iL] -= (fhu + corrL) * dtInvDx
                dHu[iR] += (fhu + corrR) * dtInvDx
                dHv[iL] -= fhv * dtInvDx
                dHv[iR] += fhv * dtInvDx
            }
        }

        // --- Z-faces: (ix, iz) <-> (ix, iz + 1) ---
        for (iz in 0 until n - 1) {
            val row0 = iz * n
            val row1 = row0 + n
            for (ix in 1 until n - 1) {
                val iL = row0 + ix
                val iR = row1 + ix
                if (!swashActive[iL] && !swashActive[iR]) continue
                val hL = sweH[iL]
                val hR = sweH[iR]
                if (hL < DRY_EPS && hR < DRY_EPS) continue

                val bL = swashEffBed[iL]
                val bR = swashEffBed[iR]
                val bStar = max(bL, bR)
                // Well-balanced 2nd-order TVD minmod free-surface reconstruction along Z (exact lake-at-rest)
                var hLRec = hL
                var hRRec = hR
                if (hL > 0.03f && hR > 0.03f && iz > 0 && iz < n - 2) {
                    val etaL = bL + hL
                    val etaR = bR + hR
                    val dEtaC = etaR - etaL
                    val iLL = iL - n
                    val iRR = iR + n
                    if (sweH[iLL] > DRY_EPS) {
                        val dEtaL = etaL - (swashEffBed[iLL] + sweH[iLL])
                        val sL = minmod(dEtaL, dEtaC) * 0.38f
                        hLRec = (hL + sL).coerceIn(0f, hL * 1.65f)
                    }
                    if (sweH[iRR] > DRY_EPS) {
                        val dEtaR = (swashEffBed[iRR] + sweH[iRR]) - etaR
                        val sR = minmod(dEtaC, dEtaR) * 0.38f
                        hRRec = (hR - sR).coerceIn(0f, hR * 1.65f)
                    }
                }
                val hLs = max(0f, hLRec + bL - bStar)
                val hRs = max(0f, hRRec + bR - bStar)

                val fh: Float
                val fhu: Float
                val fhv: Float
                if (hLs < 1e-5f && hRs < 1e-5f) {
                    fh = 0f; fhu = 0f; fhv = 0f
                } else {
                    val invHL = if (hLs > 1e-5f && hL > DRY_EPS) hL / (hL * hL + 1.5e-4f) else 0f
                    val invHR = if (hRs > 1e-5f && hR > DRY_EPS) hR / (hR * hR + 1.5e-4f) else 0f
                    val uL = (sweHu[iL] * invHL).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val vL = (sweHv[iL] * invHL).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val uR = (sweHu[iR] * invHR).coerceIn(-MAX_SPEED, MAX_SPEED)
                    val vR = (sweHv[iR] * invHR).coerceIn(-MAX_SPEED, MAX_SPEED)

                    val cL = sqrt(GRAVITY * hLs)
                    val cR = sqrt(GRAVITY * hRs)
                    val sL: Float
                    val sR: Float
                    if (hLs <= 1e-5f) {
                        sL = vR - 2f * cR
                        sR = vR + cR
                    } else if (hRs <= 1e-5f) {
                        sL = vL - cL
                        sR = vL + 2f * cL
                    } else {
                        sL = min(vL - cL, vR - cR)
                        sR = max(vL + cL, vR + cR)
                    }

                    val fHL = hLs * vL
                    val fHR = hRs * vR
                    val pL = 0.5f * GRAVITY * hLs * hLs
                    val pR = 0.5f * GRAVITY * hRs * hRs
                    val fHvL = fHL * vL + pL
                    val fHvR = fHR * vR + pR
                    val fHuL = fHL * uL
                    val fHuR = fHR * uR

                    if (sL >= 0f) {
                        fh = fHL; fhu = fHuL; fhv = fHvL
                    } else if (sR <= 0f) {
                        fh = fHR; fhu = fHuR; fhv = fHvR
                    } else {
                        val invDen = 1f / max(sR - sL, 1e-5f)
                        val sLR = sL * sR
                        fh = (sR * fHL - sL * fHR + sLR * (hRs - hLs)) * invDen
                        fhu = (sR * fHuL - sL * fHuR + sLR * (hRs * uR - hLs * uL)) * invDen
                        fhv = (sR * fHvL - sL * fHvR + sLR * (hRs * vR - hLs * vL)) * invDen
                    }
                }

                val corrL = 0.5f * GRAVITY * (hLRec * hLRec - hLs * hLs)
                val corrR = 0.5f * GRAVITY * (hRRec * hRRec - hRs * hRs)

                dH[iL] -= fh * dtInvDz
                dH[iR] += fh * dtInvDz
                dHu[iL] -= fhu * dtInvDz
                dHu[iR] += fhu * dtInvDz
                dHv[iL] -= (fhv + corrL) * dtInvDz
                dHv[iR] += (fhv + corrR) * dtInvDz
            }
        }

        // --- Cell update with strict positivity, exposed-slope thin-sheet gravity restoration,
        //     porous beach infiltration & semi-implicit quadratic Manning roughness ---
        val kSandInfil = 0.024f // Coarse tropical beach sand hydraulic conductivity (~24 mm/s)
        for (iz in 1 until n - 1) {
            val row = iz * n
            for (ix in 1 until n - 1) {
                val i = row + ix
                if (!swashActive[i]) continue
                var hNew = sweH[i] + dH[i]
                // Porous sand above sea level infiltrates thin surface water sheets into subsurface pores
                if (hNew > DRY_EPS && swashSeabed[i] > 0.02f && swashObsMask[i] < 0.25f) {
                    val poreHead = 0.60f + 0.65f * (1f - wetSand[i])
                    hNew -= kSandInfil * poreHead * dt
                }
                if (hNew <= DRY_EPS) {
                    sweH[i] = 0f
                    sweHu[i] = 0f
                    sweHv[i] = 0f
                } else {
                    val clampedH = hNew.coerceAtMost(14.0f)
                    var huNew = sweHu[i] + dHu[i]
                    var hvNew = sweHv[i] + dHv[i]

                    // Exact inclined-bed tangential gravity -g*h*grad(b)/(1+|grad(b)|^2) on exposed slopes where h < |db|
                    // (strictly 0 at lake-at-rest because eta_neighbor >= b; naturally decelerates & reflects steep-bank runup!)
                    val b = swashEffBed[i]
                    if (b > 0.0f) {
                        val etaL = swashEffBed[i - 1] + sweH[i - 1]
                        val etaR = swashEffBed[i + 1] + sweH[i + 1]
                        val etaD = swashEffBed[i - n] + sweH[i - n]
                        val etaU = swashEffBed[i + n] + sweH[i + n]
                        var slopeFx = 0f
                        var slopeFz = 0f
                        if (b > etaR) {
                            val drop = b - etaR
                            slopeFx += max(0f, drop - 0.5f * clampedH) * INV_DX
                        }
                        if (b > etaL) {
                            val drop = b - etaL
                            slopeFx -= max(0f, drop - 0.5f * clampedH) * INV_DX
                        }
                        if (b > etaU) {
                            val drop = b - etaU
                            slopeFz += max(0f, drop - 0.5f * clampedH) * INV_DZ
                        }
                        if (b > etaD) {
                            val drop = b - etaD
                            slopeFz -= max(0f, drop - 0.5f * clampedH) * INV_DZ
                        }
                        val slope2 = slopeFx * slopeFx + slopeFz * slopeFz
                        if (slope2 > 1e-6f) {
                            val cos2Theta = 1f / (1f + slope2)
                            huNew += GRAVITY * clampedH * slopeFx * cos2Theta * dt
                            hvNew += GRAVITY * clampedH * slopeFz * cos2Theta * dt
                        }
                    }

                    val invH = 1f / clampedH
                    val u = huNew * invH
                    val v = hvNew * invH
                    val speed = sqrt(u * u + v * v)
                    val manningN = swashManning[i]
                    // Quadratic Manning bottom shear: tau_b / rho = g * n^2 * |u| * u / h^(1/3)
                    val hPow = max(clampedH.toDouble().pow(1.3333).toFloat(), 0.018f)
                    val frictionDenom = 1f + dt * GRAVITY * manningN * manningN * speed / hPow
                    val scale = if (speed > MAX_SPEED) (MAX_SPEED / speed) / frictionDenom else (1f / frictionDenom)
                    sweH[i] = clampedH
                    sweHu[i] = huNew * scale
                    sweHv[i] = hvNew * scale
                }
            }
        }
    }

    private fun updateDerivedFieldsAndDarcySand(dt: Float, params: SimulationParams, waveH: Float) {
        val n = SWASH_N
        val total = n * n

        // Compute cell velocities
        for (i in 0 until total) {
            val h = sweH[i]
            if (h > DRY_EPS) {
                val invH = h / (h * h + 2e-4f)
                sweUx[i] = (sweHu[i] * invH).coerceIn(-MAX_SPEED, MAX_SPEED)
                sweUz[i] = (sweHv[i] * invH).coerceIn(-MAX_SPEED, MAX_SPEED)
            } else {
                sweUx[i] = 0f
                sweUz[i] = 0f
            }
        }

        // Physical environmental drying drivers for Darcy porous beach sand (NO hardcoded timers!)
        val sunElevRad = Math.toRadians(params.sunElevationDeg.toDouble()).toFloat()
        val solarRad = max(0f, sin(sunElevRad)) * (1f - 0.60f * params.cloudCoverage.coerceIn(0f, 1f))
        val windEvap = 0.65f + 0.045f * params.windSpeed.coerceIn(0f, 35f)
        // Penman-style potential evaporative demand (s^-1) -> faster on hot sunny windy midday, slow on calm humid night
        val evapRate = (0.010f + 0.056f * solarRad) * windEvap
        // Pore velocity scale v_p = K_sat / S_y (~0.015 m/s for medium-coarse coral beach sand)
        val poreVel = SAND_K_SAT_MS / SAND_SPECIFIC_YIELD
        // Green-Ampt initial capillary wetting-front hydraulic gradient (1 + psi_f / L_f = 1 + 0.14 / 0.04 = 4.5)
        val greenAmptGrad = 1f + CAPILLARY_PORE_M / GREEN_AMPT_FRONT_M

        val foamDecay = exp(-dt / max(params.foamDecayTime * 0.92f, 2.6f))
        val overtopDecay = exp(-dt / 2.2f)
        val boreSmooth = 1f - exp(-dt * 14.0f)
        val invDt = 1f / dt.coerceAtLeast(1e-4f)

        System.arraycopy(swashFoam, 0, prevFoam, 0, total)
        System.arraycopy(wetSand, 0, prevWetSand, 0, total)
        System.arraycopy(poreHead, 0, prevPoreHead, 0, total)

        // 0. Build hydrostatically extrapolated free-surface elevation eta = b + h across wet/dry shorelines
        //    so GPU interpolation never lifts water upward along steep island slopes.
        for (i in 0 until total) {
            val h = sweH[i]
            if (h > DRY_EPS) {
                extrapEta[i] = (swashSeabed[i] + h).coerceIn(ETA_MIN_M, ETA_MAX_M)
                extrapMaskA[i] = true
            } else {
                extrapEta[i] = 0f
                extrapMaskA[i] = false
            }
        }
        extrapolateHeadIntoDryBank(extrapEta, capToTerrain = true, passes = 3)

        for (iz in 1 until n - 1) {
            val row = iz * n
            for (ix in 1 until n - 1) {
                val i = row + ix
                val h = sweH[i]
                val terr = swashSeabed[i]
                val ux = sweUx[i]
                val uz = sweUz[i]
                val speed = sqrt(ux * ux + uz * uz)

                swashElev[i] = (h / SWASH_MAX_DEPTH_M).coerceIn(0f, 1f)

                // 1. Physical Hydraulic-Jump, Breaking Bore & Slope-Impact Aeration:
                //    High negative divergence + Froude jump + vertical impact velocity w = max(0, u · grad(b))
                val divU = (sweUx[i + 1] - sweUx[i - 1]) * (0.5f * INV_DX) +
                    (sweUz[i + n] - sweUz[i - n]) * (0.5f * INV_DZ)
                val froude = if (h > 0.015f) speed / sqrt(GRAVITY * h) else 0f
                val dhDt = (h - prevH[i]) * invDt
                val impactClimb = max(0f, ux * swashBedGx[i] + uz * swashBedGz[i])
                val isShallowSurf = h > 0.012f && terr > -2.6f
                val targetBore = if (isShallowSurf) {
                    val convSignal = smoothstep(0.18f, 1.35f, -divU) * smoothstep(0.38f, 1.15f, froude)
                    val surgeSignal = smoothstep(0.22f, 1.25f, dhDt) * smoothstep(0.15f, 1.2f, speed) * (1f - smoothstep(1.2f, 2.5f, h))
                    val impactSignal = smoothstep(0.20f, 1.05f, impactClimb) * smoothstep(0.02f, 0.16f, h) * (1f - smoothstep(0.65f, 1.50f, h)) * 0.72f
                    max(max(convSignal, surgeSignal * 0.85f), impactSignal).coerceIn(0f, 1f)
                } else {
                    0f
                }
                breakerBore[i] += (targetBore - breakerBore[i]) * boreSmooth

                // 2. Rock & Pier Piling Weir Overtopping Film (cascading streams on boulders & pilings)
                val obsMask = swashObsMask[i]
                if (obsMask > 0.04f) {
                    val hasCrownWash = h > 0.012f && swashObsCrown[i] > terr + 0.05f
                    val adjSplash = max(
                        max(sweH[i - 1], sweH[i + 1]),
                        max(sweH[i - n], sweH[i + n])
                    )
                    val crownSplash = if (hasCrownWash) {
                        smoothstep(0.01f, 0.24f, h) * (0.55f + 0.45f * smoothstep(0.2f, 2.0f, speed))
                    } else if (adjSplash > 0.14f && speed > 0.45f) {
                        smoothstep(0.45f, 2.4f, speed) * obsMask * 0.65f
                    } else {
                        0f
                    }
                    overtopSheet[i] = max(overtopSheet[i] * overtopDecay, crownSplash).coerceIn(0f, 1f)
                } else {
                    overtopSheet[i] *= overtopDecay
                }

                // 3. Semi-Lagrangian Advected Swash, Bore, Impact & Obstacle Foam
                val srcIx = (ix - ux * dt * INV_DX).coerceIn(1f, (n - 2).toFloat())
                val srcIz = (iz - uz * dt * INV_DZ).coerceIn(1f, (n - 2).toFloat())
                val sx0 = srcIx.toInt()
                val sz0 = srcIz.toInt()
                val sx1 = min(sx0 + 1, n - 1)
                val sz1 = min(sz0 + 1, n - 1)
                val advFoam = bilerp(prevFoam, sz0 * n + sx0, sz0 * n + sx1, sz1 * n + sx0, sz1 * n + sx1, srcIx - sx0, srcIz - sz0)

                val leadingSwashFoam = if (terr > -0.35f && h in 0.008f..0.24f) {
                    smoothstep(0.25f, 1.45f, speed) * (1f - smoothstep(0.12f, 0.24f, h)) * 0.78f
                } else 0f
                val slopeImpactFoam = if (h > 0.015f && impactClimb > 0.16f) {
                    smoothstep(0.16f, 0.95f, impactClimb) * smoothstep(0.015f, 0.14f, h) * (1f - smoothstep(0.60f, 1.45f, h)) * 0.66f
                } else 0f
                val obsCollarFoam = if (obsMask > 0.12f && h > 0.015f) {
                    obsMask * smoothstep(0.28f, 1.85f, speed) * 0.88f
                } else 0f
                val foamInject = max(max(breakerBore[i] * 0.94f, slopeImpactFoam), max(leadingSwashFoam, obsCollarFoam))
                swashFoam[i] = max(advFoam * foamDecay, foamInject).coerceIn(0f, 1f)

                // 4. First-Principles Porous-Media Beach Hydrology:
                //    Front A (filmHead): Green-Ampt vertical infiltration coupled to subsurface pore saturation + slope runoff
                //    Front B (poreHead): 2D Boussinesq-Darcy groundwater PDE + van Genuchten-Mualem k_r(S_e) + Stage-1/2 Penman evaporation
                val liveEta = extrapEta[i]
                val slope = swashSlopeMag[i]
                val sin2Theta = (slope * slope) / (1f + slope * slope)

                if (terr <= 0.01f) {
                    // Ocean Dirichlet boundary: hydrostatic sea level + live wave setup
                    val subHead = max(0f, liveEta).coerceIn(ETA_MIN_M, ETA_MAX_M)
                    poreHead[i] = subHead
                    filmHead[i] = subHead
                    wetSand[i] = 1f
                    surfaceFilm[i] = 1f
                } else if (h > 0.005f) {
                    // Active swash sheet above grain roughness saturates subsurface sand pores up to the ground surface `terr`
                    // (excess water column above `terr` is free surface flow already tracked by `sweH`, never stored in mid-air!)
                    val soilCapHead = terr.coerceIn(ETA_MIN_M, ETA_MAX_M)
                    val poreCharge = 1f - exp(-dt * 12.0f)
                    poreHead[i] = poreHead[i] + (max(poreHead[i], soilCapHead) - poreHead[i]) * poreCharge
                    val satPore = vanGenuchtenSaturation(terr - poreHead[i], CAPILLARY_PORE_M, VG_PORE_N)
                    if (h > 0.015f) {
                        // Residual viscous/capillary liquid film on top of the sand grains (max ~8 mm thickness)
                        val filmTarget = (terr + min(h, 0.008f)).coerceIn(ETA_MIN_M, ETA_MAX_M)
                        val filmCharge = 1f - exp(-dt * 18.0f)
                        filmHead[i] = filmHead[i] + (max(filmHead[i], filmTarget) - filmHead[i]) * filmCharge
                    } else {
                        // Thin meniscus entering coarse grain throats begins Green-Ampt infiltration
                        val filmDrainRate = poreVel * ((0.42f + 1.35f * (1f - satPore)) * greenAmptGrad + 3.8f * sin2Theta)
                        filmHead[i] = max(-0.18f, min(filmHead[i], terr + 0.008f) - filmDrainRate * dt)
                    }
                    wetSand[i] = satPore
                    surfaceFilm[i] = vanGenuchtenSaturation(terr - filmHead[i], CAPILLARY_FILM_M, VG_FILM_N)
                } else {
                    // Exposed sand above sea level:
                    // Front B: 2D Boussinesq-Mualem groundwater table anchored to sea level (0.0m) + Stage-1/2 Penman evaporation
                    val curHead = min(prevPoreHead[i], terr)
                    val seCur = vanGenuchtenSaturation(terr - curHead, CAPILLARY_PORE_M, VG_PORE_N)
                    val krCur = mualemRelativePermeability(seCur, VG_PORE_N)

                    // Lateral Darcy groundwater flow toward ocean Dirichlet boundary
                    val neighborHead = 0.25f * (prevPoreHead[i - 1] + prevPoreHead[i + 1] + prevPoreHead[i - n] + prevPoreHead[i + n])
                    val headDiff = (neighborHead - curHead) * (0.035f + 0.14f * krCur) * dt

                    // Perched wave water above mean sea level (0.0m) drains downslope & vertically at Mualem conductivity k_r(S_e)
                    val excessHead = max(0f, curHead)
                    val seepageDrop = poreVel * (0.10f + 3.0f * sin2Theta) *
                        (0.05f + 0.95f * krCur) * smoothstep(0f, 0.25f, excessHead) * dt

                    // Stage-1 (capillary-connected, rapid initial lightening in hot sun+wind) ->
                    // Stage-2 (vapor-diffusion-limited S_e^4, slow 30-60s pendular moisture fade).
                    // Competes with upward capillary wicking from the ocean-connected sea-level water table (krBase).
                    val seBase = vanGenuchtenSaturation(terr, CAPILLARY_PORE_M, VG_PORE_N)
                    val krBase = mualemRelativePermeability(seBase, VG_PORE_N)
                    val se2 = seCur * seCur
                    val evapStage = 0.03f + 0.97f * se2 * se2
                    val evapHeadDrop = evapRate * 0.78f * evapStage * (1f - 0.85f * krBase) * dt

                    // Phreatic groundwater table relaxes back to mean sea level (0.0m), never dragged below ocean level
                    val nextHead = (curHead + headDiff - seepageDrop - evapHeadDrop)
                        .coerceIn(0f, terr.coerceAtLeast(0f))
                    poreHead[i] = nextHead

                    val nextSatPore = vanGenuchtenSaturation(terr - nextHead, CAPILLARY_PORE_M, VG_PORE_N)
                    wetSand[i] = nextSatPore

                    // Front A: Green-Ampt vertical infiltration drains surface liquid film into available pore space (1 - S_p)
                    // Naturally takes ~3-4.5s on saturated lower foreshore, ~1-2s on dry upper sand or steep banks
                    val filmDrainRate = poreVel * ((0.42f + 1.35f * (1f - nextSatPore)) * greenAmptGrad + 3.8f * sin2Theta)
                    filmHead[i] = max(-0.18f, min(filmHead[i], terr + 0.008f) - filmDrainRate * dt)
                    surfaceFilm[i] = vanGenuchtenSaturation(terr - filmHead[i], CAPILLARY_FILM_M, VG_FILM_N)
                }
            }
        }

        // 5. Extrapolate poreHead and filmHead horizontally from wet/wetted cells into adjacent dry bank cells
        //    so GPU bilinear sampling evaluates exact (b - eta_pore) on steep banks with zero uphill texel smear.
        for (i in 0 until total) {
            val isWetted = sweH[i] > DRY_EPS || swashSeabed[i] <= 0.01f || poreHead[i] > 0.005f
            extrapPoreHead[i] = poreHead[i].coerceIn(ETA_MIN_M, ETA_MAX_M)
            extrapMaskA[i] = isWetted
        }
        extrapolateHeadIntoDryBank(extrapPoreHead, capToTerrain = true, passes = 3)

        for (i in 0 until total) {
            val isFilmed = sweH[i] > DRY_EPS || swashSeabed[i] <= 0.01f || filmHead[i] > -0.02f
            extrapFilmHead[i] = filmHead[i].coerceIn(ETA_MIN_M, ETA_MAX_M)
            extrapMaskA[i] = isFilmed
        }
        extrapolateHeadIntoDryBank(extrapFilmHead, capToTerrain = true, passes = 3)
    }

    /**
     * Multi-pass horizontal hydrostatic continuation from valid shoreline/wetted cells (`extrapMaskA`)
     * into adjacent dry bank cells so bilinear/bicubic texture sampling preserves horizontal hydraulic head
     * instead of smearing depth or saturation up steep slopes.
     */
    private fun extrapolateHeadIntoDryBank(field: FloatArray, capToTerrain: Boolean, passes: Int) {
        val n = SWASH_N
        val total = n * n
        for (pass in 0 until passes) {
            System.arraycopy(field, 0, extrapTmp, 0, total)
            System.arraycopy(extrapMaskA, 0, extrapMaskB, 0, total)
            for (iz in 1 until n - 1) {
                val row = iz * n
                for (ix in 1 until n - 1) {
                    val i = row + ix
                    if (!swashActive[i] || extrapMaskA[i]) continue
                    var sum = 0f
                    var cnt = 0
                    if (extrapMaskA[i - 1]) { sum += field[i - 1]; cnt++ }
                    if (extrapMaskA[i + 1]) { sum += field[i + 1]; cnt++ }
                    if (extrapMaskA[i - n]) { sum += field[i - n]; cnt++ }
                    if (extrapMaskA[i + n]) { sum += field[i + n]; cnt++ }
                    if (cnt > 0) {
                        var v = sum / cnt
                        if (capToTerrain) {
                            v = min(v, swashSeabed[i])
                        }
                        extrapTmp[i] = v.coerceIn(ETA_MIN_M, ETA_MAX_M)
                        extrapMaskB[i] = true
                    }
                }
            }
            System.arraycopy(extrapTmp, 0, field, 0, total)
            System.arraycopy(extrapMaskB, 0, extrapMaskA, 0, total)
        }
    }

    /**
     * CPU query of baked coastal SDF, refracted inward surf vector, and bay shelter at world (x, z).
     * Writes `[sdfMeters, dirX, dirZ, shelter]` into `out`.
     */
    fun sampleBakedCoastal(x: Float, z: Float, out: FloatArray) {
        if (!bakedReady) {
            out[0] = 28f; out[1] = 0f; out[2] = -1f; out[3] = 1f
            return
        }
        val u = ((x - DOMAIN_MIN_X) / DOMAIN_WIDTH).coerceIn(0f, 0.999f) * (BAKE_N - 1)
        val v = ((z - DOMAIN_MIN_Z) / DOMAIN_DEPTH).coerceIn(0f, 0.999f) * (BAKE_N - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, BAKE_N - 1)
        val z1 = min(z0 + 1, BAKE_N - 1)
        val fx = u - x0
        val fz = v - z0

        val i00 = z0 * BAKE_N + x0
        val i10 = z0 * BAKE_N + x1
        val i01 = z1 * BAKE_N + x0
        val i11 = z1 * BAKE_N + x1

        out[0] = bilerp(bakedSdfMeters, i00, i10, i01, i11, fx, fz)
        out[1] = bilerp(bakedDirX, i00, i10, i01, i11, fx, fz)
        out[2] = bilerp(bakedDirZ, i00, i10, i01, i11, fx, fz)
        out[3] = bilerp(bakedShelter, i00, i10, i01, i11, fx, fz)
    }

    /**
     * CPU query of dynamic SWE & Darcy sand state at world (x, z).
     * Writes `[swashDepthNorm, swashFoam, poreWetSand, surfaceFilm]` into `out`.
     */
    fun sampleDynamicSwash(x: Float, z: Float, out: FloatArray) {
        if (!bakedReady) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f
            return
        }
        val u = ((x - DOMAIN_MIN_X) / DOMAIN_WIDTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val v = ((z - DOMAIN_MIN_Z) / DOMAIN_DEPTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, SWASH_N - 1)
        val z1 = min(z0 + 1, SWASH_N - 1)
        val fx = u - x0
        val fz = v - z0

        val i00 = z0 * SWASH_N + x0
        val i10 = z0 * SWASH_N + x1
        val i01 = z1 * SWASH_N + x0
        val i11 = z1 * SWASH_N + x1

        out[0] = bilerp(swashElev, i00, i10, i01, i11, fx, fz)
        out[1] = bilerp(swashFoam, i00, i10, i01, i11, fx, fz)
        out[2] = bilerp(wetSand, i00, i10, i01, i11, fx, fz)
        out[3] = bilerp(surfaceFilm, i00, i10, i01, i11, fx, fz)
    }

    /**
     * CPU query of physical SWE flow & breaking bore state at world (x, z).
     * Writes `[waterDepthMeters, ux, uz, breakerBore, overtopSheet]` into `out` (length >= 5).
     */
    fun sampleFlowWorld(x: Float, z: Float, out: FloatArray) {
        if (!bakedReady || x < DOMAIN_MIN_X || x > DOMAIN_MAX_X || z < DOMAIN_MIN_Z || z > DOMAIN_MAX_Z) {
            out[0] = 0f; out[1] = 0f; out[2] = 0f; out[3] = 0f; out[4] = 0f
            return
        }
        val u = ((x - DOMAIN_MIN_X) / DOMAIN_WIDTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val v = ((z - DOMAIN_MIN_Z) / DOMAIN_DEPTH).coerceIn(0f, 0.999f) * (SWASH_N - 1)
        val x0 = u.toInt()
        val z0 = v.toInt()
        val x1 = min(x0 + 1, SWASH_N - 1)
        val z1 = min(z0 + 1, SWASH_N - 1)
        val fx = u - x0
        val fz = v - z0

        val i00 = z0 * SWASH_N + x0
        val i10 = z0 * SWASH_N + x1
        val i01 = z1 * SWASH_N + x0
        val i11 = z1 * SWASH_N + x1

        out[0] = bilerp(sweH, i00, i10, i01, i11, fx, fz)
        out[1] = bilerp(sweUx, i00, i10, i01, i11, fx, fz)
        out[2] = bilerp(sweUz, i00, i10, i01, i11, fx, fz)
        out[3] = bilerp(breakerBore, i00, i10, i01, i11, fx, fz)
        out[4] = bilerp(overtopSheet, i00, i10, i01, i11, fx, fz)
    }

    /** Returns the highest terrain elevation (m) on dry land currently reached by SWE water (h > 0.008m). */
    fun maxActiveLandRunupElevation(): Float {
        var maxElev = 0f
        for (i in sweH.indices) {
            if (sweH[i] > 0.008f && swashSeabed[i] > maxElev) {
                maxElev = swashSeabed[i]
            }
        }
        return maxElev
    }

    private fun packDynamicBuffers() {
        val total = SWASH_N * SWASH_N
        val invVel = 0.5f / FLOW_VEL_SCALE
        for (i in 0 until total) {
            val b = i * 4
            dynamicSwashBytes[b] = encodeUnit(encodeHeadNorm(extrapEta[i]))
            dynamicSwashBytes[b + 1] = encodeUnit(swashFoam[i])
            dynamicSwashBytes[b + 2] = encodeUnit(encodeHeadNorm(extrapPoreHead[i]))
            dynamicSwashBytes[b + 3] = encodeUnit(encodeHeadNorm(extrapFilmHead[i]))

            dynamicFlowBytes[b] = encodeUnit(sweUx[i] * invVel + 0.5f)
            dynamicFlowBytes[b + 1] = encodeUnit(sweUz[i] * invVel + 0.5f)
            dynamicFlowBytes[b + 2] = encodeUnit(overtopSheet[i])
            dynamicFlowBytes[b + 3] = encodeUnit(breakerBore[i])
        }
        dynamicSwashBuffer.clear()
        dynamicSwashBuffer.put(dynamicSwashBytes)
        dynamicSwashBuffer.position(0)

        dynamicFlowBuffer.clear()
        dynamicFlowBuffer.put(dynamicFlowBytes)
        dynamicFlowBuffer.position(0)
        swashDirty = true
    }

    private fun chamferSweep(dist: FloatArray, n: Int, dx: Float, dz: Float, diag: Float) {
        for (iz in 0 until n) {
            val row = iz * n
            val prevRow = (iz - 1) * n
            for (ix in 0 until n) {
                val idx = row + ix
                var d = dist[idx]
                if (ix > 0) d = min(d, dist[idx - 1] + dx)
                if (iz > 0) {
                    d = min(d, dist[prevRow + ix] + dz)
                    if (ix > 0) d = min(d, dist[prevRow + ix - 1] + diag)
                    if (ix + 1 < n) d = min(d, dist[prevRow + ix + 1] + diag)
                }
                dist[idx] = d
            }
        }
        for (iz in n - 1 downTo 0) {
            val row = iz * n
            val nextRow = (iz + 1) * n
            for (ix in n - 1 downTo 0) {
                val idx = row + ix
                var d = dist[idx]
                if (ix + 1 < n) d = min(d, dist[idx + 1] + dx)
                if (iz + 1 < n) {
                    d = min(d, dist[nextRow + ix] + dz)
                    if (ix > 0) d = min(d, dist[nextRow + ix - 1] + diag)
                    if (ix + 1 < n) d = min(d, dist[nextRow + ix + 1] + diag)
                }
                dist[idx] = d
            }
        }
    }

    private fun blurVectorField(
        srcX: FloatArray,
        srcZ: FloatArray,
        dstX: FloatArray,
        dstZ: FloatArray,
        n: Int
    ) {
        for (iz in 0 until n) {
            val zm = max(iz - 1, 0) * n
            val z0 = iz * n
            val zp = min(iz + 1, n - 1) * n
            for (ix in 0 until n) {
                val xm = max(ix - 1, 0)
                val xp = min(ix + 1, n - 1)
                val idx = z0 + ix
                dstX[idx] = (srcX[zm + xm] + srcX[zm + ix] + srcX[zm + xp] +
                    srcX[z0 + xm] + srcX[idx] * 2f + srcX[z0 + xp] +
                    srcX[zp + xm] + srcX[zp + ix] + srcX[zp + xp]) * 0.1f
                dstZ[idx] = (srcZ[zm + xm] + srcZ[zm + ix] + srcZ[zm + xp] +
                    srcZ[z0 + xm] + srcZ[idx] * 2f + srcZ[z0 + xp] +
                    srcZ[zp + xm] + srcZ[zp + ix] + srcZ[zp + xp]) * 0.1f
            }
        }
    }

    private fun bilerp(arr: FloatArray, i00: Int, i10: Int, i01: Int, i11: Int, fx: Float, fz: Float): Float {
        val top = arr[i00] + (arr[i10] - arr[i00]) * fx
        val bot = arr[i01] + (arr[i11] - arr[i01]) * fx
        return top + (bot - top) * fz
    }

    private fun minmod(a: Float, b: Float): Float {
        if (a * b <= 0f) return 0f
        return if (abs(a) < abs(b)) a else b
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / max(edge1 - edge0, 1e-5f)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun encodeUnit(value: Float): Byte {
        return (value.coerceIn(0f, 1f) * 255f + 0.5f).toInt().coerceIn(0, 255).toByte()
    }

    private fun floatToHalf(value: Float): Short {
        val clamped = value.coerceIn(-65504f, 65504f)
        val bits = java.lang.Float.floatToRawIntBits(clamped)
        val sign = (bits ushr 16) and 0x8000
        var mantissa = bits and 0x007FFFFF
        var exp = ((bits ushr 23) and 0xFF) - 127 + 15
        if (exp <= 0) {
            if (exp < -10) return sign.toShort()
            mantissa = (mantissa or 0x00800000) shr (1 - exp)
            if ((mantissa and 0x00001000) != 0) mantissa += 0x00002000
            return (sign or (mantissa shr 13)).toShort()
        } else if (exp >= 31) {
            return (sign or 0x7BFF).toShort()
        }
        if ((mantissa and 0x00001000) != 0) {
            mantissa += 0x00002000
            if ((mantissa and 0x00800000) != 0) {
                mantissa = 0
                exp += 1
            }
        }
        return (sign or (exp shl 10) or (mantissa ushr 13)).toShort()
    }

    private val HALF_ONE: Short = 0x3C00.toShort()
}
