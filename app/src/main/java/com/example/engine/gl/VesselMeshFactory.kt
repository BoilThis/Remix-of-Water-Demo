package com.example.engine.gl

/**
 * Complete GPU mesh bundle for all 4 distinct naval vessels in TideForge Water Lab.
 */
class VesselMeshBundle(
    // 1. Overhauled Offshore Patrol Cruiser / Sportfisher
    val cruiserHull: GlMesh,
    val cruiserCabin: GlMesh,
    val cruiserCabinGlass: GlMesh,
    val cruiserInterior: GlMesh,
    val cruiserDisplays: GlMesh,
    val cruiserWheel: GlMesh,
    val cruiserThrottle: GlMesh,
    val cruiserHardtop: GlMesh,
    val cruiserRigging: GlMesh,
    val cruiserRails: GlMesh,
    val cruiserOutboard: GlMesh,
    // 2. Unlimited Racing Hydroplane
    val hydroHull: GlMesh,
    val hydroCanopy: GlMesh,
    val hydroCanopyGlass: GlMesh,
    val hydroInterior: GlMesh,
    val hydroDisplays: GlMesh,
    val hydroWheel: GlMesh,
    val hydroThrottle: GlMesh,
    val hydroWings: GlMesh,
    val hydroTurnFin: GlMesh,
    // 3. Modern Luxury Motor Superyacht
    val yachtHull: GlMesh,
    val yachtSuperstructure: GlMesh,
    val yachtBridgeGlass: GlMesh,
    val yachtInterior: GlMesh,
    val yachtDisplays: GlMesh,
    val yachtWheel: GlMesh,
    val yachtThrottle: GlMesh,
    val yachtDetails: GlMesh,
    val yachtRails: GlMesh,
    // 4. Modern Container Freighter
    val freighterHull: GlMesh,
    val freighterBridge: GlMesh,
    val freighterHullWindows: GlMesh,
    val freighterBridgeGlass: GlMesh,
    val freighterInterior: GlMesh,
    val freighterDisplays: GlMesh,
    val freighterWheel: GlMesh,
    val freighterThrottle: GlMesh,
    val freighterFunnel: GlMesh,
    val freighterCargoA: GlMesh,
    val freighterCargoB: GlMesh,
    val freighterCargoC: GlMesh,
    val freighterCargoD: GlMesh
) {
    fun destroy() {
        cruiserHull.destroy()
        cruiserCabin.destroy()
        cruiserCabinGlass.destroy()
        cruiserInterior.destroy()
        cruiserDisplays.destroy()
        cruiserWheel.destroy()
        cruiserThrottle.destroy()
        cruiserHardtop.destroy()
        cruiserRigging.destroy()
        cruiserRails.destroy()
        cruiserOutboard.destroy()
        hydroHull.destroy()
        hydroCanopy.destroy()
        hydroCanopyGlass.destroy()
        hydroInterior.destroy()
        hydroDisplays.destroy()
        hydroWheel.destroy()
        hydroThrottle.destroy()
        hydroWings.destroy()
        hydroTurnFin.destroy()
        yachtHull.destroy()
        yachtSuperstructure.destroy()
        yachtBridgeGlass.destroy()
        yachtInterior.destroy()
        yachtDisplays.destroy()
        yachtWheel.destroy()
        yachtThrottle.destroy()
        yachtDetails.destroy()
        yachtRails.destroy()
        freighterHull.destroy()
        freighterBridge.destroy()
        freighterHullWindows.destroy()
        freighterBridgeGlass.destroy()
        freighterInterior.destroy()
        freighterDisplays.destroy()
        freighterWheel.destroy()
        freighterThrottle.destroy()
        freighterFunnel.destroy()
        freighterCargoA.destroy()
        freighterCargoB.destroy()
        freighterCargoC.destroy()
        freighterCargoD.destroy()
    }
}

/**
 * Facade for procedural naval architecture mesh generation, delegating hull/furniture primitives
 * and per-vessel builders to focused domain modules.
 */
object VesselMeshFactory {

