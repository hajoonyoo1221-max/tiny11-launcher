#!/usr/bin/env python3
"""
get_qemu.py - Tiny11Android 프로젝트에 QEMU(arm64 안드로이드용)를 넣어 주는 스크립트

하는 일
  1. Termux 저장소에서 qemu-system-x86-64-headless 와 의존 패키지(.deb)를 받습니다.
  2. qemu-system-x86_64 실행 파일 -> app/src/main/jniLibs/arm64-v8a/libqemu.so
     필요한 .so 라이브러리     -> app/src/main/jniLibs/arm64-v8a/
     펌웨어(bios, vgabios, rom, keymaps) -> app/src/main/assets/qemu/
  3. 안드로이드 앱에 넣을 수 있도록 라이브러리 이름(libz.so.1 -> libz1.so 등)을
     바꾸고, 파일 안의 참조(NEEDED/SONAME)도 같이 고칩니다.

사용법 (Windows, 프로젝트 맨 바깥 폴더에서)
  cd C:\\dev\\Tiny11Android
  python get_qemu.py

필요한 것: Python 3.8 이상 (추가 패키지 없음), 인터넷 연결, 여유 공간 약 1GB
"""
import io
import lzma
import os
import re
import shutil
import struct
import sys
import tarfile
import urllib.request
import gzip

MIRRORS = [
    "https://packages-cf.termux.dev/apt/termux-main",
    "https://packages.termux.dev/apt/termux-main",
    "https://grimler.se/termux-packages-24",
    "https://mirrors.tuna.tsinghua.edu.cn/termux/apt/termux-main",
    "https://mirror.mwt.me/termux/main",
]
ROOT_PKG = "qemu-system-x86-64-headless"
QEMU_BIN = "bin/qemu-system-x86_64"
ARCH = "aarch64"

# 안드로이드 시스템에 이미 있는 라이브러리 (앱에 넣지 않음)
SYSTEM_LIBS = {
    "libc.so", "libm.so", "libdl.so", "liblog.so", "libandroid.so",
    "libEGL.so", "libGLESv1_CM.so", "libGLESv2.so", "libGLESv3.so",
    "libvulkan.so", "libOpenSLES.so", "libaaudio.so", "libmediandk.so",
    "libjnigraphics.so", "libnativewindow.so", "libsync.so",
}

# 펌웨어 중 앱에 넣을 것 (share/qemu 기준)
FIRMWARE_RE = re.compile(
    r"^(bios.*\.bin|vgabios.*\.bin|kvmvapic\.bin|linuxboot.*\.bin|multiboot.*\.bin"
    r"|pvh\.bin|qboot\.rom|efi-.*\.rom|pxe-.*\.rom|keymaps/.*)$"
)

PREFIX = "data/data/com.termux/files/usr/"
CACHE = os.path.join(".qemu_download")


def log(msg):
    print(msg, flush=True)


def fail(msg):
    print("\n[오류] " + msg, file=sys.stderr, flush=True)
    sys.exit(1)


# ---------------------------------------------------------------- download
def http_get(url, dest=None):
    req = urllib.request.Request(url, headers={"User-Agent": "get_qemu.py"})
    with urllib.request.urlopen(req, timeout=60) as r:
        if dest is None:
            return r.read()
        total = int(r.headers.get("Content-Length") or 0)
        done = 0
        tmp = dest + ".part"
        with open(tmp, "wb") as f:
            while True:
                chunk = r.read(1 << 16)
                if not chunk:
                    break
                f.write(chunk)
                done += len(chunk)
                if total:
                    print("\r    %5.1f%%  %.1f MB" % (done * 100 / total, done / 1e6), end="", flush=True)
        print("", flush=True)
        os.replace(tmp, dest)


def load_index():
    last = None
    for m in MIRRORS:
        base = "%s/dists/stable/main/binary-%s/" % (m, ARCH)
        for name, dec in (("Packages", None), ("Packages.xz", lzma.decompress), ("Packages.gz", gzip.decompress)):
            try:
                log("패키지 목록 받는 중: " + base + name)
                data = http_get(base + name)
                if dec:
                    data = dec(data)
                return m, parse_index(data.decode("utf-8", "replace"))
            except Exception as e:  # noqa
                last = e
    fail("Termux 저장소에 접속하지 못했습니다. 인터넷 연결을 확인하세요. (%s)" % last)


def parse_index(text):
    pkgs = {}
    provides = {}
    for block in text.split("\n\n"):
        fields = {}
        key = None
        for line in block.splitlines():
            if line.startswith((" ", "\t")) and key:
                fields[key] += " " + line.strip()
            elif ":" in line:
                key, val = line.split(":", 1)
                fields[key] = val.strip()
        if "Package" in fields:
            pkgs[fields["Package"]] = fields
            for p in split_deps(fields.get("Provides", "")):
                provides.setdefault(p[0], fields["Package"])
    return {"pkgs": pkgs, "provides": provides}


