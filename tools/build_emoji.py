#!/usr/bin/env python3
"""Genera los emojis del panel (assets/emoji.txt) y las palabras con las que se buscan (assets/emoji_es.txt).

    M=https://raw.githubusercontent.com/googlefonts/emoji-metadata/main
    C=https://raw.githubusercontent.com/unicode-org/cldr/release-48/common
    curl -o orden.json $M/emoji_17_0_ordering.json
    curl -o es.xml $C/annotations/es.xml
    curl -o es_MX.xml $C/annotations/es_MX.xml
    curl -o derivados.xml $C/annotationsDerived/es.xml
    python3 tools/build_emoji.py orden.json es.xml es_MX.xml derivados.xml

emoji.txt: una línea por categoría. Detrás de cada emoji, separadas por barras, sus variantes en filas
de seis: sin tono y los cinco tonos de piel; cada fila, una persona distinta.
emoji_es.txt: una línea por emoji, con el nombre y las palabras clave ya sin tildes. El orden decide los
empates: primero los que más se usan.
"""
import json
import pathlib
import re
import sys
import unicodedata
import xml.etree.ElementTree as ET

ASSETS = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets"
TONES = {chr(c) for c in range(0x1F3FB, 0x1F400)}

# Los más usados según las estadísticas de Unicode, para desempatar.
POPULAR = """😂 ❤️ 🤣 👍 😭 🙏 😘 🥰 😍 😊 🎉 😁 💕 🥺 😅 🔥 ☺️ 🤦 🤷 🙄 😆 🤗 😉 🎂 🤔 👏 🙂 😳 🥳 😎 👌 💜 😔 💪 ✨ 💖 👀
😋 😏 😢 👉 💗 😩 💯 🌹 💞 🎈 💙 😃 😡 💐 😜 🙈 🤞 😄 🤤 🙌 🤪 ❣️ 😀 💋 💀 👇 💔 😌 💓 🤩 🙃 😬 😱 😴 🤭 😐 🌞 😒 😇 🌸 😈 🎶
✌️ 🎊 🥵 😞 💚 ☀️ 🖤 💰 😚 👑 🎁 💥 🙋 ☹️ 😑 🥴 👈 💩 ✅ 🐶 🐱 🍕 🍺 ⚽ 🚗 ✈️ 🏠 📱 💡 ⭐ 🌈 🌙 ☕ 🍷 🐻 🌻 🇪🇸""".split()

# Lo que se teclea de verdad y a CLDR le falta.
EXTRA = {
    "😂": "jaja|jajaja|lol|me parto", "🤣": "jaja|jajaja|lol|me parto", "😭": "buaa", "👍": "ok|vale|bien|me gusta|si", "👎": "mal|no me gusta",
    "👌": "ok|vale|perfecto", "🙏": "por favor|porfa|gracias|rezar", "❤️": "te quiero|te amo|amor", "😍": "te quiero|guapa|guapo", "🥰": "te quiero|amor",
    "😘": "besos|besito", "💋": "besos", "🤗": "abrazos", "🎉": "felicidades|enhorabuena|fiesta", "🥳": "felicidades|enhorabuena|cumpleaños",
    "🎂": "felicidades|cumple", "🎁": "cumple", "😎": "guay|chulo|sol", "🔥": "guapo|caliente", "💩": "caca|mierda", "🍺": "birra|caña", "🍻": "birras|cañas|salud",
    "🥂": "brindis|salud|chin chin", "🍾": "cava|brindis", "☕": "cafe", "🥱": "sueño|aburrido", "😴": "sueño|buenas noches", "🌙": "buenas noches", "☀️": "buenos dias",
    "💪": "fuerza|animo|gimnasio", "🤞": "suerte", "🍀": "suerte", "🤷": "ni idea|no se|da igual", "🤦": "madre mia", "🙄": "pesado|vaya", "🤔": "pensar|duda", "😱": "susto",
    "✅": "hecho|bien|vale", "❌": "no|mal", "⚽": "futbol", "🏖️": "vacaciones|verano", "✈️": "viaje|vacaciones|vuelo", "🏠": "casa|hogar", "🚗": "coche", "🥘": "paella",
    "👋": "hola|adios", "🫶": "te quiero", "💃": "bailar|flamenca|feria", "🕺": "bailar", "🎄": "navidad", "👑": "reyes|rey|reina", "🐣": "pascua", "📱": "movil", "💻": "ordenador|portatil",
    "🤮": "asco|vomitar", "🤢": "asco", "😷": "malo|enfermo", "🤒": "malo|fiebre", "💤": "dormir|sueño", "🫠": "me derrito|calor", "🥵": "calor", "🥶": "frio", "🤯": "alucino|flipar",
    "🐶": "perrito", "🐱": "gatito", "💸": "caro|dinero", "💰": "dinero|pasta", "🕐": "hora", "⏰": "hora|tarde|despertar", "📍": "aqui|ubicacion", "🎶": "cancion", "🫣": "verguenza",
}


def plain(text):
    text = unicodedata.normalize("NFD", text.lower())
    return " ".join(re.findall(r"[a-z0-9#*&?!]+", "".join(c for c in text if not unicodedata.combining(c))))


def bare(emoji):
    return emoji.replace("\ufe0f", "")


def annotations(*files):
    names, words = {}, {}
    for file in files:
        for a in ET.parse(file).iter("annotation"):
            if "↑" in a.text:
                continue
            if a.get("type") == "tts":
                names.setdefault(bare(a.get("cp")), plain(a.text))
            else:
                words.setdefault(bare(a.get("cp")), []).extend(plain(w) for w in a.text.split("|"))
    return names, words


def variants(alternates):
    """En filas de seis. Las parejas traen 25 mezclas: la primera persona por filas, la segunda por columnas."""
    if len(alternates) != 26:
        return alternates
    return [v for row in range(5) for v in [alternates[0] if row == 0 else ""] + alternates[1 + row * 5:6 + row * 5]]


order = [[["".join(map(chr, e["base"])), ["".join(map(chr, a)) for a in e["alternates"]]] for e in g["emoji"]] for g in json.load(open(sys.argv[1], encoding="utf-8"))]
for group in order:
    for base, alternates in group:
        for i, a in enumerate(alternates):
            if len(alternates) >= 6 and len(alternates) != 26:
                assert len(TONES & set(a)) == (i % 6 > 0), (base, a)
ASSETS.joinpath("emoji.txt").write_text(
    "".join(" ".join("|".join([base] + variants(alternates)[1:]) for base, alternates in group) + "\n" for group in order), encoding="utf-8")

names, words = annotations(*sys.argv[2:])
extra = {bare(k): [plain(w) for w in v.split("|")] for k, v in EXTRA.items()}
seen, lines, missing = set(), [], []
catalogue = [v for group in order for base, alternates in group for v in [base] + [a for a in alternates if not TONES & set(a)]]
rank = {e: i for i, e in enumerate(dict.fromkeys(map(bare, POPULAR + list(EXTRA))))}
for emoji in sorted(dict.fromkeys(catalogue), key=lambda e: rank.get(bare(e), len(rank))):
    key = bare(emoji)
    if key in seen:
        continue
    seen.add(key)
    if key not in names:
        missing.append(emoji)
        continue
    phrases = dict.fromkeys([names[key]] + extra.get(key, []) + words.get(key, []))
    lines.append(emoji + " " + "|".join(p for p in phrases if p))
assert not (set(extra) - seen), set(extra) - seen
ASSETS.joinpath("emoji_es.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
print("categorías", [len(g) for g in order], "índice", len(lines), "sin nombre", missing)
