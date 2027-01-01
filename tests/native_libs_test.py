#!/usr/bin/env python3
"""APK native-lib packaging gate.

IJK GSY threw UnsatisfiedLinkError on Ahmed's box in
v0.9.167 with no detail shown. Whatever the device-side
cause, packaging must be provably right before signing:
every packaged ABI carries the full IJK set plus
Exo FFmpeg-audio libffmpegJNI, each .so's ELF machine
matches its ABI
directory, and every DT_NEEDED is either packaged in the
same ABI directory or a known Android system library.
A missing/misplaced/wrong-ABI .so fails the build here
instead of on the device.

Run: python3 tests/native_libs_test.py <apk>
Wired into build.sh on the unsigned APK and again on the
signed APK (what ships), plus dex/size gates below.
"""
import struct
import sys
import zipfile

ABIS = {"arm64-v8a": 183, "armeabi-v7a": 40}  # e_machine
REQUIRED = [
    "libijkffmpeg.so", "libijksdl.so", "libijkplayer.so",
    "libffmpegJNI.so",
]
FORBIDDEN = []
SYSTEM = {
    "libandroid.so", "libc.so", "libdl.so", "libm.so",
    "liblog.so", "libz.so", "libOpenSLES.so", "libEGL.so",
    "libGLESv2.so", "libmediandk.so", "libnativewindow.so",
    "libjnigraphics.so", "libvulkan.so", "libaaudio.so",
}

passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
    else:
        failed += 1
        print(f"FAIL: {name} {detail}")


def dt_needed(data):
    """DT_NEEDED sonames from an ELF32/64 shared object."""
    is64 = data[4] == 2
    le = data[5] == 1
    en = "<" if le else ">"
    if is64:
        phoff = struct.unpack_from(en + "Q", data, 32)[0]
        phentsize, phnum = struct.unpack_from(
            en + "HH", data, 54)
    else:
        phoff = struct.unpack_from(en + "I", data, 28)[0]
        phentsize, phnum = struct.unpack_from(
            en + "HH", data, 42)
    loads, dynamic = [], None
    for i in range(phnum):
        off = phoff + i * phentsize
        p_type = struct.unpack_from(en + "I", data, off)[0]
        if is64:
            p_offset, p_vaddr, _, p_filesz = \
                struct.unpack_from(en + "QQQQ", data, off + 8)
        else:
            p_offset, p_vaddr, _, p_filesz = \
                struct.unpack_from(en + "IIII", data, off + 4)
        if p_type == 1:  # PT_LOAD
            loads.append((p_vaddr, p_offset, p_filesz))
        elif p_type == 2:  # PT_DYNAMIC
            dynamic = (p_offset, p_filesz)
    if dynamic is None:
        return []
    dyn_off, dyn_size = dynamic
    step = 16 if is64 else 8
    fmt = en + ("qQ" if is64 else "iI")
    needed_off, strtab_addr = [], None
    for off in range(dyn_off, dyn_off + dyn_size, step):
        tag, val = struct.unpack_from(fmt, data, off)
        if tag == 0:
            break
        if tag == 1:  # DT_NEEDED
            needed_off.append(val)
        elif tag == 5:  # DT_STRTAB
            strtab_addr = val
    if strtab_addr is None:
        return []
    strtab = None
    for vaddr, offset, filesz in loads:
        if vaddr <= strtab_addr < vaddr + filesz:
            strtab = offset + (strtab_addr - vaddr)
            break
    if strtab is None:
        return []
    out = []
    for o in needed_off:
        end = data.index(b"\0", strtab + o)
        out.append(data[strtab + o:end].decode())
    return out


def main():
    apk = sys.argv[1] if len(sys.argv) > 1 else \
        "build/unsigned.apk"
    import os
    size = os.path.getsize(apk)
    # Updater rejects downloads >60 MB; a tiny APK means dex
    # or native libs were lost in packaging.
    check("APK size 1MB..60MB (updater MAX_APK)",
          1024 * 1024 < size <= 60 * 1024 * 1024, str(size))
    with zipfile.ZipFile(apk) as z:
        names = set(z.namelist())
        check("classes.dex present", "classes.dex" in names)
        dex = b"".join(z.read(n) for n in names
                        if n.startswith("classes")
                        and n.endswith(".dex"))
        check("no Media3 in dex", b"Landroidx/media3/" not in dex)
        check("Exo in dex",
              b"Lcom/google/android/exoplayer2/ExoPlayer;" in dex)
        check("Exo R$string in dex",
              b"Lcom/google/android/exoplayer2/core/R$string;" in dex)
        check("IJK in dex",
              b"Ltv/danmaku/ijk/media/player/IjkMediaPlayer;" in dex)
        check("Exo FFmpeg renderer in dex",
              b"Lcom/google/android/exoplayer2/ext/ffmpeg/"
              b"FfmpegAudioRenderer;" in dex)
        check("no x86 native libs",
              not any(n.startswith(("lib/x86/", "lib/x86_64/"))
                      for n in names),
              str(sorted(n for n in names
                         if n.startswith("lib/x86"))))
        check("only arm64 + armv7 lib dirs",
              {n.split("/")[1] for n in names
               if n.startswith("lib/") and n.endswith(".so")}
              == set(ABIS))
        for abi, machine in ABIS.items():
            prefix = f"lib/{abi}/"
            packaged = {n[len(prefix):] for n in names
                        if n.startswith(prefix)
                        and n.endswith(".so")}
            for req in REQUIRED:
                check(f"{abi} has {req}", req in packaged)
            for bad in FORBIDDEN:
                check(f"{abi} no {bad}", bad not in packaged)
            for lib in sorted(packaged):
                data = z.read(prefix + lib)
                check(f"{abi}/{lib} ELF",
                      data[:4] == b"\x7fELF")
                e_machine = struct.unpack_from(
                    "<H", data, 18)[0]
                check(f"{abi}/{lib} machine",
                      e_machine == machine,
                      f"e_machine={e_machine}")
                for need in dt_needed(data):
                    check(f"{abi}/{lib} needs {need}",
                          need in packaged
                          or need in SYSTEM)
    print(f"native libs: {passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
