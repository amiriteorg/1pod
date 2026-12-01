#!/usr/bin/env python3
"""Check the native player against its design sources.

Colors are compared with Figma/design-tokens.json and with Source/. The LCD interior is
compared with the player master SVG. The housing is the photograph in
Design/Artwork-masters, shown whole and unstretched on a black screen, so the layout
checks work from that picture's landmarks: the script mirrors DeviceLayout in
iOS/1Pod/Theme.swift and asserts what must hold on each phone size.

The Figma screens that drew the player inside a page, with tabs above it and a landscape
arrangement, are no longer what the app shows. Nothing here compares against them.
Writes nothing into Figma/ or Design/.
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
SCREENS = ROOT / "iOS/1Pod/LCDScreens.swift"
MATERIALS = ROOT / "iOS/1Pod/Materials.swift"
SOURCES = ROOT / "iOS/1Pod"
FACEPLATE = ROOT / "iOS/1Pod/Assets.xcassets/Faceplate.imageset/Faceplate.png"
MASTER_ART = ROOT / "Design/Artwork-masters/Atomic-violet-faceplate.png"
CLASSIC = ROOT / "iOS/1Pod/Assets.xcassets/Classic.imageset/Classic.jpg"
CREDITS = ROOT / "CREDITS.md"
TOKENS = ROOT / "Figma/design-tokens.json"

failures: list[str] = []
notes: list[str] = []


def fail(message: str) -> None:
    failures.append(message)


def note(message: str) -> None:
    notes.append(message)


def local(tag: str) -> str:
    return tag.split("}")[-1]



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



def screen_root(path: Path) -> ET.Element:
    return ET.parse(path).getroot()


def parse_enum(text: str, name: str) -> dict[str, float]:
    block = re.search(rf"enum {name} \{{(.*?)\n\}}", text, re.S)
    if not block:
        return {}
    found = re.findall(r"static let (\w+): Double = ([0-9]+(?:\.[0-9]+)?)", block.group(1))
    return {key: float(value) for key, value in found}


def device_layout(art: dict[str, float], m: dict[str, float], w: float, h: float, safe_top: float, safe_bottom: float) -> dict[str, tuple[float, float, float, float]]:
    """Mirrors DeviceLayout.measure."""
    shell_w = art["shellRight"] - art["shellLeft"]
    shell_h = art["shellBottom"] - art["shellTop"]
    top = max(safe_top, 8)
    bottom = max(safe_bottom, 8)
    room_w = max(1.0, w - m["sideInset"] * 2)
    room_h = max(1.0, h - top - bottom)
    scale = min(room_w / shell_w, room_h / shell_h)
    shell = ((w - shell_w * scale) / 2, top + (room_h - shell_h * scale) / 2, shell_w * scale, shell_h * scale)
    art_x = shell[0] - art["shellLeft"] * scale
    art_y = shell[1] - art["shellTop"] * scale
    lcd = (art_x + art["glassX"] * scale, art_y + art["glassY"] * scale, art["glassW"] * scale, art["glassH"] * scale)
    radius = art["wheelR"] * scale
    wheel = (art_x + art["wheelX"] * scale - radius, art_y + art["wheelY"] * scale - radius, radius * 2, radius * 2)
    return {"shell": shell, "lcd": lcd, "wheel": wheel, "scale": (scale, 0.0, 0.0, 0.0)}


def metal_layout(classic: dict[str, float], lcd: tuple[float, float, float, float]) -> dict[str, tuple[float, float, float, float]]:
    """Mirrors the metal branch of DeviceLayout.measure: the same LCD, centered in the photograph's window."""
    scale = lcd[2] / (classic["displayShare"] * classic["windowW"])
    window = (0.0, 0.0, classic["windowW"] * scale, classic["windowH"] * scale)
    art_x = lcd[0] + lcd[2] / 2 - window[2] / 2 - classic["windowX"] * scale
    art_y = lcd[1] + lcd[3] / 2 - window[3] / 2 - classic["windowY"] * scale
    radius = classic["wheelR"] * scale
    return {
        "window": (art_x + classic["windowX"] * scale, art_y + classic["windowY"] * scale, window[2], window[3]),
        "shell": (
            art_x + classic["bodyLeft"] * scale,
            art_y + classic["bodyTop"] * scale,
            (classic["bodyRight"] - classic["bodyLeft"]) * scale,
            (classic["bodyBottom"] - classic["bodyTop"]) * scale,
        ),
        "wheel": (art_x + classic["wheelX"] * scale - radius, art_y + classic["wheelY"] * scale - radius, radius * 2, radius * 2),
    }