def split_deps(s):
    out = []
    for part in s.split(","):
        part = part.strip()
        if not part:
            continue
        alts = [re.sub(r"\s*\(.*?\)", "", a).strip() for a in part.split("|")]
        out.append(alts)
    return out


def resolve(index, root):
    pkgs, provides = index["pkgs"], index["provides"]
    order, seen, queue = [], set(), [root]
    while queue:
        name = queue.pop(0)
        if name in seen:
            continue
        if name not in pkgs:
            if name in provides:
                name = provides[name]
                if name in seen:
                    continue
            else:
                log("  (참고) 패키지 '%s' 를 목록에서 찾지 못해 건너뜁니다." % name)
                seen.add(name)
                continue
        seen.add(name)
        order.append(name)
        f = pkgs[name]
        for alts in split_deps(f.get("Depends", "")) + split_deps(f.get("Pre-Depends", "")):
            pick = next((a for a in alts if a in pkgs or a in provides), alts[0])
            queue.append(pick)
    return order


# ---------------------------------------------------------------- .deb
def read_ar(path):
    with open(path, "rb") as f:
        if f.read(8) != b"!<arch>\n":
            raise ValueError("deb 형식이 아닙니다: " + path)
        while True:
            hdr = f.read(60)
            if len(hdr) < 60:
                return
            name = hdr[:16].decode().strip().rstrip("/")
            size = int(hdr[48:58].decode().strip())
            data = f.read(size)
            if size % 2:
                f.read(1)
            yield name, data


def deb_files(path):
    """deb 안의 파일을 {usr 기준 상대경로: bytes} 로 돌려준다 (심볼릭 링크는 따라감)."""
    for name, data in read_ar(path):
        if not name.startswith("data.tar"):
            continue
        if name.endswith(".xz"):
            raw = lzma.decompress(data)
        elif name.endswith(".gz"):
            raw = gzip.decompress(data)
        elif name.endswith(".tar"):
            raw = data
        else:
            fail("지원하지 않는 압축 형식입니다(%s): %s" % (name, path))
        tf = tarfile.open(fileobj=io.BytesIO(raw))
        members = {}
        for m in tf.getmembers():
            p = m.name.lstrip("./")
            members[p] = m
        out = {}
        for p, m in members.items():
            if not p.startswith(PREFIX) or not (m.isfile() or m.issym()):
                continue
            target = m
            hops = 0
            cur = p
            while target is not None and target.issym() and hops < 20:
                link = target.linkname
                if link.startswith("/"):
                    nxt = link.lstrip("/")
                else:
                    nxt = os.path.normpath(os.path.join(os.path.dirname(cur), link)).replace("\\", "/")
                cur = nxt
                target = members.get(nxt)
                hops += 1
            if target is None or not target.isfile():
                continue
            out[p[len(PREFIX):]] = tf.extractfile(target).read()
        return out
    return {}


# ---------------------------------------------------------------- ELF
DT_NEEDED, DT_STRTAB, DT_SONAME = 1, 5, 14


