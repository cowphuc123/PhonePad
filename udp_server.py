"""Kênh UDP cho app Android: tìm máy tính, trạng thái nút bấm, ping (và sau này video).

Gói điện thoại -> máy tính (byte đầu là loại):
  b"PPD?"                         tìm máy (broadcast) - gói duy nhất không cần ký
  b"A" sid:u32 ctr:u32 <gói> mac  mọi gói dưới đây đều phải bọc thế này (security.py): điện thoại
                                  chưa ghép bằng PIN / gói giả / gói chép lại đều bị bỏ
  b"S" seq:u32 lx ly rx ry:i16 flags:u8 + các hành động đang giữ, ngăn bằng "\n"
                                  flags bit0 = có cần trái, bit1 = có cần phải
  b"P" + 8 byte bất kỳ            ping
  b"X"                            ngắt kết nối (nhả hết)
Gói máy tính -> điện thoại:
  b"PPD!" + JSON                  trả lời tìm máy: {"name","http","udp","pad","pc": id máy tính,"auth":1}
  b"Q" + 8 byte ping + server_us:u32
  b"I" + JSON                     thông báo (vd. không tạo được tay cầm ảo)
                                  {"t":"player","n":2} = tay cầm ảo của điện thoại này là người chơi 2
                                  (số XInput Windows gán, game dùng số này), gửi lại mỗi 3 s

Gửi *trạng thái* thay vì *sự kiện*: mất gói không sao vì gói sau mang đủ trạng thái, không bao giờ kẹt phím.
"""
import asyncio
import json
import socket
import struct
import time

import i18n
from bt_link import is_bt
from i18n import L
from session import PAD_LIB, Session

STATE_HDR = struct.Struct("<I4hB")
PEER_TIMEOUT = 1.0  # quá 1 s không nhận gói nào -> nhả hết phím của điện thoại đó
PLAYER_RESEND = 3.0
WIN_KEYS = {"k:MetaLeft", "k:MetaRight"}  # phím Windows: Win+R rồi gõ lệnh = chạy được mọi thứ


