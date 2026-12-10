"""Lưu bố cục (hồ sơ) trên máy tính: layouts.json = {"rev": số lần lưu, "profiles": [...]}.

Trình sửa chỉ gửi những gì nó đổi:  {"put": [hồ sơ đã sửa / mới], "del": [id], "order": [id theo thứ tự]}
-> máy tính gộp vào bản đang có. Nhờ vậy 2 điện thoại sửa 2 hồ sơ khác nhau cùng lúc không đè mất của
nhau (cùng một hồ sơ thì lần lưu sau thắng). Mỗi lần lưu, bản cũ được chép vào backups/ (giữ BACKUPS bản)
để lấy lại khi lỡ tay. Dữ liệu sai hình dạng bị từ chối thay vì ghi đè file đang tốt.
"""
import json
import time

import i18n
import paths
from i18n import L

BACKUPS = 10
MAX_PROFILES = 100
MAX_CONTROLS = 200


class Invalid(ValueError):
    pass


def _check_profile(p):
    if not isinstance(p, dict):
        raise Invalid(L("hồ sơ phải là object", "profile must be an object"))
    if not isinstance(p.get("id"), str) or not 1 <= len(p["id"]) <= 40:
        raise Invalid(L("hồ sơ thiếu id", "profile has no id"))
    if not isinstance(p.get("name"), str):
        raise Invalid(L("hồ sơ thiếu tên", "profile has no name"))
    cs = p.get("controls")
    if not isinstance(cs, list) or len(cs) > MAX_CONTROLS or not all(isinstance(c, dict) for c in cs):
        raise Invalid(L('hồ sơ "%s": danh sách nút không hợp lệ', 'profile "%s": bad button list') % p["name"][:30])
    p["name"] = p["name"].strip()[:40] or i18n.text(i18n.current, "unnamed", part="ed")
    return p


def load():
    """{"rev", "profiles"}; file hỏng / chưa có -> rỗng (app tự tạo bố cục mẫu)."""
    try:
        data = json.loads(paths.LAYOUTS.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return {"rev": 0, "profiles": []}
    profiles = data.get("profiles") if isinstance(data, dict) else None
    if not isinstance(profiles, list):
        profiles = []
    return {"rev": int(data.get("rev", 0)) if isinstance(data, dict) else 0,
            "profiles": [p for p in profiles if isinstance(p, dict) and isinstance(p.get("id"), str)]}


def _backup():
    if not paths.LAYOUTS.exists():
        return
    d = paths.DATA_DIR / "backups"
    try:
        d.mkdir(exist_ok=True)
        t = time.time()
        name = time.strftime("layouts-%Y%m%d-%H%M%S", time.localtime(t)) + "-%03d.json" % (t * 1000 % 1000)
        (d / name).write_bytes(paths.LAYOUTS.read_bytes())
        old = sorted(d.glob("layouts-*.json"))
        for f in old[:-BACKUPS]:
            f.unlink()
    except OSError:
        pass


def _write(data):
    tmp = paths.LAYOUTS.with_suffix(".tmp")
    tmp.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
    tmp.replace(paths.LAYOUTS)  # ghi xong mới thay: tắt máy giữa chừng không làm hỏng file


def save(change):
    """Gộp thay đổi của trình sửa vào bản đang có. Trả về bản mới {"rev", "profiles"}.
    change: {"put", "del", "order"} hoặc kiểu cũ {"profiles": [...]} (thay toàn bộ)."""
    if not isinstance(change, dict):
        raise Invalid(L("dữ liệu không hợp lệ", "bad data"))
    cur = load()
    if "put" not in change and isinstance(change.get("profiles"), list):  # kiểu cũ: thay toàn bộ
        profiles = [_check_profile(p) for p in change["profiles"]]
    else:
        put = change.get("put") or []
        dele = set(change.get("del") or [])
        if not isinstance(put, list):
            raise Invalid(L("put phải là danh sách", "put must be a list"))
        put = [_check_profile(p) for p in put]
        by_id = {p["id"]: p for p in cur["profiles"]}
        order = [p["id"] for p in cur["profiles"]]
        for p in put:
            if p["id"] not in by_id:
                order.append(p["id"])
            by_id[p["id"]] = p
        order = [i for i in order if i not in dele]
        want = change.get("order")
        if isinstance(want, list):  # thứ tự trình sửa muốn; hồ sơ máy khác vừa thêm giữ ở cuối
            pos = {i: n for n, i in enumerate(want) if isinstance(i, str)}
            order.sort(key=lambda i: pos.get(i, len(pos)))
        profiles = [by_id[i] for i in order]
    if len(profiles) > MAX_PROFILES:
        raise Invalid(L("quá %d hồ sơ", "more than %d profiles") % MAX_PROFILES)
    if not profiles and cur["profiles"]:
        raise Invalid(L("không xoá hết mọi hồ sơ", "cannot delete every profile"))
    data = {"rev": cur["rev"] + 1, "profiles": profiles}
    _backup()
    _write(data)
    return data
