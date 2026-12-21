"""Kopierer kartsiden fra Android-appen inn i Avganger.js (kjør etter endringer i map.html).

    python ios-scriptable/build_map.py
"""
import json
import pathlib

root = pathlib.Path(__file__).resolve().parent
html = (root.parent / "android/app/src/main/assets/map.html").read_text(encoding="utf-8")
html = html.replace('href="leaflet/leaflet.css"', 'href="https://unpkg.com/leaflet@1.9.4/dist/leaflet.css"')
html = html.replace('src="leaflet/leaflet.js"', 'src="https://unpkg.com/leaflet@1.9.4/dist/leaflet.js"')

js_path = root / "Avganger.js"
lines = js_path.read_text(encoding="utf-8").splitlines()
out = [("const MAP_HTML = " + json.dumps(html, ensure_ascii=False) + ";") if l.startswith("const MAP_HTML = ") else l
       for l in lines]
js_path.write_text("\n".join(out) + "\n", encoding="utf-8")
print("Oppdaterte MAP_HTML i", js_path)
