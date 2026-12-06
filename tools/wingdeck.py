#!/usr/bin/env python3
"""
WingDeck PC companion — checks the phone, builds/deploys, calibrates, and runs the
interactive 6-state test loop. Standard library only; needs `adb` on PATH (or set ADB=...).

  python tools/wingdeck.py check              # step 1: connection + display survey
  python tools/wingdeck.py probe              # second-screen test: can WingDeck own the 3.9" screen?
  python tools/wingdeck.py deploy             # build debug APK, install, set as home
  python tools/wingdeck.py calibrate          # teach it your hand angles (do once)
  python tools/wingdeck.py test               # step 3: physical test loop with y/n prompts
  python tools/wingdeck.py test --simulate    #         same, but forces each state over adb
  python tools/wingdeck.py deploy --release   # step 4: R8-minified release build
  python tools/wingdeck.py watch | dump | sim T | set textSize 22 | revert
"""
import argparse
import json
import os
import re
import shlex
import subprocess
import sys
import time
from pathlib import Path

PKG = "com.wingdeck"
HOME = f"{PKG}/.HomeActivity"
ROOT = Path(__file__).resolve().parent.parent
ADB = os.environ.get("ADB", "adb")
RESULTS = ROOT / "tools" / "test-results.json"
LOG_DIR = ROOT / "tools" / "logs"
LG_DRIVER_PAGE = "https://www.lg.com/us/support/help-library/lg-mobile-phone-drivers-and-software-downloads--20150179827560"

class Tee:
    """Mirror console output into a daily log file (colour codes stripped)."""
    def __init__(self, stream, path):
        self.stream, self.file = stream, open(path, "a", encoding="utf-8")
    def write(self, data):
        self.stream.write(data)
        self.file.write(re.sub(r"\033\[[0-9;]*m", "", data))
        self.file.flush()
        return len(data)
    def flush(self):
        self.stream.flush()
    def isatty(self):
        return self.stream.isatty()
    def __getattr__(self, name):
        return getattr(self.stream, name)

ORDER = ["CLOSED", "WIDE", "T", "INVERTED", "LEFT", "RIGHT", "FLAT"]
SWIVEL_ORDER = ["T", "INVERTED", "LEFT", "RIGHT", "FLAT"]
CLOSED_STATES = ("CLOSED", "WIDE")
SYMBOL = {"CLOSED": "|", "WIDE": "▭", "T": "T", "INVERTED": "⊥", "LEFT": "⊢", "RIGHT": "⊣", "FLAT": "-"}
HOW = {
    "CLOSED": "Close the phone (normal slab) and hold it upright, like a regular phone.",
    "WIDE": "Keep it closed and turn it sideways (landscape), like watching a video.",
    "T": "Swivel open and hold it upright: big screen on top (landscape), small screen below, facing you.",
    "INVERTED": "Still swivelled, turn the whole phone upside down: small screen on top, big screen below.",
    "LEFT": "From T, rotate the whole phone 90° to the LEFT (anticlockwise): big screen on the left, small screen pointing right.",
    "RIGHT": "From T, rotate the whole phone 90° to the RIGHT (clockwise): big screen on the right, small screen pointing left.",
    "FLAT": "Lay the swivelled phone flat on a table, screens facing up.",
}
PANELS = ["deck", "media", "nav", "toggles", "clock", "apps"]

# --- small helpers -------------------------------------------------------------------

def c(text, code):
    return f"\033[{code}m{text}\033[0m" if sys.stdout.isatty() else text

def ok(msg): print(c("✔ ", "32") + msg)
def warn(msg): print(c("! ", "33") + msg)
def fail(msg): print(c("✘ ", "31") + msg)
def head(msg): print("\n" + c(msg, "1;36"))

def run(cmd, check=True, capture=True, cwd=None):
    try:
        r = subprocess.run(cmd, cwd=cwd, text=True, encoding="utf-8", errors="replace",
                           stdout=subprocess.PIPE if capture else None,
                           stderr=subprocess.STDOUT if capture else None)
    except FileNotFoundError:
        fail(f"'{cmd[0]}' not found. Install Android platform-tools and put adb on PATH, or set ADB=/path/to/adb.")
        sys.exit(2)
    if check and r.returncode != 0:
        fail(f"Command failed ({r.returncode}): {' '.join(cmd)}")
        if capture and r.stdout:
            print(r.stdout.strip()[-3000:])
        sys.exit(1)
    return (r.stdout or "").strip()

def shell(*args, check=True):
    """adb shell with args quoted for the phone's shell (safe on Windows too)."""
    return run([ADB, "shell", " ".join(shlex.quote(str(a)) for a in args)], check=check)

def broadcast(action, **extras):
    args = ["am", "broadcast", "-a", f"{PKG}.{action}", "-p", PKG]
    for k, v in extras.items():
        if isinstance(v, bool):
            args += ["--ez", k, "true" if v else "false"]
        else:
            args += ["--es", k, str(v)]
    return shell(*args)

def logcat_clear():
    run([ADB, "logcat", "-c"], check=False)

def wait_log(marker, timeout=10.0, match=None, on_other=None):
    """Poll logcat for a WingDeck line containing `marker` (and dict `match`). Returns fields."""
    seen = set()
    end = time.time() + timeout
    while time.time() < end:
        out = run([ADB, "logcat", "-d", "-s", "WingDeck:*"], check=False)
        for line in out.splitlines():
            if marker not in line or line in seen:
                continue
            seen.add(line)
            fields = dict(re.findall(r"(\w+)=(\S+)", line))
            if match and any(fields.get(k) != v for k, v in match.items()):
                if on_other:
                    on_other(fields)
                continue
            return fields, line
        time.sleep(0.2)
    return None, None

def yes(q):
    return ask(c(f"\n  {q} (y/n) ", "1;35"), choices=["y", "n"]) == "y"

GUI = bool(os.environ.get("WINGDECK_GUI"))

def ask(prompt, choices=None, default=None, labels=None):
    while True:
        if GUI:
            # The button window reads this line and shows buttons / a text box instead.
            spec = {"prompt": re.sub(r"\033\[[0-9;]*m", "", prompt).strip(), "choices": choices, "labels": labels}
            print("@@ASK " + json.dumps(spec, ensure_ascii=False), flush=True)
            a = sys.stdin.readline()
            if not a:
                raise KeyboardInterrupt
            a = a.strip()
        else:
            try:
                a = input(prompt).strip()
            except EOFError:
                a = ""
        if isinstance(sys.stdout, Tee):
            sys.stdout.file.write(f"  [answer] {a}\n")
        if not a and default is not None:
            return default
        if choices is None or a.lower() in choices:
            return a.lower() if choices else a
        print(f"  Please answer one of: {', '.join(choices)}")

def installed():
    return f"package:{PKG}" in shell("pm", "list", "packages", PKG, check=False)

def grant_overlay():
    shell("appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow", check=False)

def ensure_running():
    if not installed():
        fail("WingDeck isn't installed yet. Run:  python tools/wingdeck.py deploy")
        sys.exit(1)
    logcat_clear()
    shell("am", "start", "-n", HOME, check=False)
    time.sleep(0.8)

def current_home():
    out = shell("cmd", "package", "resolve-activity", "--brief", "-a", "android.intent.action.MAIN",
                "-c", "android.intent.category.HOME", check=False)
    return out.strip().splitlines()[-1] if out.strip() else ""

def ensure_home_for_tests():
    if current_home().endswith(PKG + "/.HomeActivity"):
        return
    warn("WingDeck isn't your home screen yet, so the phone would show the LG launcher during the test.")
    if yes("Make WingDeck the home screen now? ('Back to LG launcher' switches back any time)"):
        shell("cmd", "package", "set-home-activity", HOME, check=False)
        ok("WingDeck is now the home screen.")

# --- commands --------------------------------------------------------------------------

