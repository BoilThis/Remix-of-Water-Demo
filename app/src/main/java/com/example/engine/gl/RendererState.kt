package com.example.engine.gl

import android.opengl.GLES30
import com.example.engine.model.QualityTier
import com.example.engine.model.SimulationMode
import com.example.engine.physics.AdaptiveFrameGovernor
import com.example.engine.physics.BuoyancySolver
import com.example.engine.physics.CoastalSwashField
import com.example.engine.physics.FftOceanSpectrum
import com.example.engine.physics.PbfFluidSolver
import com.example.engine.physics.WaterSurfaceField
import com.example.engine.physics.WaveImpactSplashSolver
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.cos
import kotlin.math.sin

internal class RendererState {
    val camera = OrbitCamera()
    val waterSurface = WaterSurfaceField()
    val buoyancy = BuoyancySolver()
    val impactSplash = WaveImpactSplashSolver()
    val pbfSolver = PbfFluidSolver()
    val governor = AdaptiveFrameGovernor(QualityTier.HIGH)
    val targets = GlRenderTargets()

    var viewportWidth = 1
    var viewportHeight = 1

    // Shader programs
    var skyProg = 0
    var seabedProg = 0
    var foliageProg = 0
    var waterProg = 0
    var solidProg = 0
    var pbfProg = 0
    var particleProg = 0
    var sprayBillboardProg = 0
    var spraySheetProg = 0
    var underwaterPostProg = 0
    var sceneCopyProg = 0
    var bloomExtractProg = 0
    var bloomBlurProg = 0
    var bloomCompositeProg = 0
    var crepuscularProg = 0
    var crepuscularAddProg = 0
    var ssfrDepthProg = 0
    var ssfrBlurProg = 0
    var ssfrCompositeProg = 0
    var shadowProg = 0
    var shadowFoliageProg = 0

    // Meshes
    var quadMesh: GlMesh? = null
    var ssfrBillboardMesh: GlMesh? = null
    var sprayQuadMesh: GlMesh? = null
    var waterMesh: GlMesh? = null
    var seabedMesh: GlMesh? = null
    var cubeMesh: GlMesh? = null
    var sphereMesh: GlMesh? = null
    var cylinderMesh: GlMesh? = null
    var buoyMesh: GlMesh? = null
    var vesselMeshes: VesselMeshBundle? = null
    val palmTrunkMeshes: Array<GlMesh?> = arrayOfNulls(3)
    val palmFrondMeshes: Array<GlMesh?> = arrayOfNulls(3)
    var duneGrassMesh: GlMesh? = null
    val coastalStoneMeshes: Array<GlMesh?> = arrayOfNulls(2)
    var coastalRockMesh: GlMesh? = null
    var pierMeshes: ArchipelagoProps.PierMeshes? = null
    var reefFishMesh: GlMesh? = null
    val reefFishFlock = ArchipelagoProps.ReefFishFlock()
    var tankWireMesh: GlMesh? = null

    // Multi-Cascade 2D FFT GPU textures (seamless GL_REPEAT + hardware mipmaps)
    var fftDispTex0 = 0
    var fftNormTex0 = 0
    var fftNormTex1 = 0
    var fftMicroTexA = 0
    var fftMicroTexB = 0
    var fftMacroDispTex = 0
    var maxAnisotropy = 1f
    var foamTex = 0
    var wakeTex = 0
    var coastalTex = 0
    var swashTex = 0
    var swashFlowTex = 0
    var bathyTex = 0
    var cloudVolTex = 0
    var clipOuter = 80f
    var clipBaseSpacing = 0.55f
    var clipHalfSegs = 20f
    var clipMaxRing = 6f
    var clipMorphStart = 0.62f
    var clipMorphEnd = 0.86f

    // Dynamic GPU streaming buffers
    var pbfInstanceVbo = 0
    lateinit var pbfInstanceBuffer: FloatBuffer

    var sprayInstanceVbo = 0
    val sprayInstanceData = FloatArray(BuoyancySolver.MAX_SPRAY * 8)
    lateinit var sprayInstanceBuffer: FloatBuffer

