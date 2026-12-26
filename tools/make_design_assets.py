"""Generate Android vector icons + chess art from the Windows MegaLAN UI sources.
usage: make_design_assets.py <WindowsMegaLAN> <AndroidProject>"""
import ast, importlib.util, re, sys, pathlib
win = pathlib.Path(sys.argv[1]); proj = pathlib.Path(sys.argv[2])
src = (win / "ui/icons.py").read_text()
m = re.search(r"^_P\s*=\s*(\{.*?^\})", src, re.S | re.M)
P = ast.literal_eval(m.group(1))
EXTRA = {
 "arrow-left": '<path d="M19 12H5M12 19l-7-7 7-7"/>',
 "arrow-right": '<path d="M5 12h14M12 5l7 7-7 7"/>',
 "chevron-right": '<path d="m9 18 6-6-6-6"/>',
 "chevron-down": '<path d="m6 9 6 6 6-6"/>',
 "plus": '<path d="M12 5v14M5 12h14"/>',
 "x": '<path d="M18 6 6 18M6 6l12 12"/>',
 "pin": '<path d="M12 17v5M9 3h6l-1 7 3 3v2H7v-2l3-3z"/>',
 "reply": '<path d="M9 14 4 9l5-5"/><path d="M4 9h10a6 6 0 0 1 6 6v3"/>',
 "forward": '<path d="m15 14 5-5-5-5"/><path d="M20 9H10a6 6 0 0 0-6 6v3"/>',
 "copy": '<rect x="9" y="9" width="13" height="13" rx="2"/><path d="M5 15H4a2 2 0 0 1-2-2V4a2 2 0 0 1 2-2h9a2 2 0 0 1 2 2v1"/>',
 "ban": '<circle cx="12" cy="12" r="9"/><path d="M5.6 5.6l12.8 12.8"/>',
 "lock": '<rect x="4" y="11" width="16" height="10" rx="2"/><path d="M8 11V7a4 4 0 0 1 8 0v4"/>',
 "camera": '<path d="M23 19a2 2 0 0 1-2 2H3a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h4l2-3h6l2 3h4a2 2 0 0 1 2 2z"/><circle cx="12" cy="13" r="4"/>',
 "download": '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3"/>',
 "upload": '<path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M17 8l-5-5-5 5M12 3v12"/>',
 "clock": '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
 "alert": '<path d="M10.3 3.9 1.8 18a2 2 0 0 0 1.7 3h17a2 2 0 0 0 1.7-3L13.7 3.9a2 2 0 0 0-3.4 0zM12 9v4M12 17h.01"/>',
 "wifi": '<path d="M5 12.55a11 11 0 0 1 14 0M1.4 9a16 16 0 0 1 21.2 0M8.5 16.1a6 6 0 0 1 7 0M12 20h.01"/>',
 "user-plus": '<path d="M16 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="8.5" cy="7" r="4"/><path d="M20 8v6M23 11h-6"/>',
 "smile": '<circle cx="12" cy="12" r="9"/><path d="M8 14s1.5 2 4 2 4-2 4-2M9 9h.01M15 9h.01"/>',
 "bookmark": '<path d="M19 21l-7-5-7 5V5a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z"/>',
 "shield": '<path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/>',
 "flag": '<path d="M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1zM4 22v-7"/>',
 "hand": '<path d="M18 11V6a2 2 0 0 0-4 0M14 10V4a2 2 0 0 0-4 0v2M10 10.5V6a2 2 0 0 0-4 0v8"/><path d="M18 8a2 2 0 1 1 4 0v6a8 8 0 0 1-8 8h-2c-2.8 0-4.5-.9-5.9-2.4L3.4 16a2 2 0 0 1 3.2-2.4L8 15"/>',
 "chess": '<path d="M5 21h14M7 21v-9M17 21v-9M5 12h14M5 12V4h3v2h2V4h4v2h2V4h3v8"/>',
 "mail": '<rect x="2" y="4" width="20" height="16" rx="2"/><path d="m22 7-10 6L2 7"/>',
 "globe": '<circle cx="12" cy="12" r="9"/><path d="M3 12h18M12 3a14 14 0 0 1 0 18M12 3a14 14 0 0 0 0 18"/>',
 "eye": '<path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"/><circle cx="12" cy="12" r="3"/>',
 "keyboard": '<rect x="2" y="5" width="20" height="14" rx="2"/><path d="M6 9h.01M10 9h.01M14 9h.01M18 9h.01M7 15h10"/>',
 "history": '<path d="M3 12a9 9 0 1 0 3-6.7L3 8"/><path d="M3 3v5h5M12 7v5l3 2"/>',
 "cpu": '<rect x="5" y="5" width="14" height="14" rx="2"/><rect x="9" y="9" width="6" height="6"/><path d="M9 1v4M15 1v4M9 19v4M15 19v4M1 9h4M1 15h4M19 9h4M19 15h4"/>',
 "swap": '<path d="M17 1l4 4-4 4"/><path d="M3 11V9a4 4 0 0 1 4-4h14M7 23l-4-4 4-4"/><path d="M21 13v2a4 4 0 0 1-4 4H3"/>',
 "arrow-up": '<path d="M12 19V5M5 12l7-7 7 7"/>',
 "arrow-down": '<path d="M12 5v14M19 12l-7 7-7-7"/>',
 "backspace": '<path d="M21 4H8l-7 8 7 8h13a2 2 0 0 0 2-2V6a2 2 0 0 0-2-2z"/><path d="m18 9-6 6M12 9l6 6"/>',
 "zoom-in": '<circle cx="11" cy="11" r="7"/><path d="M21 21l-4.3-4.3M11 8v6M8 11h6"/>',
 "move": '<path d="M5 9l-3 3 3 3M9 5l3-3 3 3M15 19l-3 3-3-3M19 9l3 3-3 3M2 12h20M12 2v20"/>',
 "flag2": '<path d="M5 22V4M5 4h13l-2 4 2 4H5"/>',
}
P = {**P, **EXTRA}

