"""Cửa sổ trạng thái của PhonePad (thay cho trang mã QR trên trình duyệt trước đây).

Thread chính chạy Tk; máy chủ (aiohttp + UDP) chạy trong ServerThread. Mọi print() của chương
trình được chuyển vào ô nhật ký của cửa sổ (bản exe không có console).
"""
import ctypes
import json
import os
import queue
import sys
import threading
import time
import tkinter as tk
import webbrowser
from pathlib import Path
from tkinter import messagebox

import customtkinter as ctk

import bt_link
import ffmpeg_fetch
import i18n
import keeper
import paths
import server
import updater
import video_control
import winlist
from i18n import L, t
from session import PAD_LIB
from version import VERSION

VIGEM_URL = "https://github.com/nefarius/ViGEmBus/releases/latest"
# cùng bảng màu với app Android (Ui.kt) và trình sửa (static/index.html)
BG, CARD, CARD2, LINE = "#111318", "#1b1e26", "#252a36", "#2e3442"
TEXT, GREY, ACCENT, HOVER = "#e8eaf0", "#9aa1b2", "#3d8bff", "#2f74dd"
GREEN, RED = "#3ddc84", "#ff6b6b"
# hình vẽ trong phông biểu tượng có sẵn của Windows 10/11
ICON = {"link": "\ue71b", "tv": "\ue7f4", "phone": "\ue8ea", "globe": "\ue774", "pad": "\ue7fc", "bt": "\ue702",
        "open": "\ue70d", "shut": "\ue76c"}


def font(size=13, bold=False):
    return ctk.CTkFont("Segoe UI", size, "bold" if bold else "normal")


def label(parent, text="", size=13, color=TEXT, bold=False, wrap=0, **kw):
    return ctk.CTkLabel(parent, text=text, font=font(size, bold), text_color=color, height=0, wraplength=wrap,
                        justify="left", anchor="w", **kw)


def icon(parent, name, size=16, color=ACCENT):
    return ctk.CTkLabel(parent, text=ICON[name], font=("Segoe MDL2 Assets", size), text_color=color, height=0)


def button(parent, text, command, primary=False, **kw):
    b = ctk.CTkButton(parent, text=text, command=command, font=font(13), height=32, width=0, corner_radius=8,
                      fg_color=ACCENT if primary else CARD2, hover_color=HOVER if primary else LINE,
                      text_color="white" if primary else TEXT, **kw)
    return b


def put(w, **kw):
    """configure() chỉ khi khác lần trước: tick() chạy liên tục mà CustomTkinter vẽ lại cả khi không đổi gì."""
    old = w.__dict__.setdefault("_pp", {})
    new = {k: v for k, v in kw.items() if old.get(k) != v}
    if new:
        old.update(new)
        w.configure(**new)


def show(w, on, **grid):
    """Hiện (grid) / giấu một ô."""
    if on != bool(w.grid_info()):
        w.grid(**grid) if on else w.grid_remove()


class Picker(ctk.CTkOptionMenu):
    """Ô chọn; fill() trả về danh sách mục mỗi lần mở (các cửa sổ đang mở thay đổi liên tục)."""

    def __init__(self, parent, fill, on_pick, width):
        self.fill = fill
        super().__init__(parent, width=width, height=32, corner_radius=8, font=font(13), dropdown_font=font(13),
                         fg_color=CARD2, button_color=CARD2, button_hover_color=LINE, text_color=TEXT,
                         dropdown_fg_color=CARD2, dropdown_hover_color=ACCENT, dropdown_text_color=TEXT,
                         values=[""], command=on_pick, dynamic_resizing=False)

    def _open_dropdown_menu(self):
        self.configure(values=self.fill())
        super()._open_dropdown_menu()
        self._close_on_next_click = False  # Windows: menu đóng rồi mới chạy tới đây


class _LogWriter:
    """Thay sys.stdout/stderr: đẩy chữ vào hàng đợi cho cửa sổ, vẫn in ra console nếu có."""

    def __init__(self, q, orig):
        self.q = q
        self.orig = orig

    def write(self, s):
        if s:
            self.q.put(("log", s))
            if self.orig is not None:
                try:
                    self.orig.write(s)
                except Exception:
                    pass
        return len(s)

    def flush(self):
        pass


