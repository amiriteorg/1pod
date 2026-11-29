#!/usr/bin/env python3
"""Compare the native layout constants with the Figma exports.

Reads Figma/design-tokens.json, the screen SVGs, Figma/prototype.json,
Source/player.js, and Source/style.css. Writes nothing into Figma/ or Design/.
The layout math mirrors DeviceLayout in iOS/1Pod/Theme.swift.
"""

from __future__ import annotations

import json
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
THEME = ROOT / "iOS/1Pod/Theme.swift"
DEVICE = ROOT / "iOS/1Pod/DeviceView.swift"
LIBRARY = ROOT / "iOS/1Pod/LibraryView.swift"
ROOT_VIEW = ROOT / "iOS/1Pod/RootView.swift"
TOKENS = ROOT / "Figma/design-tokens.json"

failures: list[str] = []
notes: list[str] = []


def fail(message: str) -> None:
    failures.append(message)


def note(message: str) -> None:
    notes.append(message)


def local(tag: str) -> str:
    return tag.split("}")[-1]


def parse_measured(text: str) -> dict[str, float]:
    found = dict(re.findall(r"static let (\w+): Double = ([0-9]+(?:\.[0-9]+)?)", text))
    return {name: float(value) for name, value in found.items()}


def parse_number(token: str) -> float:
    token = token.strip()
    if "/" in token:
        left, right = token.split("/")
        return float(left) / float(right)
    return float(token)


def parse_tokens(text: str) -> dict[str, tuple[float, float, float]]:
    pattern = re.compile(
        r"static let (\w+) = TokenRGB\(r: ([^,]+), g: ([^,]+), b: ([^)]+)\)"
    )
    colors = {}
    for name, r, g, b in pattern.findall(text):
        colors[name] = (parse_number(r), parse_number(g), parse_number(b))
    return colors


TOKEN_NAMES = {
    "paper": "Paper",
    "ink": "Ink",
    "muted": "Muted",
    "hairline": "Hairline",
    "lcdSurface": "LCD/Surface",
    "lcdInk": "LCD/Ink",
    "lcdSecondary": "LCD/Secondary",
    "lcdTitle": "LCD/Title bar",
    "lcdSelection": "LCD/Selection",
    "lcdProgress": "LCD/Progress",
    "lcdRule": "LCD/Rule",
    "violet": "Case/Violet",
    "smoke": "Case/Smoke",
    "legend": "Wheel/Legend",
}


def load_token_file() -> dict[str, tuple[float, float, float]]:
    payload = json.loads(TOKENS.read_text())
    colors = {}
    for entry in payload:
        if entry.get("type") != "COLOR":
            continue
        value = entry["values"]["3:0"]
        colors[entry["name"]] = (value["r"], value["g"], value["b"])
    return colors


def find_id(root: ET.Element, name: str) -> ET.Element | None:
    for element in root.iter():
        if element.attrib.get("id") == name:
            return element
    return None


def rect_of(element: ET.Element) -> tuple[float, float, float, float]:
    return (
        float(element.attrib.get("x", "0")),
        float(element.attrib.get("y", "0")),
        float(element.attrib["width"]),
        float(element.attrib["height"]),
    )


def face_clip(path: Path) -> tuple[float, float, float, float]:
    root = ET.parse(path).getroot()
    target = 400 / 671
    best = None
    for element in root.iter():
        if local(element.tag) != "clipPath":
            continue
        for child in element:
            if local(child.tag) != "rect":
                continue
            width = float(child.attrib.get("width", "0"))
            height = float(child.attrib.get("height", "0"))
            if height < 400 or width < 200:
                continue
            aspect = width / height
            error = abs(aspect - target)
            candidate = (
                float(child.attrib.get("x", "0")),
                float(child.attrib.get("y", "0")),
                width,
                height,
            )
            if best is None or error < best[0]:
                best = (error, candidate)
    if best is None:
        raise SystemExit(f"no faceplate clip in {path}")
    return best[1]


def screen_root(path: Path) -> ET.Element:
    return ET.parse(path).getroot()


