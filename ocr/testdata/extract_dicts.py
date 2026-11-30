"""從辨識模型的 metadata 抽出字典（Java 版 onnxruntime 讀 metadata 會弄壞表情符號等 4 位元組字元）。"""
import glob
import os
import sys

import onnxruntime as ort

models, assets = sys.argv[1], sys.argv[2]
os.makedirs(assets, exist_ok=True)
for f in glob.glob(os.path.join(models, "*rec*.onnx")):
    d = ort.InferenceSession(f).get_modelmeta().custom_metadata_map["character"].splitlines()
    for out in (f + ".dict.txt", os.path.join(assets, os.path.basename(f) + ".dict.txt")):
        with open(out, "w", encoding="utf-8", newline="\n") as fh:
            fh.write("\n".join(d))
    print(os.path.basename(f), len(d))
