package org.ncssar.rid2caltopo.video

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class CameraFootprintTest {
    private fun input(tilt: Double = -90.0, azimuth: Double = 0.0) =
        CameraFootprintInput(39.0,-121.0,39.0,-121.0,100.0,azimuth,tilt,90.0,60.0)
    @Test fun nadirRectangleUsesBothFieldsOfView() {
        val outline=CameraFootprintGeometry.project(input())
        assertEquals(4,outline.size)
        assertTrue(outline.closed)
        assertTrue(outline.vertices.all { !it.clipped && it.corner })
        // Near-left at nadir heading north is south-west of the aircraft.
        val north=Math.toRadians(outline[0].latitude-39)*6378137
        val east=Math.toRadians(outline[0].longitude+121)*6378137*cos(Math.toRadians(39.0))
        assertEquals(-100.0 * tan(PI / 6.0), north, 0.001)
        assertEquals(-100.0, east, 0.001)
    }
    @Test fun terrainMatchesFlatPlaneRegardlessOfAbsoluteElevation() {
        val flat=CameraFootprintGeometry.project(input())
        val terrain=CameraFootprintGeometry.project(input(),elevation={ _,_ -> 900.0 })
        assertEquals(32,terrain.size)
        assertTrue(terrain.closed)
        for (index in 0..3) {
            assertEquals(flat[index].latitude,terrain[index*8].latitude,1e-7)
            assertEquals(flat[index].longitude,terrain[index*8].longitude,1e-7)
        }
    }
    @Test fun coverageBoundaryClipsBeforeFlatIntersection() {
        val outline=CameraFootprintGeometry.project(input(),elevation={ lat,lon ->
            if(abs(lat-39)<0.0002 && abs(lon+121)<0.0002) 900.0 else null
        })
        // DEM holes clip rays but do not open the far edge (not horizon / max-range).
        assertEquals(32,outline.size)
        assertTrue(outline.closed)
        assertFalse(outline.clamped)
        assertTrue(outline.vertices.all { it.clipped })
        assertTrue(outline.vertices.all { abs(it.latitude-39)<0.000201 && abs(it.longitude+121)<0.000201 })
    }
    @Test fun horizonMissingCoverageAndCancellation() {
        val outline=CameraFootprintGeometry.project(input(tilt=0.0))
        assertFalse(outline.closed)
        assertTrue(outline.clamped)
        assertTrue(outline.vertices.first().clipped)
        assertTrue(outline.vertices.all { it.latitude.isFinite() && it.longitude.isFinite() })
        assertTrue(CameraFootprintGeometry.project(input(),elevation={ _,_ -> null }).isEmpty())
        assertTrue(CameraFootprintGeometry.project(input(),cancelled={ true }).isEmpty())
    }
    @Test fun azimuthRotatesNadirRectangle() {
        val p=CameraFootprintGeometry.project(input(azimuth=90.0))[0]
        assertEquals(100.0,Math.toRadians(p.latitude-39)*6378137,0.001)
        assertEquals(-100.0*tan(PI/6.0),Math.toRadians(p.longitude+121)*6378137*cos(Math.toRadians(39.0)),0.001)
    }
    @Test fun launchReferencedHeightAccountsForRaisedGroundAtAircraft() {
        val i=input().copy(launchLatitude=38.99)
        val outline=CameraFootprintGeometry.project(i,elevation={ lat,_ -> if(lat<38.995) 900.0 else 950.0 })
        assertEquals(-50.0,Math.toRadians(outline[0].longitude+121)*6378137*cos(Math.toRadians(39.0)),0.01)
        assertTrue(outline.vertices.all { !it.clipped })
    }
    @Test fun invalidHeightAndFovAreRejected() {
        assertTrue(CameraFootprintGeometry.project(input().copy(height=0.0,horizontalFov=180.0)).isEmpty())
    }
    @Test fun cornersSurviveMissingOrUnfinishedTerrainAndFollowNewPose() {
        val pending=cameraFootprintDrawing(input(),null)
        val missing=cameraFootprintDrawing(input(),CameraFootprintOutline.EMPTY)
        assertEquals(4,pending.corners.size)
        assertEquals(pending.corners,missing.corners)
        assertTrue(pending.boundary.isEmpty() && missing.boundary.isEmpty())
        val moved=cameraFootprintDrawing(input().copy(latitude=39.001),null)
        assertEquals(0.001,moved.corners[0].latitude-pending.corners[0].latitude,1e-9)
    }
    @Test fun fourRayTerrainPassHasBoundedSampleCount() {
        var samples=0
        val outline=CameraFootprintGeometry.project(input(),elevation={ _,_ -> samples++; 900.0 },edgeSubdivisions=1)
        assertEquals(4,outline.size)
        assertTrue(outline.vertices.all { it.corner })
        // Four corner rays plus the optical axis (centre crosshair, Nov 16): same per-ray budget.
        assertTrue("Five rays should need fewer than 250 samples here; got $samples",samples<250)
        assertNotNull(outline.center)
        val drawing=cameraFootprintDrawing(input(),outline)
        assertEquals(outline,drawing.boundary)
        assertEquals(outline.vertices,drawing.corners.vertices)
    }
    @Test fun cancelledTerrainBudgetCannotEraseImmediateCorners() {
        var samples=0
        val terrain=CameraFootprintGeometry.project(input(tilt=0.0),elevation={ _,_ -> samples++; 900.0 },
            cancelled={ samples>=12 },edgeSubdivisions=1)
        assertTrue(terrain.isEmpty())
        assertTrue(samples<=12)
        assertEquals(4,cameraFootprintDrawing(input(tilt=0.0),terrain).corners.size)
    }
    @Test fun cornerArmsPointAlongAdjacentSkewedEdges() {
        val points=listOf(CameraFootprintScreenPoint(0.0,0.0),CameraFootprintScreenPoint(100.0,20.0),
            CameraFootprintScreenPoint(80.0,120.0),CameraFootprintScreenPoint(-20.0,80.0))
        val strokes=cameraFootprintCornerStrokes(points,12.0)
        assertEquals(8,strokes.size)
        strokes.forEachIndexed { index, stroke ->
            val corner=index/2
            val neighbor=points[(corner+if(index%2==0) 3 else 1)%4]
            val dx=stroke.end.x-stroke.start.x; val dy=stroke.end.y-stroke.start.y
            assertEquals(points[corner],stroke.start)
            assertEquals(12.0,hypot(dx,dy),1e-8)
            assertEquals(0.0,dx*(neighbor.y-stroke.start.y)-dy*(neighbor.x-stroke.start.x),1e-8)
            assertTrue(dx*(neighbor.x-stroke.start.x)+dy*(neighbor.y-stroke.start.y)>0)
        }
    }
    @Test fun shortOrCollapsedEdgesDoNotProduceOverlappingOrInvalidArms() {
        val points=listOf(CameraFootprintScreenPoint(0.0,0.0),CameraFootprintScreenPoint(6.0,0.0),
            CameraFootprintScreenPoint(6.0,6.0),CameraFootprintScreenPoint(0.0,6.0))
        assertTrue(cameraFootprintCornerStrokes(points,12.0).all {
            abs(hypot(it.end.x-it.start.x,it.end.y-it.start.y)-2.4)<1e-8
        })
        val collapsed=points.toMutableList().apply { this[1]=this[0] }
        assertEquals(6,cameraFootprintCornerStrokes(collapsed,12.0).size)
        assertTrue(cameraFootprintCornerStrokes(points,Double.NaN).isEmpty())
    }
    @Test fun identicalPoseReusesTerrainAndASlowOrbitStaysInsideTolerance() {
        val origin = input()
        assertTrue(cameraFootprintTerrainReusable(origin, origin))
        val moved = origin.copy(latitude = 39.00005, azimuth = 6.0, tilt = -88.0, height = 104.0)
        assertTrue(cameraFootprintDistanceMeters(39.0, -121.0, 39.00005, -121.0) < CAMERA_FOOTPRINT_TERRAIN_POSITION_METERS)
        assertTrue(cameraFootprintTerrainReusable(origin, moved))
        assertEquals(6.0, cameraFootprintAngleDeltaDegrees(359.0, 5.0), 1e-9)
        assertTrue(cameraFootprintTerrainReusable(input(azimuth = 359.0), input(azimuth = 5.0)))
    }
    @Test fun largePoseChangeDropsTheTerrainOutline() {
        val origin = input()
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(latitude = 39.01)))
        assertFalse(cameraFootprintTerrainReusable(input(azimuth = 359.0), input(azimuth = 20.0)))
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(horizontalFov = 94.0)))
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(verticalFov = 64.0)))
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(height = 120.0)))
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(tilt = -80.0)))
        assertFalse(cameraFootprintTerrainReusable(origin, origin.copy(launchLatitude = 39.01)))
        assertTrue(cameraFootprintDistanceMeters(0.0, 179.9, 0.0, -179.9) < 30_000.0)
    }
    @Test fun cancelledPassKeepsPreviousOutlineUntilThePoseLeavesTolerance() {
        val origin = input()
        val near = origin.copy(longitude = -121.0001)
        val far = origin.copy(latitude = 40.0)
        val terrain = CameraFootprintOutline(
            listOf(CameraFootprintVertex(1.0, 2.0, false, true)),
            closed = true,
        )
        val previous = mapOf("a" to (origin to terrain))
        val kept = mergeCameraFootprintTerrain(previous, mapOf("a" to (near to CameraFootprintOutline.EMPTY)), mapOf("a" to near))
        assertEquals(terrain, kept["a"]?.second)
        assertTrue(mergeCameraFootprintTerrain(previous, emptyMap(), mapOf("a" to far)).isEmpty())
        val fresh = CameraFootprintOutline(
            listOf(CameraFootprintVertex(3.0, 4.0, false, true)),
            closed = true,
        )
        assertEquals(fresh, mergeCameraFootprintTerrain(previous, mapOf("a" to (near to fresh)), mapOf("a" to near))["a"]?.second)
        assertTrue(mergeCameraFootprintTerrain(previous, previous, emptyMap()).isEmpty())
        assertNull(cameraFootprintTerrainForDisplay(origin to CameraFootprintOutline.EMPTY, origin))
    }
    @Test fun liveCornersTrackTheNewPoseWhileAReusableOutlineStays() {
        val origin = input()
        val moved = origin.copy(latitude = 39.00005)
        val terrain = CameraFootprintGeometry.project(origin, elevation = { _, _ -> 900.0 }, edgeSubdivisions = 1)
        val drawing = cameraFootprintLiveDrawing(moved, cameraFootprintTerrainForDisplay(origin to terrain, moved))
        assertEquals(terrain, drawing.boundary)
        assertEquals(CameraFootprintGeometry.project(moved), drawing.corners)
        assertNull(cameraFootprintTerrainForDisplay(origin to terrain, origin.copy(latitude = 39.01)))
        val hidden = cameraFootprintLiveDrawing(origin.copy(latitude = 39.01), null)
        assertTrue(hidden.boundary.isEmpty())
        assertEquals(CameraFootprintGeometry.project(origin.copy(latitude = 39.01)), hidden.corners)
    }
    @Test fun adSubframeRaysScaleTheTangentAndPreserveAspect() {
        assertNull(cameraFootprintAdScanRect(Double.NaN))
        val rect = checkNotNull(cameraFootprintAdScanRect(0.5))
        assertEquals(0.25, rect.left, 1e-12)
        assertEquals(0.75, rect.bottom, 1e-12)
        val h = tan(Math.toRadians(45.0))
        val v = tan(Math.toRadians(30.0))
        val offsets = checkNotNull(cameraFootprintSubframeRayOffsets(90.0, 60.0, rect))
        assertEquals(-0.5 * h, offsets[0].first, 1e-9)
        assertEquals(0.5 * v, offsets[0].second, 1e-9)
        assertEquals(0.5 * h, offsets[1].first, 1e-9)
        assertEquals(-0.5 * v, offsets[2].second, 1e-9)
        assertEquals(-0.5 * h, offsets[3].first, 1e-9)
        val shifted = checkNotNull(cameraFootprintSubframeRayOffsets(90.0, 60.0, CameraFootprintFrameRect(0.0, 0.0, 0.5, 0.5)))
        assertEquals(-h, shifted[0].first, 1e-9)
        assertEquals(0.0, shifted[1].first, 1e-9)
        assertEquals(v, shifted[0].second, 1e-9)
        assertNull(cameraFootprintSubframeRayOffsets(90.0, 60.0, CameraFootprintFrameRect(-0.1, 0.0, 0.5, 1.0)))
        val full = input()
        assertEquals(90.0, cameraFootprintApplyingAdScanZone(full, null).horizontalFov, 0.0)
        assertEquals(90.0, cameraFootprintApplyingAdScanZone(full, 1.0).horizontalFov, 1e-9)
        val half = cameraFootprintApplyingAdScanZone(full, 0.5)
        assertEquals(half.horizontalFov, cameraFootprintApplyingAdScanZone(full, 0.1).horizontalFov, 1e-9)
        assertEquals(Math.toDegrees(2.0 * atan(0.5 * h)), half.horizontalFov, 1e-6)
        assertEquals(Math.toDegrees(2.0 * atan(0.5 * v)), half.verticalFov, 1e-6)
        assertEquals(
            h / v,
            tan(Math.toRadians(half.horizontalFov / 2.0)) / tan(Math.toRadians(half.verticalFov / 2.0)),
            1e-9,
        )
        val outline = CameraFootprintGeometry.project(half)
        // Near-left (image bottom-left) at nadir.
        val north = Math.toRadians(outline[0].latitude - 39.0) * 6378137
        val east = Math.toRadians(outline[0].longitude + 121.0) * 6378137 * cos(Math.toRadians(39.0))
        assertEquals(-50.0 * v, north, 0.05)
        assertEquals(-50.0, east, 0.05)
        val halfAngle = CameraFootprintGeometry.project(full.copy(horizontalFov = 45.0, verticalFov = 30.0))
        val halfAngleEast = Math.toRadians(halfAngle[0].longitude + 121.0) * 6378137 * cos(Math.toRadians(39.0))
        assertTrue(abs(halfAngleEast - east) > 5.0)
    }
    @Test fun footprintPreferenceKeyIsStableAndBlankStaysUnset() {
        assertEquals("ABC-1", cameraFootprintPreferenceKey(" abc-1 "))
        assertEquals("ABC-1", cameraFootprintPreferenceKey("abc-1"))
        assertNull(cameraFootprintPreferenceKey("  "))
        assertNull(cameraFootprintPreferenceKey(""))
    }
    @Test fun toggleOffRemovesOverlayAndToggleOnYieldsExactlyOne() {
        val book = CameraFootprintOverlayBook()
        val pose = input(tilt = -16.0, azimuth = 203.0)
        assertEquals(1, book.sync(mapOf("matrice" to pose)).size)
        assertEquals(1, book.outlineCount("matrice"))
        assertTrue(book.sync(emptyMap()).isEmpty())
        assertEquals(0, book.outlineCount("matrice"))
        assertEquals(1, book.sync(mapOf("matrice" to pose)).size)
        assertEquals(1, book.outlineCount("matrice"))
        assertEquals(1, book.size())
    }
    @Test fun singleOverlayPerDroneEvenWhenTerrainAndLiveCornersDiffer() {
        val origin = input(tilt = -45.0, azimuth = 203.0)
        val moved = origin.copy(azimuth = 206.0, tilt = -44.0)
        val terrain = CameraFootprintGeometry.project(origin, elevation = { _, _ -> 900.0 }, edgeSubdivisions = 1)
        val drawing = cameraFootprintLiveDrawing(moved, terrain)
        assertTrue(drawing.corners.size >= 3)
        assertTrue(drawing.boundary.size >= 3)
        assertEquals(1, listOf(cameraFootprintDisplayOutline(drawing)).size)
        val book = CameraFootprintOverlayBook()
        book.sync(mapOf("a" to moved), mapOf("a" to (origin to terrain)))
        assertEquals(1, book.outlineCount("a"))
        assertEquals(1, book.size())
    }
    @Test fun overlayRemovedWhenFlightOrStreamEnds() {
        val book = CameraFootprintOverlayBook()
        book.sync(mapOf("a" to input(), "b" to input(azimuth = 90.0)))
        assertEquals(2, book.size())
        book.sync(mapOf("b" to input(azimuth = 90.0)))
        assertEquals(0, book.outlineCount("a"))
        assertEquals(1, book.outlineCount("b"))
        book.sync(emptyMap())
        assertEquals(0, book.size())
    }
    @Test fun depthGrowsMonotonicallyFromNadirToShallow() {
        var previousFar = -1.0
        var previousDepth = -1.0
        for (tilt in -90..-5) {
            val outline = CameraFootprintGeometry.project(input(tilt = tilt.toDouble()), edgeSubdivisions = 1)
            assertTrue(outline.isNotEmpty())
            // Far reach grows until max-range tips; geometric depth grows while the quad stays closed.
            assertTrue(
                "Far reach should grow as tilt goes from -90 toward -5; at $tilt far=${outline.farGroundMeters} previous=$previousFar",
                outline.farGroundMeters + 1e-6 >= previousFar,
            )
            previousFar = outline.farGroundMeters
            if (outline.closed) {
                val depth = cameraFootprintDepthMeters(outline)
                assertTrue(
                    "Closed depth should grow as tilt goes from -90 toward -5; at $tilt depth=$depth previous=$previousDepth",
                    depth + 1e-6 >= previousDepth,
                )
                previousDepth = depth
            }
        }
    }
    @Test fun unboundedFootprintIsOpenWithSidesAtMaxRange() {
        val shallow = input(tilt = -10.0, azimuth = 203.0).copy(height = 30.0, horizontalFov = 90.0, verticalFov = 60.0)
        val outline = CameraFootprintGeometry.project(shallow, edgeSubdivisions = 8)
        assertTrue(outline.isNotEmpty())
        assertFalse(outline.closed)
        assertTrue(outline.clamped)
        // Open polyline: FL → … → NL → … → NR → … → FR. No far-edge connection.
        val corners = outline.vertices.filter { it.corner }
        assertEquals(4, corners.size)
        val farLeft = corners[0]
        val farRight = corners[3]
        assertTrue(farLeft.clipped && farRight.clipped)
        val farLeftRange = cameraFootprintDistanceMeters(shallow.latitude, shallow.longitude, farLeft.latitude, farLeft.longitude)
        val farRightRange = cameraFootprintDistanceMeters(shallow.latitude, shallow.longitude, farRight.latitude, farRight.longitude)
        assertEquals(CameraFootprintGeometry.MAX_RANGE, farLeftRange, 1.0)
        assertEquals(CameraFootprintGeometry.MAX_RANGE, farRightRange, 1.0)
        assertEquals(CameraFootprintGeometry.MAX_RANGE, outline.farGroundMeters, 1.0)
        assertFalse(cameraFootprintOutlineSelfIntersects(outline))
    }
    @Test fun noSelfIntersectionAcrossGimbalHeadingAndSlopeSweep() {
        val tilts = (-90..0 step 5).map { it.toDouble() }
        val headings = listOf(0.0, 45.0, 90.0, 203.0, 315.0)
        for (tilt in tilts) {
            for (heading in headings) {
                val pose = input(tilt = tilt, azimuth = heading).copy(height = 30.0)
                val flat = CameraFootprintGeometry.project(pose, edgeSubdivisions = 8)
                assertFalse("flat tilt=$tilt hdg=$heading", cameraFootprintOutlineSelfIntersects(flat))
                val slope = CameraFootprintGeometry.project(pose, elevation = { lat, lon ->
                    val east = Math.toRadians(lon + 121.0) * 6378137.0 * cos(Math.toRadians(39.0))
                    val north = Math.toRadians(lat - 39.0) * 6378137.0
                    900.0 + 0.15 * east + 0.08 * north
                }, edgeSubdivisions = 8)
                if (slope.isEmpty()) continue
                val display = cameraFootprintDisplayOutline(cameraFootprintLiveDrawing(pose, slope))
                assertFalse("display tilt=$tilt hdg=$heading", cameraFootprintOutlineSelfIntersects(display))
            }
        }
    }
    @Test fun debugLineIncludesNearFarAndClampedWithoutCoordinates() {
        val line = cameraFootprintDebugLine(
            source = "SEI",
            gimbalTiltDeg = -12.3,
            headingDeg = 203.0,
            aglMeters = 95.4,
            nearGroundMeters = 140.6,
            farGroundMeters = 3000.2,
            clamped = true,
        )
        assertTrue(line.contains("nearM=141"))
        assertTrue(line.contains("farM=3000"))
        assertTrue(line.contains("clamped=true"))
        assertTrue(line.contains("src=ato_fallback"))
        assertFalse(line.contains("39."))
        assertFalse(line.contains("-121"))
    }

    @Test fun demAglIsPreferredAndStillDrawsBelowTakeoff() {
        val dem = selectCameraFootprintHeight(
            positionStale = false, currentLatitude = 39.0, currentLongitude = -121.0,
            aglUsesDem = true, aglAvailable = true, aglStale = false, aglMeters = 25.0,
            atoAvailable = true, anchorLatitude = 39.2, anchorLongitude = -121.2, atoMeters = -11.0,
        )
        val ready = dem as CameraFootprintHeightChoice.Ready
        assertEquals(CameraFootprintHeightSource.DEM_AGL, ready.source)
        assertEquals(39.0, ready.latitude, 0.0)
        assertEquals(-121.0, ready.longitude, 0.0)
        val stale = selectCameraFootprintHeight(
            false, 39.0, -121.0, true, true, aglStale = true, aglMeters = 25.0,
            true, 39.2, -121.2, atoMeters = 40.0,
        ) as CameraFootprintHeightChoice.Ready
        assertEquals(CameraFootprintHeightSource.ATO_FALLBACK, stale.source)
        assertEquals(39.2, stale.latitude, 0.0)
        val noDem = selectCameraFootprintHeight(
            false, 39.0, -121.0, false, false, false, null, true, 39.2, -121.2, 40.0,
        ) as CameraFootprintHeightChoice.Ready
        assertEquals(CameraFootprintHeightSource.ATO_FALLBACK, noDem.source)
        assertTrue(selectCameraFootprintHeight(
            false, 39.0, -121.0, false, false, false, null, true, 39.2, -121.2, null,
        ) is CameraFootprintHeightChoice.Unavailable)
        assertTrue(selectCameraFootprintHeight(
            false, 39.0, -121.0, true, true, true, 25.0, true, 39.2, -121.2, -11.0,
        ) is CameraFootprintHeightChoice.NonPositive)
        val attempt = cameraFootprintAttempt(
            "A5", dem, true, 39.0, -121.0, 25.0, 25.0, 90.0, -45.0, 60.0, 40.0, null,
        )
        assertEquals(39.0, attempt.input!!.launchLatitude, 0.0)
        assertEquals("dem_agl", attempt.input!!.heightSource)
        val outline = CameraFootprintGeometry.project(attempt.input!!, elevation = { _, _ -> 100.0 })
        assertTrue(outline.size >= 3)
        assertNotNull(outline.center)
        assertTrue(CameraFootprintGeometry.project(attempt.input!!.copy(height = 0.0)).isEmpty())
        val shallow = CameraFootprintGeometry.project(
            CameraFootprintInput(39.0, -121.0, 39.0, -121.0, 25.0, 0.0, -5.0, 60.0, 40.0),
        )
        assertTrue(shallow.clamped)
        assertEquals(CameraFootprintGeometry.MAX_RANGE, shallow.farGroundMeters, 1.0)
        val line = cameraFootprintDebugLine("SEI", -45.0, 90.0, 25.0, 10.0, 20.0, false, "dem_agl")
        assertTrue(line.contains("src=dem_agl"))
        assertFalse(line.contains("39."))
    }

    @Test fun footprintTransitionsLogOnlyOnChange() {
        val lines = mutableListOf<String>()
        val log = CameraFootprintTransitionLog { lines += it }
        log.note("A5", false, "agl<=0", -11.0, "ato_fallback", null)
        log.note("A5", false, "agl<=0", -11.0, "ato_fallback", null)
        assertEquals(1, lines.size)
        assertTrue(lines[0].startsWith("footprint hide reason=agl<=0 agl_m=-11.0 src=ato_fallback"))
        log.note("A5", false, "no_height", null, null, null)
        assertEquals(2, lines.size)
        assertTrue(lines[1].contains("reason=no_height agl_m=- src=-"))
        log.note("A5", true, null, 25.0, "dem_agl", false)
        assertTrue(lines.any { it.startsWith("footprint show src=dem_agl agl_m=25.0") })
        assertTrue(lines.any { it.startsWith("crosshair hide reason=centre_at_max_range") })
        val afterShow = lines.size
        log.note("A5", true, null, 25.0, "dem_agl", false)
        assertEquals(afterShow, lines.size)
        log.note("A5", true, null, 25.0, "dem_agl", true)
        assertTrue(lines.last().startsWith("crosshair show"))
        assertTrue(lines.none { it.contains("39.") || it.contains("-121") })
    }
}
