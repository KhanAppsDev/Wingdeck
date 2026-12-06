#!/usr/bin/env python3
"""
WingDeck control window — buttons instead of typed menus.

Runs tools/wingdeck.py underneath (same tests, same logs). When the script asks something,
it prints an "@@ASK {...}" line; this window turns that into Yes/No buttons, option buttons,
or a text box. Standard library only (tkinter ships with Python on Windows).
"""
import json
import os
import queue
import re
import subprocess
import sys
import threading
import time
import tkinter as tk
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / "tools"
SCRIPT = TOOLS / "wingdeck.py"
LOG_DIR = TOOLS / "logs"
UPDATE_FILE = TOOLS / "update.json"
SEEN_FILE = TOOLS / ".seen-update"

sys.path.insert(0, str(TOOLS))
import wingdeck as wd  # noqa: E402  (shared helpers: fingerprint, phone checks)

BG, PANEL, FG, DIM = "#101214", "#181b1f", "#e6e6e6", "#7d8590"
ACCENT, GOOD, BAD, WARN = "#7fd1ff", "#5fd38d", "#ff6b6b", "#f2c94c"
FONT, MONO = ("Segoe UI", 11), ("Consolas", 10)

ACTIONS = [
    ("PROJECT", [
        ("Project progress", "progress", "How far along everything is, and what's next"),
        ("Copy report for Claude", "report", "Puts your phone feedback + logs on the clipboard"),
    ]),
    ("APPS", [
        ("Open WingCalc on phone", "calc", "The calculator: keys move between screens as you turn the phone"),
        ("Open WingMTG on phone", "mtg", "Magic card lookup: card on the big screen, search / art / rulings on the small one"),
        ("Install / open WingBrowser", "browser", "Open-source browser with a control deck on the small screen"),
        ("Install / open WingReddit", "reddit", "Open-source Reddit app (RedReader)"),
    ]),
    ("PHONE", [
        ("Status", "status", "What's installed, built and on the phone"),
        ("Check phone", "check", "Connection + displays"),
        ("Deep connection check", "doctor", "Phone not found? Start here"),
    ]),
    ("WINGDECK LAUNCHER", [
        ("Second-screen test", "probe", "Can WingDeck use the 3.9\" screen?"),
        ("Install / update launcher", "deploy", "Builds only if the code changed"),
        ("Calibrate angles", "calibrate", "Teach it how you hold each swivel angle"),
        ("Test all 7 states", "test", "Move the phone, answer Yes/No"),
        ("Live posture feed", "watch", "See every state change as it happens"),
    ]),
    ("OTHER", [
        ("Back to LG launcher", "revert", "Undo WingDeck as home screen"),
        ("Release build", "deploy --release", "Optimised final build"),
        ("Open logs folder", None, ""),
    ]),
]