def portrait(m: dict[str, float], w: float, h: float, safe_top: float, safe_bottom: float) -> dict[str, tuple[float, float, float, float]]:
    margin = m["sideMargin"]
    nav = (0.0, safe_top, w, m["navHeight"])
    library_tab = (
        w - m["tabTrailing"] - m["libraryTabWidth"],
        safe_top,
        m["libraryTabWidth"],
        m["navHeight"],
    )
    player_tab = (
        library_tab[0] - m["tabGap"] - m["playerTabWidth"],
        safe_top,
        m["playerTabWidth"],
        m["navHeight"],
    )
    face_w = w - margin * 2
    face_h = face_w * m["masterHeight"] / m["masterWidth"]
    face_bottom = h - safe_bottom - m["shellAboveIndicator"]
    face_y = face_bottom - face_h
    min_y = safe_top + m["navHeight"] + 12
    if face_y < min_y:
        face_h = max(0.0, face_bottom - min_y)
        face_w = face_h * m["masterWidth"] / m["masterHeight"]
        face_y = min_y
    face_x = (w - face_w) / 2
    face = (face_x, face_y, face_w, face_h)
    scale_x = face_w / m["masterWidth"]
    scale_y = face_h / m["masterHeight"]
    lcd = (
        face_x + m["lcdX"] * scale_x,
        face_y + m["lcdY"] * scale_y,
        m["lcdW"] * scale_x,
        m["lcdH"] * scale_y,
    )
    wheel_side = face_w * m["wheelW"]
    wheel = (
        face_x + face_w * m["wheelX"],
        face_y + face_h * m["wheelY"],
        wheel_side,
        wheel_side,
    )
    finish = (
        w - m["finishTrailing"] - m["finishWidth"],
        face_y + face_h,
        m["finishWidth"],
        m["finishHeight"],
    )
    return {
        "nav": nav,
        "player": player_tab,
        "library": library_tab,
        "face": face,
        "lcd": lcd,
        "wheel": wheel,
        "finish": finish,
    }


def landscape(m: dict[str, float], w: float, h: float, safe_top: float, safe_bottom: float, safe_leading: float, safe_trailing: float) -> dict[str, tuple[float, float, float, float]]:
    indicator = h - safe_bottom
    wheel_top = safe_top + m["landscapeWheelTop"]
    wheel_bottom = indicator - m["landscapeWheelGapBelow"]
    diameter = max(m["minHit"], wheel_bottom - wheel_top)
    trailing = max(w * m["landscapeWheelTrailing"], safe_trailing + 8)
    wheel = (w - trailing - diameter, wheel_top, diameter, diameter)
    bezel_h = diameter + m["landscapeBezelExtra"]
    bezel_w = bezel_h * m["landscapeBezelAspect"]
    bezel_x = max(m["landscapeBezelLeading"], safe_leading + 8)
    if bezel_x + bezel_w > wheel[0] - 16:
        bezel_w = max(0.0, wheel[0] - 16 - bezel_x)
    bezel = (bezel_x, safe_top + m["landscapeBezelTop"], bezel_w, bezel_h)
    inset = m["landscapeBezelInset"]
    lcd = (bezel[0] + inset, bezel[1] + inset, bezel[2] - inset * 2, bezel[3] - inset * 2)
    return {"wheel": wheel, "bezel": bezel, "lcd": lcd}


def contains_point(rect: tuple[float, float, float, float], x: float, y: float) -> bool:
    return rect[0] <= x <= rect[0] + rect[2] and rect[1] <= y <= rect[1] + rect[3]


def intersects(a: tuple[float, float, float, float], b: tuple[float, float, float, float]) -> bool:
    return not (
        a[0] + a[2] <= b[0]
        or b[0] + b[2] <= a[0]
        or a[1] + a[3] <= b[1]
        or b[1] + b[3] <= a[1]
    )


def near(actual: float, expected: float, tolerance: float, label: str) -> None:
    delta = actual - expected
    if abs(delta) > tolerance:
        fail(f"{label}: measured {expected:.2f}, layout {actual:.2f}, delta {delta:.2f}, tolerance {tolerance}")
    else:
        note(f"{label}: delta {delta:.2f} (tolerance {tolerance})")


PORTRAIT_SCREENS = [
    ("7:3", ROOT / "Figma/Screens/7-3_iPhone-18-Pro-Max-Now-Playing.svg", 440, 956),
    ("7:2449", ROOT / "Figma/Screens/7-2449_iPhone-17-Now-Playing.svg", 402, 874),
    ("7:3838", ROOT / "Figma/Screens/7-3838_iPhone-17e-Now-Playing.svg", 390, 844),
]
LANDSCAPE_SCREENS = [
    (ROOT / "Figma/Screens/8-3973_iPhone-18-Pro-Max-Landscape-Now-Playing.svg", 956, 440),
    (ROOT / "Figma/Screens/8-4021_iPhone-17-Landscape-Album-Shelf.svg", 874, 402),
    (ROOT / "Figma/Screens/8-4168_iPhone-17e-Landscape-Folders.svg", 844, 390),
]


