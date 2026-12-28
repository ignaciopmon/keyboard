#!/bin/bash
# Genera app/src/main/assets/context/*.bin: qué palabra suele seguir a cuáles.
#
#   tools/context/build.sh <carpeta de trabajo>
#
# Baja unos 7 GB y tarda alrededor de media hora. Los archivos señalan cada palabra por su línea en
# assets/dict/xx.txt, así que hay que repetirlo siempre que cambie un diccionario.
#
# Fuentes: OpenSubtitles 2018 (OPUS, http://www.opensubtitles.org) y Tatoeba (CC BY 2.0 FR).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd); assets=$here/../../app/src/main/assets
mkdir -p "$1"; cd "$1"
g++ -O3 -march=native -std=c++17 -o count "$here/count.cpp"

#      código tatoeba subtítulos pares   tríos
while read -r code tatoeba subtitles pairs triples; do
    curl -fsSL -C - -o "$code.gz" "https://object.pouta.csc.fi/OPUS-OpenSubtitles/v2018/mono/$subtitles.txt.gz"
    curl -fsSL -o "$code.bz2" "https://downloads.tatoeba.org/exports/per_language/$tatoeba/${tatoeba}_sentences.tsv.bz2"
    # Una de cada diez frases de Tatoeba se aparta para medir; de ahí salen también las de las pruebas.
    bzcat "$code.bz2" | cut -f3 | awk 'NR % 10 == 0' | shuf -n 40000 --random-source=<(yes) > "$code.test"
    { bzcat "$code.bz2" | cut -f3 | awk 'NR % 10'; zcat "$code.gz" | head -110000000 || true; } |
        ./count "$assets/dict/$code.txt" "$assets/context/$code.bin" "$pairs" "$triples" "$code.test"
done <<'LIST'
es spa es 500000 400000
en eng en 350000 250000
pt por pt_br 350000 200000
LIST
