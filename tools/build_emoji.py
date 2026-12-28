#!/usr/bin/env python3
"""Genera app/src/main/assets/emoji.txt (una línea por categoría) desde el paquete npm unicode-emoji-json.

    npm pack unicode-emoji-json && tar xzf unicode-emoji-json-*.tgz
    python3 tools/build_emoji.py package/data-by-group.json
"""
import json
import pathlib
import sys

out = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/emoji.txt"
groups = json.load(open(sys.argv[1], encoding="utf-8"))
out.write_text("".join(" ".join(e["emoji"] for e in g["emojis"]) + "\n" for g in groups), encoding="utf-8")
print([(g["name"], len(g["emojis"])) for g in groups])
