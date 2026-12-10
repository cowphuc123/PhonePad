"""Ngôn ngữ của PhonePad. Mỗi file lang/<mã>.json là một ngôn ngữ, chia 3 phần:
  "app"  app Android   (tools/gen_lang.py sinh ra res/values-*/strings.xml)
  "pc"   cửa sổ PhonePad và thông báo máy tính gửi cho điện thoại
  "ed"   trình sửa bố cục (server.py nhét vào static/index.html)
Thiếu chữ nào thì lấy tiếng Anh. {0}, {1}... là chỗ điền.

Cửa sổ PhonePad dùng ngôn ngữ của Windows (đổi được trên cửa sổ); thông báo gửi điện thoại dùng ngôn ngữ của
điện thoại đó (header Accept-Language).
"""
import ctypes
import json
import locale

import paths

DEFAULT = "en"
_PRIMARY = {0x2A: "vi", 0x04: "zh", 0x0A: "es", 0x16: "pt", 0x0C: "fr", 0x07: "de", 0x19: "ru", 0x11: "ja",
            0x12: "ko", 0x21: "id", 0x1E: "th", 0x09: "en"}  # mã ngôn ngữ chính của Windows


def _load():
    out = {}
    for f in sorted((paths.RES_DIR / "lang").glob("*.json")):
        try:
            out[f.stem] = json.loads(f.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            pass
    return out


LANGS = _load()


def names():
    """[(mã, tên tiếng bản xứ)] theo thứ tự bảng chữ cái, để hiện trong ô chọn."""
    return sorted(((c, d.get("name", c)) for c, d in LANGS.items()), key=lambda x: x[1].lower())


def system():
    """Ngôn ngữ giao diện của Windows."""
    try:
        code = _PRIMARY.get(ctypes.windll.kernel32.GetUserDefaultUILanguage() & 0x3FF, "")
    except Exception:
        code = (locale.getdefaultlocale()[0] or "")[:2]
    return code if code in LANGS else DEFAULT


def pick(header):
    """Header Accept-Language -> mã ngôn ngữ; không có / không hỗ trợ -> ngôn ngữ của cửa sổ PhonePad."""
    for part in (header or "").split(","):
        code = part.split(";")[0].strip().lower().split("-")[0]
        code = "id" if code == "in" else code
        if code in LANGS:
            return code
    return current


current = system()


def use(code):
    global current
    current = code if code in LANGS else system()


def setting(value=None):
    """Đọc (hoặc ghi) ngôn ngữ đã chọn trong settings.json; None nếu chưa có."""
    try:
        data = json.loads(paths.SETTINGS.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        data = {}
    if value is not None:
        data["lang"] = value
        try:
            paths.SETTINGS.write_text(json.dumps(data, ensure_ascii=False, indent=1), encoding="utf-8")
        except OSError:
            pass
    return data.get("lang")


def start():
    """Chọn ngôn ngữ lúc mở PhonePad. Các bản trước 0.9 chỉ có tiếng Việt: ai đang dùng thì vẫn giữ tiếng Việt."""
    code = setting()
    if code is None:
        code = setting("vi" if (paths.DATA_DIR / "security.json").exists() else system())
    use(code)


def text(lang, key, *args, part="pc"):
    for code in (lang, DEFAULT):
        s = LANGS.get(code, {}).get(part, {}).get(key)
        if s is not None:
            for i, a in enumerate(args):
                s = s.replace("{%d}" % i, str(a))
            return s
    return key


def t(key, *args):
    """Chữ cho cửa sổ PhonePad."""
    return text(current, key, *args)


def section(lang, part):
    """Cả một phần, đã bù tiếng Anh cho chữ còn thiếu."""
    return {**LANGS.get(DEFAULT, {}).get(part, {}), **LANGS.get(lang, {}).get(part, {})}


def L(vi, en):
    """Dòng nhật ký: chỉ có tiếng Việt và tiếng Anh."""
    return vi if current == "vi" else en
