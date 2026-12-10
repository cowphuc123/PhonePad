"""Đường Bluetooth cho app Android: một "đường ống" chở đúng những gì vẫn đi qua mạng LAN.

Máy tính mở cổng RFCOMM và đăng ký dịch vụ SDP (UUID bên dưới) để app tìm thấy. Điện thoại phải được
ghép Bluetooth với Windows trước; sau đó vẫn phải ghép mã PIN và ký mọi gói như qua Wi-Fi (security.py):
đường ống không hiểu và không nới lỏng gì ở bên trong.

Khung (little-endian): u16 độ dài nội dung, u8 loại, u16 kênh, rồi nội dung
  1 GÓI      = một gói UDP (udp_server.py). Kênh = cổng UDP nội bộ của app -> địa chỉ ("bt:<MAC>", kênh).
  2 DỮ LIỆU  = một mẩu của kết nối HTTP số <kênh>
  3 ĐÓNG     = đóng kết nối HTTP số <kênh>
  4 MỞ       = app mở kết nối HTTP số <kênh>: máy tính nối nó tới cổng HTTP của chính mình

Bluetooth chỉ ~1-2 Mbps nên thứ tự gửi là: trả lời nút bấm -> HTTP -> hình. Hình ứ quá VIDEO_MAX_AGE thì
bỏ cả khung và chờ khung IDR kế tiếp, thay vì để trễ dồn lại.
"""
import collections
import ctypes
import socket
import struct
import threading
import time
import uuid
from ctypes import wintypes

from i18n import L

SERVICE_UUID = uuid.UUID("b6c1f0d2-7a54-4e83-9d1b-5f2a8e60c937")  # trùng với Bt.kt của app
HDR = struct.Struct("<HBH")
T_DGRAM, T_DATA, T_CLOSE, T_OPEN = 1, 2, 3, 4
MAX_FRAME = 4096
STREAM_CHUNK = 900     # mẩu HTTP nhỏ để trả lời nút bấm chen vào giữa được
MAX_STREAMS = 32
MID_LIMIT = 24         # số mẩu HTTP chờ gửi tối đa của một điện thoại (quá thì ngừng đọc từ máy chủ)
HI_LIMIT = 200
VIDEO_MAX_AGE = 0.3
MAX_LINKS = 8
PREFIX = "bt:"
SLOW = b'I{"t":"btslow"}'


def is_bt(addr):
    return addr[0].startswith(PREFIX)


# ---------- đăng ký dịch vụ SDP với Windows ----------

NS_BTH, AF_BTH, RNRSERVICE_REGISTER, RNRSERVICE_DELETE = 16, 32, 0, 2


class _GUID(ctypes.Structure):
    _fields_ = [("Data1", wintypes.DWORD), ("Data2", wintypes.WORD), ("Data3", wintypes.WORD),
                ("Data4", ctypes.c_ubyte * 8)]

    @classmethod
    def of(cls, u):
        g = cls()
        g.Data1, g.Data2, g.Data3 = u.fields[0], u.fields[1], u.fields[2]
        g.Data4[:] = u.bytes[8:]
        return g


class _SOCKADDR_BTH(ctypes.Structure):
    _pack_ = 1
    _fields_ = [("addressFamily", wintypes.USHORT), ("btAddr", ctypes.c_ulonglong),
                ("serviceClassId", _GUID), ("port", wintypes.ULONG)]


class _SOCKET_ADDRESS(ctypes.Structure):
    _fields_ = [("lpSockaddr", ctypes.c_void_p), ("iSockaddrLength", ctypes.c_int)]


class _CSADDR_INFO(ctypes.Structure):
    _fields_ = [("LocalAddr", _SOCKET_ADDRESS), ("RemoteAddr", _SOCKET_ADDRESS),
                ("iSocketType", ctypes.c_int), ("iProtocol", ctypes.c_int)]