def jpeg_size(path: Path) -> tuple[int, int]:
    data = path.read_bytes()
    index = 2
    while index + 9 < len(data):
        if data[index] != 0xFF:
            index += 1
            continue
        marker = data[index + 1]
        if 0xC0 <= marker <= 0xCF and marker not in (0xC4, 0xC8, 0xCC):
            return int.from_bytes(data[index + 7:index + 9], "big"), int.from_bytes(data[index + 5:index + 7], "big")
        index += 2 + int.from_bytes(data[index + 2:index + 4], "big")
    raise SystemExit(f"no size in {path}")


def png_size(path: Path) -> tuple[int, int]:
    data = path.read_bytes()[:24]
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise SystemExit(f"{path} is not a PNG")
    return int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")




def near(actual: float, expected: float, tolerance: float, label: str) -> None:
    delta = actual - expected
    if abs(delta) > tolerance:
        fail(f"{label}: measured {expected:.2f}, layout {actual:.2f}, delta {delta:.2f}, tolerance {tolerance}")
    else:
        note(f"{label}: delta {delta:.2f} (tolerance {tolerance})")


# Portrait canvases in points with their top and bottom safe insets.
PHONES = [
    ("iPhone 18 Pro Max", 440, 956, 62, 34),
    ("iPhone 17", 402, 874, 62, 34),
    ("iPhone 17e", 390, 844, 47, 34),
    ("4.7 inch, no notch", 375, 667, 20, 0),
]


