"""Ghép điện thoại bằng mã PIN và xác thực mọi gói từ điện thoại (chặn người lạ cùng mạng).

Ghép (HTTP, một lần cho mỗi điện thoại):
  1. POST /api/pair/start  {"dev": id điện thoại, "name": tên máy, "pub": khoá ECDH P-256 (65 byte hex)}
     -> {"pair": mã phiên ghép, "pub": khoá ECDH của máy tính}
     Z = ECDH (toạ độ x, 32 byte); K = HMAC(Z, "pp-pair1" | pub điện thoại | pub máy tính).
     Người nghe lén chỉ thấy 2 khoá công khai nên không tính được K.
  2. POST /api/pair/finish {"pair": ..., "proof": HMAC(K, "pin" | PIN)}
     -> {"pc": id máy tính, "confirm": HMAC(K, "pc" | PIN)}   (điện thoại biết máy tính cũng biết PIN)
     Hai bên cùng giữ token = HMAC(K, "token"): không bao giờ gửi qua mạng.
  PIN 6 số chỉ dùng một lần. Sai 3 lần -> đổi PIN; một IP sai 5 lần -> chặn 10 phút; sai 10 lần trong
  10 phút -> đóng chế độ ghép (người dùng phải bấm mở lại trên cửa sổ PhonePad).
  Giới hạn đã biết: kẻ chen giữa chủ động (giả ARP) lúc đang ghép có thể dò PIN ngoại tuyến -> chỉ ghép ở
  mạng tin cậy; sau khi ghép xong thì không còn rủi ro này.

Phiên (HTTP, mỗi lần mở màn hình chơi):
  POST /api/session {"dev", "n": nonce 16 byte, "mac": HMAC(token, "sess" | n)}
  -> {"sid", "n": nonce máy tính, "mac": HMAC(sk, "pc-sess")}, sk = HMAC(token, "sk" | n | n máy tính)

Gói UDP từ điện thoại: b"A" + sid:u32 + ctr:u32 + gói bên trong + 8 byte HMAC(sk, mọi byte trước)[:8].
ctr tăng dần (dùng chung cho mọi socket của một phiên); máy tính nhận mỗi ctr một lần, trong cửa sổ
REPLAY_WINDOW -> chép lại gói cũ không có tác dụng.
HTTP /api/*: header X-PhonePad-Auth: "sid:ctr:hex HMAC(sk, "http\\n" METHOD "\\n" path "\\n" ctr "\\n"
sha256hex(body))".
Token lưu trong security.json, mã hoá bằng DPAPI của Windows (chỉ tài khoản Windows này giải được).
"""
import base64
import ctypes
import hashlib
import hmac
import json
import secrets
import struct
import threading
import time
from ctypes import wintypes

import i18n
from i18n import L
import paths

PIN_TRIES_PER_PIN = 3
IP_MAX_FAILS = 5
IP_BLOCK_S = 600
GLOBAL_MAX_FAILS = 10
GLOBAL_WINDOW_S = 600
PAIR_PENDING_S = 120
PAIR_OPEN_S = 300          # bấm "Ghép điện thoại mới" -> mở 5 phút
SESSION_IDLE_S = 1800
SESSIONS_PER_DEVICE = 4
REPLAY_WINDOW = 1024
MAC_LEN = 8
UDP_HDR = struct.Struct("<cII")


def _hmac(key, *parts):
    m = hmac.new(key, digestmod=hashlib.sha256)
    for p in parts:
        m.update(p.encode() if isinstance(p, str) else p)
    return m.digest()


# ---------- ECDH P-256 (thuần Python, chỉ dùng lúc ghép) ----------

_P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
_A = _P - 3
_B = 0x5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B
_N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
_G = (0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296,
      0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5)


def _jdouble(p):
    x, y, z = p
    if not y:
        return (0, 1, 0)
    yy = y * y % _P
    s = 4 * x * yy % _P
    zz = z * z % _P
    m = 3 * (x - zz) * (x + zz) % _P  # a = -3
    x3 = (m * m - 2 * s) % _P
    return x3, (m * (s - x3) - 8 * yy * yy) % _P, 2 * y * z % _P