def cmd_check(_):
    head("STEP 1 · Connection & hardware check")
    print("Plug the LG Wing in over USB with Developer options › USB debugging on.\n")
    devices = [l.split() for l in run([ADB, "devices"]).splitlines()[1:] if l.strip()]
    devices = [d for d in devices if len(d) >= 2 and not d[0].startswith("*")]
    if not devices:
        fail("adb sees no phone. Running the deep connection check…")
        cmd_doctor(None)
        sys.exit(1)
    if any(d[1] == "unauthorized" for d in devices):
        fail("Phone shows as unauthorized — unlock it and accept the 'Allow USB debugging' prompt.")
        sys.exit(1)
    if len(devices) > 1:
        warn(f"{len(devices)} devices connected; set ANDROID_SERIAL to pick one.")
    ok(f"Connected: {devices[0][0]}")

    prop = lambda k: shell("getprop", k, check=False)
    device, model = prop("ro.product.device"), prop("ro.product.model")
    release, sdk = prop("ro.build.version.release"), prop("ro.build.version.sdk")
    (ok if "wing" in device.lower() else warn)(f"Device: {model} ({device}), Android {release} / API {sdk}")
    if "wing" not in device.lower():
        warn("This doesn't look like an LG Wing (winglm). The posture engine will still run, but swivel detection won't.")

    print("  " + shell("wm", "size", check=False).replace("\n", "\n  "))
    print("  " + shell("wm", "density", check=False).replace("\n", "\n  "))

    head("Displays the system reports")
    dump = shell("dumpsys", "display", check=False)
    found = 0
    for line in dump.splitlines():
        line = line.strip()
        if line.startswith("DisplayDeviceInfo{"):
            found += 1
            name = re.search(r'DisplayDeviceInfo\{"([^"]*)"', line)
            size = re.search(r"(\d+ x \d+)", line)
            state = re.search(r"state (\w+)", line)
            print(f"  • {name.group(1) if name else '?'}  {size.group(1) if size else ''}  state={state.group(1) if state else '?'}")
    if found < 2:
        warn("Only one display listed. That's expected while CLOSED — swivel the phone open and re-run `check` to see the 3.9\" panel.")
    else:
        ok("Secondary display visible.")

    if installed():
        ensure_running()
        broadcast("DUMP")
        f, line = wait_log("WDSTATE", timeout=5)
        if line:
            ok("WingDeck is installed and responding:")
            print("  " + line.split("WDSTATE", 1)[1].strip()[:600])
    else:
        print("\nWingDeck isn't installed yet.")

    print(c("\nConnected to LG Wing successfully. Initializing lightweight launcher skeleton. "
            "Ready to build the 6-state posture engine?", "1"))
    print("Next:  python tools/wingdeck.py deploy")

def gradle(task):
    gw = ROOT / ("gradlew.bat" if os.name == "nt" else "gradlew")
    if os.name != "nt":
        gw.chmod(0o755)
    head(f"Building ({task}) — first build downloads Gradle + Android plugin, later ones take seconds")
    proc = subprocess.Popen([str(gw), task, "--console=plain"], cwd=ROOT, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, text=True, encoding="utf-8", errors="replace")
    for line in proc.stdout:
        print("  " + line.rstrip())
    if proc.wait() != 0:
        java = run([os.path.join(os.environ.get("JAVA_HOME", ""), "bin", "java"), "-version"], check=False) \
            if os.environ.get("JAVA_HOME") else run(["java", "-version"], check=False)
        jl = [l for l in java.splitlines() if "version" in l]
        print("  Java used for the build: " + (jl[0].strip() if jl else "unknown"))
        fail("Build failed. Copy the lines above (or send the log file in tools\\logs) to Claude.")
        sys.exit(1)

def apk_path(release):
    kind = "release" if release else "debug"
    p = ROOT / "app" / "build" / "outputs" / "apk" / kind / f"app-{kind}.apk"
    if not p.exists():
        fail(f"APK not found at {p}")
        sys.exit(1)
    return p

def install(release, set_home=True):
    apk = apk_path(release)
    ok(f"APK: {apk.name}  ({apk.stat().st_size / 1024:.0f} KB)")
    out = run([ADB, "install", "-r", str(apk)], check=False)
    if "Success" not in out:
        fail("Install failed:\n" + out)
        if "INSTALL_FAILED_UPDATE_INCOMPATIBLE" in out:
            print("A build signed with a different key is installed. Run:  adb uninstall com.wingdeck")
        sys.exit(1)
    ok("Installed")
    # The small screen is drawn as an overlay; grant that permission so you never see a prompt.
    shell("appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow", check=False)
    if not set_home:
        return
    res = shell("cmd", "package", "set-home-activity", HOME, check=False)
    if "Success" in res or res == "":
        ok("Set as default home launcher")
    else:
        warn(f"Couldn't set home automatically ({res}). Press Home on the phone and pick WingDeck › Always.")
    logcat_clear()
    shell("am", "start", "-n", HOME, check=False)
    f, _ = wait_log("WDREADY", timeout=8)
    if f:
        ok(f"WingDeck {f.get('version', '')} running")
    else:
        warn("App started but didn't report ready — check `adb logcat -s WingDeck`.")

# --- "already done?" checks ----------------------------------------------------------------

APP_DIR = ROOT / "app"
BUILD_STAMP = ROOT / "tools" / ".build-stamp.json"
GRADLE_VERSION_RE = re.compile(r"gradle-([\d.]+)-bin\.zip")

def fingerprint():
    """Same value app/build.gradle.kts bakes into versionName."""
    import hashlib
    files = [f for f in (APP_DIR / "src").rglob("*") if f.is_file()]
    files += [APP_DIR / "build.gradle.kts", APP_DIR / "proguard-rules.pro"]
    files = sorted((f for f in files if f.is_file()), key=lambda f: f.relative_to(APP_DIR).as_posix())
    h = hashlib.sha1()
    for f in files:
        h.update(f.read_bytes())
    return h.hexdigest()[:8]

def expected_version(release):
    base = re.search(r'versionName = "([^"+]+)', (APP_DIR / "build.gradle.kts").read_text()).group(1)
    return f"{base}+{fingerprint()}" + ("" if release else "-debug")

def phone_version():
    out = shell("dumpsys", "package", PKG, check=False)
    m = re.search(r"versionName=(\S+)", out)
    return m.group(1) if m else None

def read_stamp():
    try:
        return json.loads(BUILD_STAMP.read_text())
    except Exception:
        return {}

def ensure_app(release=False, set_home=True, force=False):
    """Build and install only what's missing. Returns True if the phone ended up with the current build."""
    kind = "release" if release else "debug"
    want = expected_version(release)
    have = None if force else phone_version()
    if have == want:
        ok(f"Phone already has this exact build ({want}) — skipping build and install.")
        grant_overlay()
        if set_home:
            shell("cmd", "package", "set-home-activity", HOME, check=False)
        return True
    if have:
        print(f"  Phone has {have}; this folder is {want} → updating.")
    apk = ROOT / "app" / "build" / "outputs" / "apk" / kind / f"app-{kind}.apk"
    if not force and apk.exists() and read_stamp().get(kind) == want:
        ok(f"Already built ({want}) — skipping the build.")
    else:
        gradle("assembleRelease" if release else "assembleDebug")
        stamp = read_stamp(); stamp[kind] = want
        BUILD_STAMP.write_text(json.dumps(stamp))
    install(release, set_home=set_home)
    got = phone_version()
    if got != want:
        warn(f"Phone reports {got}, expected {want}.")
    return got == want

def cmd_build(a):
    gradle("assembleRelease" if a.release else "assembleDebug")
    ok(f"Built {apk_path(a.release)}")

def cmd_deploy(a):
    ensure_app(a.release, set_home=True, force=a.force)
    if not a.release:
        print("\nNext:  python tools/wingdeck.py calibrate   then   python tools/wingdeck.py test")
    else:
        print("\nRelease build is live. See README › 'Switching states' and 'Reverting to stock'.")

