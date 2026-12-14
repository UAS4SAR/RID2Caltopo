# Map coverage: shading searched ground

Status: design only, not yet implemented. Android and iOS must behave the same.

## Goal
Shade the map areas the camera has searched, so searched ground can be told apart from unsearched ground.

## Design
- **Brush.** Each update, take the line from the left edge of the camera view, through the centre, to the right edge, intersected with the DEM using the same DEM ray intersection the camera footprint uses. Paint the strip between the previous line and the current line, so fast passes leave no gaps.
- **Gate.** Paint only when the gimbal is pitched to -45° or steeper (looking down), and only when the DEM height above ground is valid.
- **Storage model.** A ground grid of about 5 m cells (or an equivalent such as tiles of cells per area, to be decided with the cell-size question below).
- **Coverage file.** One coverage file per incident, tagged by pilot and drone, saved locally on the R2C tablet in the same folder as clues. Each pilot or drone is a layer, and the map shows the layers combined. It survives restarts and battery swaps. This is a deliberate exception to the BTRX rule that nothing persists. Coordinates are written only in this data file, never in logs.
- **UI.** MapPane → gear icon → Coverage, with an on/off toggle and a Reset that asks for confirmation first. MapPane.kt belongs to the R2C Scene3D bot, so the gear-menu entry needs coordination with that bot. The coverage code itself lives in its own files.
- **Percent covered.** For a polygon the user taps, such as a CalTopo assignment or area: covered cells divided by total cells inside the polygon.
- **Parity.** Android and iOS.

## Phases
1. Brush, gate, storage, toggle and Reset.
2. Percent covered for a tapped polygon.
3. Post the coverage to CalTopo as a shape.
4. Later: post-deployment debrief reports, and a per-video sidecar file holding each frame's drone position and view outline for playback synced to the captured video. The sidecar is kept separate from logs.

## Open questions
- Cell size (about 5 m is the starting point).
- Layer colours and opacity.
- IR versus visible camera (different field of view, and whether IR paints coverage the same way).
