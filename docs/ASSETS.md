
## Face (face agent)
| Asset | Source | Licence |
|---|---|---|
| `assets/models/face_landmarker.task` (float16, 478 landmarks + blendshapes) | https://storage.googleapis.com/mediapipe-models/face_landmarker/face_landmarker/float16/1/face_landmarker.task | Apache-2.0 (MediaPipe) |
| `assets/face/canonical_face.bin` (468 canonical UVs + 898 triangles, derived) | https://raw.githubusercontent.com/google-ai-edge/mediapipe/master/mediapipe/modules/face_geometry/data/canonical_face_model.obj (repo LICENSE: Apache-2.0, https://github.com/google-ai-edge/mediapipe/blob/master/LICENSE) | Apache-2.0 |

`canonical_face.bin` format (big-endian): int32 vertexCount(468), int32 triCount(898), vertexCount x (float32 u, float32 v) with OBJ convention (v up), then vertexCount x (float32 x,y,z) canonical positions in cm (y up, +z toward viewer),
triCount x (uint16 a, b, c). The OBJ uses different v/vt index numbering; the vt for each vertex was resolved through the face records
(consistent for all 468 vertices). Only the first 468 of the 478 landmarks (without irises) are meshed.

## Vision models (vision agent) — `app/src/main/assets/models/`
All downloaded from `storage.googleapis.com/mediapipe-models/...` (Google MediaPipe, Apache License 2.0). Bundled; no runtime network.
| File | Size | URL |
|---|---|---|
| `pose_landmarker_full.task` | ~9.4 MB | https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_full/float16/latest/pose_landmarker_full.task |
| `pose_landmarker_lite.task` (auto fallback when FPS < 12) | ~5.8 MB | https://storage.googleapis.com/mediapipe-models/pose_landmarker/pose_landmarker_lite/float16/latest/pose_landmarker_lite.task |
| `selfie_multiclass_256x256.tflite` (0 bg, 1 hair, 2 body-skin, 3 face-skin, 4 clothes, 5 others) | ~16.4 MB | https://storage.googleapis.com/mediapipe-models/image_segmenter/selfie_multiclass_256x256/float32/latest/selfie_multiclass_256x256.tflite |
