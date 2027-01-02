#!/usr/bin/env python3
"""Permanent static pins: AndroidManifest.xml + opt-in defaults.

The manifest was pinned by nothing (audit): a stray edit could
add a permission, raise minSdk past old boxes, flip cleartext
or backup, export a component, or bump the version without
the release flow noticing. This test pins the current,
deliberate values. Changing one is allowed -- but it must be
a deliberate change here too, in the same commit.

NOTE version pin: 0.9.198 / 217. Every release bump must
update EXPECTED_VERSION_* below (build.sh test gate runs
this before building, so a forgotten bump fails loudly
instead of shipping a duplicate versionCode).

Also pins the opt-in defaults that live in callers this
audit could not edit: normalize / daily_update /
boot_autostart must default false at every settingBool call
site, and the receiver action literals must agree across
Updater / InstallReceiver / Receivers.

Run: python3 tests/manifest_test.py   (exit 1 on failure)
Wired into build.sh, .github/workflows/logic-test.yml and
./gradlew test.
"""
import json
import pathlib
import re
import sys
import xml.etree.ElementTree as ET

ROOT = pathlib.Path(__file__).resolve().parent.parent
A = "{http://schemas.android.com/apk/res/android}"

EXPECTED_VERSION_CODE = "264"
EXPECTED_VERSION_NAME = "0.9.244"
EXPECTED_PERMISSIONS = {
    "android.permission.INTERNET",
    "android.permission.ACCESS_NETWORK_STATE",
    "android.permission.WAKE_LOCK",
    "android.permission.REQUEST_INSTALL_PACKAGES",
    "android.permission.RECEIVE_BOOT_COMPLETED",
}

passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
    else:
        failed += 1
        print(f"FAIL: {name} {detail}")