    fun createAll(): VesselMeshBundle {
        val (cargoA, cargoB, cargoC, cargoD) = YachtAndFreighterMeshes.createFreighterCargoStacks()
        return VesselMeshBundle(
            cruiserHull = CruiserAndHydroMeshes.createPatrolCruiserHull(),
            cruiserCabin = CruiserAndHydroMeshes.createPatrolCruiserCabin(),
            cruiserCabinGlass = CruiserAndHydroMeshes.createPatrolCruiserGlass(),
            cruiserInterior = CruiserAndHydroMeshes.createPatrolCruiserInterior(),
            cruiserDisplays = CruiserAndHydroMeshes.createPatrolCruiserDisplays(),
            cruiserWheel = VesselMeshBuilder.createHelmWheelMesh(radius = 0.135f, spokeCount = 3, rimRadius = 0.015f, hubDepth = 0.055f),
            cruiserThrottle = VesselMeshBuilder.createThrottleMesh(leverCount = 2, leverHeight = 0.105f, spacing = 0.036f, knobWidth = 0.055f),
            cruiserHardtop = CruiserAndHydroMeshes.createPatrolCruiserHardtop(),
            cruiserRigging = CruiserAndHydroMeshes.createPatrolCruiserRigging(),
            cruiserRails = CruiserAndHydroMeshes.createPatrolCruiserRails(),
            cruiserOutboard = CruiserAndHydroMeshes.createSculptedOutboard(),
            hydroHull = CruiserAndHydroMeshes.createHydroplaneHull(),
            hydroCanopy = CruiserAndHydroMeshes.createHydroplaneCanopyFrame(),
            hydroCanopyGlass = CruiserAndHydroMeshes.createHydroplaneCanopyGlass(),
            hydroInterior = CruiserAndHydroMeshes.createHydroplaneInterior(),
            hydroDisplays = CruiserAndHydroMeshes.createHydroplaneDisplays(),
            hydroWheel = VesselMeshBuilder.createRaceYokeMesh(halfWidth = 0.095f, halfHeight = 0.062f),
            hydroThrottle = VesselMeshBuilder.createThrottleMesh(leverCount = 1, leverHeight = 0.085f, spacing = 0f, knobWidth = 0.038f),
            hydroWings = CruiserAndHydroMeshes.createHydroplaneWings(),
            hydroTurnFin = CruiserAndHydroMeshes.createHydroplaneTurnFin(),
            yachtHull = YachtAndFreighterMeshes.createLuxuryYachtHull(),
            yachtSuperstructure = YachtAndFreighterMeshes.createLuxuryYachtSuperstructure(),
            yachtBridgeGlass = YachtAndFreighterMeshes.createLuxuryYachtBridgeGlass(),
            yachtInterior = YachtAndFreighterMeshes.createLuxuryYachtInterior(),
            yachtDisplays = YachtAndFreighterMeshes.createLuxuryYachtDisplays(),
            yachtWheel = VesselMeshBuilder.createHelmWheelMesh(radius = 0.21f, spokeCount = 4, rimRadius = 0.022f, hubDepth = 0.08f),
            yachtThrottle = VesselMeshBuilder.createThrottleMesh(leverCount = 2, leverHeight = 0.14f, spacing = 0.06f, knobWidth = 0.08f),
            yachtDetails = YachtAndFreighterMeshes.createLuxuryYachtDetails(),
            yachtRails = YachtAndFreighterMeshes.createLuxuryYachtRails(),
            freighterHull = YachtAndFreighterMeshes.createContainerFreighterHull(),
            freighterBridge = YachtAndFreighterMeshes.createFreighterBridgeTower(),
            freighterHullWindows = YachtAndFreighterMeshes.createFreighterHullWindows(),
            freighterBridgeGlass = YachtAndFreighterMeshes.createFreighterBridgeGlass(),
            freighterInterior = YachtAndFreighterMeshes.createFreighterInterior(),
            freighterDisplays = YachtAndFreighterMeshes.createFreighterDisplays(),
            freighterWheel = VesselMeshBuilder.createHelmWheelMesh(radius = 0.22f, spokeCount = 6, rimRadius = 0.024f, hubDepth = 0.09f),
            freighterThrottle = VesselMeshBuilder.createThrottleMesh(leverCount = 1, leverHeight = 0.18f, spacing = 0f, knobWidth = 0.11f),
            freighterFunnel = YachtAndFreighterMeshes.createFreighterFunnel(),
            freighterCargoA = cargoA,
            freighterCargoB = cargoB,
            freighterCargoC = cargoC,
            freighterCargoD = cargoD
        )
    }
}