class _WSAQUERYSETW(ctypes.Structure):
    _fields_ = [("dwSize", wintypes.DWORD), ("lpszServiceInstanceName", wintypes.LPWSTR),
                ("lpServiceClassId", ctypes.POINTER(_GUID)), ("lpVersion", ctypes.c_void_p),
                ("lpszComment", wintypes.LPWSTR), ("dwNameSpace", wintypes.DWORD),
                ("lpNSProviderId", ctypes.c_void_p), ("lpszContext", wintypes.LPWSTR),
                ("dwNumberOfProtocols", wintypes.DWORD), ("lpafpProtocols", ctypes.c_void_p),
                ("lpszQueryString", wintypes.LPWSTR), ("dwNumberOfCsAddrs", wintypes.DWORD),
                ("lpcsaBuffer", ctypes.POINTER(_CSADDR_INFO)), ("dwOutputFlags", wintypes.DWORD),
                ("lpBlob", ctypes.c_void_p)]


def _sdp(channel, op):
    """Đăng ký / huỷ bản ghi "PhonePad" trỏ tới kênh RFCOMM."""
    ws2 = ctypes.WinDLL("ws2_32")
    ws2.WSASetServiceW.argtypes = [ctypes.POINTER(_WSAQUERYSETW), ctypes.c_int, wintypes.DWORD]
    addr = _SOCKADDR_BTH(AF_BTH, 0, _GUID(), channel)
    cs = _CSADDR_INFO(_SOCKET_ADDRESS(ctypes.addressof(addr), ctypes.sizeof(addr)), _SOCKET_ADDRESS(None, 0),
                      socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
    guid = _GUID.of(SERVICE_UUID)
    q = _WSAQUERYSETW()
    q.dwSize = ctypes.sizeof(q)
    q.lpszServiceInstanceName = "PhonePad"
    q.lpServiceClassId = ctypes.pointer(guid)
    q.dwNameSpace = NS_BTH
    q.dwNumberOfCsAddrs = 1
    q.lpcsaBuffer = ctypes.pointer(cs)
    if ws2.WSASetServiceW(ctypes.byref(q), op, 0) != 0:
        raise OSError("WSASetService error %d" % ws2.WSAGetLastError())


def _open_listener():
    """Cổng RFCOMM đang nghe. OSError nếu Bluetooth tắt / máy không có Bluetooth."""
    s = socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM)
    try:
        s.bind(("00:00:00:00:00:00", -1))  # -1 = Windows tự cấp kênh (0 thì SDP báo lỗi 10022)
        s.listen(4)
        _sdp(s.getsockname()[1], RNRSERVICE_REGISTER)
    except BaseException:
        s.close()
        raise
    return s


def radio_on():
    try:
        with socket.socket(socket.AF_BLUETOOTH, socket.SOCK_STREAM, socket.BTPROTO_RFCOMM) as s:
            s.bind(("00:00:00:00:00:00", -1))
        return True
    except OSError:
        return False


# ---------- một điện thoại ----------

