#!/bin/bash
# entrena.sh CARPETA — rehace GlideWeights.kt con los trazos de CARPETA (es-ajuste.tsv y en-ajuste.tsv, como los lee
# GlideBench; salen de swipe.futo.org, licencia MIT, y no van en el repositorio). Antes hay que volcarlos con la prueba
# GlideDump: -Dvolcar=CARPETA. Tarda una media hora con dos hilos.
set -e
data=$(realpath "$1"); cd "$(dirname "$0")"; out=$data/pesos; mkdir -p "$out"
g++ -O3 -march=native -ffast-math -std=c++20 glide.cpp -o "$out/glide"
rm -f "$data/aprendido.bin"
# Dónde pone cada uno sus teclas, según modelos que no lo han visto.
for part in 0 1 2 3; do "$out/glide" busca "$data" $part 10 "$out/busca.$part"; done
"$out/glide" aprende "$data" "$out/busca"
# Lo que se puede esperar con gente nueva.
for part in 0 1 2 3; do "$out/glide" busca "$data" $part 10 "$out/busca.$part"; "$out/glide" repasa "$data" "$out/busca.$part" $part 8 "$out/repasa.$part"; done
# Y los definitivos, con todos.
"$out/glide" busca "$data" -1 10 "$out/busca"
"$out/glide" repasa "$data" "$out/busca" -1 8 "$out/repasa"
python3 weights.py "$out/busca" "$out/repasa" > ../../app/src/main/kotlin/io/github/ignaciopmon/meaculpa/core/GlideWeights.kt
