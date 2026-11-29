# Measurement validation (tape measure vs. app)

Goal (plan, Phase 3): chest / waist / hip within about +-5 cm of a tape measure on 3-5 volunteers. Values shown in the
app are approximate. Fill the table below on real volunteers, then tune `ScanConfig.measurementCorrection`.

## Protocol
- Volunteer in fitted clothes, standing on the floor mark, arms in a relaxed A-pose, 2-3 m from the phone, front camera.
- Tape measure (same person measures everyone), relaxed breath out: chest = fullest part at nipple line, waist = narrowest
  point / navel level, hip = fullest part of the buttocks, thigh = 1/3 of the way from hip joint to knee (the app's thigh
  row is 40 % of hip->knee), inseam = crotch to floor, shoulder = acromion to acromion across the back.
- Run the scan, read the numbers from the Result card (or the dev sliders screen).

## Results (to be filled in by a human)

| # | Height (cm) | Weight (kg) | Clothing | Chest tape | Chest app | Waist tape | Waist app | Hip tape | Hip app | Thigh tape | Thigh app | Shoulder tape | Shoulder app | Inseam tape | Inseam app | Confidence | Notes |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| 1 | | | | | | | | | | | | | | | | | |
| 2 | | | | | | | | | | | | | | | | | |
| 3 | | | | | | | | | | | | | | | | | |
| 4 | | | | | | | | | | | | | | | | | |
| 5 | | | | | | | | | | | | | | | | | |

Per level: error = app - tape; suggested correction = mean(tape / app). Enter it in `MeasurementCorrection`
(`chest`, `waist`, `hip`, `thigh`, `shoulder`; default 1.0) once at least 3 volunteers agree on the bias direction.

## Config knobs to tune (all in `core/ScanConfig.kt` unless noted)
- `measurementCorrection` - per-level multiplier applied last (after the BMI factor).
- `chestRowRatio` (0.28) and `waistRowRatio` (0.62) - fraction of shoulder->hip distance below the shoulders.
- `minLandmarkVisibility` (0.6) - frames with weaker required landmarks are rejected.
- In `measure/` (constants, not yet config): `FrameAnalyzer.CHEST_WIDTH_BOUND` / `WAIST_WIDTH_BOUND` / `HIP_WIDTH_BOUND`
  (arm-exclusion clamps relative to shoulder / hip joint distance), `HIP_ROW_OFFSET`, `THIGH_ROW_RATIO`,
  `ANKLE_NOSE_RATIO` (0.885), `SCALE_TOLERANCE` / `LANDMARK_HEIGHT_TOLERANCE` (frame rejection),
  `MeasurementEngine.RATIO_*` (depth/width ratios used when the side step is missing), `MIN_FRONTAL_FRAMES`,
  `MIN_CONFIDENCE`, and `Circumference.bodyMassFactor` (0.25 % per BMI point, clamped 0.97..1.03).
- Colours: `ColorSampler.TRIM_LOW/TRIM_HIGH` (lightness trim, 20..80 %), `PATTERN_SPREAD` (dominant-colour switch).

## Synthetic replay check
`app/src/test/.../measure/MeasurementEngineTest.kt` renders parametric people (`SyntheticPerson`) and asserts
chest/waist/hip/thigh within +-5 cm and colours within Lab dE 8. Passing there only proves the geometry pipeline is
self-consistent; real-world bias (loose clothing, hair, posture) must come from the table above.