def calibrate_one(name):
    print(f"\n  {c(SYMBOL[name] + '  ' + name, '1')}: {HOW[name]}")
    for attempt in range(3):
        ask("  Hold it there and press Enter… " if attempt == 0 else "  Swivel it open, hold the angle, press Enter to retry… ")
        logcat_clear()
        broadcast("CALIBRATE", posture=name)
        f, line = wait_log("WDCAL", timeout=4)
        if f and "vec" in f:
            ok(f"Recorded gravity {f['vec']}")
            return [float(x) for x in f["vec"].split(",")]
        fail("Not recorded — the phone looks closed. Calibration only works while swivelled open.")
    warn(f"Skipped {name}.")
    return None

def cmd_calibrate(a):
    head("Calibration · teach WingDeck how you hold each swivelled angle")
    ensure_running()
    broadcast("SIMULATE", posture="AUTO")
    vecs = {}
    for name in (a.only or SWIVEL_ORDER):
        v = calibrate_one(name)
        if v:
            vecs[name] = v
    names = list(vecs)
    for i in range(len(names)):
        for j in range(i + 1, len(names)):
            d = sum(x * y for x, y in zip(vecs[names[i]], vecs[names[j]]))
            if d > 0.7:
                warn(f"{names[i]} and {names[j]} look almost the same (similarity {d:.2f}). Re-run calibrate for one of them.")
    ok("Calibration saved on the phone (survives reinstalls with -r; cleared by uninstall).")

def screenshots(tag):
    out_dir = ROOT / "tools" / "shots"
    out_dir.mkdir(parents=True, exist_ok=True)
    ids = re.findall(r"Display (\d+) ", shell("dumpsys", "SurfaceFlinger", "--display-id", check=False))
    targets = ids or [None]
    saved = []
    for i, did in enumerate(targets):
        cmd = [ADB, "exec-out", "screencap", "-p"] + (["-d", did] if did else [])
        data = subprocess.run(cmd, stdout=subprocess.PIPE).stdout
        if data[:4] == b"\x89PNG":
            p = out_dir / f"{tag}_display{i}.png"
            p.write_bytes(data)
            saved.append(p.name)
    if saved:
        ok("Screenshots: tools/shots/" + ", tools/shots/".join(saved))

def tweak(name):
    """Returns 'retest', 'rebuilt', or 'done'."""
    panel_row = (("6", "Small screen when closed (off/clock)", "secondaryWhenClosed") if name in CLOSED_STATES
                 else ("6", f"Small-screen panel for {SYMBOL[name]} ({'/'.join(PANELS)})", f"panel_{name}"))
    menu = [
        ("1", "Icon size (dp)", "iconSize"),
        ("2", "Padding (dp)", "padding"),
        ("3", "Icon columns, landscape screen", "columns"),
        ("3p", "Icon columns, portrait screen", "columnsPortrait"),
        ("4", "Deck button height (dp)", "deckButton"),
        ("5", "Deck button text (sp)", "deckText"),
        panel_row,
        ("7", "Switch delay ms (lower = snappier, higher = steadier)", "debounceMs"),
        ("9", "Deck favourites (comma-separated package names)", "favorites"),
    ]
    if name in ("LEFT", "RIGHT"):
        menu.insert(7, ("8", "Utility strip side for this state (start/end/none)", f"strip_{name}"))
    if name in CLOSED_STATES:
        menu.insert(7, ("8", "Sideways sensitivity 0.5–0.9 (lower = switches to ▭ sooner)", "wideThreshold"))
    while True:
        print()
        for key, label, _ in menu:
            print(f"  {key}) {label}")
        if name not in CLOSED_STATES:
            print("  k) Re-calibrate this angle")
        print("  c) Custom key=value     x) Reset all layout tweaks")
        print("  r) I edited the code — rebuild & reinstall")
        print("  t) Re-test this state    d) Done tweaking")
        labels = {k: lbl for k, lbl, _ in menu}
        if name not in CLOSED_STATES:
            labels["k"] = "Re-calibrate this angle"
        labels.update({"c": "Custom key=value", "x": "Reset all tweaks", "r": "Rebuild & reinstall",
                       "t": "Re-test this state", "d": "Done tweaking"})
        choice = ask("  What to tweak? ", choices=list(labels), labels=labels).lower()
        if choice == "t":
            return "retest"
        if choice == "d":
            return "done"
        if choice == "r":
            ensure_app(False, set_home=True)
            return "rebuilt"
        if choice == "k" and name not in CLOSED_STATES:
            calibrate_one(name)
            continue
        if choice == "x":
            key, value = "reset", ""
        elif choice == "c":
            kv = ask("  key=value: ")
            if "=" not in kv:
                continue
            key, value = kv.split("=", 1)
        else:
            row = next((m for m in menu if m[0] == choice), None)
            if not row:
                continue
            key = row[2]
            value = ask(f"  New value for {key} (blank = default): ")
        logcat_clear()
        broadcast("SET", key=key.strip(), value=value.strip())
        f, _ = wait_log("WDPOSTURE", timeout=5, match={"source": "set"})
        if f:
            ok(f"Applied live · redrawn in {f.get('render_ms')} ms · small screen: {f.get('secondary')}")
        else:
            warn("No redraw confirmation — is WingDeck on screen?")

def cmd_test(a):
    head("STEP 3 · Interactive test loop" + (" (simulated)" if a.simulate else ""))
    ensure_home_for_tests()
    ensure_running()
    states = a.only or ORDER
    results = {}
    try:
        for name in states:
            while True:
                head(f"State {SYMBOL[name]}  ({name})")
                logcat_clear()
                if a.simulate:
                    broadcast("SIMULATE", posture=name)
                    print("  Forced over adb.")
                else:
                    broadcast("SIMULATE", posture="AUTO")
                    print("  " + HOW[name])
                    print("  Waiting for the phone to detect it (30 s)…")
                f, _ = wait_log("WDPOSTURE", timeout=30 if not a.simulate else 6, match={"posture": name},
                                on_other=lambda o: print(f"    …currently seeing {SYMBOL.get(o.get('posture'), '?')} ({o.get('posture')})"))
                if not f:
                    fail(f"{name} not detected.")
                    if name not in CLOSED_STATES and not a.simulate:
                        print("  Tip: run `calibrate`, or answer n and pick k to re-calibrate this angle.")
                else:
                    sec = f.get("secondary", "?")
                    ok(f"Detected via {f.get('source')} · settle {f.get('detect_ms')} ms · redraw {f.get('render_ms')} ms · small screen: {sec}")
                    if sec.startswith("blocked"):
                        warn("LG blocked drawing on the 3.9\" screen. Open Swivel settings on the phone and allow WingDeck "
                             "on the second screen (LG hides non-approved apps there), then re-test.")
                if a.shots:
                    screenshots(name)
                ans = ask(c(f"\n[WingDeck Test Runner] State '{SYMBOL[name]}' deployed. Are you satisfied with the layout "
                            f"and response speed? (y = continue to next state / n = adjust parameters) ", "1;35"),
                          choices=["y", "n"])
                if ans == "y":
                    results[name] = {"satisfied": True, **(f or {})}
                    break
                outcome = tweak(name)
                if outcome == "done":
                    results[name] = {"satisfied": False, **(f or {})}
                    break
    except KeyboardInterrupt:
        print()
        warn("Stopped.")
    finally:
        if a.simulate:
            broadcast("SIMULATE", posture="AUTO")
        RESULTS.write_text(json.dumps({"time": time.strftime("%Y-%m-%d %H:%M"), "results": results}, indent=2))

    head("Summary")
    for name in states:
        r = results.get(name)
        mark = "✔" if r and r.get("satisfied") else ("~" if r else "·")
        extra = f"redraw {r.get('render_ms', '?')} ms, small screen {r.get('secondary', '?')}" if r else "not tested"
        print(f"  {mark} {SYMBOL[name]:>2} {name:<9} {extra}")
    print(f"\nSaved to {RESULTS.relative_to(ROOT)}")
    if all(results.get(n, {}).get("satisfied") for n in states):
        print("All states signed off. Final step:  python tools/wingdeck.py deploy --release")

