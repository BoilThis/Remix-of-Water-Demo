package com.example.engine.model

enum class SimulationMode {
    OPEN_OCEAN,
    COASTAL_SHORE,
    PARTICLE_TANK
}

enum class CameraViewMode(val label: String) {
    ORBIT("Orbit"),
    BOAT_CHASE("Chase"),
    CAPTAIN_FPV("Helm"),
    SKY_FLY("Fly"),
    WATERLINE_SPLIT("Split"),
    UNDERWATER("Dive")
}

enum class QualityTier(
    val gridResolution: Int,
    val pbfParticleCount: Int,
    val fboScale: Float,
    val cloudSteps: Int,
    val ssfrBlurRadius: Int,
    val shadowMapSize: Int,
    val shadowPcfTaps: Int,
    val reflScale: Float,
    val reflMaxDim: Int,
    val underwaterRaySteps: Int,
    val swashStepStride: Int,
    val label: String
) {
    LOW(
        gridResolution = 96,
        pbfParticleCount = 520,
        fboScale = 0.66f,
        cloudSteps = 5,
        ssfrBlurRadius = 3,
        shadowMapSize = 1024,
        shadowPcfTaps = 4,
        reflScale = 0.25f,
        reflMaxDim = 448,
        underwaterRaySteps = 3,
        swashStepStride = 1,
        label = "LOW"
    ),
    MEDIUM(
        gridResolution = 128,
        pbfParticleCount = 860,
        fboScale = 0.78f,
        cloudSteps = 8,
        ssfrBlurRadius = 4,
        shadowMapSize = 1536,
        shadowPcfTaps = 4,
        reflScale = 0.30f,
        reflMaxDim = 576,
        underwaterRaySteps = 6,
        swashStepStride = 1,
        label = "MED"
    ),
    HIGH(
        gridResolution = 160,
        pbfParticleCount = 1220,
        fboScale = 0.90f,
        cloudSteps = 12,
        ssfrBlurRadius = 5,
        shadowMapSize = 2048,
        shadowPcfTaps = 6,
        reflScale = 0.36f,
        reflMaxDim = 768,
        underwaterRaySteps = 10,
        swashStepStride = 1,
        label = "HIGH"
    )
}

enum class TouchMode {
    ORBIT_CAMERA,
    STIR_WATER
}

enum class PropKind {
    BUOY,
    CRATE,
    BOAT
}

enum class VesselType(
    val shortLabel: String,
    val displayName: String,
    val subtitle: String
) {
    PATROL_CRUISER("Cruiser", "Patrol Cruiser", "Deep-V Planing"),
    RACING_HYDROPLANE("Hydro", "Racing Hydroplane", "3-Point 80 kt"),
    LUXURY_YACHT("Yacht", "Luxury Yacht", "Tri-Deck Superyacht"),
    CONTAINER_FREIGHTER("Freighter", "Container Freighter", "Bulbous Displacement")
}

enum class CloudType(
    val shaderId: Int,
    val label: String
) {
    AUTO(0, "Auto"),
    CUMULUS(1, "Cumulus"),
    STORM_ANVIL(2, "Anvil"),
    CIRRUS(3, "Cirrus"),
    STRATUS(4, "Stratus"),
    CLEAR(5, "Clear")
}

enum class SimulationPreset(
    val mode: SimulationMode,
    val titleResKey: String
) {
    TROPICAL_COVE(SimulationMode.COASTAL_SHORE, "tropical_cove"),
    GOLDEN_HOUR(SimulationMode.COASTAL_SHORE, "golden_hour"),
    OPEN_OCEAN(SimulationMode.OPEN_OCEAN, "open_ocean"),
    ATLANTIC_STORM(SimulationMode.OPEN_OCEAN, "atlantic_storm"),
    DAM_BREAK(SimulationMode.PARTICLE_TANK, "dam_break"),
    WAVE_CHAMBER(SimulationMode.PARTICLE_TANK, "wave_chamber")
}