    // Dual-layer waterline-anchored 3D curling hull spray sheets (2 layers x 2 sides x 11 bow-to-stern rows x 9 outward cols)
    val sheetLayers = 2
    val sheetRows = 11
    val sheetCols = 9
    val sheetVertFloats = 9 // xyz(3), u/v/alpha/jetSpeed(4), layerId/curlSlope(2)
    var spraySheetVao = 0
    var spraySheetVbo = 0
    var spraySheetEbo = 0
    var spraySheetIndexCount = 0
    val spraySheetVertData = FloatArray(sheetLayers * 2 * sheetRows * sheetCols * sheetVertFloats)
    lateinit var spraySheetVertBuffer: FloatBuffer

    // Pooled Stage 1 3D ballistic liquid impact splash curtains (14 curtains x 7 span rows x 7 arc cols)
    val impactCurtainRows = 7
    val impactCurtainCols = 7
    var impactCurtainVao = 0
    var impactCurtainVbo = 0
    var impactCurtainEbo = 0
    var impactCurtainIndexCountPerSlot = 0
    val impactCurtainVertData = FloatArray(
        WaveImpactSplashSolver.MAX_CURTAINS * impactCurtainRows * impactCurtainCols * sheetVertFloats
    )
    lateinit var impactCurtainVertBuffer: FloatBuffer

    var weatherVao = 0
    var weatherVbo = 0
    val maxWeatherPts = 420
    val weatherData = FloatArray(maxWeatherPts * 5)
    lateinit var weatherBuffer: FloatBuffer

    // Rain state
    val rainCount = 150
    val rainPos = FloatArray(rainCount * 3)

    // Reusable matrices
    val modelMatrix = FloatArray(16)
    val tempMatrix = FloatArray(16)
    val invProjMatrix = FloatArray(16)
    val invViewMatrix = FloatArray(16)
    val sunClipVec = FloatArray(4)
    val lightViewMatrix = FloatArray(16)
    val lightProjMatrix = FloatArray(16)
    val lightViewProjMatrix = FloatArray(16)
    val lightCenterVec = FloatArray(4)
    var hasActiveSunShadow = false
    var swashFrameCounter = 0
    var swashDtAccum = 0f

    // Cached GL uniform locations per program to eliminate per-frame JNI string lookups
    val uniformCache = HashMap<Int, HashMap<String, Int>>()

    var simTime = 0f
    var simTick = 0L
    private var randSeed = 0x71E4F20B

    fun nextRand(): Float {
        var x = randSeed
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        randSeed = x
        return ((x ushr 8) and 0xFFFFFF) / 16777216f
    }

    fun uLoc(program: Int, name: String): Int {
        val map = uniformCache.getOrPut(program) { HashMap(32) }
        return map.getOrPut(name) { GLES30.glGetUniformLocation(program, name) }
    }

