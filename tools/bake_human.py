"""
Bakes the CC0 MakeHuman base mesh + macro/measure targets (as shipped in naver/anny `data/mpfb2`, CC0 1.0)
into two compact binary assets for the Android app:

  human_mesh.bin    body-only mesh (render vertices, UV seams already split), metres, y up, +z = front
  human_targets.bin named per-vertex float16 deltas (metres) for the macro + measure targets

Usage:  python bake_human.py <mpfb2_data_dir> <out_dir>
Licence of inputs: CC0 1.0 (MakeHuman assets re-released 2020-09). No SMPL / non-commercial data is used.
"""
import gzip, json, struct, sys, os
import numpy as np

SRC, OUT = sys.argv[1], sys.argv[2]
DM = 0.1  # MakeHuman units are decimetres

# ---------------------------------------------------------------- base mesh (group "body" only)
verts, uvs, body_faces, cur = [], [], [], None
for line in open(os.path.join(SRC, "3dobjs", "base.obj"), encoding="utf8"):
    if line.startswith("v "):
        verts.append([float(t) for t in line.split()[1:4]])
    elif line.startswith("vt "):
        uvs.append([float(t) for t in line.split()[1:3]])
    elif line.startswith("g "):
        cur = line.split()[1]
    elif line.startswith("f ") and cur == "body":
        body_faces.append([tuple(int(i) - 1 for i in tok.split("/")[:2]) for tok in line.split()[1:]])
verts = np.array(verts, dtype=np.float64)
uvs = np.array(uvs, dtype=np.float64)

render_index, src_of, tris, uv_out = {}, [], [], []
def rv(vi, ti):
    key = (vi, ti)
    if key not in render_index:
        render_index[key] = len(src_of)
        src_of.append(vi)
        uv_out.append(uvs[ti])
    return render_index[key]
for f in body_faces:
    ids = [rv(v, t) for v, t in f]
    for k in range(1, len(ids) - 1):          # triangulate quads / n-gons as a fan
        tris.append((ids[0], ids[k], ids[k + 1]))
src_of = np.array(src_of)
tris = np.array(tris, dtype=np.uint32)
uv_out = np.array(uv_out, dtype=np.float32)
print("render verts", len(src_of), "tris", len(tris))

# ---------------------------------------------------------------- rig anchors (joint positions that morph with the body)
groups = json.load(open(os.path.join(SRC, "mesh_metadata", "basemesh_vertex_groups.json")))
def group_ids(name):
    out = []
    for a, b in groups[name]:
        out.extend(range(a, b + 1))
    return out
rig = json.load(open(os.path.join(SRC, "rigs", "standard", "rig.default.json")))
anchor_key, anchor_ids = {}, []
def anchor_of(spec):
    if spec["strategy"] == "CUBE": ids = group_ids(spec["cube_name"])
    elif spec["strategy"] == "VERTEX": ids = [spec["vertex_index"]]
    else: ids = spec["vertex_indices"]
    key = tuple(sorted(ids))
    if key not in anchor_key:
        anchor_key[key] = len(anchor_ids); anchor_ids.append(list(key))
    return anchor_key[key]
bone_names = sorted(rig, key=lambda n: (rig[n]["parent"] != "", n))   # parents resolved by name later
bone_names = list(rig)
order, seen = [], set()
def visit(n):
    if n in seen or n == "": return
    visit(rig[n]["parent"]); seen.add(n); order.append(n)
for n in rig: visit(n)
bone_index = {n: i for i, n in enumerate(order)}
bones = [(n, bone_index.get(rig[n]["parent"], -1), anchor_of(rig[n]["head"]), anchor_of(rig[n]["tail"])) for n in order]
N_ANCHOR = len(anchor_ids)
print("bones", len(bones), "anchors", N_ANCHOR)

def to_render(delta_full):  # (nBase,3) -> (nRender + nAnchors, 3)
    rows = [delta_full[src_of]]
    rows.append(np.array([delta_full[ids].mean(axis=0) for ids in anchor_ids]))
    return np.concatenate(rows)

anchor_base = np.array([verts[ids].mean(axis=0) for ids in anchor_ids]) * DM
base = verts[src_of] * DM

# skin weights (top 4 bones per render vertex, normalised)
wts = json.load(open(os.path.join(SRC, "rigs", "standard", "weights.default.json")))["weights"]
per_vertex = {}
for bn, lst in wts.items():
    if bn not in bone_index: continue
    for vid, w in lst:
        if vid < 13380 and w > 1e-4: per_vertex.setdefault(vid, []).append((w, bone_index[bn]))
