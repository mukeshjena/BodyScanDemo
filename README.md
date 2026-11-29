# BodyScanDemo - on-device 3D body scan

Native Android app (Kotlin, Jetpack Compose, Hilt, CameraX, MediaPipe, SceneView/Filament) that scans a person with the
phone camera and shows a 3D avatar. Everything runs on the device and in memory: no photo or measurement is uploaded or
stored.

Flow: **Start** (height, weight, Male/Female, face on/off, front/back camera) -> **Position** -> **Scan** (front, side,
back, front finish, plus a face capture) -> **Processing** -> **Result** (turntable 3D avatar + measurements).

## How the avatar is made

1. **Vision** (`vision/`): MediaPipe pose landmarker (CPU delegate) gives 33 landmarks and a person mask per frame; a
   landmark-based category builder labels hair / skin / face / clothes.
2. **Scan state machine** (`scan/`): each step waits for the right body angle and a stable pose. Frames are only kept
   when the whole body is inside the frame (`StepCondition.wholeBodyInFrame`); otherwise the banner says to step back.
3. **Measurement** (`measure/`): silhouette widths at chest / waist / hip rows, scaled by the typed height -> chest, waist,
   hip, thigh, shoulder, inseam, arm length, plus clothing / skin colours.
4. **Body model** (`human/`): a parametric human built from the CC0 **MakeHuman** base mesh and targets
   (gender, muscle, weight, height macro targets + waist / bust / hip / shoulder / belly measure targets).
   `HumanFitter` solves height (exact), weight (through the enclosed mesh volume) and the three girths. The MakeHuman rig
   (163 bones, skin weights) poses the arms to the angles seen in the person's own front photo.
5. **Texture** (`human/HumanTextureBaker.kt`): the front / side / back photos and the sharp face capture are projected
   onto the body's UV map (landmark-driven mapping, per-height silhouette fit, view-angle blending, hole filling).
6. **Rendering** (`avatar/`): SceneView / Filament mesh + texture on a turntable stage. If the human assets or the texture
   bake fail for any reason the app falls back to the older procedural mannequin, never to a crash.

## Build and run

```
gradlew.bat :app:assembleDebug          # APK in app/build/outputs/apk/debug
gradlew.bat :app:testDebugUnitTest      # JVM unit tests (no device needed)
```

Gradle is memory hungry: close other apps, and never run two Gradle builds at the same time (they corrupt each other's
build directory). `gradle.properties` already uses reduced heap settings.

Debug builds only: **Developer: test on sample photo** (runs the real pipeline on `app/src/debug/assets/testdata/*`)
and **Developer: avatar sliders**. `adb shell setprop debug.bodyscan.cam "yaw,pitch,zoom,targetFraction"` frames the
avatar for close-ups. The baked texture of the last avatar is written to
`/sdcard/Android/data/com.p2m.bodyscan/files/human_tex.png` in debug builds.

## Licences of the 3D assets (CC0 - free for commercial use)

| Asset | Source | Licence |
|---|---|---|
| `assets/human/human_mesh.bin`, `human_targets.bin` (MakeHuman base mesh, macro / measure targets, rig and skin weights) | MakeHuman community assets as shipped in [naver/anny](https://github.com/naver/anny) `src/anny/data/mpfb2` | **CC0 1.0** - MakeHuman re-released its base mesh and targets as CC0 in September 2020 ([FAQ](https://static.makehumancommunity.org/oldsite/faq/what_changed_regarding_the_license_in_2020.html)); the licence text is in `docs/third_party/MakeHuman_CC0_LICENSE.md` |
| MediaPipe models (`assets/models/*.task`, face landmarker) | Google MediaPipe | Apache 2.0 |

**Not used on purpose:** SMPL / SMPL-X / STAR (non-commercial or research-only) and Anny's optional "smplx" topology
(non-commercial). Do not add them without a commercial licence. Have your legal contact confirm the CC0 position before
shipping to a client.

## Re-baking the human assets

`tools/bake_human.py` converts the CC0 data into the two binary assets the app loads.

```
git clone --depth 1 https://github.com/naver/anny.git <some folder>
python tools/bake_human.py <some folder>/src/anny/data/mpfb2 app/src/main/assets/human
```

Needs Python 3 with numpy. It writes `human_mesh.bin` (body-only mesh, UVs, rig, skin weights, joint anchors) and
`human_targets.bin` (float16 per-vertex deltas for 84 targets). To add a target, add it in the script's `add(...)` list
and handle it in `human/HumanModel.kt` (`HumanBody.evaluate`).

## Project layout

| Folder | What |
|---|---|
| `vision/` | MediaPipe engine, smoothing, quality hints |
| `scan/` | scan state machine, stable-pose detector, frame store, view-model |
| `measure/` | silhouette measurement engine |
| `face/` | face capture, landmark mesh, face texture |
| `human/` | MakeHuman body model, fitter, skinning / posing, texture baker |
| `avatar/` | Filament rendering, stage, procedural fallback mannequin |
| `ui/` | Compose screens |
| `debug/` | debug-only photo test screen (gated by `BuildConfig.DEBUG`) |

See `docs/limitations.md` for what the demo does not do yet.