def _jadd(p, q):
    if not p[2]:
        return q
    if not q[2]:
        return p
    x1, y1, z1 = p
    x2, y2, z2 = q
    z1z1, z2z2 = z1 * z1 % _P, z2 * z2 % _P
    u1, u2 = x1 * z2z2 % _P, x2 * z1z1 % _P
    s1, s2 = y1 * z2 * z2z2 % _P, y2 * z1 * z1z1 % _P
    if u1 == u2:
        return _jdouble(p) if s1 == s2 else (0, 1, 0)
    h, r = (u2 - u1) % _P, (s2 - s1) % _P
    hh = h * h % _P
    hhh = h * hh % _P
    v = u1 * hh % _P
    x3 = (r * r - hhh - 2 * v) % _P
    return x3, (r * (v - x3) - s1 * hhh) % _P, h * z1 * z2 % _P


def _mul(k, pt):
    r, q = (0, 1, 0), (pt[0], pt[1], 1)
    while k:
        if k & 1:
            r = _jadd(r, q)
        q = _jdouble(q)
        k >>= 1
    if not r[2]:
        raise ValueError("điểm vô cực")
    zi = pow(r[2], -1, _P)
    return r[0] * zi * zi % _P, r[1] * zi * zi * zi % _P


def ecdh_keypair():
    d = secrets.randbelow(_N - 1) + 1
    x, y = _mul(d, _G)
    return d, b"\x04" + x.to_bytes(32, "big") + y.to_bytes(32, "big")


def ecdh_shared(d, peer_pub):
    """Toạ độ x (32 byte) của d * điểm của điện thoại. Kiểm tra điểm nằm trên đường cong."""
    if len(peer_pub) != 65 or peer_pub[0] != 4:
        raise ValueError("khoá công khai sai định dạng")
    x, y = int.from_bytes(peer_pub[1:33], "big"), int.from_bytes(peer_pub[33:], "big")
    if not (0 <= x < _P and 0 <= y < _P) or (y * y - (x * x * x + _A * x + _B)) % _P:
        raise ValueError("khoá công khai không nằm trên P-256")
    return _mul(d, (x, y))[0].to_bytes(32, "big")


# ---------- DPAPI: mã hoá token khi lưu ra đĩa ----------

class _Blob(ctypes.Structure):
    _fields_ = [("cbData", wintypes.DWORD), ("pbData", ctypes.POINTER(ctypes.c_char))]


def _dpapi(data, protect):
    try:
        crypt32 = ctypes.windll.crypt32
        kernel32 = ctypes.windll.kernel32
    except AttributeError:
        return None
    buf = ctypes.create_string_buffer(data, len(data))
    src = _Blob(len(data), ctypes.cast(buf, ctypes.POINTER(ctypes.c_char)))
    dst = _Blob()
    fn = crypt32.CryptProtectData if protect else crypt32.CryptUnprotectData
    if not fn(ctypes.byref(src), None, None, None, None, 0x1, ctypes.byref(dst)):  # UI_FORBIDDEN
        return None
    try:
        return ctypes.string_at(dst.pbData, dst.cbData)
    finally:
        kernel32.LocalFree(dst.pbData)


def _seal(token):
    enc = _dpapi(token, True)
    return ("dpapi:" + base64.b64encode(enc).decode()) if enc else ("plain:" + token.hex())


def _unseal(s):
    kind, _, v = s.partition(":")
    if kind == "dpapi":
        return _dpapi(base64.b64decode(v), False)
    if kind == "plain":
        return bytes.fromhex(v)
    return None


class _Replay:
    """Cửa sổ chống phát lại: mỗi ctr chỉ nhận một lần, chấp nhận gói đến lệch thứ tự."""

    def __init__(self):
        self.top = 0
        self.bits = 0  # bit i = đã nhận ctr (top - i)

    def check(self, ctr):
        if ctr > self.top:
            shift = ctr - self.top
            self.bits = ((self.bits << shift) | 1) & ((1 << REPLAY_WINDOW) - 1) if shift < REPLAY_WINDOW else 1
            self.top = ctr
            return True
        off = self.top - ctr
        if off >= REPLAY_WINDOW or self.bits >> off & 1:
            return False
        self.bits |= 1 << off
        return True