class BtLink:
    """Một kết nối từ điện thoại: luồng đọc + luồng gửi (có thứ tự ưu tiên)."""

    def __init__(self, owner, sock, key):
        self.owner = owner
        self.sock = sock
        self.key = key
        self.cv = threading.Condition()
        self.hi = collections.deque()    # trả lời nút bấm / thông báo
        self.mid = collections.deque()   # HTTP
        self.low = collections.deque()   # hình: (lúc vào hàng, khung)
        self.streams = {}                # số kênh -> socket tới máy chủ HTTP của chính máy này
        self.closed = False
        self.vframe = None               # số khung hình đang được nhận vào hàng
        self.need_idr = False
        self.dropped = 0                 # số khung hình đã bỏ vì đường truyền không kịp

    def start(self):
        for fn in (self._read, self._write):
            threading.Thread(target=fn, name="BtLink", daemon=True).start()

    # --- gửi ---

    def send_datagram(self, data, port):
        """Gọi được từ mọi luồng (luồng máy chủ, luồng đọc ffmpeg)."""
        frame = HDR.pack(len(data), T_DGRAM, port) + data
        with self.cv:
            if self.closed:
                return
            if data[:1] == b"V" and len(data) > 16:
                if not self._take_video(data, port):
                    self.cv.notify_all()
                    return
                self.low.append((time.monotonic(), frame))
            else:
                if len(self.hi) >= HI_LIMIT:
                    self.hi.popleft()
                self.hi.append(frame)
            self.cv.notify_all()

    def _take_video(self, pkt, port):
        """Có đưa gói hình này vào hàng không? Quyết định theo cả khung, ở gói đầu của khung."""
        idx, = struct.unpack_from("<H", pkt, 2)
        num, = struct.unpack_from("<I", pkt, 8)
        if idx == 0:
            idr = pkt[1] & 1
            if self.low and time.monotonic() - self.low[0][0] > VIDEO_MAX_AGE:
                if not self.need_idr:  # bắt đầu bỏ khung: nhắc app hạ tốc độ hình
                    self.hi.append(HDR.pack(len(SLOW), T_DGRAM, port) + SLOW)
                self.need_idr = True
                self.dropped += 1
                self.vframe = None
            elif self.need_idr and not idr:
                self.dropped += 1
                self.vframe = None
            else:
                self.need_idr = False
                self.vframe = num
        return num == self.vframe

    def _send_stream(self, kind, chan, data=b""):
        with self.cv:
            while len(self.mid) >= MID_LIMIT and not self.closed:
                self.cv.wait(1.0)
            if not self.closed:
                self.mid.append(HDR.pack(len(data), kind, chan) + data)
                self.cv.notify_all()

    def _write(self):
        try:
            while True:
                with self.cv:
                    while not (self.closed or self.hi or self.mid or self.low):
                        self.cv.wait()
                    if self.closed:
                        return
                    if self.hi:
                        frame = self.hi.popleft()
                    elif self.mid:
                        frame = self.mid.popleft()
                        self.cv.notify_all()
                    else:
                        frame = self.low.popleft()[1]
                self.sock.sendall(frame)
        except OSError:
            pass
        finally:
            self.close()

    # --- nhận ---

    def _recv(self, n):
        b = bytearray()
        while len(b) < n:
            part = self.sock.recv(n - len(b))
            if not part:
                raise ConnectionError
            b += part
        return bytes(b)

    def _read(self):
        try:
            while not self.closed:
                n, kind, chan = HDR.unpack(self._recv(HDR.size))
                if n > MAX_FRAME:
                    raise ConnectionError
                data = self._recv(n)
                if kind == T_DGRAM:
                    self.owner.on_datagram(data, (self.key, chan))
                elif kind == T_DATA:
                    s = self.streams.get(chan)
                    if s is not None:
                        try:
                            s.sendall(data)
                        except OSError:
                            self._close_stream(chan)
                elif kind == T_OPEN:
                    self._open_stream(chan)
                elif kind == T_CLOSE:
                    self._close_stream(chan)
        except OSError:
            pass
        finally:
            self.close()

    def _open_stream(self, chan):
        self._close_stream(chan)
        if len(self.streams) >= MAX_STREAMS:
            self._send_stream(T_CLOSE, chan)
            return
        try:
            s = socket.create_connection(("127.0.0.1", self.owner.http_port), timeout=3)
            s.settimeout(10)
            s.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        except OSError:
            self._send_stream(T_CLOSE, chan)
            return
        self.streams[chan] = s
        threading.Thread(target=self._pump, args=(chan, s), name="BtHttp", daemon=True).start()

    def _pump(self, chan, s):
        try:
            while True:
                try:
                    data = s.recv(STREAM_CHUNK)
                except socket.timeout:
                    if self.closed:
                        break
                    continue
                if not data:
                    break
                self._send_stream(T_DATA, chan, data)
        except OSError:
            pass
        if self.streams.get(chan) is s:  # app chưa đóng: báo cho nó
            self._send_stream(T_CLOSE, chan)
        self._close_stream(chan, s)

    def _close_stream(self, chan, only=None):
        s = self.streams.get(chan)
        if s is None or (only is not None and s is not only):
            return
        del self.streams[chan]
        s.close()

    def close(self):
        with self.cv:
            if self.closed:
                return
            self.closed = True
            self.cv.notify_all()
        try:
            self.sock.shutdown(socket.SHUT_RDWR)
        except OSError:
            pass
        self.sock.close()
        for chan in list(self.streams):
            self._close_stream(chan)
        self.owner.on_gone(self)