    fun bindSunShadowUniforms(program: Int, shadowTexUnit: Int) {
        GLES30.glUniform1i(uLoc(program, "uHasShadowMap"), if (hasActiveSunShadow) 1 else 0)
        if (!hasActiveSunShadow) return
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + shadowTexUnit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, targets.shadowDepthTex)
        GLES30.glUniform1i(uLoc(program, "uShadowMap"), shadowTexUnit)
        GLES30.glUniformMatrix4fv(uLoc(program, "uLightViewProj"), 1, false, lightViewProjMatrix, 0)
        GLES30.glUniform1f(uLoc(program, "uShadowTexelSize"), 1f / targets.shadowSize.coerceAtLeast(256))
        GLES30.glUniform1i(uLoc(program, "uShadowPcfTaps"), governor.effectiveTier.shadowPcfTaps)
    }

    /** Swash depth/wetness (unit 3), FFT height (unit 4), and SWE flow/overtop sheet (unit 5) for rocks, pilings & hulls. */
    fun bindSolidWetnessTextures(program: Int, params: com.example.engine.model.SimulationParams) {
        val hasSwash = params.mode == SimulationMode.COASTAL_SHORE && swashTex != 0
        GLES30.glUniform1i(uLoc(program, "uHasCoastalSwash"), if (hasSwash) 1 else 0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE3)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (swashTex != 0) swashTex else fftNormTex0)
        GLES30.glUniform1i(uLoc(program, "uSwashTex"), 3)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE4)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftDispTex0)
        GLES30.glUniform1i(uLoc(program, "uDispTex0"), 4)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE5)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (swashFlowTex != 0) swashFlowTex else fftNormTex0)
        GLES30.glUniform1i(uLoc(program, "uSwashFlowTex"), 5)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
    }

    fun bindCloudAtmosphereUniforms(
        program: Int,
        params: com.example.engine.model.SimulationParams,
        cloudTexUnit: Int,
        includeShadowToggle: Boolean,
        includeWind: Boolean,
        includeCoverage: Boolean
    ) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + cloudTexUnit)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_3D, cloudVolTex)
        GLES30.glUniform1i(uLoc(program, "uCloudVolTex"), cloudTexUnit)
        GLES30.glUniform1i(uLoc(program, "uCloudType"), params.cloudType.shaderId)
        GLES30.glUniform1f(uLoc(program, "uCloudAltitude"), params.cloudAltitude)
        GLES30.glUniform1f(uLoc(program, "uAtmosphereHaze"), params.atmosphereHaze)
        if (includeCoverage) {
            GLES30.glUniform1f(uLoc(program, "uCloudCoverage"), params.cloudCoverage)
        }
        if (includeShadowToggle) {
            GLES30.glUniform1i(uLoc(program, "uCloudShadowsEnabled"), if (params.cloudShadowsEnabled) 1 else 0)
        }
        if (includeWind) {
            val windRad = Math.toRadians(params.windDirectionDeg.toDouble()).toFloat()
            GLES30.glUniform2f(uLoc(program, "uWindDir"), cos(windRad), sin(windRad))
            GLES30.glUniform1f(uLoc(program, "uWindSpeed"), params.windSpeed)
        }
    }

    fun compileAllShaders() {
        skyProg = ShaderLibrary.compileProgram(ShaderLibrary.SKY_VERT, ShaderLibrary.SKY_FRAG, "Sky")
        seabedProg = ShaderLibrary.compileProgram(ShaderLibrary.SEABED_VERT, ShaderLibrary.SEABED_FRAG, "Seabed")
        foliageProg = ShaderLibrary.compileProgram(ShaderLibrary.FOLIAGE_VERT, ShaderLibrary.FOLIAGE_FRAG, "Foliage")
        waterProg = ShaderLibrary.compileProgram(ShaderLibrary.WATER_VERT, ShaderLibrary.WATER_FRAG, "Water")
        solidProg = ShaderLibrary.compileProgram(ShaderLibrary.SOLID_VERT, ShaderLibrary.SOLID_FRAG, "Solid")
        pbfProg = ShaderLibrary.compileProgram(ShaderLibrary.PBF_VERT, ShaderLibrary.PBF_FRAG, "Pbf")
        particleProg = ShaderLibrary.compileProgram(ShaderLibrary.PARTICLE_VERT, ShaderLibrary.PARTICLE_FRAG, "Particle")
        sprayBillboardProg = ShaderLibrary.compileProgram(ShaderLibrary.SPRAY_BILLBOARD_VERT, ShaderLibrary.SPRAY_BILLBOARD_FRAG, "SprayBillboard")
        spraySheetProg = ShaderLibrary.compileProgram(ShaderLibrary.SPRAY_SHEET_VERT, ShaderLibrary.SPRAY_SHEET_FRAG, "SpraySheet")

        underwaterPostProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.UNDERWATER_POST_FRAG, "UnderwaterPost")
        sceneCopyProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.SCENE_COPY_FRAG, "SceneCopy")
        bloomExtractProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.BLOOM_EXTRACT_FRAG, "BloomExtract")
        bloomBlurProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.BLOOM_BLUR_FRAG, "BloomBlur")
        bloomCompositeProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.BLOOM_COMPOSITE_FRAG, "BloomComposite")
        crepuscularProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.CREPUSCULAR_RAYS_FRAG, "CrepuscularRays")
        crepuscularAddProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.CREPUSCULAR_ADD_FRAG, "CrepuscularAdd")
        ssfrDepthProg = ShaderLibrary.compileProgram(FluidPostShaders.SSFR_DEPTH_VERT, FluidPostShaders.SSFR_DEPTH_FRAG, "SsfrDepth")
        ssfrBlurProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.SSFR_BLUR_FRAG, "SsfrBlur")
        ssfrCompositeProg = ShaderLibrary.compileProgram(FluidPostShaders.POST_QUAD_VERT, FluidPostShaders.SSFR_COMPOSITE_FRAG, "SsfrComposite")
        shadowProg = ShaderLibrary.compileProgram(ShaderLibrary.SHADOW_VERT, ShaderLibrary.SHADOW_FRAG, "SunShadow")
        shadowFoliageProg = ShaderLibrary.compileProgram(ShaderLibrary.SHADOW_FOLIAGE_VERT, ShaderLibrary.SHADOW_FRAG, "SunShadowFoliage")
    }

    fun initAllMeshes() {
        quadMesh = MeshBuilder.createFullscreenQuad()
        ssfrBillboardMesh = MeshBuilder.createFullscreenQuad()
        sprayQuadMesh = MeshBuilder.createFullscreenQuad()
        cubeMesh = MeshBuilder.createUnitCube()
        sphereMesh = MeshBuilder.createSphere(stacks = 9, slices = 12)
        cylinderMesh = MeshBuilder.createCylinder(segments = 12)
        buoyMesh = MeshBuilder.createBuoyMesh()
        vesselMeshes = VesselMeshFactory.createAll()
        for (v in 0..2) {
            palmTrunkMeshes[v] = MeshBuilder.createPalmTrunkMesh(v)
            palmFrondMeshes[v] = MeshBuilder.createPalmFrondsMesh(v)
        }
        duneGrassMesh = MeshBuilder.createDuneGrassMesh()
        coastalStoneMeshes[0] = MeshBuilder.createCoastalStoneMesh(0)
        coastalStoneMeshes[1] = MeshBuilder.createCoastalStoneMesh(1)
        coastalRockMesh = MeshBuilder.createCoastalRockMesh()
        pierMeshes = ArchipelagoProps.createTimberPierMeshes()
        reefFishMesh = ArchipelagoProps.createReefFishMesh()
        tankWireMesh = MeshBuilder.createTankWireframe()
    }

    fun initInstancedPbfVbo() {
        pbfInstanceBuffer = ByteBuffer.allocateDirect(pbfSolver.capacity * 4 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val vbos = IntArray(1)
        GLES30.glGenBuffers(1, vbos, 0)
        pbfInstanceVbo = vbos[0]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pbfInstanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            pbfSolver.capacity * 4 * 4,
            null,
            GLES30.GL_STREAM_DRAW
        )

        // Attach shared instance VBO to BOTH sphere mesh (inspect mode) and SSFR billboard quad (liquid mode)
        sphereMesh?.let { sphere ->
            GLES30.glBindVertexArray(sphere.vao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pbfInstanceVbo)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glVertexAttribDivisor(2, 1)
        }
        ssfrBillboardMesh?.let { bill ->
            GLES30.glBindVertexArray(bill.vao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, pbfInstanceVbo)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 16, 0)
            GLES30.glVertexAttribDivisor(2, 1)
        }
        GLES30.glBindVertexArray(0)
    }

    fun initInstancedSprayVbo() {
        sprayInstanceBuffer = ByteBuffer.allocateDirect(BuoyancySolver.MAX_SPRAY * 8 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val vbos = IntArray(1)
        GLES30.glGenBuffers(1, vbos, 0)
        sprayInstanceVbo = vbos[0]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sprayInstanceVbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER,
            BuoyancySolver.MAX_SPRAY * 8 * 4,
            null,
            GLES30.GL_STREAM_DRAW
        )

        sprayQuadMesh?.let { quad ->
            GLES30.glBindVertexArray(quad.vao)
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, sprayInstanceVbo)
            // loc 1: vec4(worldX, worldY, worldZ, radius)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, 32, 0)
            GLES30.glVertexAttribDivisor(1, 1)
            // loc 2: vec4(velX, velY, velZ, signedAlpha)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, 32, 16)
            GLES30.glVertexAttribDivisor(2, 1)
        }
        GLES30.glBindVertexArray(0)
    }

    fun initSpraySheetMesh() {
        val vertsPerRibbon = sheetRows * sheetCols
        val ribbonCount = sheetLayers * 2
        val totalVerts = ribbonCount * vertsPerRibbon
        val strideBytes = sheetVertFloats * 4
        spraySheetVertBuffer = ByteBuffer.allocateDirect(totalVerts * strideBytes)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val quadsPerRibbon = (sheetRows - 1) * (sheetCols - 1)
        spraySheetIndexCount = ribbonCount * quadsPerRibbon * 6
        val indices = ShortArray(spraySheetIndexCount)
        var ptr = 0
        for (ribbon in 0 until ribbonCount) {
            val baseVert = ribbon * vertsPerRibbon
            for (r in 0 until sheetRows - 1) {
                for (c in 0 until sheetCols - 1) {
                    val v00 = (baseVert + r * sheetCols + c).toShort()
                    val v10 = (baseVert + (r + 1) * sheetCols + c).toShort()
                    val v01 = (baseVert + r * sheetCols + (c + 1)).toShort()
                    val v11 = (baseVert + (r + 1) * sheetCols + (c + 1)).toShort()
                    indices[ptr++] = v00
                    indices[ptr++] = v10
                    indices[ptr++] = v11
                    indices[ptr++] = v00
                    indices[ptr++] = v11
                    indices[ptr++] = v01
                }
            }
        }
        val idxBuf = ByteBuffer.allocateDirect(indices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(indices)
        idxBuf.position(0)

        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)
        spraySheetVao = vaos[0]
        spraySheetVbo = bufs[0]
        spraySheetEbo = bufs[1]

        GLES30.glBindVertexArray(spraySheetVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, spraySheetVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, totalVerts * strideBytes, null, GLES30.GL_STREAM_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, spraySheetEbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, idxBuf, GLES30.GL_STATIC_DRAW)

        // loc 0: vec3 aPos (world xyz)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, strideBytes, 0)
        // loc 1: vec4 aSheetData (u, v, alpha, jetSpeed)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, strideBytes, 12)
        // loc 2: vec2 aLayerSlope (layerId, curlSlope)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, strideBytes, 28)
        GLES30.glBindVertexArray(0)
    }

    fun initImpactCurtainMesh() {
        val slots = WaveImpactSplashSolver.MAX_CURTAINS
        val vertsPerSlot = impactCurtainRows * impactCurtainCols
        val totalVerts = slots * vertsPerSlot
        val strideBytes = sheetVertFloats * 4
        impactCurtainVertBuffer = ByteBuffer.allocateDirect(totalVerts * strideBytes)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()

        val quadsPerSlot = (impactCurtainRows - 1) * (impactCurtainCols - 1)
        impactCurtainIndexCountPerSlot = quadsPerSlot * 6
        val indices = ShortArray(slots * impactCurtainIndexCountPerSlot)
        var ptr = 0
        for (slot in 0 until slots) {
            val baseVert = slot * vertsPerSlot
            for (r in 0 until impactCurtainRows - 1) {
                for (c in 0 until impactCurtainCols - 1) {
                    val v00 = (baseVert + r * impactCurtainCols + c).toShort()
                    val v10 = (baseVert + (r + 1) * impactCurtainCols + c).toShort()
                    val v01 = (baseVert + r * impactCurtainCols + (c + 1)).toShort()
                    val v11 = (baseVert + (r + 1) * impactCurtainCols + (c + 1)).toShort()
                    indices[ptr++] = v00
                    indices[ptr++] = v10
                    indices[ptr++] = v11
                    indices[ptr++] = v00
                    indices[ptr++] = v11
                    indices[ptr++] = v01
                }
            }
        }
        val idxBuf = ByteBuffer.allocateDirect(indices.size * 2)
            .order(ByteOrder.nativeOrder())
            .asShortBuffer()
            .put(indices)
        idxBuf.position(0)

        val vaos = IntArray(1)
        val bufs = IntArray(2)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(2, bufs, 0)
        impactCurtainVao = vaos[0]
        impactCurtainVbo = bufs[0]
        impactCurtainEbo = bufs[1]

        GLES30.glBindVertexArray(impactCurtainVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, impactCurtainVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, totalVerts * strideBytes, null, GLES30.GL_STREAM_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, impactCurtainEbo)
        GLES30.glBufferData(GLES30.GL_ELEMENT_ARRAY_BUFFER, indices.size * 2, idxBuf, GLES30.GL_STATIC_DRAW)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, strideBytes, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 4, GLES30.GL_FLOAT, false, strideBytes, 12)
        GLES30.glEnableVertexAttribArray(2)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, strideBytes, 28)
        GLES30.glBindVertexArray(0)
    }

    fun initWeatherBuffer() {
        weatherBuffer = ByteBuffer.allocateDirect(maxWeatherPts * 5 * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        val vaos = IntArray(1)
        val vbos = IntArray(1)
        GLES30.glGenVertexArrays(1, vaos, 0)
        GLES30.glGenBuffers(1, vbos, 0)
        weatherVao = vaos[0]
        weatherVbo = vbos[0]

        GLES30.glBindVertexArray(weatherVao)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, weatherVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, maxWeatherPts * 5 * 4, null, GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 4, GLES30.GL_FLOAT, false, 20, 0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 1, GLES30.GL_FLOAT, false, 20, 16)
        GLES30.glBindVertexArray(0)
    }

    fun initFftTextures() {
        val ext = GLES30.glGetString(GLES30.GL_EXTENSIONS) ?: ""
        if (ext.contains("GL_EXT_texture_filter_anisotropic")) {
            val maxAnisoBuf = FloatArray(1)
            GLES30.glGetFloatv(0x84FF /* GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT */, maxAnisoBuf, 0)
            maxAnisotropy = maxAnisoBuf[0].coerceIn(1f, 8f)
        } else {
            maxAnisotropy = 1f
        }

        val texIds = IntArray(6)
        GLES30.glGenTextures(6, texIds, 0)
        fftDispTex0 = texIds[0]
        fftNormTex0 = texIds[1]
        fftNormTex1 = texIds[2]
        fftMicroTexA = texIds[3]
        fftMicroTexB = texIds[4]
        fftMacroDispTex = texIds[5]

        configureFftTexture(fftDispTex0, FftOceanSpectrum.N, useMipmaps = false)
        configureFftTexture(fftNormTex0, FftOceanSpectrum.N, useMipmaps = true)
        configureFftTexture(fftNormTex1, FftOceanSpectrum.N, useMipmaps = true)
        configureFftTexture(fftMicroTexA, FftOceanSpectrum.MICRO_N, useMipmaps = true)
        configureFftTexture(fftMicroTexB, FftOceanSpectrum.MICRO_N, useMipmaps = true)
        configureFftTexture(fftMacroDispTex, FftOceanSpectrum.N, useMipmaps = false)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun initWorldFieldTextures() {
        if (foamTex != 0 || wakeTex != 0 || coastalTex != 0 || swashTex != 0 || swashFlowTex != 0 || bathyTex != 0) {
            GLES30.glDeleteTextures(6, intArrayOf(foamTex, wakeTex, coastalTex, swashTex, swashFlowTex, bathyTex), 0)
            foamTex = 0
            wakeTex = 0
            coastalTex = 0
            swashTex = 0
            swashFlowTex = 0
            bathyTex = 0
        }
        val ids = IntArray(6)
        GLES30.glGenTextures(6, ids, 0)
        foamTex = ids[0]
        wakeTex = ids[1]
        coastalTex = ids[2]
        swashTex = ids[3]
        swashFlowTex = ids[4]
        bathyTex = ids[5]
        allocFieldTexture(foamTex, waterSurface.foamField.resolution)
        allocHalfFloatTexture(wakeTex, waterSurface.wakeField.resolution)
        allocFieldTexture(coastalTex, CoastalSwashField.BAKE_N)
        allocFieldTexture(swashTex, CoastalSwashField.SWASH_N)
        allocFieldTexture(swashFlowTex, CoastalSwashField.SWASH_N)
        allocHalfFloatTexture(bathyTex, CoastalSwashField.BAKE_N)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun uploadCoastalSwashTextures(forceBaked: Boolean) {
        val coastal = waterSurface.coastalSwash
        val needBaked = (forceBaked || coastal.bakedDirty) && coastal.bakedReady
        val needSwash = swashTex != 0 && (forceBaked || coastal.swashDirty)
        if (!needBaked && !needSwash) return
        if (needBaked) {
            if (coastalTex != 0) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, coastalTex)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    CoastalSwashField.BAKE_N, CoastalSwashField.BAKE_N,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, coastal.bakedCoastalBuffer
                )
            }
            if (bathyTex != 0) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bathyTex)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    CoastalSwashField.BAKE_N, CoastalSwashField.BAKE_N,
                    GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, coastal.bakedBathymetryBuffer
                )
            }
            coastal.markBakedUploaded()
        }
        if (swashTex != 0 && (forceBaked || coastal.swashDirty)) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, swashTex)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                CoastalSwashField.SWASH_N, CoastalSwashField.SWASH_N,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, coastal.dynamicSwashBuffer
            )
            if (swashFlowTex != 0) {
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, swashFlowTex)
                GLES30.glTexSubImage2D(
                    GLES30.GL_TEXTURE_2D, 0, 0, 0,
                    CoastalSwashField.SWASH_N, CoastalSwashField.SWASH_N,
                    GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, coastal.dynamicFlowBuffer
                )
            }
            coastal.markSwashUploaded()
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun allocHalfFloatTexture(texId: Int, size: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA16F,
            size,
            size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_HALF_FLOAT,
            null
        )
    }

    private fun allocFieldTexture(texId: Int, size: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            size,
            size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
    }

    fun uploadWorldFieldTextures() {
        val foam = waterSurface.foamField
        val wake = waterSurface.wakeField
        if (!foam.uploadDirty && !wake.uploadDirty) return
        if (foam.uploadDirty) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, foamTex)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                foam.resolution, foam.resolution,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, foam.upload
            )
            foam.markUploaded()
        }
        if (wake.uploadDirty) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, wakeTex)
            GLES30.glTexSubImage2D(
                GLES30.GL_TEXTURE_2D, 0, 0, 0,
                wake.resolution, wake.resolution,
                GLES30.GL_RGBA, GLES30.GL_HALF_FLOAT, wake.uploadHalf
            )
            wake.markUploaded()
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    private fun configureFftTexture(texId: Int, size: Int, useMipmaps: Boolean) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texId)
        GLES30.glTexParameteri(
            GLES30.GL_TEXTURE_2D,
            GLES30.GL_TEXTURE_MIN_FILTER,
            if (useMipmaps) GLES30.GL_LINEAR_MIPMAP_LINEAR else GLES30.GL_LINEAR
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_REPEAT)
        if (useMipmaps && maxAnisotropy > 1.1f) {
            GLES30.glTexParameterf(
                GLES30.GL_TEXTURE_2D,
                0x84FE /* GL_TEXTURE_MAX_ANISOTROPY_EXT */,
                maxAnisotropy
            )
        }
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D,
            0,
            GLES30.GL_RGBA8,
            size,
            size,
            0,
            GLES30.GL_RGBA,
            GLES30.GL_UNSIGNED_BYTE,
            null
        )
    }

    fun uploadFftTextures(forceMicro: Boolean) {
        val fft = waterSurface.fftSpectrum
        val n = FftOceanSpectrum.N

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftDispTex0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.dispTex0Buffer)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftNormTex0)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.normTex0Buffer)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftNormTex1)
        GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.normTex1Buffer)
        GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

        if (fftMacroDispTex != 0) {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftMacroDispTex)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, n, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.dispTexMacroBuffer)
        }

        if (forceMicro || fft.microTexturesDirty) {
            val mn = FftOceanSpectrum.MICRO_N
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftMicroTexA)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, mn, mn, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.microTexABuffer)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)

            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fftMicroTexB)
            GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, mn, mn, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, fft.microTexBBuffer)
            GLES30.glGenerateMipmap(GLES30.GL_TEXTURE_2D)
            fft.markMicroTexturesUploaded()
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
    }

    fun rebuildTerrainAndWaterMeshes(quality: QualityTier, mode: SimulationMode, rebuildWater: Boolean = true) {
        if (rebuildWater || waterMesh == null) {
            waterMesh?.destroy()
            val (mesh, geo) = MeshBuilder.createClipmapWater(rings = 7, segments = 40, baseSpacing = 0.55f)
            waterMesh = mesh
            clipOuter = geo.outerExtent
            clipBaseSpacing = geo.baseSpacing
            clipHalfSegs = geo.halfSegments.toFloat()
            clipMaxRing = (geo.rings - 1).toFloat()
            clipMorphStart = geo.morphStart
            clipMorphEnd = geo.morphEnd
        }
        seabedMesh?.destroy()
        val seabedRes = (quality.gridResolution + 48).coerceIn(160, 192)
        seabedMesh = MeshBuilder.createSeabedGrid(seabedRes, mode, waterSurface)
    }
}
