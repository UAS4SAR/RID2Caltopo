# Shared-core Stage 4

Map coverage gate, cell index, pixels per foot, heading sector, view-depth clamp, legend cell scale, archive shading, TIFF description text, and sheet publisher payloads are in Rust behind `CoreFlags.mapCoverage`, default off.

Local time stamps stay on the platform. The core builds the description from those stamps. GeoTIFF pixel packing and Deflate stay on the platform. The publisher upload still base64-encodes the TIFF on the platform; the core returns titles, deterministic sheet ids, path checks, progress parsing, and the MapGeoImage JSON.

Android and iPad already share the gate, equirectangular cell math, legend scale, archive shading, and publisher payloads. Flag-on decisions match both platforms.

`MapCoverageTiffMetadataTest` checks that the description contains the host zone's short abbreviation. A host whose local zone is UTC is allowed to stamp `UTC`.

## Mac

```
core/scripts/generate-bindings.sh
core/scripts/build-apple.sh
swift test --package-path apple
```