class StatusWindow:
    def __init__(self, root, srv, args):
        self.root = root
        self.srv = srv
        self.args = args
        self.q = queue.Queue()
        self.downloading = False
        self.sec = srv.app["sec"]
        self.update_info = None
        self.updating = False
        self.keeper = keeper.WindowKeeper(log=print)
        self.keeper.enabled = self._setting("keep_minimized", True)

        root.title("PhonePad")
        root.configure(fg_color=BG)
        try:
            root.iconbitmap(str(paths.RES_DIR / "phonepad.ico"))
        except tk.TclError:
            pass
        root.columnconfigure((0, 1), weight=1, uniform="card")
        root.rowconfigure(3, weight=1)
        root.protocol("WM_DELETE_WINDOW", self.quit)
        self.build_ui()
        tk.Tk.geometry(root, "")  # CustomTkinter đặt sẵn 600x500: để cửa sổ tự vừa nội dung
        # màn hình thấp: ô nhật ký co lại chứ cửa sổ không tràn ra ngoài
        tk.Tk.maxsize(root, root.winfo_screenwidth(), root.winfo_screenheight() - 80)
        self.height = 0
        root.bind("<Configure>", self.keep_on_screen)

        sys.stdout = _LogWriter(self.q, sys.__stdout__)
        sys.stderr = _LogWriter(self.q, sys.__stderr__)
        server.print_banner(args)
        print(L("Dữ liệu (bố cục, ffmpeg): %s", "Data (layouts, ffmpeg): %s") % paths.DATA_DIR)
        if getattr(args, "after_update", False):
            print(L("Đã cập nhật lên bản %s", "Updated to version %s") % VERSION)
        self.load_source()
        self.tick()
        root.after(2000, self.check_update)

    def keep_on_screen(self, e):
        """Cửa sổ vừa cao thêm (có điện thoại mới, mở nhật ký) mà lòi ra dưới màn hình: kéo lên. Chỉ ở màn hình chính."""
        root = self.root
        if e.widget is not root or e.height == self.height:
            return
        self.height = e.height
        x, y = root.winfo_x(), root.winfo_y()
        over = root.winfo_rooty() + e.height + 50 - root.winfo_screenheight()  # 50: thanh tác vụ
        if over > 0 and 0 <= x < root.winfo_screenwidth() and 0 <= y < root.winfo_screenheight():
            tk.Tk.geometry(root, "+%d+%d" % (x, max(0, y - over)))

    def card(self, icon_name, title):
        """Một thẻ: (khung, dòng tiêu đề để gắn thêm nút, thân)."""
        f = ctk.CTkFrame(self.root, fg_color=CARD, corner_radius=14, border_width=1, border_color=LINE)
        head = ctk.CTkFrame(f, fg_color="transparent")
        head.pack(fill="x", padx=16, pady=(14, 8))
        icon(head, icon_name).pack(side="left", padx=(0, 8))
        label(head, title, 14, bold=True).pack(side="left")
        body = ctk.CTkFrame(f, fg_color="transparent")
        body.pack(fill="both", expand=True, padx=16, pady=(0, 14))
        body.columnconfigure(0, weight=1)
        return f, head, body

    def build_ui(self):
        """Dựng mọi thứ trong cửa sổ; gọi lại khi đổi ngôn ngữ."""
        root = self.root
        self.log_open = getattr(self, "log_open", False)

        # --- đầu cửa sổ ---
        head = ctk.CTkFrame(root, fg_color="transparent")
        head.grid(row=0, column=0, columnspan=2, sticky="we", padx=20, pady=(18, 14))
        icon(head, "pad", 26).pack(side="left", padx=(0, 10))
        label(head, "PhonePad", 22, bold=True).pack(side="left")
        ctk.CTkLabel(head, text="●  " + t("on"), font=font(12), text_color=GREEN, fg_color="#16301f",
                     corner_radius=12, height=26).pack(side="left", padx=12)
        self.langs = {name: code for code, name in i18n.names()}
        self.lang_cb = Picker(head, lambda: list(self.langs), self.on_lang, 160)
        self.lang_cb.set(i18n.LANGS[i18n.current]["name"])
        self.lang_cb.pack(side="right")
        icon(head, "globe", 15, GREY).pack(side="right", padx=8)

        # --- kết nối + ghép điện thoại bằng mã PIN (security.py): chỉ máy đã ghép mới điều khiển / xem được ---
        f, _, body = self.card("link", t("connection"))
        f.grid(row=1, column=0, sticky="nsew", padx=(20, 7))
        label(body, t("open_app"), 12, GREY, wrap=300).grid(row=0, column=0, sticky="w")
        ips = ctk.CTkEntry(body, font=ctk.CTkFont("Consolas", 18, "bold"), text_color=TEXT, fg_color=CARD2,
                           border_width=0, corner_radius=10, height=40)
        ips.insert(0, "   ".join(server.lan_ips()))
        ips.configure(state="readonly")
        ips.grid(row=1, column=0, sticky="we", pady=8)
        pf = ctk.CTkFrame(body, fg_color=CARD2, corner_radius=10)
        pf.grid(row=2, column=0, sticky="we")
        pf.columnconfigure(0, weight=1)
        label(pf, t("pair_label").rstrip(" :："), 12, GREY).grid(row=0, column=0, sticky="w", padx=12, pady=(9, 0))
        self.pin_lbl = ctk.CTkLabel(pf, font=ctk.CTkFont("Consolas", 30, "bold"), text_color=ACCENT, height=34, anchor="w")
        self.pin_lbl.grid(row=1, column=0, sticky="w", padx=12, pady=(2, 0))
        self.pair_btn = ctk.CTkButton(pf, command=self.toggle_pairing, font=font(13), height=32, width=0,
                                      corner_radius=8, text_color="white")
        self.pair_at = None
        self.pin_note = label(pf, "", 12, GREY, wrap=275)
        self.pin_note.grid(row=2, column=0, columnspan=2, sticky="w", padx=12, pady=(2, 11))

        # --- hình máy tính ---
        f, _, body = self.card("tv", t("video_label").rstrip(" :："))
        f.grid(row=1, column=1, sticky="nsew", padx=(7, 20))
        self.video_lbl = label(body, "", 13, GREEN, wrap=300)
        self.video_lbl.grid(row=0, column=0, sticky="w")
        self.ff_btn = button(body, "", self.download_ffmpeg, primary=True)
        self.ff_btn.grid(row=1, column=0, sticky="w", pady=(8, 0))
        self.ff_btn.grid_remove()
        self.ff_bar = ctk.CTkProgressBar(body, progress_color=ACCENT, fg_color=CARD2, height=8)
        self.ff_bar.set(0)
        self.ff_bar.grid(row=2, column=0, sticky="we", pady=(8, 0))
        self.ff_bar.grid_remove()
        # phát cả màn hình hay chỉ một cửa sổ (kể cả khi cửa sổ đó bị che / không ở trên cùng)
        label(body, t("stream_label").rstrip(" :："), 12, GREY).grid(row=3, column=0, sticky="w", pady=(12, 4))
        self.items = {}  # ô chọn nguồn -> {chữ hiện trong ô: cửa sổ}
        self.src = Picker(body, lambda: self.fill_sources(self.src), self.on_source, 300)
        self.src.grid(row=4, column=0, sticky="we")
        self.src_lbl = label(body, "", 12, GREY, wrap=300)
        self.src_lbl.grid(row=5, column=0, sticky="w", pady=(6, 0))
        # bấm "–" trên cửa sổ đó: giấu đi nhưng vẫn chạy (cửa sổ thu nhỏ thật thì không có hình) - keeper.py
        kf = ctk.CTkFrame(body, fg_color="transparent")
        kf.grid(row=6, column=0, sticky="w", pady=(10, 0))
        self.keep_var = tk.BooleanVar(value=self.keeper.enabled)
        ctk.CTkSwitch(kf, text="", width=44, variable=self.keep_var, command=self.on_keep, progress_color=ACCENT,
                      fg_color=LINE, button_color="white", button_hover_color="white").pack(side="left", anchor="n")
        kl = label(kf, t("keep"), 12, GREY, wrap=250)
        kl.pack(side="left")
        kl.bind("<Button-1>", lambda _e: (self.keep_var.set(not self.keep_var.get()), self.on_keep()))

        # --- Bluetooth, driver tay cầm: dính đáy thẻ ---
        body.rowconfigure(7, weight=1)
        tk.Frame(body, bg=LINE, height=1).grid(row=7, column=0, sticky="sew", pady=12)
        st = ctk.CTkFrame(body, fg_color="transparent")
        st.grid(row=8, column=0, sticky="we")
        icon(st, "bt", 13, GREY).grid(row=0, column=0, sticky="n", padx=(0, 8), pady=2)
        self.bt_lbl = label(st, "", 12, GREY, wrap=275)
        self.bt_lbl.grid(row=0, column=1, sticky="w")
        icon(st, "pad", 13, GREY).grid(row=1, column=0, padx=(0, 8), pady=(4, 0))
        vg = ctk.CTkFrame(st, fg_color="transparent")
        vg.grid(row=1, column=1, sticky="w", pady=(4, 0))
        label(vg, t("pad_label"), 12, GREY).pack(side="left", padx=(0, 5))
        label(vg, t("ready" if PAD_LIB else "no_vigem"), 12, GREEN if PAD_LIB else RED).pack(side="left")
        if not PAD_LIB:
            button(st, t("install_driver"), self.install_vigem, primary=True).grid(row=2, column=1, sticky="w", pady=(6, 0))

        # --- điện thoại: số người chơi 1-4, có đang xem hình không, nguồn hình riêng ---
        f, head, body = self.card("phone", t("phones").rstrip(" :："))
        f.grid(row=2, column=0, columnspan=2, sticky="we", padx=20, pady=14)
        button(head, t("manage").rstrip("…."), self.manage_devices).pack(side="right")
        self.paired_lbl = label(head, "", 12, GREY)
        self.paired_lbl.pack(side="right", padx=12)
        self.phone_box = body
        self.phone_empty = label(body, t("no_phone"), 13, GREY)
        self.phone_empty.grid(row=0, column=0, sticky="w")
        self.phone_rows = {}     # addr -> (khung, số người chơi, tên, dòng phụ, ô chọn nguồn)
        self.phone_order = ()

        # --- nhật ký (gập lại được) + chân cửa sổ ---
        self.log = ctk.CTkTextbox(root, height=150, font=ctk.CTkFont("Consolas", 12), fg_color=CARD, text_color=GREY,
                                  corner_radius=12, wrap="word", state="disabled")
        bf = ctk.CTkFrame(root, fg_color="transparent")
        bf.grid(row=4, column=0, columnspan=2, sticky="wes", padx=20, pady=(0, 16))
        self.log_btn = button(bf, "", self.toggle_log)
        self.log_btn.pack(side="left")
        button(bf, t("data_folder"), lambda: os.startfile(paths.DATA_DIR)).pack(side="left", padx=8)
        button(bf, t("quit"), self.quit).pack(side="right")
        self.upd_btn = button(bf, "", self.start_update, primary=True)  # hiện khi có bản mới
        self.ver_lbl = label(bf, "v" + VERSION, 12, GREY)
        self.ver_lbl.pack(side="right", padx=12)
        self.show_log()

    def toggle_log(self):
        self.log_open = not self.log_open
        self.show_log()

    def show_log(self):
        show(self.log, self.log_open, row=3, column=0, columnspan=2, sticky="nsew", padx=20, pady=(0, 14))
        self.log_btn.configure(text=("▾  " if self.log_open else "▸  ") + t("log"))

    def on_lang(self, name):
        code = self.langs[name]
        if code == i18n.current:
            return
        i18n.use(code)
        self._save_setting("lang", code)
        log = self.log.get("1.0", "end-1c")
        for w in self.root.winfo_children():
            w.destroy()
        self.build_ui()
        self.write_log(log)
        self.show_source()
        if self.update_info is not None:
            self.show_update()

    def write_log(self, s):
        self.log.configure(state="normal")
        self.log.insert("end", s)
        if float(self.log.index("end")) > 600:
            self.log.delete("1.0", "200.0")
        self.log.see("end")
        self.log.configure(state="disabled")

    def show_update(self):
        self.upd_btn.configure(text="⬆ " + t("update_btn", self.update_info.version))
        self.upd_btn.pack(side="right", padx=(0, 8))

    # --- cập nhật định kỳ ---

    def tick(self):
        try:
            while True:
                kind, val = self.q.get_nowait()
                if kind == "log":
                    self.write_log(val)
                elif kind == "progress":
                    done, total = val
                    self.ff_bar.set(done / max(total, 1))
                elif kind == "update_found":
                    self.update_info = val
                    self.show_update()
                elif kind == "update_progress":
                    done, total = val
                    self.upd_btn.configure(text=t("downloading", done * 100 // max(total, 1)))
                elif kind == "update_failed":
                    self.updating = False
                    self.show_update()
                    messagebox.showerror("PhonePad", t("update_failed", val, self.update_info.page))
                elif kind == "update_ready":
                    print(L("Mở bản mới...", "Opening the new version..."))
                    self.quit(relaunch=val)
                    return
                elif kind == "ffmpeg_done":
                    self.downloading = False
                    if val:
                        messagebox.showerror("PhonePad", t("ffmpeg_failed", val))
        except queue.Empty:
            pass

        bt = self.srv.app["bt"]
        status = bt.status if bt else ""
        put(self.bt_lbl, text=t({"ready": "bt_ready", "off": "bt_off"}[status]) if status in ("ready", "off") else "Bluetooth: –")
        self.update_pairing()
        vc = self.srv.app["video"]
        self.update_phones(vc)
        kind = self.ffmpeg_kind(vc)
        missing = vc is None or kind is not None
        if missing:
            put(self.video_lbl, text=t("getting_ffmpeg" if self.downloading else "need_ffmpeg"),
                text_color=GREY if self.downloading else RED)
            put(self.ff_btn, text=t("get_ffmpeg", ffmpeg_fetch.size_mb(kind or "screen")))
        else:
            watching = vc.watching
            if len(watching) == 1:
                text = t("streaming_to", watching[0][0], watching[0][1] or t("opening"))
            else:
                text = t("streaming_n", len(watching)) if watching else t("video_ready")
            put(self.video_lbl, text=text, text_color=GREEN)
        show(self.ff_btn, missing and not self.downloading)
        show(self.ff_bar, self.downloading)
        if vc is not None:
            keep = set()
            for w in vc.window_targets():
                vc.resolve(w)  # cập nhật trạng thái cửa sổ (tìm lại nếu game vừa mở lại)
                if w.get("state") in ("ok", "minimized"):
                    keep.add(w["hwnd"])
            self.keeper.targets = frozenset(keep)
        note, color = "", GREY
        if vc is not None and vc.target:
            state = vc.target.get("state", "")
            note = {
                "ok": t("src_ok"),
                "minimized": t("src_min"),
                "closed": t("src_closed"),
            }.get(state, "")
            color = RED if state == "closed" else GREY
        hidden = self.keeper.hidden
        if hidden:
            note = t("hidden", len(hidden))
            color = GREY
        put(self.src_lbl, text=note, text_color=color)
        show(self.src_lbl, bool(note))
        self.root.after(300, self.tick)

    def ffmpeg_kind(self, vc):
        """Bản ffmpeg còn thiếu cho các nguồn đang chọn ("screen"/"window"), None nếu đủ."""
        if vc is None:
            return "screen"
        ips = [addr[0] for addr in self.phone_rows] or [None]
        kinds = {"window" if (vc.source_for(ip) if ip else vc.target) else "screen" for ip in ips}
        for k in ("window", "screen"):
            if k in kinds and not vc.ffmpeg_ok(k):
                return k
        return None

    # --- ghép điện thoại ---

    def update_pairing(self):
        sec = self.sec
        put(self.paired_lbl, text=t("paired_n", len(sec.devices)))
        pin = sec.pin
        opened = bool(sec.pairing_open and pin)
        show(self.pin_lbl, opened)
        if self.pair_at == opened:
            pass
        elif opened:  # nút Đóng nằm cạnh mã PIN, nút Ghép điện thoại mới nằm dưới lời nhắn
            self.pair_btn.grid(row=1, column=1, sticky="e", padx=12, pady=0)
        else:
            self.pair_btn.grid(row=3, column=0, sticky="w", padx=12, pady=(0, 12))
        self.pair_at = opened
        if opened:
            put(self.pin_lbl, text="%s %s" % (pin[:3], pin[3:]))
            left = sec.pairing_left()
            until = "" if left == float("inf") else " " + t("pin_until", "%d:%02d" % (left // 60, left % 60))
            put(self.pin_note, text=t("pin_note") + until)
            put(self.pair_btn, text=t("close"), fg_color=LINE, hover_color=BG)
        else:
            put(self.pin_note, text=t("closed_note"))
            put(self.pair_btn, text=t("pair_new"), fg_color=ACCENT, hover_color=HOVER)

    def toggle_pairing(self):
        if self.sec.pairing_open:
            self.sec.close_pairing()
        else:
            self.sec.open_pairing()

    def manage_devices(self):
        """Cửa sổ danh sách điện thoại đã ghép: gỡ từng máy / tất cả, phím Windows."""
        top = ctk.CTkToplevel(self.root, fg_color=BG)
        top.title(t("devices_title"))
        try:
            top.iconbitmap(str(paths.RES_DIR / "phonepad.ico"))
        except tk.TclError:
            pass
        top.transient(self.root)
        top.resizable(False, False)
        body = ctk.CTkFrame(top, fg_color=CARD, corner_radius=14, border_width=1, border_color=LINE)
        body.pack(padx=18, pady=(18, 10), fill="x")
        body.columnconfigure(0, weight=1)
        win_var = tk.BooleanVar(value=self.sec.allow_win_key)

        def fill():
            for w in body.winfo_children():
                w.destroy()
            devs = self.sec.device_list()
            if not devs:
                label(body, t("none_paired"), 13, GREY).grid(padx=16, pady=16, sticky="w")
            for i, (dev, name, added, seen) in enumerate(devs):
                f = ctk.CTkFrame(body, fg_color="transparent")
                f.grid(row=i, column=0, sticky="we", padx=16, pady=(12 if i == 0 else 4, 12 if i == len(devs) - 1 else 4))
                f.columnconfigure(0, weight=1)
                label(f, name, 14, bold=True).grid(row=0, column=0, sticky="w")
                label(f, t("paired_on", time.strftime("%Y-%m-%d", time.localtime(added)),
                           time.strftime("%Y-%m-%d %H:%M", time.localtime(seen))), 12, GREY).grid(
                    row=1, column=0, sticky="w")
                button(f, t("remove"), lambda d=dev, n=name: forget(d, n)).grid(
                    row=0, column=1, rowspan=2, padx=(30, 0))

        def forget(dev, name):
            if messagebox.askyesno("PhonePad", t("remove_ask", name or t("all_phones")), parent=top):
                self.sec.forget(dev)
                fill()

        fill()
        ctk.CTkSwitch(top, text=t("allow_win"), variable=win_var, font=font(13), text_color=TEXT, progress_color=ACCENT,
                      fg_color=LINE, button_color="white", button_hover_color="white",
                      command=lambda: self.sec.set_allow_win_key(win_var.get())).pack(anchor="w", padx=20, pady=(6, 2))
        label(top, t("allow_win_note"), 12, GREY, wrap=420).pack(anchor="w", padx=20)
        row = ctk.CTkFrame(top, fg_color="transparent")
        row.pack(fill="x", padx=18, pady=(14, 18))
        button(row, t("remove_all"), lambda: forget(None, None)).pack(side="left")
        button(row, t("close"), top.destroy, primary=True).pack(side="right")

    # --- danh sách điện thoại ---

    def update_phones(self, vc):
        udp = self.srv.app["udp"]
        try:
            peers = list(udp.peers.values()) if udp is not None else []
        except RuntimeError:  # dict đổi kích thước giữa chừng (thread máy chủ)
            return
        peers.sort(key=lambda p: (p.player or 9, p.addr))
        alive = {p.addr for p in peers}
        for addr in list(self.phone_rows):
            if addr not in alive:
                row = self.phone_rows.pop(addr)
                self.items.pop(row[-1], None)
                row[0].destroy()
        for p in peers:
            row = self.phone_rows.get(p.addr)
            if row is None:
                row = self.phone_rows[p.addr] = self.phone_row(vc, p)
            _, num, name, sub, _ = row
            put(num, text=str(p.player or "–"), fg_color=ACCENT if p.player else LINE)
            put(name, text=p.name if len(p.name) <= 30 else p.name[:29] + "…")
            text = "Bluetooth" if bt_link.is_bt(p.addr) else p.addr[0]
            if p.player:
                text += "  ·  " + t("pad_n", p.player)
            if vc is not None and vc.viewer(p.addr) is not None:
                text += "  ·  📺"
            put(sub, text=text)
        order = tuple(p.addr for p in peers)
        if order != self.phone_order:  # xếp lại theo số tay cầm
            self.phone_order = order
            for i, addr in enumerate(order):
                self.phone_rows[addr][0].grid(row=i + 1, column=0, sticky="we", pady=3)
            show(self.phone_empty, not order)

    def phone_row(self, vc, p):
        f = ctk.CTkFrame(self.phone_box, fg_color=CARD2, corner_radius=10)
        f.columnconfigure(1, weight=1)
        num = ctk.CTkLabel(f, width=34, height=34, corner_radius=9, font=font(16, True), text_color="white")
        num.grid(row=0, column=0, rowspan=2, padx=(10, 12), pady=8)
        name = label(f, "", 14, bold=True)
        name.grid(row=0, column=1, sticky="sw", pady=(7, 0))
        sub = label(f, "", 12, GREY)
        sub.grid(row=1, column=1, sticky="nw", pady=(0, 7))
        cb = Picker(f, lambda: self.fill_sources(cb, per_phone=True), lambda v: self.on_phone_source(p.addr[0], cb, v), 270)
        cb.configure(fg_color=CARD, button_color=CARD)
        cb.set(self.phone_source_label(vc, p.addr[0]))
        cb.grid(row=0, column=2, rowspan=2, padx=10)
        return f, num, name, sub, cb

    # --- chọn nguồn hình ---

    def _label(self, title, exe):
        short = title if len(title) <= 34 else title[:33] + "…"
        return "%s  —  %s" % (short, exe) if exe else short

    def fill_sources(self, cb, per_phone=False):
        """Các mục của ô chọn nguồn. Hai cửa sổ trùng tên (Nucleus Co-op) thì thêm số để chọn được đúng cái."""
        head = [t("same_src"), t("full_screen")] if per_phone else [t("full_screen")]
        found = {}
        for hwnd, title, exe in winlist.list_windows():
            base = text = self._label(title, exe)
            n = 1
            while text in found or text in head:
                n += 1
                text = "%s (%d)" % (base, n)
            found[text] = {"hwnd": hwnd, "title": title, "exe": exe}
        self.items[cb] = found
        return head + list(found)

    def on_source(self, text):
        vc = self.srv.app["video"]
        target = self.items.get(self.src, {}).get(text)
        if target is None:
            print(L("Phát: toàn màn hình", "Showing: full screen"))
        else:
            print(L('Phát: chỉ cửa sổ "%s" (%s)', 'Showing: only window "%s" (%s)') % (target["title"], target["exe"]))
        if vc is not None:
            vc.target = target  # lần 'W' kế tiếp của điện thoại sẽ chuyển sang luồng theo nguồn mới
        self.save_source(target)

    def on_phone_source(self, ip, cb, text):
        """Điện thoại ip xem nguồn riêng (vd. Nucleus Co-op: mỗi người một cửa sổ game)."""
        vc = self.srv.app["video"]
        if vc is None:
            return
        win = self.items.get(cb, {}).get(text)
        if win is not None:
            vc.sources[ip] = win
            print(L('Điện thoại %s: chỉ cửa sổ "%s" (%s)', 'Phone %s: only window "%s" (%s)')
                  % (ip, win["title"], win["exe"]))
        elif text == t("full_screen"):
            vc.sources[ip] = video_control.SCREEN
            print(L("Điện thoại %s: phát toàn màn hình", "Phone %s: full screen") % ip)
        else:
            vc.sources.pop(ip, None)
            print(L("Điện thoại %s: phát như ô Phát lên điện thoại", "Phone %s: same picture as the others") % ip)
        self._save_setting("phone_sources", {
            k: v if v == video_control.SCREEN else {"exe": v["exe"], "title": v["title"]}
            for k, v in vc.sources.items()})

    def phone_source_label(self, vc, ip):
        s = vc.sources.get(ip) if vc is not None else None
        if s is None:
            return t("same_src")
        if s == video_control.SCREEN:
            return t("full_screen")
        return self._label(s["title"], s["exe"])

    def load_source(self):
        """Lần trước chọn cửa sổ nào thì tìm lại theo tên tiến trình (hwnd đổi mỗi lần mở app).
        Nhiều người chơi chọn nhiều cửa sổ của cùng một game: mỗi người một cửa sổ khác nhau."""
        vc = self.srv.app["video"]
        saved = self._setting("window")
        used = set()

        def find(saved):
            found = winlist.find(saved.get("exe", ""), saved.get("title", ""), exclude=used)
            if found:
                used.add(found[0])
            hwnd, title = (found[0], found[1]) if found else (0, saved.get("title", ""))
            return {"hwnd": hwnd, "title": title, "exe": saved.get("exe", "")}, found

        if saved and vc is not None:
            vc.target, found = find(saved)
            print(L('Phát: chỉ cửa sổ "%s"%s', 'Showing: only window "%s"%s')
                  % (vc.target["title"], "" if found else L(" (chưa mở)", " (not open)")))
        self.show_source()
        if vc is None:
            return
        for ip, s in (self._setting("phone_sources") or {}).items():
            if s == video_control.SCREEN:
                vc.sources[ip] = s
            elif isinstance(s, dict):
                vc.sources[ip] = find(s)[0]

    def show_source(self):
        vc = self.srv.app["video"]
        target = vc.target if vc is not None else None
        self.src.set(self._label(target["title"], target["exe"]) if target else t("full_screen"))

    def save_source(self, target):
        self._save_setting("window", {"exe": target["exe"], "title": target["title"]} if target else None)

    def on_keep(self):
        self.keeper.enabled = self.keep_var.get()
        self._save_setting("keep_minimized", self.keeper.enabled)

    def _setting(self, key, default=None):
        try:
            return json.loads(paths.SETTINGS.read_text(encoding="utf-8")).get(key, default)
        except (OSError, ValueError):
            return default

    def _save_setting(self, key, value):
        try:
            data = json.loads(paths.SETTINGS.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            data = {}
        data[key] = value
        try:
            paths.SETTINGS.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
        except OSError as e:
            print(L("Không lưu được lựa chọn: %s", "Could not save settings: %s") % e)

    # --- hành động ---

    def download_ffmpeg(self):
        if self.downloading:
            return
        self.downloading = True
        self.ff_bar.set(0)
        kind = self.ffmpeg_kind(self.srv.app["video"]) or "screen"
        version, url = ffmpeg_fetch.KINDS[kind][:2]
        print(L("Đang tải ffmpeg %s từ %s", "Downloading ffmpeg %s from %s") % (version, url))

        def work():
            err = None
            try:
                exe = ffmpeg_fetch.fetch(lambda d, n: self.q.put(("progress", (d, n))), kind=kind)
                print(L("Đã tải ffmpeg: %s", "Downloaded ffmpeg: %s") % exe)
            except Exception as e:
                err = str(e)
                print("ffmpeg: %s" % e)
            self.q.put(("ffmpeg_done", err))

        threading.Thread(target=work, daemon=True).start()

    def install_vigem(self):
        """Chạy bộ cài ViGEmBus đi kèm gói vgamepad (Windows tự hỏi quyền Administrator)."""
        msi = vigem_msi()
        if msi is None:
            webbrowser.open(VIGEM_URL)
            return
        try:
            os.startfile(msi)
        except OSError as e:
            messagebox.showerror("PhonePad", t("vigem_err", e))
            return
        messagebox.showinfo("PhonePad", t("vigem_done"))

    def check_update(self):
        """Hỏi GitHub có bản mới không (lúc mở và mỗi 6 giờ); lỗi mạng thì im lặng."""
        def work():
            try:
                info = updater.check()
            except Exception as e:
                print(L("Không kiểm tra được bản cập nhật: %s", "Could not check for updates: %s") % e)
                return
            if info is not None:
                print(L("Có bản mới: v%s", "New version: v%s") % info.version)
                self.q.put(("update_found", info))
        if self.update_info is None:
            threading.Thread(target=work, daemon=True).start()
        self.root.after(6 * 3600 * 1000, self.check_update)

    def start_update(self):
        info = self.update_info
        if info is None or self.updating:
            return
        if not updater.can_self_update():  # chạy từ mã nguồn: chỉ mở trang tải
            webbrowser.open(info.page)
            return
        if not messagebox.askyesno("PhonePad", t("update_ask", info.version, "%.1f" % (info.size / 1e6))):
            return
        self.updating = True
        print(L("Đang tải bản v%s: %s", "Downloading v%s: %s") % (info.version, info.url))

        def work():
            try:
                exe = updater.apply(info, lambda d, n: self.q.put(("update_progress", (d, n))))
            except Exception as e:
                print(L("Cập nhật lỗi: %s", "Update error: %s") % e)
                self.q.put(("update_failed", str(e)))
                return
            self.q.put(("update_ready", exe))

        threading.Thread(target=work, daemon=True).start()

    def quit(self, relaunch=None):
        print(L("Đang tắt...", "Closing..."))
        self.root.update()
        self.keeper.close()  # cửa sổ đang giấu phải hiện lại, không thì nó trong suốt mãi
        self.srv.stop()  # nhả cổng 8765/8766 trước khi bản mới mở
        if relaunch is not None:
            try:
                updater.relaunch(relaunch)
            except OSError as e:
                messagebox.showerror("PhonePad", t("relaunch_err", e))
        self.root.destroy()


def vigem_msi():
    import importlib.util
    import platform
    arch = "x64" if platform.machine().endswith("64") else "x86"
    rel = ("vgamepad", "win", "vigem", "install", arch, "ViGEmBusSetup_%s.msi" % arch)
    bases = [paths.RES_DIR]
    try:
        spec = importlib.util.find_spec("vgamepad")
        if spec and spec.submodule_search_locations:
            bases.append(Path(list(spec.submodule_search_locations)[0]).parent)
    except Exception:
        pass
    for b in bases:
        msi = b.joinpath(*rel)
        if msi.exists():
            return str(msi)
    return None


def run(args):
    try:  # chữ nét trên màn hình phóng to; ddagrab cũng cần toạ độ pixel thật
        ctypes.windll.shcore.SetProcessDpiAwareness(2)
    except Exception:
        pass
    updater.cleanup()
    srv = server.ServerThread(args.port, args.udp_port)
    err = srv.start()
    # vừa tự cập nhật: bản cũ có thể chưa thoát hẳn, chờ nó nhả cổng
    for _ in range(20 if getattr(args, "after_update", False) else 0):
        if not err:
            break
        time.sleep(0.5)
        srv = server.ServerThread(args.port, args.udp_port)
        err = srv.start()
    ctk.set_appearance_mode("dark")
    root = ctk.CTk()
    if err:
        root.withdraw()
        messagebox.showerror("PhonePad", err)
        root.destroy()
        return 1
    StatusWindow(root, srv, args)
    root.mainloop()
    return 0