def now_us32():
    return (time.perf_counter_ns() // 1000) & 0xFFFFFFFF


class UdpPeer:
    def __init__(self, addr, dev=None, name=None, lang=None):
        self.addr = addr
        self.lang = lang          # thứ tiếng của app
        self.dev = dev            # id điện thoại đã ghép (security.py)
        self.name = name or addr[0]
        self.sess = Session("%s (%s)" % (self.name, addr[0]))
        self.seq = -1
        self.last = self.active = time.monotonic()  # active = lần bấm nút / kéo cần gần nhất
        self.held = set()
        self.axes = {"L": (0.0, 0.0), "R": (0.0, 0.0)}
        self.reported_pad_error = False
        self.player = None        # 1-4: số người chơi của tay cầm ảo (tạo khi bấm nút Xbox đầu tiên)
        self.player_sent = 0.0
        self.pad_since = None
        self.reported_no_slot = False

    def apply(self, seq, lx, ly, rx, ry, flags, held):
        self.seq = seq
        if held != self.held:
            self.active = time.monotonic()
        for act in self.held - held:
            self.sess.release(act)
        for act in held - self.held:
            self.sess.press(act)
        self.held = held
        for side, bit, x, y in (("L", 1, lx, ly), ("R", 2, rx, ry)):
            v = (x / 32767.0, y / 32767.0) if flags & bit else (0.0, 0.0)
            if v != self.axes[side]:
                self.axes[side] = v
                self.active = time.monotonic()
                self.sess.analog(side, *v)

    def close(self):
        self.sess.close()
        self.held.clear()


class UdpServer(asyncio.DatagramProtocol):
    def __init__(self, http_port, udp_port, sec):
        self.http_port = http_port
        self.udp_port = udp_port
        self.sec = sec
        self.peers = {}
        self._old_app_at = {}
        self.transport = None
        self.bt = None         # BtServer (bt_link.py): điện thoại nối qua Bluetooth có địa chỉ ("bt:<MAC>", kênh)
        self.on_packet = None  # móc cho module video: on_packet(data, addr, thứ tiếng của app)

    def connection_made(self, transport):
        self.transport = transport
        sock = transport.get_extra_info("socket")
        try:
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_RCVBUF, 1 << 20)
            sock.setsockopt(socket.SOL_SOCKET, socket.SO_SNDBUF, 4 << 20)
        except OSError:
            pass
        if hasattr(socket, "SIO_UDP_CONNRESET"):
            # Windows: điện thoại tắt app -> ICMP "port unreachable" làm socket báo lỗi; tắt hành vi đó
            try:
                sock.ioctl(socket.SIO_UDP_CONNRESET, False)
            except OSError:
                pass
        asyncio.get_running_loop().create_task(self._reaper())

    def error_received(self, exc):
        pass

    def send(self, data, addr):
        if is_bt(addr):
            if self.bt is not None:
                self.bt.send(data, addr)
        elif self.transport is not None:
            self.transport.sendto(data, addr)

    def datagram_received(self, data, addr):
        if not data:
            return
        if data[:4] == b"PPD?":
            info = {"name": socket.gethostname(), "http": self.http_port, "udp": self.udp_port, "pad": PAD_LIB,
                    "pc": self.sec.pc_id, "auth": 1}
            self.send(b"PPD!" + json.dumps(info).encode(), addr)
            return
        if data[0] != 0x41:  # 'A'
            # app cũ (chưa biết ghép PIN) gửi gói trần: bỏ, nhắc cập nhật (không quá 1 lần / 5 s)
            now = time.monotonic()
            if data[0] in b"SW" and now - self._old_app_at.get(addr[0], 0.0) > 5.0:
                self._old_app_at[addr[0]] = now
                self.send(b"I" + json.dumps({"t": "padfail", "msg": i18n.t("m_old_app")}).encode(), addr)
            return
        r = self.sec.open_udp(data)
        if r is None:
            return  # chữ ký sai / phiên lạ / gói chép lại
        sess, data = r
        if not data:
            return
        t = data[0]
        if t == 0x53 and len(data) >= 1 + STATE_HDR.size:  # 'S'
            peer = self.peers.get(addr)
            if peer is None or peer.dev != sess.dev:
                if peer is not None:
                    self._drop(addr)
                peer = self.peers[addr] = UdpPeer(addr, sess.dev, self.sec.device_name(sess.dev), sess.lang)
                print(L("[+] %s kết nối: %s", "[+] %s connected: %s") % (peer.name, addr[0]))
            seq, lx, ly, rx, ry, flags = STATE_HDR.unpack_from(data, 1)
            now = time.monotonic()
            # bỏ gói đến muộn; nếu im lặng lâu (app mở lại) thì chấp nhận seq mới
            if seq > peer.seq or now - peer.last > 0.5:
                raw = data[1 + STATE_HDR.size:]
                held = set(raw.decode("utf-8", "ignore").split("\n")) if raw else set()
                held.discard("")
                if not self.sec.allow_win_key:
                    held -= WIN_KEYS
                peer.apply(seq, lx, ly, rx, ry, flags, held)
            peer.last = now
            if peer.sess.pad_error and not peer.reported_pad_error:
                peer.reported_pad_error = True
                print("[!] %s" % i18n.t(*peer.sess.pad_error))
                msg = i18n.text(peer.lang, *peer.sess.pad_error)
                self.send(b"I" + json.dumps({"t": "padfail", "msg": msg}).encode(), addr)
        elif t == 0x50:  # 'P' ping
            self.send(b"Q" + data[1:9] + struct.pack("<I", now_us32()), addr)
            peer = self.peers.get(addr)
            if peer is not None:
                peer.last = time.monotonic()
        elif t == 0x58:  # 'X'
            self._drop(addr)
        elif self.on_packet is not None:
            self.on_packet(data, addr, sess.lang)

    def _drop(self, addr):
        peer = self.peers.pop(addr, None)
        if peer is not None:
            peer.close()
            print(L("[-] %s ngắt kết nối: %s", "[-] %s disconnected: %s") % (peer.name, addr[0]))

    def drop_host(self, host):
        """Ngắt mọi kết nối của một điện thoại (đường Bluetooth vừa đứt)."""
        for addr in [a for a in self.peers if a[0] == host]:
            self._drop(addr)

    async def _reaper(self):
        while True:
            await asyncio.sleep(0.25)
            now = time.monotonic()
            for addr, peer in list(self.peers.items()):
                if now - peer.last > PEER_TIMEOUT:
                    self._drop(addr)
                else:
                    self._check_player(peer, now)

    def _check_player(self, peer, now):
        """Báo cho điện thoại nó là người chơi số mấy (để 4 người biết ai là ai)."""
        if peer.sess.pad is None:
            return
        if peer.player is None:
            if peer.pad_since is None:
                peer.pad_since = now
            peer.player = peer.sess.player()
            if peer.player is not None:
                print(L("[pad] %s là tay cầm %d", "[pad] %s is controller %d") % (peer.addr[0], peer.player))
            elif now - peer.pad_since > 2.0 and not peer.reported_no_slot:
                peer.reported_no_slot = True
                print("[!] %s: %s" % (peer.addr[0], i18n.t("m_no_slot")))
                msg = i18n.text(peer.lang, "m_no_slot")
                self.send(b"I" + json.dumps({"t": "padfail", "msg": msg}).encode(), peer.addr)
                return
        if peer.player is not None and now - peer.player_sent > PLAYER_RESEND:
            peer.player_sent = now
            self.send(b"I" + json.dumps({"t": "player", "n": peer.player}).encode(), peer.addr)

    def close_all(self):
        for addr in list(self.peers):
            self._drop(addr)


async def start_udp(http_port, udp_port, sec):
    loop = asyncio.get_running_loop()
    _, proto = await loop.create_datagram_endpoint(
        lambda: UdpServer(http_port, udp_port, sec), local_addr=("0.0.0.0", udp_port))
    return proto