data class SimulationParams(
    val mode: SimulationMode = SimulationMode.COASTAL_SHORE,
    val activePreset: SimulationPreset = SimulationPreset.TROPICAL_COVE,
    val qualityTier: QualityTier = QualityTier.HIGH,
    val autoQualityEnabled: Boolean = true,
    val cameraViewMode: CameraViewMode = CameraViewMode.ORBIT,
    val paused: Boolean = false,
    // Wave & Wind
    val windSpeed: Float = 8.5f,            // 1..30 m/s
    val windDirectionDeg: Float = 215f,     // 0..360 deg (toward shore in Coastal)
    val waveHeight: Float = 0.72f,          // 0.1..2.4 m significant-height multiplier
    val choppiness: Float = 0.62f,          // 0.0..1.35
    val peakWavelengthM: Float = 42f,       // dominant wavelength, meters
    val crossWind: Float = 0.16f,           // 0..1 secondary lobe 90 degrees off the wind
    val timeScale: Float = 1.0f,
    // Optics, Sky & Volumetric Atmosphere
    val sunElevationDeg: Float = 38f,       // -18 (midnight)..80 deg (noon)
    val sunAzimuthDeg: Float = 205f,        // 0..360 deg
    val cloudCoverage: Float = 0.44f,       // 0.0..1.0
    val cloudType: CloudType = CloudType.AUTO,
    val cloudAltitude: Float = 0.48f,       // 0.0..1.0 (low coastal deck -> high billowing towers)
    val atmosphereHaze: Float = 0.42f,      // 0.0..1.0 (Mie turbidity + crepuscular sunbeams)
    val cloudShadowsEnabled: Boolean = true,
    val fresnelStrength: Float = 0.94f,     // 0.2..1.5
    val foamThreshold: Float = 0.48f,       // 0.15..0.95
    val foamCrestStrength: Float = 0.90f,
    val foamWindwardStrength: Float = 0.70f,
    val foamDecayTime: Float = 4.6f,        // seconds
    val surfaceDetail: Float = 0.62f,       // 0.0..1.0 (smooth glass -> crisp wind micro-facets)
    val subsurfaceIntensity: Float = 1.02f, // 0.0..1.6
    val causticIntensity: Float = 1.25f,    // 0.0..1.8
    val waterClarity: Float = 0.86f,        // 0.15..1.0
    val godRaysIntensity: Float = 1.05f,    // 0.0..1.5
    val colorMode: WaterColorMode = WaterColorMode.ARTIST,
    val jerlov: JerlovType = JerlovType.IB,
    val ssrEnabled: Boolean = true,
    val rainEnabled: Boolean = false,
    val rainIntensity: Float = 0.65f,
    val sprayEnabled: Boolean = true,
    val boatAutopilot: Boolean = true,
    val boatAnchored: Boolean = false,
    val followBoatCamera: Boolean = false,
    val vesselType: VesselType = VesselType.PATROL_CRUISER,
    val boatWeightScale: Float = 1.0f,      // 0.5..3.0x displacement weight multiplier
    val boatEnginePower: Float = 1.50f,     // 0.6..4.0x propulsion power multiplier
    // PBF Particle Tank
    val tankLiquidSurface: Boolean = true,
    val pbfSubsteps: Int = 3,               // 2..5
    val surfaceTension: Float = 0.35f,      // 0.0..1.0
    val viscosity: Float = 0.14f,           // 0.02..0.5
    val paddleEnabled: Boolean = false
) {
    companion object {
        fun forPreset(
            preset: SimulationPreset,
            currentQuality: QualityTier = QualityTier.HIGH,
            autoQuality: Boolean = true,
            vesselType: VesselType = VesselType.PATROL_CRUISER
        ): SimulationParams = when (preset) {
            SimulationPreset.TROPICAL_COVE -> SimulationParams(
                mode = SimulationMode.COASTAL_SHORE,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                windSpeed = 9.0f,
                windDirectionDeg = 215f,
                waveHeight = 0.72f,
                choppiness = 0.65f,
                peakWavelengthM = 28f,
                crossWind = 0.08f,
                colorMode = WaterColorMode.ARTIST,
                jerlov = JerlovType.IA,
                sunElevationDeg = 34f,
                sunAzimuthDeg = 200f,
                cloudCoverage = 0.48f,
                cloudType = CloudType.AUTO,
                cloudAltitude = 0.48f,
                atmosphereHaze = 0.36f,
                cloudShadowsEnabled = true,
                fresnelStrength = 0.96f,
                foamThreshold = 0.50f,
                surfaceDetail = 0.56f,
                subsurfaceIntensity = 1.06f,
                causticIntensity = 1.35f,
                waterClarity = 0.88f,
                godRaysIntensity = 1.12f,
                rainEnabled = false,
                sprayEnabled = true,
                boatAutopilot = true,
                paddleEnabled = false
            )

            SimulationPreset.GOLDEN_HOUR -> SimulationParams(
                mode = SimulationMode.COASTAL_SHORE,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                windSpeed = 10.5f,
                windDirectionDeg = 212f,
                waveHeight = 0.88f,
                choppiness = 0.72f,
                peakWavelengthM = 36f,
                crossWind = 0.12f,
                colorMode = WaterColorMode.ARTIST,
                jerlov = JerlovType.IB,
                sunElevationDeg = 7.5f,
                sunAzimuthDeg = 192f,
                cloudCoverage = 0.46f,
                cloudType = CloudType.AUTO,
                cloudAltitude = 0.45f,
                atmosphereHaze = 0.68f,
                cloudShadowsEnabled = true,
                fresnelStrength = 1.08f,
                foamThreshold = 0.48f,
                surfaceDetail = 0.54f,
                subsurfaceIntensity = 1.24f,
                causticIntensity = 1.15f,
                waterClarity = 0.84f,
                godRaysIntensity = 1.22f,
                rainEnabled = false,
                sprayEnabled = true,
                boatAutopilot = true,
                paddleEnabled = false
            )

            SimulationPreset.OPEN_OCEAN -> SimulationParams(
                mode = SimulationMode.OPEN_OCEAN,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                windSpeed = 13.5f,
                windDirectionDeg = 135f,
                waveHeight = 1.15f,
                choppiness = 0.84f,
                peakWavelengthM = 70f,
                crossWind = 0.22f,
                colorMode = WaterColorMode.JERLOV,
                jerlov = JerlovType.II,
                sunElevationDeg = 26f,
                sunAzimuthDeg = 200f,
                cloudCoverage = 0.52f,
                cloudType = CloudType.AUTO,
                cloudAltitude = 0.52f,
                atmosphereHaze = 0.42f,
                cloudShadowsEnabled = true,
                fresnelStrength = 1.05f,
                foamThreshold = 0.48f,
                surfaceDetail = 0.62f,
                subsurfaceIntensity = 1.05f,
                causticIntensity = 0.40f,
                waterClarity = 0.62f,
                godRaysIntensity = 0.92f,
                rainEnabled = false,
                sprayEnabled = true,
                boatAutopilot = true,
                paddleEnabled = false
            )

            SimulationPreset.ATLANTIC_STORM -> SimulationParams(
                mode = SimulationMode.OPEN_OCEAN,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                windSpeed = 24.5f,
                windDirectionDeg = 160f,
                waveHeight = 2.00f,
                choppiness = 0.98f,
                peakWavelengthM = 130f,
                crossWind = 0.48f,
                colorMode = WaterColorMode.JERLOV,
                jerlov = JerlovType.III,
                sunElevationDeg = 14f,
                sunAzimuthDeg = 195f,
                cloudCoverage = 0.86f,
                cloudType = CloudType.AUTO,
                cloudAltitude = 0.34f,
                atmosphereHaze = 0.72f,
                cloudShadowsEnabled = true,
                fresnelStrength = 1.12f,
                foamThreshold = 0.44f,
                surfaceDetail = 0.64f,
                subsurfaceIntensity = 0.94f,
                causticIntensity = 0.22f,
                waterClarity = 0.44f,
                godRaysIntensity = 0.55f,
                rainEnabled = true,
                rainIntensity = 0.85f,
                sprayEnabled = true,
                boatAutopilot = true,
                paddleEnabled = false
            )

            SimulationPreset.DAM_BREAK -> SimulationParams(
                mode = SimulationMode.PARTICLE_TANK,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                sunElevationDeg = 46f,
                sunAzimuthDeg = 215f,
                cloudCoverage = 0.35f,
                tankLiquidSurface = true,
                pbfSubsteps = 3,
                surfaceTension = 0.38f,
                viscosity = 0.12f,
                paddleEnabled = false,
                rainEnabled = false,
                boatAutopilot = false
            )

            SimulationPreset.WAVE_CHAMBER -> SimulationParams(
                mode = SimulationMode.PARTICLE_TANK,
                activePreset = preset,
                qualityTier = currentQuality,
                autoQualityEnabled = autoQuality,
                vesselType = vesselType,
                cameraViewMode = CameraViewMode.ORBIT,
                sunElevationDeg = 40f,
                sunAzimuthDeg = 200f,
                cloudCoverage = 0.40f,
                tankLiquidSurface = true,
                pbfSubsteps = 3,
                surfaceTension = 0.32f,
                viscosity = 0.10f,
                paddleEnabled = true,
                rainEnabled = false,
                boatAutopilot = false
            )
        }
    }
}