def elf_info(buf):
    """(needed 목록, soname, [(문자열 파일오프셋, 값)]) 반환. ELF가 아니면 None."""
    if buf[:4] != b"\x7fELF" or buf[4] != 2 or buf[5] != 1:
        return None
    e_phoff, = struct.unpack_from("<Q", buf, 0x20)
    e_phentsize, e_phnum = struct.unpack_from("<HH", buf, 0x36)
    loads, dyn = [], None
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type, _flags, p_offset, p_vaddr, _pa, p_filesz = struct.unpack_from("<IIQQQQ", buf, off)
        if p_type == 1:
            loads.append((p_vaddr, p_offset, p_filesz))
        elif p_type == 2:
            dyn = (p_offset, p_filesz)
    if dyn is None:
        return [], None, []
    entries = []
    for i in range(dyn[1] // 16):
        tag, val = struct.unpack_from("<qQ", buf, dyn[0] + i * 16)
        if tag == 0:
            break
        entries.append((tag, val))
    strtab_va = next((v for t, v in entries if t == DT_STRTAB), None)
    strtab_off = None
    for va, off, sz in loads:
        if strtab_va is not None and va <= strtab_va < va + sz:
            strtab_off = strtab_va - va + off
    if strtab_off is None:
        return [], None, []

    def s(o):
        start = strtab_off + o
        end = buf.index(b"\0", start)
        return buf[start:end].decode(), start

    needed, soname, refs = [], None, []
    for t, v in entries:
        if t == DT_NEEDED:
            name, at = s(v)
            needed.append(name)
            refs.append((at, name))
        elif t == DT_SONAME:
            soname, at = s(v)
            refs.append((at, soname))
    return needed, soname, refs


def android_name(name):
    """libz.so.1 -> libz1.so (항상 원래보다 1글자 짧음). 이미 lib*.so 면 그대로."""
    if re.match(r"^lib.+\.so$", name):
        return name
    m = re.match(r"^(lib.+)\.so\.([0-9A-Za-z._]+)$", name)
    if m:
        return m.group(1) + m.group(2).replace(".", "_") + ".so"
    return None


def patch_names(buf, refs, mapping):
    b = bytearray(buf)
    for at, old in refs:
        new = mapping.get(old)
        if new and new != old:
            enc = new.encode()
            assert len(enc) <= len(old)
            b[at:at + len(old)] = enc + b"\0" * (len(old) - len(enc))
    return bytes(b)


# ---------------------------------------------------------------- main
def main():
    proj = os.getcwd()
    app = os.path.join(proj, "app", "src", "main")
    if not os.path.isdir(app):
        fail("app\\src\\main 폴더가 없습니다. Tiny11Android 프로젝트 맨 바깥 폴더(예: C:\\dev\\Tiny11Android)에서 실행하세요.")
    jni = os.path.join(app, "jniLibs", "arm64-v8a")
    assets = os.path.join(app, "assets", "qemu")

    mirror, index = load_index()
    if ROOT_PKG not in index["pkgs"]:
        fail("저장소에 %s 패키지가 없습니다." % ROOT_PKG)
    names = resolve(index, ROOT_PKG)
    log("받을 패키지 %d개: %s" % (len(names), ", ".join(names)))

    os.makedirs(CACHE, exist_ok=True)
    files = {}
    for n in names:
        fn = index["pkgs"][n]["Filename"]
        # Windows 파일 이름에 쓸 수 없는 문자(: 등)를 _ 로 바꾼다 (예: 1:11.1.4 -> 1_11.1.4)
        safe = re.sub(r'[<>:"/\\|?*]', "_", os.path.basename(fn))
        dest = os.path.join(CACHE, safe)
        if not os.path.exists(dest):
            log("받는 중: " + n)
            http_get(mirror + "/" + fn, dest)
        files.update(deb_files(dest))

    if QEMU_BIN not in files:
        fail("패키지 안에서 %s 를 찾지 못했습니다." % QEMU_BIN)

    # 라이브러리 목록 (파일 이름 -> 내용)
    libs = {}
    for p, data in files.items():
        if p.startswith("lib/") and p.count("/") == 1 and ".so" in p:
            libs[p[4:]] = data

    # qemu 실행 파일부터 필요한 라이브러리를 따라가며 모은다
    need_queue = [("libqemu.so", files[QEMU_BIN])]
    chosen, missing, mapping = {}, set(), {}
    while need_queue:
        out_name, data = need_queue.pop()
        if out_name in chosen:
            continue
        info = elf_info(data)
        if info is None:
            fail("%s 가 arm64 ELF 파일이 아닙니다." % out_name)
        chosen[out_name] = data
        for dep in info[0]:
            if dep in libs:
                new = android_name(dep)
                if new is None:
                    fail("라이브러리 이름을 바꿀 수 없습니다: " + dep)
                mapping[dep] = new
                need_queue.append((new, libs[dep]))
            elif dep in SYSTEM_LIBS or android_name(dep) in SYSTEM_LIBS:
                continue
            else:
                missing.add(dep)
    if missing:
        fail("다음 라이브러리를 패키지에서 찾지 못했습니다: " + ", ".join(sorted(missing)))

    # 이름 변경 적용 후 저장
    if os.path.isdir(jni):
        for f in os.listdir(jni):
            if f.endswith(".so"):
                os.remove(os.path.join(jni, f))
    os.makedirs(jni, exist_ok=True)
    total = 0
    for out_name, data in sorted(chosen.items()):
        _needed, _soname, refs = elf_info(data)
        m2 = dict(mapping)
        if _soname and _soname not in m2:
            m2[_soname] = android_name(_soname) or _soname
        data = patch_names(data, refs, m2)
        with open(os.path.join(jni, out_name), "wb") as f:
            f.write(data)
        total += len(data)
    log("jniLibs/arm64-v8a 에 %d개 파일 (%.1f MB)" % (len(chosen), total / 1e6))

    # 펌웨어
    if os.path.isdir(assets):
        shutil.rmtree(assets)
    count = 0
    for p, data in files.items():
        if not p.startswith("share/qemu/"):
            continue
        rel = p[len("share/qemu/"):]
        if FIRMWARE_RE.match(rel):
            dest = os.path.join(assets, *rel.split("/"))
            os.makedirs(os.path.dirname(dest), exist_ok=True)
            with open(dest, "wb") as f:
                f.write(data)
            count += 1
    for must in ("bios-256k.bin", "vgabios-stdvga.bin"):
        if not os.path.exists(os.path.join(assets, must)):
            fail("펌웨어 %s 를 찾지 못했습니다." % must)
    log("assets/qemu 에 펌웨어 %d개" % count)

    modules = [p for p in files if p.startswith("lib/qemu/") and p.endswith(".so")]
    if modules:
        log("(참고) 이 QEMU 빌드에는 모듈 %d개가 따로 있습니다. 기본 VGA/VNC 실행에는 보통 필요 없습니다." % len(modules))

    log("\n완료! Android Studio에서 Sync 후 Run 하세요.")
    log("받은 원본 패키지는 .qemu_download 폴더에 있습니다. 필요 없으면 지워도 됩니다.")


if __name__ == "__main__":
    main()