class BtServer:
    """Nghe Bluetooth và nối các điện thoại vào UdpServer / máy chủ HTTP đang chạy trong event loop `loop`."""

    def __init__(self, udp, http_port, loop, log=print):
        self.udp = udp
        self.http_port = http_port
        self.loop = loop
        self.log = log
        self.links = {}            # "bt:<MAC>" -> BtLink
        self.status = "starting"   # "ready" / "off" (Bluetooth tắt hoặc máy không có) / "none"
        self._stop = threading.Event()
        udp.bt = self

    def start(self):
        if not hasattr(socket, "AF_BLUETOOTH"):
            self.status = "none"
            return
        threading.Thread(target=self._listen, name="BtListen", daemon=True).start()

    def _listen(self):
        last_err = None
        while not self._stop.is_set():
            try:
                s = _open_listener()
            except OSError as e:
                self.status = "off"
                if str(e) != last_err:
                    last_err = str(e)
                    self.log(L("[bluetooth] chưa dùng được (Bluetooth trên máy tính đang tắt?): %s",
                               "[bluetooth] not available (is Bluetooth off on this PC?): %s") % e)
                self._stop.wait(3)
                continue
            last_err = None
            channel = s.getsockname()[1]
            self.status = "ready"
            self.log(L("[bluetooth] sẵn sàng", "[bluetooth] ready"))
            try:
                self._accept(s)
            finally:
                try:
                    _sdp(channel, RNRSERVICE_DELETE)
                except OSError:
                    pass
                s.close()

    def _accept(self, s):
        """Nhận điện thoại tới khi dừng hoặc Bluetooth bị tắt (bật lại thì phải mở cổng mới)."""
        s.settimeout(1.0)
        checked = time.monotonic()
        while not self._stop.is_set():
            try:
                c, who = s.accept()
            except socket.timeout:
                if time.monotonic() - checked > 3:
                    checked = time.monotonic()
                    if not radio_on():
                        return
                continue
            except OSError:
                self._stop.wait(1)
                return
            c.settimeout(None)
            self.attach(c, PREFIX + who[0])

    def attach(self, sock, key):
        old = self.links.get(key)
        if old is not None:  # điện thoại nối lại khi kết nối cũ chưa kịp báo đứt
            old.close()
        if len(self.links) >= MAX_LINKS:
            sock.close()
            return
        link = self.links[key] = BtLink(self, sock, key)
        self.log(L("[bluetooth] điện thoại đã nối: %s", "[bluetooth] phone connected: %s") % key[len(PREFIX):])
        link.start()

    def on_gone(self, link):
        if self.links.get(link.key) is not link:
            return
        del self.links[link.key]
        if self._stop.is_set():
            return
        self.log(L("[bluetooth] điện thoại đã ngắt: %s", "[bluetooth] phone disconnected: %s") % link.key[len(PREFIX):])
        try:
            self.loop.call_soon_threadsafe(self.udp.drop_host, link.key)  # nhả phím ngay, không chờ hết giờ
        except RuntimeError:  # event loop đã đóng
            pass

    def on_datagram(self, data, addr):
        try:
            self.loop.call_soon_threadsafe(self.udp.datagram_received, data, addr)
        except RuntimeError:
            pass

    def send(self, data, addr):
        link = self.links.get(addr[0])
        if link is not None:
            link.send_datagram(data, addr[1])

    def stop(self):
        self._stop.set()
        for link in list(self.links.values()):
            link.close()