# --- doctor: deep USB / adb diagnosis ------------------------------------------------------

def powershell(script):
    try:
        r = subprocess.run(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-Command", script],
                           stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                           encoding="utf-8", errors="replace", timeout=60)
        return r.stdout.strip()
    except Exception as e:
        return f"(powershell failed: {e})"

def usb_devices():
    """LG/Android USB devices Windows currently sees, with driver status."""
    ps = ("$d = Get-PnpDevice -PresentOnly -ErrorAction SilentlyContinue | Where-Object { "
          "$_.InstanceId -match 'VID_1004|VID_18D1' -or $_.FriendlyName -match 'LG|LGE|Android|ADB|Wing' }; "
          "$d | Select-Object FriendlyName,Class,Status,Problem,InstanceId | ConvertTo-Json -Depth 2")
    out = powershell(ps)
    try:
        data = json.loads(out) if out.startswith(("[", "{")) else []
    except json.JSONDecodeError:
        data = []
    return [data] if isinstance(data, dict) else data

def adb_list():
    out = run([ADB, "devices", "-l"], check=False)
    return [l.split() for l in out.splitlines()[1:] if l.strip() and not l.startswith("*")]

def cmd_doctor(_):
    head("DEEP CONNECTION CHECK")
    findings = []

    # 1. Which adb, which version
    adb_path = ADB
    print(f"  adb being used: {adb_path}")
    ver = run([ADB, "version"], check=False).splitlines()
    print("  " + (ver[0] if ver else "adb did not respond"))

    if os.name != "nt":
        warn("Deep USB checks are Windows-only; showing adb status only.")
    else:
        # 2. Other adb copies running (Arduino, phone tools, etc. ship their own adb)
        procs = [l.strip() for l in powershell(
            "Get-Process adb -ErrorAction SilentlyContinue | ForEach-Object { $_.Path }").splitlines() if l.strip()]
        ours = os.path.normcase(os.path.abspath(ADB)) if os.path.exists(ADB) else None
        others = [p for p in procs if ours and os.path.normcase(p) != ours]
        if others:
            warn("Another program's adb is running and may be blocking ours:")
            for o in sorted(set(others)):
                print("     " + o)
            if yes("Stop the other adb so WingDeck's can take over?"):
                powershell("Get-Process adb -ErrorAction SilentlyContinue | Stop-Process -Force")
                ok("Stopped.")
                findings.append("other_adb_stopped")
        elif procs:
            ok("Only WingDeck's adb is running.")

    # 3. Fresh adb server
    print("\n  Restarting the adb server…")
    run([ADB, "kill-server"], check=False)
    time.sleep(1)
    run([ADB, "start-server"], check=False)
    time.sleep(2)
    devs = adb_list()
    for d in devs:
        print("   adb: " + " ".join(d))
    states = {d[1] for d in devs if len(d) > 1}
    if "device" in states:
        ok("adb can see the phone now. Go back and use option 1 again.")
        findings.append("fixed_by_restart")
        save_doctor(findings, devs, [])
        return
    if "unauthorized" in states:
        fail("The phone is connected but hasn't trusted this laptop yet.")
        print("   • Unlock the phone and look for 'Allow USB debugging?' → tick 'Always allow' → Allow.")
        print("   • No popup? Developer options → 'Revoke USB debugging authorizations', unplug, plug back in.")
        findings.append("unauthorized")
        save_doctor(findings, devs, [])
        return
    if "offline" in states:
        warn("The phone shows as 'offline'. Unplug it, wait 5 seconds, plug it back in, and run this again.")
        findings.append("offline")

    if os.name != "nt":
        save_doctor(findings, devs, [])
        return

    # 4. What does Windows see on USB?
    print("\n  Looking at what Windows sees on USB…")
    usb = usb_devices()
    for u in usb:
        name = u.get("FriendlyName") or "(no name — no driver)"
        print(f"   • {name:<40} class={u.get('Class') or '?':<22} status={u.get('Status')}")
    lg = [u for u in usb if "VID_1004" in (u.get("InstanceId") or "").upper()]
    adb_if = [u for u in lg if "ADB" in (u.get("FriendlyName") or "").upper()
              or (u.get("Class") or "") in ("AndroidUsbDeviceClass", "AndroidDevice")]
    broken = [u for u in lg if u.get("Status") not in ("OK", None) or not u.get("FriendlyName")
              or (u.get("Class") or "") in ("", "Unknown", "Other")]

    print()
    if not lg:
        findings.append("no_lg_usb_device")
        fail("Windows doesn't see an LG device at all.")
        print("   This is almost always the cable or port:")
        print("   • Many USB cables only charge. Try a different cable (ideally the one that came with the phone).")
        print("   • Try a different USB port, directly on the laptop (not a hub or dock).")
        print("   • On the phone, pull down notifications → tap the USB notification → choose 'File transfer'.")
    elif broken:
        findings.append("driver_missing")
        fail("Windows sees the LG phone, but part of it has no working driver (that part is the adb connection).")
        print("   Fix: install LG's USB driver, then unplug and replug the phone.")
        print(f"   LG's download page: {LG_DRIVER_PAGE}")
        print("   (Look for 'LG Universal Mobile Drivers'. Install it, restart this check.)")
        if yes("Open LG's driver page in your browser now?"):
            os.startfile(LG_DRIVER_PAGE)
        if yes("Open Device Manager so you can see the phone's entry?"):
            subprocess.Popen(["mmc", "devmgmt.msc"])
            print("   Look under 'Other devices' or 'Portable Devices' for the LG entry with a yellow warning sign.")
    elif not adb_if:
        findings.append("no_adb_interface")
        warn("Windows sees the phone for file transfer, but the phone isn't offering the debugging connection.")
        print("   This is a phone-side USB setting, not a driver problem.")
        if yes("Start the live USB monitor while you change settings on the phone?"):
            cmd_usbwatch(None)
    else:
        findings.append("adb_interface_ok_but_not_listed")
        warn("The driver looks fine but adb still doesn't list the phone.")
        print("   • Unplug, wait 5 seconds, replug, and unlock the phone (watch for the 'Allow USB debugging?' popup).")
        print("   • Developer options → 'Revoke USB debugging authorizations', then replug.")
        print("   • Restart the laptop if it still fails — Windows sometimes holds the old connection.")

    save_doctor(findings, devs, usb)

def describe_usb(u):
    iid = (u.get("InstanceId") or "")
    m = re.search(r"PID_([0-9A-F]{4})(&MI_([0-9A-F]{2}))?", iid.upper())
    pid = m.group(1) if m else "?"
    iface = f" interface {m.group(3)}" if m and m.group(3) else ""
    return f"{u.get('FriendlyName') or '(no driver)'} [{u.get('Class') or '?'}] PID {pid}{iface} status={u.get('Status')}"

def cmd_usbwatch(_):
    head("LIVE USB MONITOR · change settings on the phone and watch this window (Ctrl+C to stop)")
    if os.name != "nt":
        warn("Windows only."); return
    print("  Try these on the phone, one at a time, waiting ~5 s after each:")
    print("   1. Pull down notifications → tap the USB notification → pick 'Send images (PTP)', then 'File transfer' again")
    print("   2. Settings › System › Developer options → USB debugging OFF, then ON (watch for 'Allow USB debugging?')")
    print("   3. Developer options → 'Revoke USB debugging authorizations', then unplug and replug")
    print("   4. USB notification → 'Charging only' (some LG phones offer debugging in this mode)")
    print("   5. Developer options → 'Default USB configuration' → File transfer\n")
    run([ADB, "start-server"], check=False)
    last_usb, last_adb = None, None
    try:
        while True:
            usb = sorted(describe_usb(u) for u in usb_devices()
                         if "VID_1004" in (u.get("InstanceId") or "").upper())
            adb = sorted(" ".join(d[:2]) for d in adb_list())
            stamp = time.strftime("%H:%M:%S")
            if usb != last_usb:
                print(f"  {stamp}  Windows sees: " + ("; ".join(usb) if usb else "no LG device"))
                if any("ADB" in x.upper() or "ANDROIDUSB" in x.upper() or "interface 01" in x for x in usb):
                    ok("A debugging interface just appeared!")
                last_usb = usb
            if adb != last_adb:
                print(f"  {stamp}  adb sees: " + (", ".join(adb) if adb else "nothing"))
                if any(x.endswith(" device") for x in adb):
                    ok("adb is connected to the phone. Press Ctrl+C, then use option 1 or 2.")
                elif any(x.endswith(" unauthorized") for x in adb):
                    warn("Phone found but not trusted yet: unlock it and tap Allow on 'Allow USB debugging?'.")
                last_adb = adb
            time.sleep(2)
    except KeyboardInterrupt:
        print("\n  Stopped.")

