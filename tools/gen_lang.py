"""Sinh chữ cho app Android từ lang/*.json và kiểm tra các bản dịch.

  python tools/gen_lang.py          ghi android/app/src/main/res/values*/strings.xml
  python tools/gen_lang.py --check  chỉ kiểm tra (thiếu chữ, sai chỗ điền {0}, file XML chưa sinh lại)
Thêm ngôn ngữ: chép lang/en.json thành lang/<mã>.json rồi dịch, thêm mã vào i18n._PRIMARY, chạy lại file này.
"""
import json
import re
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "android/app/src/main/res"
FOLDER = {"en": "values", "id": "values-in"}  # Android dùng mã cũ "in" cho tiếng Indonesia
HOLE = re.compile(r"\{(\d)\}")
OPTIONAL = {"mouse_l", "mouse_r", "mouse_m"}  # LMB/RMB/MMB dùng chung được


def android(s):
    if HOLE.search(s):
        s = HOLE.sub(lambda m: "%%%d$s" % (int(m[1]) + 1), s.replace("%", "%%"))
    s = s.replace("&", "&amp;").replace("<", "&lt;").replace("\\", "\\\\").replace("'", "\\'").replace('"', '\\"')
    return s.replace("\n", "\\n")


def xml(code, strings):
    rows = ["    <string name=\"%s\">%s</string>" % (k, android(v)) for k, v in strings.items()]
    return ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            "<!-- tools/gen_lang.py sinh ra từ lang/%s.json, đừng sửa tay -->\n<resources>\n"
            "    <string name=\"lang_code\">%s</string>\n%s\n</resources>\n" % (code, code, "\n".join(rows)))


def main():
    check = "--check" in sys.argv
    langs = {f.stem: json.loads(f.read_text(encoding="utf-8")) for f in sorted((ROOT / "lang").glob("*.json"))}
    en, bad, out = langs["en"], [], {}
    for code, d in langs.items():
        for part in ("app", "pc", "ed"):
            for k, s in en[part].items():
                if k not in d[part]:
                    if k not in OPTIONAL:
                        bad.append("%s: thiếu %s.%s" % (code, part, k))
                elif sorted(HOLE.findall(s)) != sorted(HOLE.findall(d[part][k])):
                    bad.append("%s: %s.%s sai chỗ điền" % (code, part, k))
            bad += ["%s: thừa %s.%s" % (code, part, k) for k in d[part] if k not in en[part]]
        out[RES / FOLDER.get(code, "values-" + code) / "strings.xml"] = xml(code, {**en["app"], **d["app"]})
    tags = "".join("    <locale android:name=\"%s\" />\n" % c for c in langs)
    out[RES / "xml/locales.xml"] = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!-- tools/gen_lang.py sinh ra -->\n"
                                    "<locale-config xmlns:android=\"http://schemas.android.com/apk/res/android\">\n"
                                    + tags + "</locale-config>\n")
    names = "    <string-array name=\"langs\" translatable=\"false\">\n%s    </string-array>\n" % "".join(
        "        <item>%s|%s</item>\n" % (c, d["name"]) for c, d in langs.items())
    out[RES / "values/langs.xml"] = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<!-- tools/gen_lang.py sinh ra -->\n"
                                     "<resources>\n" + names + "</resources>\n")
    for f, s in out.items():
        old = f.read_text(encoding="utf-8") if f.exists() else ""
        if old == s:
            continue
        if check:
            bad.append("%s chưa sinh lại" % f.relative_to(ROOT))
        else:
            f.parent.mkdir(parents=True, exist_ok=True)
            f.write_text(s, encoding="utf-8", newline="\n")
    print("\n".join(bad) if bad else "OK: %d ngôn ngữ" % len(langs))
    return 1 if bad else 0


if __name__ == "__main__":
    if sys.stdout:
        sys.stdout.reconfigure(encoding="utf-8")
    sys.exit(main())
