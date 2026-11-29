"""Build a single, self-contained 1Pod player with Python 3 (standard library only)."""
from pathlib import Path
import base64
import json

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "Assets"
SOURCE = ROOT / "Source"

def embedded(filename, mime):
    payload = base64.b64encode((ASSETS / filename).read_bytes()).decode("ascii")
    return "data:" + mime + ";base64," + payload

def build():
    album_data = [
        ("orbit", "Low Orbit", "Phase Index", "Soft Relay", "Soft-Relay.webp", "image/webp", "flac", "audio/flac", 20.43),
        ("glass", "Glass Hours", "Sora Vale", "Crosslight", "Crosslight.svg", "image/svg+xml", "mp3", "audio/mpeg", 17.30),
        ("drift", "Cold Inlet", "North Array", "Tidal Forms", "Tidal-Forms.svg", "image/svg+xml", "m4a", "audio/mp4", 22.59),
    ]
    tracks = []
    for key, title, artist, album, sleeve, image_type, ext, audio_type, duration in album_data:
        tracks.append(dict(id=key,title=title,artist=artist,album=album,
                           folder=album,format=ext.upper(),duration=duration,
                           art=embedded(sleeve,image_type),url=embedded("Audio/"+key+"."+ext,audio_type)))
    inputs = {
        "/*__CSS__*/": (SOURCE / "style.css").read_text() + '\n:root{--shell-image:url("' + embedded("Violet-Faceplate.webp","image/webp") + '");--board-image:url("' + embedded("Circuit-Detail.webp","image/webp") + '")}',
        "__ICON__": embedded("1Pod-Mark.svg","image/svg+xml"),
        "__ASSETS__": json.dumps(dict(demo=tracks,fallback=embedded("Untitled-Sleeve.svg","image/svg+xml"))),
        "/*__TAGS__*/": (SOURCE / "tags.js").read_text(),
        "/*__JS__*/": (SOURCE / "player.js").read_text(),
    }
    html=(SOURCE / "index.template.html").read_text()
    for token, value in inputs.items():
        html=html.replace(token,value)
    (ROOT/"1Pod-Player.html").write_text(html)

if __name__ == "__main__":
    build()