/**
 * Reusable query response for game integrations (buoyancy, fishing bobbers, AI navigation).
 */
data class WaterSample(
    val height: Float,
    val normalX: Float,
    val normalY: Float,
    val normalZ: Float,
    val seabedHeight: Float,
    val waterDepth: Float,
    val foamFactor: Float
)

data class RippleEvent(
    var x: Float = 0f,
    var z: Float = 0f,
    var startTime: Float = -100f,
    var amplitude: Float = 0f,
    var speed: Float = 4.2f
)

data class EngineTelemetry(
    val fps: Int = 60,
    val activeMode: SimulationMode = SimulationMode.COASTAL_SHORE,
    val qualityTier: QualityTier = QualityTier.HIGH,
    val autoQualityEnabled: Boolean = true,
    val cameraViewMode: CameraViewMode = CameraViewMode.ORBIT,
    val isUnderwater: Boolean = false,
    val propCount: Int = 0,
    val particleCount: Int = 0,
    val simTick: Long = 0L,
    val hasBoat: Boolean = false,
    val activeVessel: VesselType = VesselType.PATROL_CRUISER,
    val boatSpeedKnots: Float = 0f,
    val boatAnchored: Boolean = false,
    val boatGrounded: Boolean = false,
    val boatPlaning: Boolean = false,
    val boatAirborne: Boolean = false,
    val cameraAltitudeMeters: Float = 0f,
    val shaderError: String? = null
)