class App:
    def __init__(self, root: tk.Tk):
        self.root = root
        self.proc = None
        self.q: "queue.Queue[tuple]" = queue.Queue()
        self.action_buttons = []
        root.title("WingDeck")
        root.geometry("1180x820")
        root.minsize(900, 600)
        root.configure(bg=BG)

        # ---- left: action buttons
        left = tk.Frame(root, bg=PANEL, padx=14, pady=12)
        left.pack(side="left", fill="y")
        tk.Label(left, text="WingDeck", bg=PANEL, fg=ACCENT, font=("Segoe UI Semibold", 18)).pack(anchor="w")
        tk.Label(left, text=f"LG Wing launcher toolkit · v{wd.local_version()}", bg=PANEL, fg=DIM,
                 font=FONT).pack(anchor="w", pady=(0, 8))
        self.update_btn = tk.Button(left, text="⬇  Get updates", anchor="w", font=("Segoe UI Semibold", 12), width=24,
                                    bg="#1d2b38", fg=ACCENT, activebackground="#24384a", activeforeground=ACCENT,
                                    relief="flat", bd=0, highlightthickness=0, padx=12, pady=6, cursor="hand2",
                                    command=lambda: self.run("update"))
        self.update_btn.pack(anchor="w", pady=(2, 0), fill="x")
        self.action_buttons.append(self.update_btn)
        coach = tk.Button(left, text="📱  Start coach on phone", anchor="w", font=("Segoe UI Semibold", 12), width=24,
                          bg="#1f3a2a", fg=GOOD, activebackground="#264a35", activeforeground=GOOD,
                          relief="flat", bd=0, highlightthickness=0, padx=12, pady=8, cursor="hand2",
                          command=lambda: self.run("coach"))
        coach.pack(anchor="w", pady=(6, 0), fill="x")
        self._tooltip(coach, "Guided test on the phone: it tells you how to hold it, you tap 👍/👎")
        self.action_buttons.append(coach)
        for section, items in ACTIONS:
            tk.Label(left, text=section, bg=PANEL, fg=DIM, font=("Segoe UI Semibold", 9)).pack(anchor="w", pady=(9, 3))
            for label, args, tip in items:
                b = tk.Button(left, text=label, anchor="w", font=("Segoe UI", 11), width=24,
                              bg="#22272e", fg=FG, activebackground="#2d333b", activeforeground=FG,
                              relief="flat", bd=0, highlightthickness=0, padx=12, pady=5, cursor="hand2",
                              command=(lambda a=args: self.run(a)) if args else self.open_logs)
                b.pack(anchor="w", pady=1, fill="x")
                if tip:
                    self._tooltip(b, tip)
                if args:
                    self.action_buttons.append(b)

        # ---- right: status, output, prompt
        right = tk.Frame(root, bg=BG)
        right.pack(side="left", fill="both", expand=True)

        top = tk.Frame(right, bg=BG, padx=12, pady=8)
        top.pack(fill="x")
        self.phone_lbl = tk.Label(top, text="Phone: checking…", bg=BG, fg=DIM, font=FONT)
        self.phone_lbl.pack(side="left")
        self.app_lbl = tk.Label(top, text="", bg=BG, fg=DIM, font=FONT)
        self.app_lbl.pack(side="left", padx=18)
        self.proj_lbl = tk.Label(top, text="Project: press Project progress", bg=BG, fg=DIM, font=FONT, cursor="hand2")
        self.proj_lbl.pack(side="left")
        self.proj_lbl.bind("<Button-1>", lambda e: self.run("progress"))
        self.stop_btn = tk.Button(top, text="■  Stop", font=FONT, bg="#3a1f22", fg=BAD, relief="flat",
                                  padx=12, state="disabled", command=self.stop, cursor="hand2")
        self.stop_btn.pack(side="right")

        self.banner = tk.Label(right, text="", bg="#1d2b38", fg=ACCENT, font=FONT, anchor="w", padx=12, pady=6,
                               justify="left", wraplength=820)

        out_frame = tk.Frame(right, bg=BG, padx=12)
        out_frame.pack(fill="both", expand=True)
        self.out = tk.Text(out_frame, bg="#0b0d0f", fg=FG, insertbackground=FG, font=MONO, wrap="word",
                           relief="flat", padx=10, pady=8, state="disabled")
        sb = tk.Scrollbar(out_frame, command=self.out.yview)
        self.out.configure(yscrollcommand=sb.set)
        sb.pack(side="right", fill="y")
        self.out.pack(side="left", fill="both", expand=True)
        for tag, color in (("good", GOOD), ("bad", BAD), ("warn", WARN), ("head", ACCENT),
                           ("old", DIM), ("me", "#c792ea"), ("ask", "#f0a3ff")):
            self.out.tag_configure(tag, foreground=color)
        self.out.tag_configure("head", font=("Consolas", 11, "bold"))

        self.prompt = tk.Frame(right, bg=PANEL, padx=12, pady=10)
        self.prompt.pack(fill="x", padx=12, pady=(6, 12))
        self._idle_prompt()

        self.load_history()
        self.root.after(50, self.pump)
        self.refresh_status()
        self.check_update()

    # ---------------------------------------------------------------- output
    def write(self, text, tag=None):
        self.out.configure(state="normal")
        self.out.insert("end", text, tag)
        self.out.see("end")
        self.out.configure(state="disabled")

    def write_line(self, line):
        s = line.rstrip("\n")
        t = s.lstrip()
        tag = None
        if t.startswith("✔"):
            tag = "good"
        elif t.startswith("✘"):
            tag = "bad"
        elif t.startswith("!"):
            tag = "warn"
        elif t.startswith("=====") or (t and t.upper() == t and any(ch.isalpha() for ch in t) and len(t) < 90) \
                or re.match(r"^(STEP|Stage|State|Result|Summary)\b", t):
            tag = "head"
        elif t.startswith("[WingDeck Test Runner]"):
            tag = "ask"
        self.write(s + "\n", tag)

    def load_history(self):
        logs = sorted(LOG_DIR.glob("wingdeck-*.log")) if LOG_DIR.exists() else []
        if not logs:
            self.write("Welcome! Pick an action on the left.\n", "head")
            return
        lines = logs[-1].read_text(encoding="utf-8", errors="replace").splitlines()[-300:]
        self.write(f"— earlier ({logs[-1].name}) —\n", "old")
        for l in lines:
            self.write(l + "\n", "old")
        self.write("— now —\n\n", "old")

    # ---------------------------------------------------------------- running
    def run(self, args):
        if self.proc:
            self.flash("Something is already running — finish it or press Stop.")
            return
        for b in self.action_buttons:
            b.configure(state="disabled")
        self.stop_btn.configure(state="normal")
        env = os.environ.copy()
        env.update(WINGDECK_GUI="1", PYTHONUNBUFFERED="1", PYTHONIOENCODING="utf-8")
        flags = 0
        if os.name == "nt":
            flags = subprocess.CREATE_NEW_PROCESS_GROUP | subprocess.CREATE_NO_WINDOW
        self.proc = subprocess.Popen([sys.executable, "-u", str(SCRIPT)] + args.split(), cwd=ROOT, env=env,
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, encoding="utf-8", errors="replace", bufsize=1,
                                     creationflags=flags)
        threading.Thread(target=self._reader, args=(self.proc,), daemon=True).start()
        self._idle_prompt("Running…")

    def _reader(self, proc):
        for line in proc.stdout:
            self.q.put(("line", line))
        self.q.put(("done", proc.wait()))

    def pump(self):
        try:
            while True:
                kind, val = self.q.get_nowait()
                if kind == "line":
                    if val.startswith("@@RESTART"):
                        self._restart = True
                    elif val.startswith("@@ASK "):
                        try:
                            self.show_prompt(json.loads(val[6:]))
                        except json.JSONDecodeError:
                            self.write_line(val)
                    else:
                        m = re.search(r"Project progress: (\d+)%", val)
                        if m:
                            self.proj_lbl.configure(text=f"Project: {m.group(1)}% done", fg=ACCENT)
                        self.write_line(val)
                elif kind == "done":
                    self.finished(val)
                elif kind == "status":
                    self._apply_status(*val)
        except queue.Empty:
            pass
        self.root.after(50, self.pump)

    def finished(self, code):
        self.proc = None
        if getattr(self, "_restart", False):
            self.write("Restarting the window with the new version…\n", "head")
            self.root.after(800, self._relaunch)
            return
        for b in self.action_buttons:
            b.configure(state="normal")
        self.stop_btn.configure(state="disabled")
        self.write(f"\n{'─' * 60}\n\n", "old")
        self._idle_prompt()
        self.refresh_status()

    def stop(self):
        p = self.proc
        if not p:
            return
        try:
            if os.name == "nt":
                import signal
                p.send_signal(signal.CTRL_BREAK_EVENT)
            else:
                p.send_signal(2)
        except Exception:
            pass
        self.root.after(3000, lambda: p.poll() is None and p.kill())

    # ---------------------------------------------------------------- questions
    def _clear_prompt(self):
        for w in self.prompt.winfo_children():
            w.destroy()

    def _idle_prompt(self, text="Pick an action on the left."):
        self._clear_prompt()
        tk.Label(self.prompt, text=text, bg=PANEL, fg=DIM, font=FONT).pack(anchor="w")

    def show_prompt(self, spec):
        self._clear_prompt()
        prompt, choices, labels = spec.get("prompt", ""), spec.get("choices"), spec.get("labels") or {}
        self.write(prompt + "\n", "ask")
        tk.Label(self.prompt, text=prompt, bg=PANEL, fg=FG, font=("Segoe UI", 12), wraplength=780,
                 justify="left").pack(anchor="w", pady=(0, 8))
        row = tk.Frame(self.prompt, bg=PANEL)
        row.pack(anchor="w", fill="x")

        def big(parent, text, value, color="#22272e", fg=FG):
            return tk.Button(parent, text=text, font=("Segoe UI Semibold", 12), bg=color, fg=fg, relief="flat",
                             padx=18, pady=8, cursor="hand2", command=lambda: self.answer(value))

        if choices and sorted(choices) == ["n", "y"]:
            big(row, "Yes", "y", "#1f3a2a", GOOD).pack(side="left", padx=(0, 8))
            big(row, "No", "n", "#3a1f22", BAD).pack(side="left")
            self.root.bind("<Key-y>", lambda e: self.answer("y"))
            self.root.bind("<Key-n>", lambda e: self.answer("n"))
        elif choices:
            col, r = 0, tk.Frame(row, bg=PANEL)
            r.pack(anchor="w")
            for ch in choices:
                b = big(r, labels.get(ch, ch), ch)
                b.configure(font=FONT, padx=12, pady=6)
                b.grid(row=col // 3, column=col % 3, sticky="ew", padx=3, pady=3)
                col += 1
        else:
            entry = tk.Entry(row, font=("Segoe UI", 12), bg="#0b0d0f", fg=FG, insertbackground=FG, relief="flat",
                             width=40)
            needs_text = not re.search(r"press enter|Press Enter", prompt)
            if needs_text:
                entry.pack(side="left", ipady=6, padx=(0, 8))
                entry.focus_set()
                entry.bind("<Return>", lambda e: self.answer(entry.get()))
                send = big(row, "Send", "")
                send.configure(command=lambda: self.answer(entry.get()))
                send.pack(side="left")
            else:
                btn = big(row, "Continue  ▶", "", "#1d2b38", ACCENT)
                btn.pack(side="left")
                btn.focus_set()
                self.root.bind("<Return>", lambda e: self.answer(""))

    def answer(self, value):
        p = self.proc
        for k in ("<Key-y>", "<Key-n>", "<Return>"):
            self.root.unbind(k)
        if not p or p.stdin is None:
            return
        self.write(f"  → {value if value else '(continue)'}\n", "me")
        try:
            p.stdin.write(value + "\n")
            p.stdin.flush()
        except OSError:
            pass
        self._idle_prompt("Running…")

    # ---------------------------------------------------------------- status bar
    def refresh_status(self):
        if getattr(self, "_status_busy", False):
            return
        self._status_busy = True
        threading.Thread(target=self._status_worker, daemon=True).start()
        self.root.after(8000, self._periodic_status)

    def _periodic_status(self):
        if not self.proc:
            self.refresh_status()
        else:
            self.root.after(8000, self._periodic_status)

    def _status_worker(self):
        phone, app = "Phone: not connected", ""
        try:
            devs = [d for d in wd.adb_list() if len(d) > 1]
            states = {d[1] for d in devs}
            if "device" in states:
                phone = "📱 Phone connected"
                have = wd.phone_version()
                want = wd.expected_version(False)
                if not have:
                    app = "WingDeck: not on phone yet"
                elif have in (want, wd.expected_version(True)):
                    app = f"WingDeck {have.split('+')[0]}: up to date"
                else:
                    app = "WingDeck: newer code here — Install/update applies it"
            elif "unauthorized" in states:
                phone = "Phone: tap Allow on the phone"
            elif devs:
                phone = f"Phone: {devs[0][1]}"
        except Exception as e:  # never let the status bar crash the window
            phone = f"Phone: unknown ({e.__class__.__name__})"
        self.q.put(("status", (phone, app)))

    def _apply_status(self, phone, app):
        self._status_busy = False
        color = GOOD if "connected" in phone and "not" not in phone else WARN
        self.phone_lbl.configure(text=phone, fg=color)
        self.app_lbl.configure(text=app, fg=GOOD if "up to date" in app else (WARN if app else DIM))

    # ---------------------------------------------------------------- updates
    def check_update(self):
        """On open: say what's new once. Then look for newer versions every few minutes."""
        try:
            info = json.loads(wd.UPDATE_INFO.read_text(encoding="utf-8"))
            seen = SEEN_FILE.read_text().strip() if SEEN_FILE.exists() else ""
            if str(info.get("version")) != seen:
                self.show_banner(f"✓  You're on v{info.get('version')}: {info.get('notes', '')}   (click to hide)",
                                 lambda: SEEN_FILE.write_text(str(info.get("version"))))
        except Exception:
            pass
        self._look_for_update()

    def _look_for_update(self):
        if not self.proc:
            threading.Thread(target=self._update_worker, daemon=True).start()
        self.root.after(5 * 60 * 1000, self._look_for_update)

    def _update_worker(self):
        try:
            found = wd.find_update()
        except Exception:
            found = None
        if found:
            _, version, notes, label = found
            self.root.after(0, lambda: self.show_banner(
                f"⬆  Update v{version} is ready ({label}): {notes}   → press Get updates", None))

    def show_banner(self, text, on_click):
        self.banner.configure(text=text)
        self.banner.pack(fill="x", padx=12, before=self.out.master)

        def click(_):
            if on_click:
                on_click()
            self.banner.pack_forget()
        self.banner.bind("<Button-1>", click)

    def _relaunch(self):
        subprocess.Popen([sys.executable, str(Path(__file__).resolve())], cwd=ROOT)
        self.root.destroy()

    # ---------------------------------------------------------------- misc
    def open_logs(self):
        LOG_DIR.mkdir(parents=True, exist_ok=True)
        if os.name == "nt":
            os.startfile(LOG_DIR)

    def flash(self, msg):
        self.write(msg + "\n", "warn")

    def _tooltip(self, widget, text):
        tip = {}

        def show(_):
            tip["w"] = w = tk.Toplevel(widget)
            w.wm_overrideredirect(True)
            w.geometry(f"+{widget.winfo_rootx() + widget.winfo_width() + 6}+{widget.winfo_rooty() + 4}")
            tk.Label(w, text=text, bg="#2d333b", fg=FG, font=("Segoe UI", 10), padx=8, pady=4).pack()

        def hide(_):
            if tip.get("w"):
                tip["w"].destroy()
                tip["w"] = None
        widget.bind("<Enter>", show)
        widget.bind("<Leave>", hide)

    def on_close(self):
        if self.proc:
            self.stop()
            self.root.after(500, self.root.destroy)
        else:
            self.root.destroy()


def main():
    root = tk.Tk()
    try:
        root.tk.call("tk", "scaling", 1.25)
    except tk.TclError:
        pass
    app = App(root)
    root.protocol("WM_DELETE_WINDOW", app.on_close)
    root.mainloop()


if __name__ == "__main__":
    main()