def main():
    tree = ET.parse(ROOT / "AndroidManifest.xml")
    m = tree.getroot()
    check("package", m.get("package") == "com.egymayor.muse",
          m.get("package"))
    check("versionCode pinned",
          m.get(f"{A}versionCode") == EXPECTED_VERSION_CODE,
          m.get(f"{A}versionCode"))
    check("versionName pinned",
          m.get(f"{A}versionName") == EXPECTED_VERSION_NAME,
          m.get(f"{A}versionName"))

    sdk = m.find("uses-sdk")
    check("minSdk 21 (old Android boxes)",
          sdk is not None and sdk.get(f"{A}minSdkVersion") == "21")
    check("targetSdk 34",
          sdk is not None and sdk.get(f"{A}targetSdkVersion") == "34")

    perms = [p.get(f"{A}name") for p in m.findall("uses-permission")]
    check("exactly the 5 known permissions",
          set(perms) == EXPECTED_PERMISSIONS
          and len(perms) == len(EXPECTED_PERMISSIONS),
          str(perms))
    check("no uses-permission-sdk-23 / maxSdk tricks",
          m.find("uses-permission-sdk-23") is None)

    feats = {f.get(f"{A}name"): f.get(f"{A}required")
             for f in m.findall("uses-feature")}
    check("touchscreen/leanback not required (TV + phone)",
          feats.get("android.hardware.touchscreen") == "false"
          and feats.get("android.software.leanback") == "false",
          str(feats))

    app = m.find("application")
    check("allowBackup false (accounts/servers stay private)",
          app.get(f"{A}allowBackup") == "false")
    check("usesCleartextTraffic true (http IPTV panels)",
          app.get(f"{A}usesCleartextTraffic") == "true")
    check("largeHeap true (catalogue on weak boxes)",
          app.get(f"{A}largeHeap") == "true")
    check("hardwareAccelerated true",
          app.get(f"{A}hardwareAccelerated") == "true")

    def component(tag, name):
        for el in app.findall(tag):
            if el.get(f"{A}name") == name:
                return el
        return None

    main_act = component("activity", ".MainActivity")
    check("MainActivity exported (launcher)",
          main_act is not None
          and main_act.get(f"{A}exported") == "true")
    actions = [a.get(f"{A}name") for a in
               main_act.iter("action")] if main_act is not None else []
    check("MainActivity MAIN action",
          actions == ["android.intent.action.MAIN"], str(actions))

    player = component("activity", ".PlayerActivity")
    check("PlayerActivity not exported",
          player is not None
          and player.get(f"{A}exported") == "false")

    install = component("receiver", ".InstallReceiver")
    check("InstallReceiver not exported, no intent-filter",
          install is not None
          and install.get(f"{A}exported") == "false"
          and install.find("intent-filter") is None)

    recv = component("receiver", ".Receivers")
    recv_actions = [a.get(f"{A}name") for a in
                    recv.iter("action")] if recv is not None else []
    check("Receivers exported, BOOT_COMPLETED filter only",
          recv is not None
          and recv.get(f"{A}exported") == "true"
          and recv_actions
          == ["android.intent.action.BOOT_COMPLETED"],
          str(recv_actions))

    prov = component("provider",
                     ".CacheFileProvider")
    check("CacheFileProvider not exported, grantUriPermissions",
          prov is not None
          and prov.get(f"{A}exported") == "false"
          and prov.get(f"{A}grantUriPermissions") == "true"
          and prov.get(f"{A}authorities")
          == "com.egymayor.muse.files")

    # Every manifest component is instantiated by name: R8 must
    # keep each exact class or startActivity fails on device
    # (v209-v211 EgyMayor Player: OwnPlayerActivity renamed).
    proguard = (ROOT / "proguard-rules.pro").read_text(
        encoding="utf-8")
    for tag in ("activity", "receiver", "service", "provider"):
        for el in app.findall(tag):
            nm = el.get(f"{A}name") or ""
            fq = ("com.egymayor.muse" + nm
                  if nm.startswith(".") else nm)
            check(f"R8 keep {fq}",
                  f"-keep class {fq} " in proguard)

    check("no other activities/receivers/services/providers",
          len(app.findall("activity")) == 2
          and len(app.findall("receiver")) == 2
          and len(app.findall("service")) == 0
          and len(app.findall("provider")) == 1)

    # ---- caller-side opt-in defaults + action literals ----
    src = {p.name: p.read_text(encoding="utf-8")
           for p in (ROOT / "src/com/egymayor/muse").glob("*.java")}
    for setting in ("normalize", "daily_update", "boot_autostart"):
        defaults = []
        for name, text in src.items():
            defaults += re.findall(
                    r'(?:player)?[Ss]ettingBool\((?:\s*"Built-in",)?\s*"'
                    + setting + r'",\s*(true|false)\)',
                    text)
        check(f'"{setting}" defaults Off at every call site',
              len(defaults) > 0 and all(d == "false"
                                        for d in defaults),
              str(defaults))

    def literal(file, const):
        mm = re.search(const + r'\s*=\s*"([^"]+)"', src[file])
        return mm.group(1) if mm else None

    check("INSTALL_ACTION agrees Updater <-> InstallReceiver",
          literal("Updater.java", "INSTALL_ACTION")
          == literal("InstallReceiver.java", "INSTALL_ACTION")
          == "com.egymayor.muse.INSTALL_STATUS")
    check("DAILY action literal only in Receivers",
          literal("Receivers.java", "DAILY_ACTION")
          == "com.egymayor.muse.DAILY"
          and all("com.egymayor.muse.DAILY" not in text
                  for name, text in src.items()
                  if name != "Receivers.java"))

    # ---- queries / extraction rules ----
    check("fullBackupContent + dataExtractionRules set",
          app.get(f"{A}fullBackupContent") == "@xml/backup_rules"
          and app.get(f"{A}dataExtractionRules")
          == "@xml/data_extraction_rules")
    for xml_name, root_tag in (
            ("backup_rules.xml", "full-backup-content"),
            ("data_extraction_rules.xml", "data-extraction-rules")):
        xf = ROOT / "res/xml" / xml_name
        ok = xf.is_file()
        if ok:
            try:
                ok = ET.parse(xf).getroot().tag == root_tag
                text = xf.read_text(encoding="utf-8")
                ok = ok and text.count("<exclude") >= 5
            except Exception:
                ok = False
        check(f"res/xml/{xml_name} excludes all domains", ok)
    queries = m.find("queries")
    qdata = []
    if queries is not None:
        for intent in queries.findall("intent"):
            acts = [a.get(f"{A}name")
                    for a in intent.findall("action")]
            for d in intent.findall("data"):
                qdata.append((acts, d.get(f"{A}scheme"),
                              d.get(f"{A}mimeType")))
    check("queries: external video/audio + installer + share",
          any("android.intent.action.VIEW" in a
              and mime == "video/*" for a, _, mime in qdata)
          and any("android.intent.action.VIEW" in a
                  and mime == "audio/*" for a, _, mime in qdata)
          and any(mime == "application/vnd.android"
                  ".package-archive" for _, _, mime in qdata)
          and any("android.intent.action.SEND" in a
                  and mime == "text/plain"
                  for a, _, mime in qdata),
          str(qdata))

    # ---- stable/dev metadata must match its own APK record
    # and never run ahead of the manifest being built ----
    for fname in ("version.json", "version-dev.json"):
        try:
            meta = json.loads((ROOT / fname).read_text(
                    encoding="utf-8"))
        except Exception as e:
            check(f"{fname} parses", False, str(e))
            continue
        name = meta.get("versionName", "")
        code = meta.get("versionCode", 0)
        check(f"{fname} code/name not ahead of manifest",
              isinstance(code, int)
              and 0 < code <= int(EXPECTED_VERSION_CODE)
              and bool(re.fullmatch(r"0\.9\.\d+", name or "")),
              f"{name}/{code}")
        if fname == "version-dev.json":
            # 1-write dev publish: APK + version-dev.json in
            # one dev-apk commit, no pre-release, so no
            # release apkUrlAlt (a stale alt 404 would abort
            # the download instead of falling back).
            check(f"{fname} apkUrl raw dev-apk, no alt",
                  meta.get("apkUrl", "") ==
                  "https://raw.githubusercontent.com/EgyMayor/"
                  "EgyMayorStreamMuse/dev-apk/"
                  f"EgyMayorStreamMuse-v{name}.apk"
                  and "apkUrlAlt" not in meta,
                  meta.get("apkUrl", ""))
        else:
            check(f"{fname} apkUrl matches its versionName",
                  meta.get("apkUrl", "").endswith(
                      f"distribution-v{name}/"
                      f"EgyMayorStreamMuse-v{name}.apk"),
                  meta.get("apkUrl", ""))
        check(f"{fname} sha256 + size sane (updater MAX 60MB)",
              bool(re.fullmatch(r"[0-9a-f]{64}",
                                meta.get("sha256", "")))
              and 0 < meta.get("size", 0) <= 60 * 1024 * 1024,
              str(meta.get("size")))

    # ---- update metadata locations: dev on dev-apk (one
    # commit publishes APK + version-dev.json), stable on
    # main, unchanged by the dev workaround ----
    check("dev metadata URL is dev-apk branch",
          literal("Updater.java", "DEV_URL") ==
          "https://raw.githubusercontent.com/EgyMayor/"
          "EgyMayorStreamMuse/dev-apk/version-dev.json"
          and literal("Updater.java", "DEV_URL_ALT") ==
          "https://raw.githubusercontent.com/EgyMayor/"
          "EgyMayorStreamMuse/refs/heads/dev-apk/"
          "version-dev.json")
    check("stable metadata URL stays main",
          literal("Updater.java", "UPDATE_URL") ==
          "https://raw.githubusercontent.com/EgyMayor/"
          "EgyMayorStreamMuse/main/version.json"
          and literal("Updater.java", "UPDATE_URL_ALT") ==
          "https://raw.githubusercontent.com/EgyMayor/"
          "EgyMayorStreamMuse/refs/heads/main/version.json")

    # ---- size review pins (Ahmed 2027-01-01): unused
    # database AAR out, locale filter, R8 optimize on,
    # launcher/banner xxxhdpi only (downscaled below) ----
    build_txt = (ROOT / "build.sh").read_text(
        encoding="utf-8")
    gradle_txt = (ROOT / "app/build.gradle").read_text(
        encoding="utf-8")
    check("dormant players removed (no fetch/libs/deps)",
          not (ROOT / "fetch-alt-players.sh").exists()
          and "fetch-alt-players" not in build_txt
          and "exoplayer-" not in build_txt
          and "gsy" not in build_txt
          and "guava.jar" not in build_txt
          and "exoplayer" not in gradle_txt
          and "gsy" not in gradle_txt
          and "guava" not in gradle_txt.lower())
    check("aapt2 locale filter en,ar",
          "-c en,ar" in build_txt)
    check("R8 optimize on (no -dontoptimize)",
          not any(l.strip() == "-dontoptimize"
                  for l in (ROOT / "proguard-rules.pro")
                  .read_text(encoding="utf-8")
                  .splitlines()))
    check("icons/banner xxxhdpi only",
          (ROOT / "res/mipmap-xxxhdpi"
              / "ic_launcher.png").is_file()
          and not (ROOT / "res/mipmap-mdpi").exists()
          and not (ROOT / "res/drawable-xhdpi").exists())

    # ---- signer pin agrees build.sh <-> Updater ----
    build_sh = (ROOT / "build.sh").read_text(encoding="utf-8")
    pin_build = re.search(r'SIGNER_SHA256="([0-9a-f]{64})"',
                          build_sh)
    pin_upd = re.search(
            r'PINNED_SIGNER_SHA256 =\s*"([0-9a-f]{64})"',
            src["Updater.java"])
    check("signer pin agrees build.sh <-> Updater",
          pin_build is not None and pin_upd is not None
          and pin_build.group(1) == pin_upd.group(1))
    check("build.sh APK name derives from manifest version",
          'APK="EgyMayorStreamMuse-v$VERSION.apk"' in build_sh
          and "EgyMayorStreamMuse-v0.9." not in build_sh)
    check("build.sh dexes no library jars",
          "libs/extracted" not in build_sh
          and ".aar" not in build_sh)

    print(f"\n{passed} passed, {failed} failed")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