def save_doctor(findings, devs, usb):
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    path = LOG_DIR / "doctor-report.json"
    path.write_text(json.dumps({"time": time.strftime("%Y-%m-%d %H:%M:%S"), "findings": findings,
                                "adb_devices": [" ".join(d) for d in devs], "usb": usb}, indent=2))
    print(f"\n  Saved {path.relative_to(ROOT)}")

# --- second-screen probe ----------------------------------------------------------------

PROBE_REPORT = ROOT / "tools" / "probe-report.json"
YOUTUBE = "com.google.android.youtube"

def logs_since(marker):
    out = run([ADB, "logcat", "-d", "-s", "WingDeck:*"], check=False)
    return [l.split(marker, 1)[1].strip() for l in out.splitlines() if marker in l]

def count_taps(marker, need, timeout=45):
    end = time.time() + timeout
    while time.time() < end:
        taps = [l for l in logs_since(marker) if l.startswith("tap")]
        if len(taps) >= need:
            return len(taps)
        time.sleep(0.3)
    return len([l for l in logs_since(marker) if l.startswith("tap")])

def deck_dumpsys():
    out = shell("dumpsys", "activity", "activities", check=False)
    lines = [l.strip() for l in out.splitlines()
             if "DeckActivity" in l or ("Resumed" in l and "ActivityRecord" in l)]
    return lines[:12]

def cmd_probe(a):
    head("SECOND-SCREEN TEST · can WingDeck keep its own screen on the 3.9\" display?")
    report = {"time": time.strftime("%Y-%m-%d %H:%M")}
    prop = lambda k: shell("getprop", k, check=False)
    report["phone"] = {k: prop(v) for k, v in {
        "model": "ro.product.model", "device": "ro.product.device", "android": "ro.build.version.release",
        "sdk": "ro.build.version.sdk", "firmware": "ro.build.display.id",
        "incremental": "ro.build.version.incremental", "security_patch": "ro.build.version.security_patch"}.items()}
    ph = report["phone"]
    ok(f"{ph['model']} ({ph['device']}) · Android {ph['android']} · firmware {ph['firmware']} · patch {ph['security_patch']}")

    if not a.no_build:
        ensure_app(False, set_home=False, force=a.force)
    elif not installed():
        fail("WingDeck isn't installed. Run without --no-build.")
        sys.exit(1)

    print("\n  " + c("Swivel the phone open now (T shape)", "1") + ", screens facing you.")
    ask("  Press Enter when it's open… ")

    # Stage 1 — launch our own activity on the secondary display
    head("Stage 1 · open a WingDeck screen on the small display")
    shell("am", "force-stop", PKG, check=False)
    logcat_clear()
    shell("am", "start", "-n", f"{PKG}/.probe.ProbeActivity", check=False)
    time.sleep(2.5)
    probe = logs_since("WDPROBE")
    deck = logs_since("WDDECK")
    for l in probe:
        print("   " + l)
    report["probe_log"] = probe
    created = next((l for l in deck if l.startswith("created")), None)
    if created:
        ok("Android created the deck screen: " + created)
    else:
        fail("The deck screen was not created.")
    shown = bool(created) and yes("Do you see 'WingDeck · second-screen test' on the SMALL screen?")
    report["stage1_visible"] = shown

    tappable = False
    if shown:
        print("  Tap the big TAP ME button on the small screen 3 times…")
        n = count_taps("WDDECK", 3)
        tappable = n >= 3
        (ok if tappable else fail)(f"Registered {n} taps")
    report["stage1_tappable"] = tappable

    # Stage 2 — another app on the main screen
    survived = interactive = False
    if shown:
        head("Stage 2 · open YouTube on the big screen")
        logcat_clear()
        if f"package:{YOUTUBE}" in shell("pm", "list", "packages", YOUTUBE, check=False):
            shell("am", "start", "--display", "0", "-a", "android.intent.action.MAIN",
                  "-c", "android.intent.category.LAUNCHER", "-p", YOUTUBE, check=False)
            print("  YouTube was opened on the big screen. Start any video playing.")
        else:
            print("  YouTube isn't installed — open any app on the big screen instead.")
        ask("  Press Enter once something is playing/open on the big screen… ")
        events = logs_since("WDDECK")
        for l in events:
            print("   deck: " + l)
        stopped = any(l in ("lifecycle=stop", "lifecycle=destroy") for l in events)
        report["stage2_deck_events"] = events
        report["stage2_dumpsys"] = deck_dumpsys()
        if stopped:
            warn("Android stopped the deck screen when the other app opened.")
        survived = yes("Is the WingDeck test screen STILL showing on the small screen?") and not stopped
        if survived:
            print("  While the video keeps playing, tap TAP ME 3 more times…")
            n = count_taps("WDDECK", 3)
            interactive = n >= 3 and yes("Did the video keep playing and the big screen stay usable?")
            (ok if interactive else warn)(f"{n} taps registered while the other app ran")
    report["stage2_survived"] = survived
    report["stage2_interactive"] = interactive

    # Stage 3 — robustness (informational)
    if survived:
        head("Stage 3 · does it survive locking and closing?")
        logcat_clear()
        ask("  Lock the phone (power button), unlock it, then press Enter… ")
        report["stage3_after_lock"] = yes("Is the test screen still on the small screen?")
        logcat_clear()
        ask("  Close the swivel, open it again, then press Enter… ")
        after = logs_since("WDDECK")
        report["stage3_swivel_events"] = after
        report["stage3_after_swivel"] = yes("Is the test screen back on the small screen?")
        if not report["stage3_after_swivel"]:
            print("  (Fine — the real deck can relaunch itself when the phone swivels open.)")

    # Stage 4 — overlay fallback, only if the independent screen failed
    overlay_ok = False
    if not (survived and interactive) and not a.skip_overlay:
        head("Stage 4 · fallback: a 'display over other apps' panel on the small screen")
        shell("am", "force-stop", PKG, check=False)
        shell("appops", "set", PKG, "SYSTEM_ALERT_WINDOW", "allow", check=False)
        logcat_clear()
        shell("am", "start-foreground-service", "-n", f"{PKG}/.probe.OverlayProbeService", check=False)
        time.sleep(2)
        res = logs_since("WDOVERLAY")
        for l in res:
            print("   " + l)
        report["overlay_log"] = res
        if any(l.startswith("result=shown") for l in res):
            shell("am", "start", "--display", "0", "-a", "android.intent.action.MAIN",
                  "-c", "android.intent.category.LAUNCHER", "-p", YOUTUBE, check=False)
            ask("  YouTube is on the big screen again — start a video, then press Enter… ")
            if yes("Do you see a purple 'WingDeck overlay test' panel on the small screen?"):
                print("  Tap it 3 times…")
                n = count_taps("WDOVERLAY", 3)
                overlay_ok = n >= 3
                (ok if overlay_ok else warn)(f"{n} taps registered")
        shell("am", "startservice", "-n", f"{PKG}/.probe.OverlayProbeService", "-a", "stop", check=False)
    report["overlay_works"] = overlay_ok

    # Verdict
    head("Result")
    if survived and interactive:
        verdict = "A"
        ok("PASS — WingDeck can run its own interactive screen on the small display while another app uses the big one.")
        print("  → Launcher v2 (independent deck with media controls, quick replies, profiles) is a go.")
    elif overlay_ok:
        verdict = "B"
        warn("PARTIAL — an independent screen didn't hold, but an overlay panel works.")
        print("  → Launcher v2 can still happen, built on an overlay panel instead.")
    elif shown:
        verdict = "C"
        warn("LIMITED — the small screen works only while WingDeck itself is in front.")
        print("  → The deck stays a home-screen feature; full dual-screen behaviour goes into custom apps.")
    else:
        verdict = "D"
        fail("BLOCKED — WingDeck couldn't draw on the small screen at all.")
        print("  → Check the phone's Swivel / second-screen settings for an app allow-list, add WingDeck, and re-run.")
    report["verdict"] = verdict
    PROBE_REPORT.write_text(json.dumps(report, indent=2))
    try:
        ensure_running()
        sync_phone_state()
    except Exception:
        pass
    print(f"\n  Full details saved to {PROBE_REPORT.relative_to(ROOT)} — send that file to Claude.")
    shell("am", "force-stop", PKG, check=False)