class Session:
    def __init__(self, sid, dev, sk, lang=None):
        self.sid = sid
        self.dev = dev
        self.sk = sk
        self.lang = lang or i18n.current  # thứ tiếng app đang dùng
        self.replay = _Replay()
        self.last = time.monotonic()


class AuthError(Exception):
    """Lỗi trả cho điện thoại: status HTTP + thông báo (khoá trong lang/*.json, dịch theo điện thoại)."""

    def __init__(self, status, key, *args, **extra):
        super().__init__(key)
        self.status = status
        self.key = key
        self.fill = args
        self.extra = extra

    def text(self, lang):
        return i18n.text(lang, self.key, *self.fill)


class Security:
    """Thiết bị đã ghép + PIN + phiên. Dùng từ thread máy chủ và thread cửa sổ: có khoá."""

    def __init__(self, path=None, log=print):
        self.path = path or paths.DATA_DIR / "security.json"
        self.log = log
        self.lock = threading.RLock()
        self.pc_id = secrets.token_hex(8)
        self.devices = {}       # dev -> {"name", "token"(bytes), "added", "seen"}
        self.allow_win_key = False
        self.log_pin = False    # bản --console không có cửa sổ hiện PIN: in ra log
        self._load()
        self.pin = None
        self.pin_fails = 0
        self.pair_until = 0.0   # 0 = đóng; float("inf") = mở tới khi ghép xong
        self.pending = {}       # pair_id -> {dev, name, K, ip, t}
        self.ip_fails = {}      # ip -> [số lần sai, chặn tới]
        self.recent_fails = []  # thời điểm các lần sai (giới hạn toàn cục)
        self.sessions = {}      # sid -> Session
        self.on_change = None   # gọi khi danh sách thiết bị / trạng thái ghép đổi (cửa sổ cập nhật)
        if not self.devices:
            self.open_pairing(forever=True)  # chưa có điện thoại nào: mở ghép sẵn

    # --- lưu trữ ---

    def _load(self):
        try:
            data = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return
        self.pc_id = data.get("pc_id") or self.pc_id
        self.allow_win_key = bool(data.get("allow_win_key", False))
        for dev, d in (data.get("devices") or {}).items():
            tok = _unseal(d.get("token", ""))
            if tok:
                self.devices[dev] = {"name": d.get("name", "?"), "token": tok,
                                     "added": d.get("added", 0), "seen": d.get("seen", 0)}

    def _save(self):
        data = {"pc_id": self.pc_id, "allow_win_key": self.allow_win_key,
                "devices": {dev: {"name": d["name"], "token": _seal(d["token"]),
                                  "added": d["added"], "seen": d["seen"]} for dev, d in self.devices.items()}}
        try:
            tmp = self.path.with_suffix(".tmp")
            tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
            tmp.replace(self.path)
        except OSError as e:
            self.log(L("[bảo mật] không lưu được %s: %s", "[security] could not save %s: %s") % (self.path, e))

    def _changed(self):
        cb = self.on_change
        if cb:
            try:
                cb()
            except Exception:
                pass

    def set_allow_win_key(self, on):
        with self.lock:
            self.allow_win_key = bool(on)
            self._save()

    # --- chế độ ghép ---

    @property
    def pairing_open(self):
        return time.monotonic() < self.pair_until

    def pairing_left(self):
        """Số giây còn mở ghép (inf nếu mở tới khi ghép xong), 0 nếu đóng."""
        return max(0.0, self.pair_until - time.monotonic())

    def open_pairing(self, forever=False):
        with self.lock:
            self.pair_until = float("inf") if forever else time.monotonic() + PAIR_OPEN_S
            self.recent_fails.clear()
            self._new_pin()
        self._changed()

    def close_pairing(self):
        with self.lock:
            self.pair_until = 0.0
            self.pin = None
            self.pending.clear()
        self._changed()

    def _new_pin(self):
        self.pin = "%06d" % secrets.randbelow(1_000_000)
        self.pin_fails = 0
        if self.log_pin:
            self.log(L("[bảo mật] mã PIN ghép điện thoại: %s %s", "[security] pairing PIN: %s %s") % (self.pin[:3], self.pin[3:]))
        self.pending.clear()  # phiên ghép đang dở phải bắt đầu lại với PIN mới

    def _check_ip(self, ip):
        f = self.ip_fails.get(ip)
        if f and f[1] > time.monotonic():
            raise AuthError(429, "m_pin_wait", max(1, int(f[1] - time.monotonic()) // 60 + 1))

    def _fail(self, ip):
        now = time.monotonic()
        f = self.ip_fails.setdefault(ip, [0, 0.0])
        f[0] += 1
        self.pin_fails += 1
        self.recent_fails = [t for t in self.recent_fails if now - t < GLOBAL_WINDOW_S] + [now]
        self.log(L("[bảo mật] %s nhập sai PIN (lần %d)", "[security] %s entered a wrong PIN (#%d)") % (ip, f[0]))
        if f[0] >= IP_MAX_FAILS:
            f[0], f[1] = 0, now + IP_BLOCK_S
            self.log(L("[bảo mật] chặn ghép từ %s trong %d phút", "[security] blocked %s for %d minutes") % (ip, IP_BLOCK_S // 60))
        if len(self.recent_fails) >= GLOBAL_MAX_FAILS:
            self.pair_until = 0.0
            self.pin = None
            self.pending.clear()
            self.log(L("[bảo mật] quá nhiều lần sai PIN: đã đóng chế độ ghép. Mở lại nếu đó là bạn.",
                       "[security] too many wrong PINs: pairing is now closed. Reopen it if that was you."))
        elif self.pin_fails >= PIN_TRIES_PER_PIN:
            self._new_pin()
            self.log(L("[bảo mật] đã đổi mã PIN sau %d lần sai", "[security] PIN changed after %d wrong tries") % PIN_TRIES_PER_PIN)

    def pair_start(self, ip, dev, name, pub_hex):
        with self.lock:
            self._check_ip(ip)
            if not self.pairing_open:
                raise AuthError(403, "m_pair_closed")
            if not (isinstance(dev, str) and 8 <= len(dev) <= 64 and dev.isalnum()):
                raise AuthError(400, "m_bad")
            now = time.monotonic()
            for k in [k for k, p in self.pending.items() if now - p["t"] > PAIR_PENDING_S or p["ip"] == ip]:
                del self.pending[k]
            if len(self.pending) >= 8:
                raise AuthError(429, "m_busy")
        try:
            peer = bytes.fromhex(pub_hex)
            d, pub = ecdh_keypair()
            z = ecdh_shared(d, peer)
        except (TypeError, ValueError):
            raise AuthError(400, "m_bad")
        pair_id = secrets.token_hex(8)
        with self.lock:
            self.pending[pair_id] = {"dev": dev, "name": str(name)[:40] or i18n.t("phone"),
                                     "K": _hmac(z, b"pp-pair1", peer, pub), "ip": ip, "t": time.monotonic(),
                                     "pin": self.pin}
        return {"pair": pair_id, "pub": pub.hex()}

    def pair_finish(self, ip, pair_id, proof_hex):
        with self.lock:
            self._check_ip(ip)
            p = self.pending.pop(str(pair_id), None)
            if p is None or p["ip"] != ip or p["pin"] != self.pin or not self.pairing_open:
                raise AuthError(410, "m_expired")
            try:
                proof = bytes.fromhex(proof_hex)
            except (TypeError, ValueError):
                proof = b""
            if not hmac.compare_digest(proof, _hmac(p["K"], b"pin", self.pin)):
                self._fail(ip)
                self._changed()
                raise AuthError(403, "m_bad_pin")
            pin = self.pin
            now = time.time()
            self.devices[p["dev"]] = {"name": p["name"], "token": _hmac(p["K"], b"token"),
                                      "added": now, "seen": now}
            self._save()
            self.pair_until = 0.0
            self.pin = None
            self.pending.clear()
            self.ip_fails.pop(ip, None)
            self.log(L("[bảo mật] đã ghép điện thoại mới: %s (%s)", "[security] new phone paired: %s (%s)") % (p["name"], ip))
        self._changed()
        return {"pc": self.pc_id, "confirm": _hmac(p["K"], b"pc", pin).hex()}

    # --- thiết bị ---

    def device_list(self):
        with self.lock:
            return sorted(((dev, d["name"], d["added"], d["seen"]) for dev, d in self.devices.items()),
                          key=lambda x: x[2])

    def forget(self, dev=None):
        """Gỡ một điện thoại (dev) hoặc tất cả (None): phải ghép lại bằng PIN mới dùng được."""
        with self.lock:
            devs = list(self.devices) if dev is None else [dev]
            for d in devs:
                info = self.devices.pop(d, None)
                if info:
                    self.log(L("[bảo mật] đã gỡ điện thoại %s", "[security] removed phone %s") % info["name"])
            for sid in [s for s, ss in self.sessions.items() if ss.dev in devs]:
                del self.sessions[sid]
            self._save()
            if not self.devices:
                self.open_pairing(forever=True)
        self._changed()

    def device_name(self, dev):
        d = self.devices.get(dev)
        return d["name"] if d else None

    # --- phiên ---

    def new_session(self, ip, dev, nonce_hex, mac_hex, lang=None):
        with self.lock:
            d = self.devices.get(dev) if isinstance(dev, str) else None
            try:
                nonce, mac = bytes.fromhex(nonce_hex), bytes.fromhex(mac_hex)
            except (TypeError, ValueError):
                nonce = mac = b""
            if d is None or len(nonce) != 16 or not hmac.compare_digest(mac, _hmac(d["token"], b"sess", nonce)):
                raise AuthError(401, "m_unpaired", unpaired=True)
            now = time.monotonic()
            for sid in [s for s, ss in self.sessions.items() if now - ss.last > SESSION_IDLE_S]:
                del self.sessions[sid]
            mine = sorted((ss.last, sid) for sid, ss in self.sessions.items() if ss.dev == dev)
            for _, sid in mine[:max(0, len(mine) - SESSIONS_PER_DEVICE + 1)]:
                del self.sessions[sid]
            sid = 0
            while not sid or sid in self.sessions:
                sid = secrets.randbits(32)
            npc = secrets.token_bytes(16)
            sk = _hmac(d["token"], b"sk", nonce, npc)
            self.sessions[sid] = Session(sid, dev, sk, lang)
            d["seen"] = time.time()
            self._save()
        return {"sid": sid, "n": npc.hex(), "mac": _hmac(sk, b"pc-sess").hex()}

    def _use(self, sid, ctr, msg, mac):
        """Phiên nếu chữ ký đúng và ctr chưa dùng; None nếu không."""
        s = self.sessions.get(sid)
        if s is None or not hmac.compare_digest(mac, _hmac(s.sk, msg)[:MAC_LEN]):
            return None
        with self.lock:
            if not s.replay.check(ctr):
                return None
        s.last = time.monotonic()
        return s

    def open_udp(self, data):
        """Gói 'A' đã ký -> (phiên, gói bên trong) hoặc None (sai chữ ký / phát lại / phiên lạ)."""
        if len(data) < UDP_HDR.size + MAC_LEN:
            return None
        _, sid, ctr = UDP_HDR.unpack_from(data)
        s = self._use(sid, ctr, data[:-MAC_LEN], data[-MAC_LEN:])
        return (s, data[UDP_HDR.size:-MAC_LEN]) if s else None

    def check_http(self, header, method, path, body):
        """Header X-PhonePad-Auth -> phiên, hoặc None."""
        try:
            sid, ctr, mac = header.split(":")
            sid, ctr, mac = int(sid), int(ctr), bytes.fromhex(mac)
        except (AttributeError, ValueError):
            return None
        msg = "http\n%s\n%s\n%d\n%s" % (method, path, ctr, hashlib.sha256(body).hexdigest())
        s = self.sessions.get(sid)
        if s is None or not hmac.compare_digest(mac, _hmac(s.sk, msg)):
            return None
        with self.lock:
            if not s.replay.check(ctr):
                return None
        s.last = time.monotonic()
        return s
