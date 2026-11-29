"""Desktop MediaPipe dump for the JVM bake harness (RealPhotoBakeHarness).

Usage:
  python tools/dump_pose.py <out_set_dir> <view>=<image> [<view>=<image> ...] [--crop view=x0,y0,x1,y1] [--face <image>]

view is one of: front, back, sideA.  Writes <out_set_dir>/<view>.bin (and face.bin when --face is given).
.bin layout (little endian): int w, int h, w*h int ARGB, w*h float person probability,
33*4 float image landmarks (x,y,z,visibility), 33*4 float world landmarks.
face.bin: int w, int h, int nLandmarks, w*h int ARGB, nLandmarks*3 float xyz (normalised).
Crops (pixel box on the EXIF-corrected image) are for multi-view character sheets.
"""
import os, struct, sys
import numpy as np
from PIL import Image, ImageOps
import mediapipe as mp
from mediapipe.tasks import python as mpp
from mediapipe.tasks.python import vision

MODELS = os.path.join(os.path.dirname(__file__), "..", "app", "src", "main", "assets", "models")
MAX_SIDE = 1280  # the app analyses downscaled frames; keep the same order of magnitude


FIT = 1.0  # <1 shrinks the photo onto a larger canvas so a head/feet touching the frame edge still counts as "whole body"


def load_image(path, crop=None):
    im = ImageOps.exif_transpose(Image.open(path)).convert("RGB")
    if crop:
        im = im.crop(crop)
    s = MAX_SIDE / max(im.size)
    if s < 1:
        im = im.resize((round(im.width * s), round(im.height * s)), Image.LANCZOS)
    if FIT < 1.0 and not crop:
        a = np.array(im)
        fill = np.median(np.concatenate([a[:, :6].reshape(-1, 3), a[:, -6:].reshape(-1, 3)]), axis=0).astype(np.uint8)
        canvas = Image.new("RGB", im.size, tuple(int(c) for c in fill))
        small = im.resize((round(im.width * FIT), round(im.height * FIT)), Image.LANCZOS)
        canvas.paste(small, ((im.width - small.width) // 2, (im.height - small.height) // 2))
        im = canvas
    return im


def to_mp(im):
    return mp.Image(image_format=mp.ImageFormat.SRGB, data=np.ascontiguousarray(np.array(im)))


def argb(im):
    a = np.array(im, dtype=np.uint32)
    return (0xFF000000 | (a[..., 0] << 16) | (a[..., 1] << 8) | a[..., 2]).astype("<u4")


def dump_pose(im, out_path):
    opts = vision.PoseLandmarkerOptions(
        base_options=mpp.BaseOptions(model_asset_path=os.path.join(MODELS, "pose_landmarker_full.task")),
        running_mode=vision.RunningMode.IMAGE, output_segmentation_masks=True, num_poses=1)
    with vision.PoseLandmarker.create_from_options(opts) as lm:
        r = lm.detect(to_mp(im))
    if not r.pose_landmarks:
        raise SystemExit(f"no pose found for {out_path}")
    w, h = im.size
    prob = r.segmentation_masks[0].numpy_view().astype("<f4").reshape(h, w)
    img = [(p.x, p.y, p.z, p.visibility) for p in r.pose_landmarks[0]]
    wld = [(p.x, p.y, p.z, p.visibility) for p in r.pose_world_landmarks[0]]
    with open(out_path, "wb") as f:
        f.write(struct.pack("<ii", w, h))
        f.write(argb(im).tobytes())
        f.write(prob.tobytes())
        f.write(np.array(img, dtype="<f4").tobytes())
        f.write(np.array(wld, dtype="<f4").tobytes())
    print("pose", out_path, w, h, "vis nose/shoulders", round(img[0][3], 2), round(img[11][3], 2))


def dump_face(im, out_path):
    opts = vision.FaceLandmarkerOptions(
        base_options=mpp.BaseOptions(model_asset_path=os.path.join(MODELS, "face_landmarker.task")),
        running_mode=vision.RunningMode.IMAGE, num_faces=1)
    with vision.FaceLandmarker.create_from_options(opts) as lm:
        r = lm.detect(to_mp(im))
    if not r.face_landmarks:
        print("no face found for", out_path); return
    w, h = im.size
    pts = r.face_landmarks[0]
    with open(out_path, "wb") as f:
        f.write(struct.pack("<iii", w, h, len(pts)))
        f.write(argb(im).tobytes())
        f.write(np.array([(p.x, p.y, p.z) for p in pts], dtype="<f4").tobytes())
    print("face", out_path, w, h, len(pts))


def main(argv):
    global FIT
    out = argv[0]; os.makedirs(out, exist_ok=True)
    crops, views, face = {}, {}, None
    i = 1
    while i < len(argv):
        a = argv[i]
        if a == "--crop":
            k, v = argv[i + 1].split("="); crops[k] = tuple(int(t) for t in v.split(",")); i += 2
        elif a == "--face":
            face = argv[i + 1]; i += 2
        elif a == "--fit":
            FIT = float(argv[i + 1]); i += 2
        else:
            k, v = a.split("=", 1); views[k] = v; i += 1
    for k, path in views.items():
        dump_pose(load_image(path, crops.get(k)), os.path.join(out, k + ".bin"))
    if face:
        FIT = 1.0  # the face still always uses the full-resolution photo
        dump_face(load_image(face, crops.get("face")), os.path.join(out, "face.bin"))


if __name__ == "__main__":
    main(sys.argv[1:])
