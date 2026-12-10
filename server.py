"""PhonePad - biến điện thoại thành tay cầm / bàn phím ảo cho máy tính qua mạng LAN.

Chỉ nhận kết nối từ app Android PhonePad (UDP cổng 8766 cho nút bấm + hình; HTTP cổng 8765 cho
bố cục và trình sửa bố cục trong app). Trình duyệt thường bị từ chối. Điện thoại phải ghép bằng mã
PIN hiện trên cửa sổ PhonePad; sau đó mọi gói UDP và mọi yêu cầu /api/* đều phải có chữ ký của phiên
(security.py) - người lạ cùng mạng không điều khiển được máy, cũng không xem được màn hình.

Chạy:  python server.py              mở cửa sổ trạng thái (bản exe cũng chạy thế này)
       python server.py --console    chỉ in ra console, không mở cửa sổ
       python server.py --port 9000 --udp-port 9001
"""
import argparse
import asyncio
import json
import socket
import sys
import threading

from aiohttp import web

import bt_link
import i18n
import layouts_store
import paths
import security
from i18n import L
from session import PAD_LIB
from udp_server import start_udp
from video_control import VideoControl

# WebView sửa bố cục và httpGet của app gắn chuỗi này vào User-Agent
APP_UA = "PhonePadApp"
RELEASES = "https://github.com/cowphuc123/PhonePad/releases/latest"

REFUSED = """<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width">
<body style="font-family:sans-serif;background:#111;color:#eee;padding:24px;line-height:1.5">
<h2>{1}</h2>
<p>{2} <a style="color:#6cf" href="{0}">{0}</a></p></body>"""


def lang_of(request):
    """Thứ tiếng của điện thoại đang hỏi."""
    return i18n.pick(request.headers.get("Accept-Language"))


@web.middleware
async def app_only(request, handler):
    if APP_UA not in request.headers.get("User-Agent", ""):
        lang = lang_of(request)
        return web.Response(status=403, content_type="text/html", text=REFUSED.format(
            RELEASES, i18n.text(lang, "m_app_only"), i18n.text(lang, "m_app_get")))
    return await handler(request)


OPEN_PATHS = {"/", "/api/pair/start", "/api/pair/finish", "/api/session", "/api/speed"}  # còn lại phải có chữ ký phiên


@web.middleware
async def signed_only(request, handler):
    if request.path not in OPEN_PATHS:
        body = await request.read()  # aiohttp giữ lại, handler đọc lại được
        sec = request.app["sec"]
        if sec.check_http(request.headers.get("X-PhonePad-Auth", ""), request.method, request.path, body) is None:
            return web.json_response({"error": i18n.text(lang_of(request), "m_unauth")}, status=401)
    return await handler(request)


def _json_api(fn):
    """Handler nhận JSON, gọi fn(sec, ip, data, lang); lỗi AuthError -> JSON {"error"}."""
    async def handler(request):
        lang = lang_of(request)
        try:
            data = await request.json()
            if not isinstance(data, dict):
                raise ValueError
        except ValueError:
            return web.json_response({"error": i18n.text(lang, "m_bad")}, status=400)
        try:
            return web.json_response(fn(request.app["sec"], request.remote or "?", data, lang))
        except security.AuthError as e:
            return web.json_response(dict(e.extra, error=e.text(lang)), status=e.status)
    return handler


pair_start = _json_api(lambda sec, ip, d, _: sec.pair_start(ip, d.get("dev"), d.get("name", ""), d.get("pub", "")))
pair_finish = _json_api(lambda sec, ip, d, _: sec.pair_finish(ip, d.get("pair"), d.get("proof", "")))
new_session = _json_api(lambda sec, ip, d, lang: sec.new_session(ip, d.get("dev"), d.get("n", ""), d.get("mac", ""), lang))


async def editor(request):
    lang = i18n.pick(request.query.get("lang") or request.headers.get("Accept-Language"))
    text = json.dumps(i18n.section(lang, "ed"), ensure_ascii=False).replace("<", "\\u003c")
    page = (paths.STATIC / "index.html").read_text(encoding="utf-8").replace("/*I18N*/{}", text)
    return web.Response(text=page, content_type="text/html", headers={"Cache-Control": "no-cache"})


async def get_layouts(request):
    return web.json_response(layouts_store.load())


async def put_layouts(request):
    """Trình sửa gửi phần đã đổi ({"put","del","order"}); trả về bản đã gộp để nó cập nhật theo máy khác."""
    raw = await request.text()
    try:
        data = layouts_store.save(json.loads(raw))
    except (TypeError, ValueError) as e:  # gồm layouts_store.Invalid
        return web.json_response({"error": i18n.text(lang_of(request), "m_save_fail", e)}, status=400)
    except OSError as e:
        return web.json_response({"error": i18n.text(lang_of(request), "m_save_fail", e)}, status=500)
    return web.json_response(data)


async def speed(request):
    """Dữ liệu rỗng để app đo tốc độ đường truyền (so Wi-Fi với Bluetooth trước khi kết nối)."""
    try:
        n = int(request.query.get("n", "0"))
    except ValueError:
        n = 0
    return web.Response(body=bytes(max(1, min(n, 1_000_000))), content_type="application/octet-stream",
                        headers={"Cache-Control": "no-store"})


def lan_ips():
    ips = []
    try:  # IP của card mạng đang ra internet (không gửi gói nào thật)
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ips.append(s.getsockname()[0])
        s.close()
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            ip = info[4][0]
            if ip not in ips and not ip.startswith("127."):
                ips.append(ip)
    except OSError:
        pass
    return ips or ["127.0.0.1"]


