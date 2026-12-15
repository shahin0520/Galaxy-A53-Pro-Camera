# Samsung Camera — Galaxy A53 (v2.0)

Root-free CameraX app for Samsung Galaxy A53.

## Included
- Live rear/front camera preview and switching
- Photo capture saved to Pictures/Samsung Camera using MediaStore
- Maximum-quality capture mode and JPEG quality setting
- 1x / 2x / 3x / 5x quick zoom presets, clamped to camera-reported zoom range
- Continuous zoom slider
- Tap-to-focus with auto-exposure metering
- Flash Off / On / Auto
- Exposure compensation when supported by the active camera
- Gallery access and camera capability information

## Hardware limitations
The Galaxy A53 has no telephoto lens. Zoom beyond 1x is digital crop and cannot become true optical zoom through software. Portrait/bokeh and Night processing depend on vendor camera capabilities exposed to third-party apps. This build does not fake portrait segmentation, night stacking, or AI detail. Samsung's stock camera may have privileged/vendor processing unavailable to third-party apps. Validate on the physical A53.

## Build
GitHub Actions builds a debug APK on pushes to main and via workflow_dispatch. Artifact: Galaxy-A53-Pro-Camera-debug-apk.
