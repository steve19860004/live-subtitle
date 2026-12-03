"""Google Play 要求 64 位元原生函式庫支援 16KB 記憶體分頁：檢查 APK／AAB 裡每個 .so 的 LOAD 區段對齊 ≥ 16KB。"""
import struct
import sys
import zipfile

bad = []
for path in sys.argv[1:]:
    with zipfile.ZipFile(path) as z:
        for n in z.namelist():
            if not n.endswith(".so") or "arm64" not in n:
                continue
            d = z.read(n)
            if d[:4] != b"\x7fELF" or d[4] != 2:
                continue
            phoff = struct.unpack_from("<Q", d, 0x20)[0]
            phentsize, phnum = struct.unpack_from("<HH", d, 0x36)
            aligns = [struct.unpack_from("<Q", d, phoff + i * phentsize + 0x30)[0]
                      for i in range(phnum) if struct.unpack_from("<I", d, phoff + i * phentsize)[0] == 1]
            ok = all(a >= 0x4000 for a in aligns)
            print(("OK  " if ok else "BAD ") + n, [hex(a) for a in aligns])
            if not ok:
                bad.append(n)
if bad:
    print("::warning::這些原生函式庫不是 16KB 對齊，Google Play 會擋：" + ", ".join(bad))
    sys.exit(1)
print("16KB 對齊檢查通過")