def main() -> int:
    theme = THEME.read_text()
    device = DEVICE.read_text()
    library = LIBRARY.read_text()
    root_view = ROOT_VIEW.read_text()
    measured = parse_measured(theme)
    required = [
        "sideMargin", "masterWidth", "masterHeight", "navHeight", "finishHeight", "finishWidth",
        "finishTrailing", "shellAboveIndicator", "lcdX", "lcdY", "lcdW", "lcdH", "statusH",
        "coverX", "coverY", "coverSide", "progressX", "progressY", "progressW", "progressH",
        "wheelX", "wheelY", "wheelW", "cornerRatio", "minHit", "playerTabWidth", "libraryTabWidth",
        "tabTrailing", "underlineWidth", "underlineHeight", "markSide", "landscapeWheelTop",
        "landscapeBezelTop", "landscapeWheelGapBelow", "landscapeWheelTrailing", "landscapeBezelLeading",
        "landscapeBezelExtra", "landscapeBezelAspect", "landscapeBezelInset",
    ]
    for name in required:
        if name not in measured:
            fail(f"Theme.swift is missing Measured.{name}")
    if failures:
        report()
        return 1

    file_tokens = load_token_file()
    swift_tokens = parse_tokens(theme)
    for swift_name, token_name in TOKEN_NAMES.items():
        if token_name not in file_tokens:
            fail(f"design-tokens.json has no {token_name}")
            continue
        if swift_name not in swift_tokens:
            fail(f"Theme.swift has no TokenRGB {swift_name}")
            continue
        for index, channel in enumerate("rgb"):
            delta = abs(swift_tokens[swift_name][index] - file_tokens[token_name][index])
            if delta > 1e-9:
                fail(f"{swift_name} {channel} differs from {token_name} by {delta}")
    if any("glacier" in name.lower() or "Glacier" in name for name in file_tokens):
        fail("design-tokens.json gained a glacier token; Theme.swift still hard-codes #92bbaa")
    else:
        note("Glacier is not in design-tokens.json. Theme uses 146, 187, 170 over 255 (#92bbaa).")
    glacier = swift_tokens.get("glacier")
    if glacier != (146 / 255, 187 / 255, 170 / 255):
        fail(f"glacier RGB is {glacier}, expected 146/255, 187/255, 170/255")

    player = (ROOT / "Source/player.js").read_text()
    accent = re.search(r"const accents = \{([^}]+)\}", player)
    if not accent:
        fail("Source/player.js has no accents table")
    else:
        pairs = {
            name: (dark, light)
            for name, dark, light in re.findall(
                r"(\w+):\['(#[0-9a-fA-F]{6})','(#[0-9a-fA-F]{6})'\]",
                accent.group(1),
            )
        }
        expect = {
            "violet": ("accentViolet", "accentVioletLight"),
            "green": ("accentGreen", "accentGreenLight"),
        }
        for key, (dark, light) in expect.items():
            if key not in pairs:
                fail(f"player.js accents missing {key}")
                continue
            for swift_name, hex_color in ((dark, pairs[key][0]), (light, pairs[key][1])):
                if hex_to_rgb(hex_color) != color_literal(theme, swift_name):
                    fail(f"{swift_name} does not match player.js {key} {hex_color}")
        note("LCD blue uses token LCD/Selection and LCD/Progress. Violet and green use player.js accents.")

    css = (ROOT / "Source/style.css").read_text()
    if "#101117" not in css or "#59385c" not in css:
        fail("Source/style.css no longer has the carbon or plum wheel tint")
    if color_literal(theme, "carbon") != (16, 17, 23):
        fail("carbon is not #101117")
    if color_literal(theme, "plum") != (89, 56, 92):
        fail("plum is not #59385c")

    master = ROOT / "Figma/Components/5-337_Player-Now-Playing.svg"
    master_root = screen_root(master)
    lcd_rect = rect_of(find_id(master_root, "Metal title strip"))
    # The LCD surface rect is the untitled rect translated to 37.3, 36.1001.
    surface = None
    for element in master_root.iter():
        if local(element.tag) == "rect" and element.attrib.get("transform") == "translate(37.3 36.1001)":
            surface = (
                37.3,
                36.1001,
                float(element.attrib["width"]),
                float(element.attrib["height"]),
            )
            break
    if surface != (measured["lcdX"], measured["lcdY"], measured["lcdW"], measured["lcdH"]):
        fail(f"LCD master rect {surface} does not match Measured lcd values")
    if abs(lcd_rect[3] - measured["statusH"]) > 0.01 or abs(lcd_rect[2] - measured["lcdW"]) > 0.01:
        fail(f"status strip {lcd_rect} does not match status height {measured['statusH']}")
    cover = None
    for element in master_root.iter():
        if local(element.tag) == "rect" and element.attrib.get("width") == "105" and element.attrib.get("height") == "105":
            cover = rect_of(element)
            break
    if cover != (measured["coverX"], measured["coverY"], measured["coverSide"], measured["coverSide"]):
        fail(f"cover rect {cover} does not match Measured cover")
    progress = rect_of(find_id(master_root, "Progress track"))
    if progress != (measured["progressX"], measured["progressY"], measured["progressW"], measured["progressH"]):
        fail(f"progress rect {progress} does not match Measured progress")

    if measured["minHit"] != 44:
        fail("minimum hit is not 44")
    if "accessibilityReduceMotion" not in device or "accessibilityReduceMotion" not in root_view:
        fail("reduced motion is not read from the environment")
    for phrase in ("Unknown artist", "Your collection is empty.", "Add a folder to start your album shelf.", "Missing cover", "Click sound on"):
        blob = device + library + theme
        if phrase not in blob:
            fail(f"missing copy: {phrase}")
    if "truncationMode(.tail)" not in device or "lineLimit(1)" not in device:
        fail("Now Playing title does not truncate to one line")
    for number in ("13.875", "21.75", "29.625", "4.5"):
        if number not in theme:
            fail(f"equalizer cutout {number} is missing from the mark")
    if "eoFill: true" not in root_view:
        fail("equalizer mark is not filled even-odd, so the three bars are not cutouts")
    if "WKWebView" in device or "WKWebView" in library or "WKWebView" in root_view or "WKWebView" in theme:
        fail("native screens load a web view")
    navigation = (ROOT / "Native/OnePodCore/Sources/OnePodCore/Navigation.swift").read_text()
    for phrase in ("LCD accent", "Wheel tint", "case .cycleLCD", "case .cycleWheel", "case .openSettings"):
        if phrase not in navigation:
            fail(f"Navigation.swift is missing {phrase}")
    for phrase in (
        "Measured.masterHeight / Measured.masterWidth",
        "Measured.shellAboveIndicator",
        "Measured.landscapeWheelTop",
        "Measured.landscapeWheelTrailing",
        "Measured.wheelW",
        "Measured.lcdX",
    ):
        if phrase not in theme:
            fail(f"DeviceLayout no longer uses {phrase}")

    prototype = json.loads((ROOT / "Figma/prototype.json").read_text())
    for node, path, width, height in PORTRAIT_SCREENS:
        root = screen_root(path)
        cutout = rect_of(find_id(root, "System / Camera cutout"))
        indicator = rect_of(find_id(root, "System / Home indicator"))
        clip = face_clip(path)
        safe_bottom = height - indicator[1]
        library_hit = next(hit for hit in prototype[node] if hit[0] == "Tap / Library tab")
        # Prototype rows are [name, destination, x, y, w, h]. The tab's y is the nav origin.
        safe_top = library_hit[3]
        frames = portrait(measured, width, height, safe_top, safe_bottom)
        near(frames["face"][0], clip[0], 0.6, f"{node} face x")
        near(frames["face"][2], clip[2], 0.6, f"{node} face width")
        near(frames["face"][3], clip[3], 0.8, f"{node} face height")
        near(frames["face"][1], clip[1], 6, f"{node} face y")
        near(frames["library"][0], library_hit[2], 0.6, f"{node} library tab x")
        near(frames["library"][2], library_hit[4], 0.6, f"{node} library tab width")
        if frames["library"][3] < 44 or frames["player"][3] < 44 or frames["finish"][3] < 44:
            fail(f"{node} hit shorter than 44")
        if intersects(frames["nav"], cutout) or intersects(frames["library"], cutout) or intersects(frames["player"], cutout):
            fail(f"{node} chrome intersects the camera cutout {cutout}")
        else:
            note(f"{node} chrome clears camera cutout bottom {cutout[1] + cutout[3]:.0f}")
        if intersects(frames["finish"], indicator) or frames["finish"][1] + frames["finish"][3] > indicator[1]:
            fail(f"{node} finish control intersects the home indicator")
        else:
            note(f"{node} finish ends {indicator[1] - (frames['finish'][1] + frames['finish'][3]):.1f}pt above the home indicator")
        for hit in prototype[node]:
            name, _dest, x, y, w, h = hit
            if name in ("Tap / Center select", "Tap / MENU", "Tap / Play or pause", "Tap / Next track"):
                cx, cy = x + w / 2, y + h / 2
                if not contains_point(frames["wheel"], cx, cy):
                    fail(f"{node} {name} center ({cx:.1f},{cy:.1f}) is outside the wheel {frames['wheel']}")
                else:
                    note(f"{node} {name} center is inside the wheel")
        if frames["lcd"][0] < frames["face"][0] or frames["wheel"][0] < frames["face"][0]:
            fail(f"{node} LCD or wheel leaves the faceplate")
        if frames["lcd"][1] + frames["lcd"][3] > frames["wheel"][1]:
            # The LCD sits above the wheel on the portrait master.
            pass
        if frames["lcd"][1] >= frames["wheel"][1]:
            fail(f"{node} portrait LCD is not above the wheel")

    for path, width, height in LANDSCAPE_SCREENS:
        root = screen_root(path)
        indicator = rect_of(find_id(root, "System / Home indicator"))
        bezel = rect_of(find_id(root, "Metal display bezel"))
        wheel_el = find_id(root, "Wheel material and center switch")
        cx = float(wheel_el.attrib["cx"])
        cy = float(wheel_el.attrib["cy"])
        radius = float(wheel_el.attrib["r"])
        safe_bottom = height - indicator[1]
        frames = landscape(measured, width, height, 0, safe_bottom, 0, 0)
        wheel = frames["wheel"]
        near(wheel[1], cy - radius, 1.5, f"{path.name} wheel top")
        near(wheel[3], radius * 2, 1.5, f"{path.name} wheel diameter")
        near(wheel[0] + wheel[2], cx + radius, 8, f"{path.name} wheel right")
        near(frames["bezel"][1], bezel[1], 1.5, f"{path.name} bezel top")
        near(frames["bezel"][3], bezel[3], 1.5, f"{path.name} bezel height")
        near(frames["bezel"][0], bezel[0], 12, f"{path.name} bezel x")
        if frames["lcd"][0] + frames["lcd"][2] >= frames["wheel"][0]:
            fail(f"{path.name} landscape LCD is not left of the wheel")
        else:
            note(f"{path.name} LCD ends at {frames['lcd'][0] + frames['lcd'][2]:.1f}, wheel starts at {frames['wheel'][0]:.1f}")
        if intersects(frames["wheel"], (indicator[0], indicator[1], indicator[2], indicator[3])):
            fail(f"{path.name} wheel intersects the home indicator")

    # A 34pt bottom inset, the usual portrait gesture inset, still clears the nav.
    system = portrait(measured, 440, 956, 59, 34)
    if system["face"][1] < system["nav"][1] + system["nav"][3]:
        fail("440 canvas with a 59/34 inset puts the shell over the nav")
    else:
        note(
            f"440 with safe top 59 and safe bottom 34: face y {system['face'][1]:.1f}, "
            f"height {system['face'][3]:.1f}"
        )

    report()
    return 1 if failures else 0


def hex_to_rgb(value: str) -> tuple[int, int, int]:
    value = value.removeprefix("#")
    return tuple(int(value[index:index + 2], 16) for index in (0, 2, 4))


def color_literal(theme: str, name: str) -> tuple[int, int, int] | None:
    match = re.search(
        rf"static (?:var|let) {name} = Color\(red: ([0-9.]+) / 255, green: ([0-9.]+) / 255, blue: ([0-9.]+) / 255\)",
        theme,
    )
    if not match:
        return None
    return tuple(int(float(part)) for part in match.groups())


def report() -> None:
    print("Native design check")
    for line in notes:
        print(f"  {line}")
    if failures:
        print(f"{len(failures)} failure(s):")
        for line in failures:
            print(f"  FAIL {line}")
    else:
        print("All compared values are inside the stated tolerances.")


if __name__ == "__main__":
    sys.exit(main())