skin_idx = np.zeros((len(src_of), 4), dtype=np.uint8); skin_w = np.zeros((len(src_of), 4), dtype=np.float32)
for r, vid in enumerate(src_of):
    lst = sorted(per_vertex.get(int(vid), [(1.0, bone_index.get("root", 0))]), reverse=True)[:4]
    tot = sum(w for w, _ in lst)
    for k, (w, b) in enumerate(lst): skin_idx[r, k] = b; skin_w[r, k] = w / tot
# ---------------------------------------------------------------- targets
def load_target(rel):
    path = os.path.join(SRC, "targets", rel + ".target.gz")
    d = np.zeros((len(verts), 3))
    with gzip.open(path, "rt") as fh:
        for line in fh:
            p = line.split()
            if len(p) == 4 and not line.startswith("#"):
                d[int(p[0])] = [float(p[1]), float(p[2]), float(p[3])]
    return d

names, blobs = [], []
def add(name, rel):
    d = to_render(load_target(rel)) * DM
    names.append(name)
    blobs.append(d.astype(np.float16))

AGE = "young"
for g in ("female", "male"):
    for m in ("minmuscle", "averagemuscle", "maxmuscle"):
        for w in ("minweight", "averageweight", "maxweight"):
            add(f"U/{g}/{m}/{w}", f"macrodetails/universal-{g}-{AGE}-{m}-{w}")
for r in ("african", "asian", "caucasian"):
    for g in ("female", "male"):
        add(f"R/{r}/{g}", f"macrodetails/{r}-{g}-{AGE}")
for g in ("female", "male"):
    for m in ("minmuscle", "averagemuscle", "maxmuscle"):
        for w in ("minweight", "averageweight", "maxweight"):
            for h in ("minheight", "maxheight"):
                add(f"H/{g}/{m}/{w}/{h}", f"macrodetails/height/{g}-{AGE}-{m}-{w}-{h}")
# independent measurement / shape targets (decr = -1 .. incr = +1)
for key, rel in {
    "waist": "torso/measure-waist-circ", "hips": "torso/measure-hips-circ", "bust": "torso/measure-bust-circ",
    "underbust": "torso/measure-underbust-circ", "shoulder": "torso/measure-shoulder-dist",
    "torsodepth": "torso/torso-scale-depth", "torsowidth": "torso/torso-scale-horiz",
    "torsovert": "torso/torso-scale-vert", "vshape": "torso/torso-vshape",
    "belly": "stomach/stomach-pregnant", "hipdepth": "hip/hip-scale-depth", "hipwidth": "hip/hip-scale-horiz",
}.items():
    for sign in ("decr", "incr"):
        try:
            add(f"M/{key}/{sign}", f"{rel}-{sign}")
        except FileNotFoundError:
            print("missing", rel, sign)

with open(os.path.join(OUT, "human_mesh.bin"), "wb") as f:
    f.write(b"HMSH")
    f.write(struct.pack("<ii", len(src_of), len(tris)))
    f.write(base.astype("<f4").tobytes())
    f.write(uv_out.astype("<f4").tobytes())
    f.write(tris.astype("<i4").tobytes())
    f.write(struct.pack("<i", N_ANCHOR))
    f.write(anchor_base.astype("<f4").tobytes())
    f.write(struct.pack("<i", len(bones)))
    for n, parent, h, t in bones:
        b = n.encode(); f.write(struct.pack("<H", len(b)) + b + struct.pack("<iii", parent, h, t))
    f.write(skin_idx.tobytes())
    f.write(skin_w.astype("<f4").tobytes())
with open(os.path.join(OUT, "human_targets.bin"), "wb") as f:
    f.write(b"HTGT")
    f.write(struct.pack("<ii", len(names), len(src_of) + N_ANCHOR))
    for n in names:
        b = n.encode()
        f.write(struct.pack("<H", len(b)) + b)
    for d in blobs:
        f.write(d.astype("<f2").tobytes())
print("targets", len(names), "bytes", sum(d.nbytes for d in blobs))
print("base height m:", base[:, 1].max() - base[:, 1].min(), "x", base[:, 0].min(), base[:, 0].max(), "z", base[:, 2].min(), base[:, 2].max())