# --- updates: GitHub (if configured) or the newest WingDeck*.zip in Downloads -------------

UPDATE_INFO = ROOT / "tools" / "update.json"
UPDATE_SOURCE = ROOT / "tools" / "update-source.json"   # {"github": "owner/repo", "branch": "main"}
# Never overwritten by an update: your machine's settings, logs, results and build output.
PROTECTED = ("local.properties", "tools/.browser-sha", "tools/.reddit-sha", "tools/logs/", "tools/update-source.json", "tools/test-results.json",
             "tools/probe-report.json", "tools/.build-stamp.json", "tools/.seen-update", "app/build/",
             ".gradle/", "build/")

def local_version():
    try:
        return int(json.loads(UPDATE_INFO.read_text(encoding="utf-8")).get("version", 0))
    except Exception:
        return 0

def _zip_info(zpath):
    """(version, notes, top_folder) from a WingDeck zip, or None."""
    import zipfile
    try:
        with zipfile.ZipFile(zpath) as z:
            name = next((n for n in z.namelist() if n.endswith("tools/update.json")), None)
            if not name:
                return None
            info = json.loads(z.read(name).decode("utf-8"))
            return int(info.get("version", 0)), info.get("notes", ""), name[: -len("tools/update.json")]
    except Exception:
        return None

DEFAULT_SOURCE = {"github": "KhanAppsDev/Wingdeck", "branch": "main"}

def _github_zip():
    try:
        src = json.loads(UPDATE_SOURCE.read_text(encoding="utf-8"))
    except Exception:
        src = DEFAULT_SOURCE
    repo, branch = src.get("github"), src.get("branch", "main")
    if not repo:
        return None
    import tempfile, urllib.request
    url = f"https://codeload.github.com/{repo}/zip/refs/heads/{branch}"
    dest = Path(tempfile.gettempdir()) / "wingdeck-github.zip"
    with urllib.request.urlopen(url, timeout=30) as r:
        dest.write_bytes(r.read())
    return dest

def find_update():
    """Returns (zip_path, version, notes, source_label) for something newer than this folder, else None."""
    mine = local_version()
    candidates = []
    try:
        g = _github_zip()
        if g:
            candidates.append((g, "GitHub"))
    except Exception as e:
        code = getattr(e, "code", None)
        if code != 404:  # 404 = repo still empty; not worth mentioning
            print(f"  (GitHub check skipped: {e.__class__.__name__})")
    downloads = Path.home() / "Downloads"
    zips = sorted(downloads.glob("WingDeck*.zip"), key=lambda f: f.stat().st_mtime, reverse=True)[:5] \
        if downloads.exists() else []
    candidates += [(z, f"Downloads\\{z.name}") for z in zips]
    best = None
    for path, label in candidates:
        info = _zip_info(path)
        if info and info[0] > mine and (best is None or info[0] > best[1]):
            best = (path, info[0], info[1], label)
    return best

def apply_update(zpath):
    import zipfile
    info = _zip_info(zpath)
    top = info[2] if info else ""
    written = 0
    with zipfile.ZipFile(zpath) as z:
        for member in z.infolist():
            if member.is_dir() or not member.filename.startswith(top):
                continue
            rel = member.filename[len(top):]
            if not rel or rel.startswith(PROTECTED) or ".." in Path(rel).parts:
                continue
            target = ROOT / rel
            target.parent.mkdir(parents=True, exist_ok=True)
            target.write_bytes(z.read(member))
            written += 1
    return written

def cmd_update(_):
    head("Checking for updates")
    print(f"  This folder is v{local_version()}.")
    found = find_update()
    if not found:
        ok("Already up to date. (Checked GitHub and your Downloads folder.)")
        return
    path, version, notes, label = found
    print(f"  Found v{version} in {label}: {notes}")
    n = apply_update(path)
    ok(f"Updated to v{version} ({n} files). Your logs, settings and results were kept.")
    print("  Anything that needs rebuilding happens automatically the next time you install or test.")
    if GUI:
        print("@@RESTART", flush=True)

# --- phone-first: coach, progress, report ----------------------------------------------------

ROADMAP = ROOT / "app" / "src" / "main" / "assets" / "roadmap.json"

def sync_phone_state():
    """Tell the phone things only the PC knows (e.g. the second-screen test result)."""
    try:
        verdict = json.loads(PROBE_REPORT.read_text(encoding="utf-8")).get("verdict")
    except Exception:
        verdict = None
    if verdict:
        broadcast("SET", key="probeVerdict", value=verdict)

def phone_progress():
    logcat_clear()
    broadcast("DUMP")
    f, _ = wait_log("WDPROGRESS", timeout=5)
    return f

def coach_line(o):
    p = o.get("posture", "")
    sym = SYMBOL.get(p, "")
    t = o.get("type")
    if t == "note":
        return f"📝 NOTE FOR CLAUDE: {o.get('text')}"
    if t == "reached":
        return f"📱 {sym} {p}: you're holding it right"
    if t == "rating":
        v = o.get("value")
        return f"{'👍' if v != 'bad' else '👎'} {sym} {p}: " + {"good": "love it", "bad": "wants changes",
                                                              "good_after_tweak": "good after tweaks"}.get(v, v)
    if t == "tweak":
        return f"   ✎ {sym} {o.get('key')}: {o.get('from')} → {o.get('to')}"
    if t == "record_angle":
        return f"   ⊙ {sym} angle re-recorded" + ("" if o.get("ok") else " (failed — hold steady and retry)")
    if t == "skip":
        return f"   ↷ {sym} {p} skipped"
    if t == "coach_done":
        return "🎉 All 7 states signed off!\n" + "\n".join("   " + l for l in str(o.get("likings", "")).splitlines())
    if t == "coach_close":
        return "   Coach closed on the phone."
    return None

def cmd_coach(_):
    head("PHONE COACH · pick up the phone and follow its prompts")
    ensure_app(False, set_home=True)
    ensure_running()
    sync_phone_state()
    logcat_clear()
    shell("am", "start", "-n", HOME, "--ez", "coach", "true", check=False)
    print("  The coach card is now on the phone's screen. Everything you tap there shows up here.")
    print("  Press Stop when you're done.\n")
    p = subprocess.Popen([ADB, "logcat", "-s", "WingDeck:*", "-v", "raw"], stdout=subprocess.PIPE,
                         text=True, encoding="utf-8", errors="replace")
    try:
        for line in p.stdout:
            if "WDCOACH " in line:
                try:
                    o = json.loads(line.split("WDCOACH ", 1)[1])
                except json.JSONDecodeError:
                    continue
                msg = coach_line(o)
                if msg:
                    print(msg, flush=True)
                if o.get("type") in ("coach_done", "coach_close"):
                    break
            elif "WDPOSTURE" in line and "source=sensor" in line or "WDPOSTURE" in line and "source=display" in line:
                f = dict(re.findall(r"(\w+)=(\S+)", line))
                print(f"      phone is now {SYMBOL.get(f.get('posture'), '?')} {f.get('posture')}", flush=True)
    except KeyboardInterrupt:
        print("\n  Stopped watching (the coach keeps working on the phone).")
    finally:
        p.terminate()
    cmd_progress(None)

