# Known limitations

Be explicit with the client about these. The avatar is a **fitted parametric body with the person's own photos
projected on it**, not a photogrammetry or LiDAR scan.

## Accuracy
- Measurements come from a single-camera silhouette. They are approximate and **not yet validated against a tape
  measure** (see `docs/validation.md` for the protocol and the empty results table).
- Weight is typed in by the user and treated as exact; the three girths are estimated. When they disagree (for example
  65 kg typed for a person whose silhouette says waist 110 cm) the body follows the weight and the girths drift
  (waist 99 cm instead of 110 cm in the sample test). Entering the real weight gives a matching body.
- Very heavy bodies (about 100 kg and above) rely on an extrapolated "bulk" parameter; mass distribution between belly and
  hips is only roughly realistic.
- The model covers adults (the "young" age slice of MakeHuman). Children and elderly bodies are not modelled.

## Appearance
- **Hair** is a dark cap: no hair volume or hair hanging below the chin.
- Texture is **soft**: live frames are only about 640 px tall, so the body texture is blurry up close. The face is sharper
  because it comes from a separate close-up capture.
- Seams where the front, side and back photos meet can show as stair-steps; the neck / collar can show a flat band.
- Pale patches can appear where a hand overlapped a thigh in the photo.
- The legs keep MakeHuman's default stance; only the arms are posed to match the photo. Fingers are not individually posed.
- Clothing is paint on the body (there is no separate cloth mesh), so loose clothing is shown as body shape.
- Nothing is inferred for hidden surfaces: the top of the head, the soles and the inner thighs are filled from neighbouring
  pixels or a flat colour.

## Capture
- The whole-body check (head and feet inside the frame) is covered by unit tests, but it has **not been exercised with a
  real person at 2-3 m** on the device. It also needs decent, even lighting.
- The back-camera scan starts and shows the live feed; a full back-camera scan with a person has not been repeated since
  the whole-body check was added.
- A person must stay in one pose for each step; two people in frame are not supported.

## Platform
- Tested on one device (Samsung Galaxy S25, Android 17). The pose model runs on the **CPU delegate** because the GPU
  delegate returned corrupted masks on that device; expect lower frame rates on slow phones (the lite pose model is used
  automatically below 12 FPS).
- The debug APK is large (about 110 MB: models + human assets). Release builds are unsigned; the Samsung 16 KB page-size
  alignment warning is still open.
- First scan after a cold start is slower while the models load.

## Privacy
- Photos, masks, the face texture and the baked body texture exist in memory only and are cleared when leaving the Result
  screen or starting a new scan. Nothing is written to disk in release builds (debug builds write `human_tex.png` for
  inspection).
