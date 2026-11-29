# Module contracts (read this first if you are a parallel agent)

Project: `d:\MyFiles\p2m-solutions\Demo\BodyScanDemo`, package `com.p2m.bodyscan`. Source of truth for requirements:
`..\MattressKiosk3D_Demo_Build_Plan.md`. Foundation (Gradle, Hilt, theme/DesignTokens, shared models) is done and builds.

## Shared files (DO NOT edit; if you need a change, make a minimal additive edit and say so in your report)
`core/ScanConfig.kt`, `core/ScanData.kt`, `measure/Models.kt`, `avatar/AvatarParams.kt`, `vision/PoseModels.kt`,
`vision/VisionSource.kt`, `camera/StillCapturer.kt`, `ui/theme/*`, `gradle/libs.versions.toml`, `app/build.gradle.kts`
(adding a dependency is OK: append only, no version changes of existing ones).

## Conventions
- Front camera is used (person stands 2-3 m from the phone and watches the screen).
- ALL 2D data (`PoseFrame.image`, `PersonMask`, `CategoryFrame`) is in **display space**: upright and mirrored like the
  preview, so overlays drawn on the preview need no flipping. `PoseFrame.world` is raw (NOT mirrored; real anatomy:
  `L_*` landmarks are the person's left). Angle math uses world landmarks only.
- No hardcoded user-visible strings (put in `res/values/strings.xml` — **prefix your strings with your module name**, e.g.
  `scan_`, `pos_`, `res_`, `face_`, to avoid merge collisions; append to the file with Edit, do not rewrite it).
  No hardcoded colours: use `DesignTokens` (you may add tokens by appending).
- Pure math in small pure-Kotlin functions (no android.* imports) with JVM unit tests in `app/src/test/java/com/p2m/bodyscan/...`.
- Memory only: nothing saved or uploaded. No network calls at runtime. No analytics.
- Hilt for DI. Each module exposes a Hilt `@Module` in its own package if it needs bindings
  (`@InstallIn(SingletonComponent::class)`); name it `<Module>Module`.
- Do NOT touch `ui/AppRoot.kt`, `MainActivity.kt`, `AndroidManifest.xml` (the integrator owns navigation and the Start screen).
  Expose screens as composables with explicit callback params (see below).
- Build/verify: `./gradlew.bat :app:compileDebugKotlin --console=plain` and
  `./gradlew.bat :app:testDebugUnitTest --console=plain` from the project dir (Git Bash or PowerShell). Several agents
  edit the repo at the same time: only fix compile errors in YOUR files; if errors are in someone else's files, wait
  ~60 s and retry (they are mid-edit). Never run `gradlew clean`. Never reformat/rename files you don't own.
- Models/assets go to `app/src/main/assets/models/` (the vision agent adds pose + segmenter, the face agent adds face landmarker).
  Download from the official MediaPipe storage URLs (storage.googleapis.com/mediapipe-models/...) and verify the file is
  non-trivial in size. Record URL + licence in `docs/ASSETS.md` (append your section).
- There is no phone attached: you cannot run the app. Be extra careful with API usage; check the real library
  jars/AARs in the Gradle cache (`~/.gradle/caches/modules-2/files-2.1/...`) or official docs for exact signatures
  rather than guessing from memory.

## Ownership and public surface
| Package | Owner | Public surface other modules rely on |
|---|---|---|
| `camera/`, `vision/` | **vision agent** | `VisionSource` (Hilt-bindable singleton `VisionEngine`), `StillCapturer` impl, composable `CameraPreviewHost(...)` (binds CameraX lifecycle, front camera, Preview + ImageAnalysis + ImageCapture, feeds VisionEngine), `QualityChecker`, `PositionScreen(onReady: () -> Unit, onCancel: () -> Unit)` with its ViewModel |
| `scan/` + `ui/scan/` | **scan agent** | `ScanScreen(request: ScanRequest, onFinished: (ScanOutcome) -> Unit, onCancelled: () -> Unit, onFailed: (String) -> Unit, faceStep: @Composable (onDone: (FaceAsset?) -> Unit) -> Unit)` + `ScanViewModel`; pure `ScanStateMachine`, `AngleMath`, `OneEuroFilter` is in vision (vision agent) — scan agent must not duplicate it |
| `measure/` | **measure agent** | `MeasurementEngine.compute(capture: ScanCapture): Result<MeasurementResult>` (pure Kotlin, Hilt-injectable class), `ColorSampler`, `Circumference`, replay fixture |
| `avatar/`, `ui/result/` | **avatar agent** | `AvatarViewer(params: AvatarParams, modifier)`, `ProcessingScreen()`, `ResultScreen(outcome: ScanOutcome, onScanAgain: () -> Unit)`, `DevSlidersScreen(onClose)` (debug builds), `SamplePeople`, face mesh/plate rendering from `FaceAsset` (Filament runtime mesh) |
| `face/` | **face agent** | `FaceStep(stillCapturer: StillCapturer, vision: VisionSource, config: FaceConfig, onDone: (FaceAsset?) -> Unit)` composable, `FaceQualityGate` (pure), `FaceTextureBuilder`, `FacePipeline` (landmarks → `FaceAsset`), generic-face fallback |

`ScanOutcome(result, face)` flows: ScanScreen → integrator → Processing → Result.
The integrator (main agent) writes `ui/start/StartScreen`, `ui/AppRoot.kt` navigation, permission flow, and wires everything.