def main() -> int:
    theme = THEME.read_text()
    device = DEVICE.read_text()
    screens = SCREENS.read_text()
    materials = MATERIALS.read_text()
    everything = "\n".join(path.read_text() for path in sorted(SOURCES.glob("*.swift")))
    measured = parse_enum(theme, "Measured")
    art = parse_enum(theme, "Art")
    classic = parse_enum(theme, "Classic")
    required = [
        "lcdX", "lcdY", "lcdW", "lcdH", "statusH", "coverX", "coverY", "coverSide",
        "progressX", "progressY", "progressW", "progressH", "minHit", "menuRow", "sideInset",
    ]
    for name in required:
        if name not in measured:
            fail(f"Theme.swift is missing Measured.{name}")
    for name in (
        "width", "height", "shellLeft", "shellRight", "shellTop", "shellBottom", "shellCorner",
        "glassX", "glassY", "glassW", "glassH", "wheelX", "wheelY", "wheelR", "capR",
    ):
        if name not in art:
            fail(f"Theme.swift is missing Art.{name}")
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
    if "accessibilityReduceMotion" not in device or "accessibilityReduceMotion" not in screens:
        fail("reduced motion is not read from the environment")
    for phrase in ("Unknown artist", "Your collection is empty.", "Add a folder to start your album shelf.", "Missing cover", "Click sound on"):
        if phrase not in everything:
            fail(f"missing copy: {phrase}")
    if "truncationMode(.tail)" not in screens or "lineLimit(1)" not in screens:
        fail("Now Playing title does not truncate to one line")
    if 'Text("1Pod")' not in device or "SourceSans3-Bold" not in device:
        fail("the boot screen does not set the 1Pod wordmark in Source Sans 3")
    if not (ROOT / "iOS/1Pod/Fonts/SourceSans3-Bold.ttf").exists() or not (ROOT / "iOS/1Pod/Fonts/SourceSans3-OFL.txt").exists():
        fail("Source Sans 3 or its license is missing from iOS/1Pod/Fonts")
    if "WKWebView" in everything or "import WebKit" in everything:
        fail("native screens load a web view")
    navigation = (ROOT / "Native/OnePodCore/Sources/OnePodCore/Navigation.swift").read_text()
    for phrase in ("LCD accent", "Wheel tint", "Shell material", "case .cycleLCD", "case .cycleWheel", "case .cycleMaterial", "case .openSettings"):
        if phrase not in navigation:
            fail(f"Navigation.swift is missing {phrase}")

    # The landmarks are pixel positions in one picture. Make sure the app ships that picture.
    if not FACEPLATE.exists():
        fail("Faceplate.png is missing from the asset catalog")
    else:
        size = png_size(FACEPLATE)
        if size != (int(art["width"]), int(art["height"])):
            fail(f"Faceplate.png is {size}, but Art says {int(art['width'])}x{int(art['height'])}")
        if FACEPLATE.read_bytes() != MASTER_ART.read_bytes():
            fail("Faceplate.png differs from Design/Artwork-masters/Atomic-violet-faceplate.png, so the landmarks may be off")
        else:
            note(f"Faceplate.png is the {size[0]}x{size[1]} master, byte for byte.")
    if not (0 < art["shellLeft"] < art["glassX"] and art["glassX"] + art["glassW"] < art["shellRight"] <= art["width"]):
        fail("Art: the glass is not inside the shell horizontally")
    if not (0 < art["shellTop"] < art["glassY"] and art["wheelY"] + art["wheelR"] < art["shellBottom"] <= art["height"]):
        fail("Art: the glass and wheel are not inside the shell vertically")
    if art["glassY"] + art["glassH"] >= art["wheelY"] - art["wheelR"]:
        fail("Art: the glass is not above the wheel")
    # The glass and the wheel sit on the housing's center line. If the outline is measured off,
    # the player lands off center on the screen with unequal black on either side.
    shell_center = (art["shellLeft"] + art["shellRight"]) / 2
    for label, center in (("glass", art["glassX"] + art["glassW"] / 2), ("wheel", art["wheelX"])):
        if abs(center - shell_center) > 1.5:
            fail(f"Art: the {label} center {center:.1f} is off the shell center {shell_center:.1f}")
    body_center = (classic["bodyLeft"] + classic["bodyRight"]) / 2
    for label, center in (("window", classic["windowX"] + classic["windowW"] / 2), ("wheel", classic["wheelX"])):
        if abs(center - body_center) > 1.5:
            fail(f"Classic: the {label} center {center:.1f} is off the body center {body_center:.1f}")
    note(f"Clear housing center line {shell_center:.1f}, metal {body_center:.1f}. Glass and wheel are within 1.5px of both.")
    # WheelSession treats the inner 18 percent of the diameter as the center button.
    center_share = art["capR"] / (art["wheelR"] * 2)
    if abs(center_share - 0.18) > 0.012:
        fail(f"Art: the cap is {center_share:.3f} of the wheel, the gesture uses 0.18")
    else:
        note(f"Center cap is {center_share:.3f} of the wheel diameter. The gesture uses 0.18.")
    for phrase in ("Art.shellRight - Art.shellLeft", "Art.glassW", "Art.wheelR", "Measured.sideInset"):
        if phrase not in theme:
            fail(f"DeviceLayout no longer uses {phrase}")
    if "scaleEffect(x:" in materials and "Faceplate" in materials.split("scaleEffect(x:")[0][-200:]:
        fail("the faceplate is scaled unevenly")
    # The player turns as one body. A part that is offset by the tilt on its own slides against
    # the housing on a real phone, which is how the wheel came loose once.
    if "Raised(" in everything or "Depth.shift" in everything:
        fail("a part of the player is offset by the tilt separately from the body")
    if everything.count("rotation3DEffect") != materials.count("rotation3DEffect") + screens.count("rotation3DEffect"):
        fail("something outside Materials.swift and the album shelf turns in 3D")
    if "TiltFilter" not in materials:
        fail("device motion does not go through TiltFilter")
    note("One rigid body: no part carries its own tilt offset, and motion goes through TiltFilter.")

    # The metal housing is a photograph by someone else, under CC BY. It has to be the picture
    # the landmarks were measured on, and it has to be credited in the repository and in the app.
    for name in ("width", "height", "bodyLeft", "bodyRight", "bodyTop", "bodyBottom", "bodyCorner", "windowX", "windowY", "windowW", "windowH", "wheelX", "wheelY", "wheelR", "capR", "displayShare"):
        if name not in classic:
            fail(f"Theme.swift is missing Classic.{name}")
    if failures:
        report()
        return 1
    if not CLASSIC.exists():
        fail("Classic.jpg is missing from the asset catalog")
    elif jpeg_size(CLASSIC) != (int(classic["width"]), int(classic["height"])):
        fail(f"Classic.jpg is {jpeg_size(CLASSIC)}, but Classic says {int(classic['width'])}x{int(classic['height'])}")
    credits = CREDITS.read_text() if CREDITS.exists() else ""
    for phrase in ("Michał Sulik", "CC BY 3.0", "SIL Open Font License"):
        if phrase not in credits:
            fail(f"CREDITS.md does not mention {phrase}")
    if "Michał Sulik" not in everything or "CC BY 3.0" not in everything:
        fail("the app's About page does not credit the metal housing photograph")
    else:
        note("The metal photograph is credited in CREDITS.md and on the About page.")
    if not 0.9 <= classic["displayShare"] < 1:
        fail("Classic.displayShare should leave a thin black border around the display")

    shell_aspect = (art["shellRight"] - art["shellLeft"]) / (art["shellBottom"] - art["shellTop"])
    glass_aspect = art["glassW"] / art["glassH"]
    for name, width, height, safe_top, safe_bottom in PHONES:
        frames = device_layout(art, measured, width, height, safe_top, safe_bottom)
        shell, lcd, wheel = frames["shell"], frames["lcd"], frames["wheel"]
        near(shell[2] / shell[3], shell_aspect, 1e-6, f"{name} shell aspect")
        near(lcd[2] / lcd[3], glass_aspect, 1e-6, f"{name} glass aspect")
        if shell[0] < measured["sideInset"] - 1e-6 or shell[0] + shell[2] > width - measured["sideInset"] + 1e-6:
            fail(f"{name} shell leaves its side inset")
        if abs(shell[0] - (width - shell[0] - shell[2])) > 1e-6:
            fail(f"{name} shell is not centered: {shell[0]:.2f} on the left, {width - shell[0] - shell[2]:.2f} on the right")
        if shell[1] < safe_top - 1e-6:
            fail(f"{name} shell starts above the top safe inset, under the camera housing")
        if shell[1] + shell[3] > height - safe_bottom + 1e-6:
            fail(f"{name} shell runs into the home indicator inset")
        if lcd[1] + lcd[3] >= wheel[1]:
            fail(f"{name} LCD is not above the wheel")
        if wheel[1] + wheel[3] > shell[1] + shell[3] or lcd[0] < shell[0] or lcd[0] + lcd[2] > shell[0] + shell[2]:
            fail(f"{name} LCD or wheel leaves the shell")
        # Four wheel buttons and the center each need 44 points. They sit on a ring of
        # the wheel's diameter, a third of it apiece at the least.
        if wheel[2] / 3 < measured["minHit"]:
            fail(f"{name} wheel is {wheel[2]:.1f}pt across, too small for 44pt controls")
        # Metal: the same LCD, inside the photograph's black window, with the body on screen.
        metal = metal_layout(classic, lcd)
        window, body, metal_wheel = metal["window"], metal["shell"], metal["wheel"]
        border = min(lcd[0] - window[0], window[0] + window[2] - (lcd[0] + lcd[2]), lcd[1] - window[1], window[1] + window[3] - (lcd[1] + lcd[3]))
        if border <= 0:
            fail(f"{name} metal: the LCD is not inside the black window")
        if body[0] < 0 or body[0] + body[2] > width:
            fail(f"{name} metal: the body is wider than the screen")
        if abs(body[0] - (width - body[0] - body[2])) > 0.6:
            fail(f"{name} metal: the body is not centered: {body[0]:.2f} on the left, {width - body[0] - body[2]:.2f} on the right")
        if body[1] < safe_top - 12 or body[1] + body[3] > height - safe_bottom + 12:
            fail(f"{name} metal: the body runs past the safe area by more than 12 points")
        if metal_wheel[1] <= lcd[1] + lcd[3] or metal_wheel[2] / 3 < measured["minHit"]:
            fail(f"{name} metal: the wheel is misplaced or too small")
        note(f"{name} metal: body {body[2]:.1f}x{body[3]:.1f} at y {body[1]:.1f}, {border:.1f}pt of black around the same LCD, wheel {metal_wheel[2]:.1f}")
        for label, wheel_frame in (("clear", wheel), ("metal", metal_wheel)):
            center_y = wheel_frame[1] + wheel_frame[3] / 2
            note(f"{name} {label}: wheel center sits {center_y / height * 100:.0f}% of the way down the screen")
        rows = max(4, round((lcd[3] - max(24, round(measured["statusH"] * lcd[2] / measured["lcdW"] * 0.86))) / (measured["menuRow"] * lcd[2] / measured["lcdW"])))
        note(
            f"{name} {width}x{height}: shell {shell[2]:.1f}x{shell[3]:.1f} at y {shell[1]:.1f}, "
            f"LCD {lcd[2]:.1f}x{lcd[3]:.1f}, wheel {wheel[2]:.1f}, {rows} menu rows"
        )

    project = (ROOT / "iOS/1Pod.xcodeproj/project.pbxproj").read_text()
    spec = (ROOT / "iOS/project.yml").read_text()
    model = (ROOT / "iOS/1Pod/AppModel.swift").read_text()
    offered = re.findall(r'\("([\w-]+)", (nil|"[\w-]+"), "[^"]+"\)', model)
    if len(offered) < 2:
        fail("AppModel offers no alternate app icons")
    catalog = ROOT / "iOS/1Pod/Assets.xcassets"
    for key, icon_set in offered:
        name = "AppIcon" if icon_set == "nil" else icon_set.strip('"')
        icon = catalog / f"{name}.appiconset" / f"{name}.png"
        if not icon.exists() or png_size(icon) != (1024, 1024):
            fail(f"app icon {name} is missing or is not 1024x1024")
        elif icon.read_bytes()[25] not in (0, 2):
            fail(f"app icon {name} has an alpha channel, which App Store Connect rejects")
        if not (catalog / f"IconPreview-{key}.imageset" / f"{key}.png").exists():
            fail(f"the Settings preview for icon {key} is missing")
    # A set that is not offered would mean this did not read the whole list.
    names = {"AppIcon" if icon_set == "nil" else icon_set.strip('"') for _, icon_set in offered}
    for unread in sorted({path.stem for path in catalog.glob("*.appiconset")} - names):
        fail(f"app icon {unread} is in the asset catalog and not offered in Settings")
    for label, text in (("project.pbxproj", project), ("project.yml", spec)):
        if "ASSETCATALOG_COMPILER_INCLUDE_ALL_APPICON_ASSETS" not in text:
            fail(f"{label} does not include the alternate icon sets in the build")
    note(f"{len(offered)} app icons offered, each 1024x1024 without alpha, each with a preview.")
    for label, text in (("project.pbxproj", project), ("project.yml", spec)):
        if "UIInterfaceOrientationLandscape" in text:
            fail(f"{label} still allows landscape. The player is drawn for portrait only")
    note("Portrait only. The housing is never cropped or stretched. Past it the screen is black.")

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