def cmd_calc(_):
    head("WINGCALC · opening the calculator on the phone")
    ensure_app(False, set_home=False)
    shell("am", "start", "-n", f"{PKG}/.calc.CalculatorActivity", check=False)
    print("  Try it in each position: closed upright, closed sideways, open (T), open and turned (⊢ / ⊣).")
    print("  The keys move between the two screens as you change how you hold it.")
    print("  Anything you'd change: WingDeck home → ⚙ Settings → Tell Claude.")

BROWSER_PKG = "info.plateaukao.einkbro.wing"
BROWSER_BASE = "https://raw.githubusercontent.com/KhanAppsDev/Wingdeck/browser-apk/"
BROWSER_STAMP = ROOT / "tools" / ".browser-sha"

def cmd_browser(_):
    """Install (or update) WingBrowser from the copy GitHub built, then open it."""
    import urllib.request, tempfile
    head("WINGBROWSER · open-source browser (EinkBro) with a small-screen control deck")
    try:
        latest = urllib.request.urlopen(BROWSER_BASE + "sha.txt", timeout=20).read().decode().strip()
    except Exception as e:
        fail(f"Couldn't reach GitHub to check for the browser ({e.__class__.__name__}). Check your internet and retry.")
        return
    have = BROWSER_STAMP.read_text().strip() if BROWSER_STAMP.exists() else ""
    on_phone = f"package:{BROWSER_PKG}" in shell("pm", "list", "packages", BROWSER_PKG, check=False)
    if on_phone and have == latest:
        ok(f"Phone already has the latest WingBrowser ({latest}).")
    else:
        print(f"  Downloading WingBrowser {latest} (about 21 MB)…")
        apk = Path(tempfile.gettempdir()) / "wingbrowser.apk"
        with urllib.request.urlopen(BROWSER_BASE + "wingbrowser.apk", timeout=120) as r:
            apk.write_bytes(r.read())
        print("  Installing… (if the phone shows a Play Protect prompt, tap Install)")
        out = run([ADB, "install", "-r", str(apk)], check=False)
        if "Success" not in out:
            fail("Install failed:\n" + out)
            return
        BROWSER_STAMP.write_text(latest)
        ok("Installed WingBrowser")
    shell("appops", "set", BROWSER_PKG, "SYSTEM_ALERT_WINDOW", "allow", check=False)
    shell("monkey", "-p", BROWSER_PKG, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    print("  It's open on the phone. Swivel the phone open: the small screen becomes the control deck")
    print("  (back, forward, tabs, paging, reader mode, text size, bookmarks). Close it and the deck goes away.")

def cmd_mtg(_):
    head("WINGMTG · Magic card and deck companion")
    ensure_app(False, set_home=False)
    shell("am", "start", "-n", f"{PKG}/.mtg.MtgActivity", check=False)
    print("  Big screen: the card (art, rules text, price, rulings). Small screen: Deck / Find / Life tabs.")
    print("  To load a deck: on Moxfield open the deck → More → Export → copy the text, then tap Import deck.")

REDDIT_PKG = "org.quantumbadger.redreader.wing"
REDDIT_BASE = "https://raw.githubusercontent.com/KhanAppsDev/Wingdeck/reddit-apk/"

def install_from_github(title, base, apk_name, pkg, stamp_name):
    """Download an app GitHub built for us and install it, skipping if the phone already has it."""
    import urllib.request, tempfile
    try:
        latest = urllib.request.urlopen(base + "sha.txt", timeout=20).read().decode().strip()
    except Exception as e:
        fail(f"{title} isn't available from GitHub yet ({e.__class__.__name__}).")
        return False
    stamp = ROOT / "tools" / stamp_name
    have = stamp.read_text().strip() if stamp.exists() else ""
    on_phone = f"package:{pkg}" in shell("pm", "list", "packages", pkg, check=False)
    if on_phone and have == latest:
        ok(f"Phone already has the latest {title} ({latest}).")
    else:
        print(f"  Downloading {title} {latest}…")
        apk = Path(tempfile.gettempdir()) / apk_name
        with urllib.request.urlopen(base + apk_name, timeout=180) as r:
            apk.write_bytes(r.read())
        print("  Installing… (if the phone shows a Play Protect prompt, tap Install)")
        out = run([ADB, "install", "-r", str(apk)], check=False)
        if "Success" not in out:
            fail("Install failed:\n" + out)
            return False
        stamp.write_text(latest)
        ok(f"Installed {title}")
    shell("monkey", "-p", pkg, "-c", "android.intent.category.LAUNCHER", "1", check=False)
    return True

def cmd_reddit(_):
    head("WINGREDDIT · open-source Reddit app (RedReader)")
    if install_from_github("WingReddit", REDDIT_BASE, "wingreddit.apk", REDDIT_PKG, ".reddit-sha"):
        print("  It's open on the phone. This is the plain app for now; the small-screen panel comes next.")

def cmd_progress(_):
    head("PROJECT PROGRESS")
    f = None
    if installed():
        ensure_running()
        sync_phone_state()
        f = phone_progress()
    if f:
        print(f"Project progress: {f.get('percent')}%")
        print(f"  Next up: {f.get('next', 'none').replace('_', ' ')}")
        print(f"  Coach: {f.get('coach')}/7 states signed off · angles calibrated: {f.get('calibrated')}/5")
        print(f"  Second-screen test: {f.get('probe')} · app launches learned: {f.get('launches')} · "
              f"ratings/tweaks saved: {f.get('feedback')}")
    else:
        print("  (Phone not connected — showing the plan only.)")
    try:
        road = json.loads(ROADMAP.read_text(encoding="utf-8"))
        icon = {"done": "✔", "active": "◐", "next": "→", "later": "·"}
        for ph in road["phases"]:
            print(f"\n  {ph['name'].upper()}")
            for it in ph["items"]:
                st = it.get("status", "auto")
                print(f"   {icon.get(st, '◐')} {it['title']}" + ("  (see phone for live status)" if "auto" in it else ""))
    except Exception:
        pass

def cmd_report(_):
    head("REPORT FOR CLAUDE")
    parts = [f"WingDeck report · {time.strftime('%Y-%m-%d %H:%M')} · toolkit v{local_version()}"]
    if installed():
        ensure_running()
        f = phone_progress()
        if f:
            parts.append("Progress: " + " ".join(f"{k}={v}" for k, v in f.items()))
        fb = shell("run-as", PKG, "cat", "files/feedback.jsonl", check=False)
        lines = [l for l in fb.splitlines() if l.startswith("{")]
        parts.append(f"Phone feedback ({len(lines)} events, newest last):")
        for l in lines[-150:]:
            try:
                msg = coach_line(json.loads(l))
            except json.JSONDecodeError:
                msg = None
            if msg:
                parts.append(msg)
        broadcast("DUMP")
        _, st = wait_log("WDSTATE", timeout=4)
        if st:
            parts.append("Settings: " + st.split("cfg:", 1)[-1].strip())
    for name in ("probe-report.json", "test-results.json"):
        f = ROOT / "tools" / name
        if f.exists():
            parts.append(f"{name}: " + f.read_text(encoding="utf-8")[:3000])
    logs = sorted(LOG_DIR.glob("wingdeck-*.log"))
    if logs:
        tail = logs[-1].read_text(encoding="utf-8", errors="replace").splitlines()[-60:]
        parts.append("Last log lines:\n" + "\n".join(tail))
    text = "\n".join(parts)
    out = LOG_DIR / "report-for-claude.txt"
    out.write_text(text, encoding="utf-8")
    copied = False
    if os.name == "nt":
        r = subprocess.run(["powershell", "-NoProfile", "-Command",
                            f"Get-Content -Raw -Encoding UTF8 '{out}' | Set-Clipboard"], capture_output=True)
        copied = r.returncode == 0
    ok(("Copied to your clipboard — paste it into the chat with Claude. " if copied else "") +
       f"Also saved to {out.relative_to(ROOT)}")

def cmd_status(_):
    head("What's already set up")
    ok(f"WingDeck toolkit: v{local_version()}")
    jh = os.environ.get("JAVA_HOME")
    if jh:
        v = [l for l in run([os.path.join(jh, "bin", "java"), "-version"], check=False).splitlines() if "version" in l]
        ok(f"Java: {v[0].strip() if v else jh}")
    else:
        warn("Java: not found (Android Studio's)")
    ok(f"Python: {sys.version.split()[0]}")
    ok(f"adb: {ADB}") if os.path.exists(ADB) or ADB == "adb" else warn("adb: not found")
    want_gradle = GRADLE_VERSION_RE.search((ROOT / "gradle" / "wrapper" / "gradle-wrapper.properties").read_text()).group(1)
    dists = Path.home() / ".gradle" / "wrapper" / "dists" / f"gradle-{want_gradle}-bin"
    (ok if dists.exists() else warn)(f"Gradle {want_gradle}: " + ("already downloaded" if dists.exists()
                                     else "not downloaded yet (first build fetches it once)"))
    for kind in ("debug", "release"):
        built = read_stamp().get(kind)
        if built:
            current = built == expected_version(kind == "release")
            print(f"  · Last {kind} build: {built}" + ("" if current else "  (out of date — will rebuild)"))
    devs = [d for d in adb_list() if len(d) > 1]
    if not any(d[1] == "device" for d in devs):
        warn("Phone: not connected" + (f" ({devs[0][1]})" if devs else "") + " — plug it in, or use D")
        return
    model = shell("getprop", "ro.product.model", check=False)
    ok(f"Phone: {model} connected")
    have, want = phone_version(), expected_version(False)
    if not have:
        print("  · WingDeck: not on the phone yet")
    elif have in (want, expected_version(True)):
        ok(f"WingDeck on phone: {have} (up to date — nothing to rebuild)")
    else:
        print(f"  · WingDeck on phone: {have} (this folder has newer code: {want})")

def cmd_watch(_):
    head("Live posture feed (Ctrl+C to stop) — move the phone around")
    logcat_clear()
    p = subprocess.Popen([ADB, "logcat", "-s", "WingDeck:*", "-v", "time"], stdout=subprocess.PIPE,
                         text=True, encoding="utf-8", errors="replace")
    try:
        for line in p.stdout:
            f = dict(re.findall(r"(\w+)=(\S+)", line))
            if "WDPOSTURE" in line:
                print(f"{time.strftime('%H:%M:%S')}  {SYMBOL.get(f.get('posture'), '?'):>2}  {f.get('posture'):<9} "
                      f"via {f.get('source'):<8} settle {f.get('detect_ms')} ms  redraw {f.get('render_ms')} ms  small={f.get('secondary')}")
            elif "WD" in line:
                print("   " + line.strip())
    except KeyboardInterrupt:
        p.terminate()

def cmd_dump(_):
    ensure_running()
    broadcast("DUMP")
    _, line = wait_log("WDSTATE", timeout=5)
    print(line.split("WDSTATE", 1)[1].strip() if line else "No response.")

def cmd_sim(a):
    broadcast("SIMULATE", posture=a.posture.upper())
    ok(f"Simulating {a.posture.upper()}" if a.posture.upper() != "AUTO" else "Back to real sensors")

def cmd_set(a):
    broadcast("SET", key=a.key, value=a.value or "")
    ok(f"{a.key} = {a.value or '(default)'}")

def cmd_revert(_):
    head("Revert to the stock LG launcher")
    print("  1) Keep WingDeck installed, just pick a different Home app on the phone")
    print("  2) Uninstall WingDeck completely (stock launcher takes over)")
    choice = ask("  Choose 1 or 2: ", choices=["1", "2"],
                 labels={"1": "Keep WingDeck, pick LG Home", "2": "Uninstall WingDeck"})
    if choice == "1":
        shell("am", "start", "-a", "android.settings.HOME_SETTINGS", check=False)
        ok("Opened Default home app settings on the phone — choose the LG launcher (Home).")
    else:
        print(run([ADB, "uninstall", PKG], check=False))
        ok("Uninstalled. Press Home on the phone; it returns to the LG launcher.")

def main():
    ap = argparse.ArgumentParser(description="WingDeck PC companion")
    sub = ap.add_subparsers(dest="cmd", required=True)
    sub.add_parser("check").set_defaults(fn=cmd_check)
    sub.add_parser("doctor", help="deep USB/adb connection check").set_defaults(fn=cmd_doctor)
    sub.add_parser("usbwatch", help="live USB monitor").set_defaults(fn=cmd_usbwatch)
    for n, fn in (("build", cmd_build), ("deploy", cmd_deploy)):
        p = sub.add_parser(n)
        p.add_argument("--release", action="store_true")
        p.add_argument("--force", action="store_true", help="rebuild and reinstall even if up to date")
        p.set_defaults(fn=fn)
    sub.add_parser("status").set_defaults(fn=cmd_status)
    sub.add_parser("update", help="apply the newest WingDeck update").set_defaults(fn=cmd_update)
    sub.add_parser("coach", help="guided on-phone test").set_defaults(fn=cmd_coach)
    sub.add_parser("calc", help="open WingCalc on the phone").set_defaults(fn=cmd_calc)
    sub.add_parser("browser", help="install/open WingBrowser").set_defaults(fn=cmd_browser)
    sub.add_parser("mtg", help="open WingMTG").set_defaults(fn=cmd_mtg)
    sub.add_parser("reddit", help="install/open WingReddit").set_defaults(fn=cmd_reddit)
    sub.add_parser("progress", help="overall project progress").set_defaults(fn=cmd_progress)
    sub.add_parser("report", help="copy a report for Claude").set_defaults(fn=cmd_report)
    p = sub.add_parser("calibrate")
    p.add_argument("--only", nargs="+", type=str.upper, choices=SWIVEL_ORDER)
    p.set_defaults(fn=cmd_calibrate)
    p = sub.add_parser("test")
    p.add_argument("--simulate", action="store_true", help="force each state over adb instead of moving the phone")
    p.add_argument("--only", nargs="+", type=str.upper, choices=ORDER)
    p.add_argument("--shots", action="store_true", help="save screenshots of both screens per state")
    p.set_defaults(fn=cmd_test)
    p = sub.add_parser("probe", help="second-screen test (run this first)")
    p.add_argument("--no-build", action="store_true")
    p.add_argument("--force", action="store_true")
    p.add_argument("--skip-overlay", action="store_true")
    p.set_defaults(fn=cmd_probe)
    sub.add_parser("watch").set_defaults(fn=cmd_watch)
    sub.add_parser("dump").set_defaults(fn=cmd_dump)
    p = sub.add_parser("sim")
    p.add_argument("posture", help="CLOSED WIDE T INVERTED LEFT RIGHT FLAT or AUTO")
    p.set_defaults(fn=cmd_sim)
    p = sub.add_parser("set")
    p.add_argument("key")
    p.add_argument("value", nargs="?")
    p.set_defaults(fn=cmd_set)
    sub.add_parser("revert").set_defaults(fn=cmd_revert)
    a = ap.parse_args()
    if os.name == "nt":
        os.system("")  # enable ANSI colours on Windows terminals
        try:
            sys.stdout.reconfigure(encoding="utf-8")
        except Exception:
            pass
    if GUI and os.name == "nt":
        import signal
        def _stop(*_):
            raise KeyboardInterrupt
        signal.signal(signal.SIGBREAK, _stop)
    LOG_DIR.mkdir(parents=True, exist_ok=True)
    sys.stdout = Tee(sys.stdout, LOG_DIR / f"wingdeck-{time.strftime('%Y-%m-%d')}.log")
    print(f"\n===== {time.strftime('%H:%M:%S')}  wingdeck {' '.join(sys.argv[1:])} =====")
    a.fn(a)

if __name__ == "__main__":
    main()