def make_app(port, udp_port, sec=None):
    app = web.Application(middlewares=[app_only, signed_only], client_max_size=2_100_000)
    app["port"] = port
    app["udp_port"] = udp_port
    app["sec"] = sec or security.Security(log=print)
    app["udp"] = None
    app["video"] = None
    app["bt"] = None

    async def udp_start(_app):
        app["udp"] = await start_udp(port, udp_port, app["sec"])
        app["video"] = VideoControl(app["udp"])
        app["bt"] = bt_link.BtServer(app["udp"], port, asyncio.get_running_loop())
        app["bt"].start()

    async def udp_stop(_app):
        if app["bt"] is not None:
            app["bt"].stop()
        if app["video"] is not None:
            app["video"].close()
        if app["udp"] is not None:
            app["udp"].close_all()
            app["udp"].transport.close()

    app.on_startup.append(udp_start)
    app.on_cleanup.append(udp_stop)

    async def status(request):
        return web.json_response({"clients": phones(app), "pad": PAD_LIB})

    app.router.add_get("/", editor)  # trình sửa bố cục, app mở bằng /?edit=1
    app.router.add_get("/api/layouts", get_layouts)
    app.router.add_post("/api/layouts", put_layouts)
    app.router.add_get("/api/status", status)
    app.router.add_get("/api/speed", speed)
    app.router.add_post("/api/pair/start", pair_start)
    app.router.add_post("/api/pair/finish", pair_finish)
    app.router.add_post("/api/session", new_session)
    return app


def phones(app):
    """Tên các điện thoại đang kết nối (gọi được từ thread khác)."""
    udp = app["udp"]
    if udp is None:
        return []
    try:
        return [p.sess.peer for p in list(udp.peers.values())]
    except RuntimeError:  # dict đổi kích thước giữa chừng
        return []


class ServerThread:
    """Chạy aiohttp + UDP trong một thread nền có event loop riêng (thread chính để cho cửa sổ)."""

    def __init__(self, port, udp_port, sec=None):
        self.app = make_app(port, udp_port, sec)
        self.loop = asyncio.new_event_loop()
        self.runner = None
        self.error = None
        self._ready = threading.Event()
        self._thread = threading.Thread(target=self._run, name="PhonePadServer", daemon=True)

    def start(self, timeout=10):
        """Trả về None nếu chạy được, ngược lại là thông báo lỗi (vd. cổng đang bị dùng)."""
        self._thread.start()
        self._ready.wait(timeout)
        return self.error

    def _run(self):
        asyncio.set_event_loop(self.loop)
        try:
            self.loop.run_until_complete(self._start())
        except OSError as e:
            self.error = i18n.t("port_err", self.app["port"], self.app["udp_port"], e)
        except Exception as e:
            self.error = i18n.t("start_err", repr(e))
        self._ready.set()
        if self.error is None:
            self.loop.run_forever()
        self.loop.run_until_complete(self._cleanup())
        # tác vụ nền (dọn điện thoại mất kết nối, theo dõi video) chạy vô hạn: huỷ trước khi đóng loop
        tasks = asyncio.all_tasks(self.loop)
        for t in tasks:
            t.cancel()
        if tasks:
            self.loop.run_until_complete(asyncio.gather(*tasks, return_exceptions=True))
        self.loop.close()

    async def _start(self):
        self.runner = web.AppRunner(self.app, access_log=None)
        await self.runner.setup()
        await web.TCPSite(self.runner, "0.0.0.0", self.app["port"]).start()

    async def _cleanup(self):
        if self.runner is not None:
            await self.runner.cleanup()

    def stop(self):
        if self.loop.is_running():
            self.loop.call_soon_threadsafe(self.loop.stop)
        self._thread.join(timeout=5)


def print_banner(args):
    print("=" * 56)
    print(" " + i18n.t("running"))
    print(" " + i18n.t("open_app"))
    for ip in lan_ips():
        print("   %s" % ip)
    print(" %s %s" % (i18n.t("pad_label"), i18n.t("ready" if PAD_LIB else "no_vigem")))
    print("=" * 56)


def main():
    ap = argparse.ArgumentParser(description="PhonePad server")
    ap.add_argument("--port", type=int, default=8765, help="cổng HTTP (bố cục, trình sửa trong app)")
    ap.add_argument("--udp-port", type=int, default=8766, help="cổng UDP cho app Android")
    ap.add_argument("--console", action="store_true", help="không mở cửa sổ, chỉ in ra console")
    ap.add_argument("--after-update", action="store_true", help=argparse.SUPPRESS)  # do updater.relaunch truyền
    args = ap.parse_args()

    if sys.stdout is not None and hasattr(sys.stdout, "reconfigure"):
        sys.stdout.reconfigure(encoding="utf-8", errors="replace")
    i18n.start()
    paths.ensure_layouts({"Tay cầm Xbox": i18n.t("layout_xbox"), "Bàn phím WASD": i18n.t("layout_kb")})

    if not args.console:
        import gui
        return gui.run(args)

    print_banner(args)
    sec = security.Security(log=print)
    sec.log_pin = True  # không có cửa sổ: in mã PIN ra console mỗi lần đổi
    sec.open_pairing(forever=not sec.devices)
    print(L(" Nhấn Ctrl+C để tắt.", " Press Ctrl+C to stop."))
    web.run_app(make_app(args.port, args.udp_port, sec), host="0.0.0.0", port=args.port,
                print=None, access_log=None)


if __name__ == "__main__":
    sys.exit(main())