def circ(cx, cy, r):
    return f"M{cx-r} {cy}a{r} {r} 0 1 0 {2*r} 0a{r} {r} 0 1 0 {-2*r} 0"
def rect(x, y, w, h, rx):
    rx = min(rx, w/2, h/2)
    if rx == 0:
        return f"M{x} {y}h{w}v{h}h{-w}z"
    return (f"M{x+rx} {y}h{w-2*rx}a{rx} {rx} 0 0 1 {rx} {rx}v{h-2*rx}a{rx} {rx} 0 0 1 {-rx} {rx}"
            f"h{-(w-2*rx)}a{rx} {rx} 0 0 1 {-rx} {-rx}v{-(h-2*rx)}a{rx} {rx} 0 0 1 {rx} {-rx}z")

def to_path_data(svg):
    out = []
    for t in re.finditer(r"<(path|circle|rect)\b([^>]*)/>", svg):
        kind, attrs = t.groups()
        a = dict(re.findall(r'([\w-]+)="([^"]*)"', attrs))
        if kind == "path": out.append(a["d"])
        elif kind == "circle": out.append(circ(float(a["cx"]), float(a["cy"]), float(a["r"])))
        else: out.append(rect(float(a["x"]), float(a["y"]), float(a["width"]), float(a["height"]), float(a.get("rx", 0))))
    return out

def camel(n):
    p = n.split("-"); return p[0] + "".join(x.title() for x in p[1:])

draw = proj / "app/src/main/res/drawable"; draw.mkdir(parents=True, exist_ok=True)
names = []
for name, svg in sorted(P.items()):
    paths = to_path_data(svg)
    body = "".join(
        f'    <path android:pathData="{d}" android:strokeColor="#FFFFFF" android:strokeWidth="1.8" '
        f'android:strokeLineCap="round" android:strokeLineJoin="round" android:fillColor="#00000000"/>\n' for d in paths)
    (draw / f"ic_{name.replace('-', '_')}.xml").write_text(
        '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" '
        'android:viewportWidth="24" android:viewportHeight="24">\n' + body + '</vector>\n')
    names.append(name)

kt = proj / "app/src/main/java/com/megalan/android"
(kt / "Ic.kt").write_text(
    "package com.megalan.android\n\n/** Stroke icons from the Windows MegaLAN icon set (generated by tools/make_design_assets.py). */\nobject Ic {\n"
    + "".join(f"    val {camel(n)} = R.drawable.ic_{n.replace('-', '_')}\n" for n in names) + "}\n")

spec = importlib.util.spec_from_file_location("cp", win / "ui/chess_pieces.py")
cp = importlib.util.module_from_spec(spec); spec.loader.exec_module(cp)
lines = ["package com.megalan.android", "",
 "/** Chess piece shapes from the Windows MegaLAN set, 100x100 box. Kind f = filled+outlined, d = detail line, e = engraved dot. */",
 "object ChessArt {", "    val shapes: Map<Char, List<Pair<Char, String>>> = mapOf("]
for s in "pnbrqk":
    items = ", ".join(f'\'{k}\' to "{d}"' for k, d in cp.piece_shapes(s))
    lines.append(f"        '{s}' to listOf({items}),")
lines += ["    )", "}"]
(kt / "ChessArt.kt").write_text("\n".join(lines) + "\n")
print(len(names), "icons")
