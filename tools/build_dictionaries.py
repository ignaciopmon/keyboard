#!/usr/bin/env python3
"""Genera app/src/main/assets/dict/*.txt a partir de wordfreq + hunspell.

wordfreq aporta la frecuencia de cada palabra; hunspell actúa de filtro para
quitar faltas comunes ("tambien") y recuperar las mayúsculas ("Madrid", "ONU").

    pip install wordfreq
    apt install hunspell hunspell-es hunspell-en-us hunspell-pt-br
    python3 tools/build_dictionaries.py

Formato de salida: una palabra por línea, "palabra<TAB>zipf*100".
"""
import os
import pathlib
import subprocess
import unicodedata

import wordfreq

OUT = pathlib.Path(__file__).resolve().parent.parent / "app/src/main/assets/dict"

LANGS = {
    # idioma: (diccionario hunspell, letras admitidas, palabras de una letra, máximo)
    "es": ("es_ES", "abcdefghijklmnopqrstuvwxyzñáéíóúü", "aeouy", 110000),
    "en": ("en_US", "abcdefghijklmnopqrstuvwxyz'", "ai", 40000),
    "pt": ("pt_BR", "abcdefghijklmnopqrstuvwxyzáàâãçéêíóôõúü", "aeo", 80000),
}

# Formas que hunspell acepta en minúscula pero que casi siempre son otra cosa.
FORCED = {
    "es": {"maría": "María", "marías": "Marías"},
    "en": {"i": "I"},
    "pt": {"maria": "Maria"},
}

# Imperativos y palabras de diario que hunspell da por malas y no lo son.
EXTRA = {
    "es": """
        ponme ponte ponle ponles ponlo ponla ponlos ponlas ponnos ponedme ponérmelo porfa porfi grupito insti
        flipar flipo flipas flipante flipando selfi selfie finde findes peli pelis profe profes cole coles
        cumple cumples boli bolis compi compis tranqui super súper guay guapi cari bici bicis moto mates
        ubi mili peque peques abu yayo yaya tito tita bua buah puf uff ufff jo jope jolín ostras hala ala
        jaja jajaja jajajaja jeje jejeje jiji ains ay uy ey epa venga vale okey ok wasap wasaps guasap
        whatsapps tuit tuits tuitear googlear podcast podcasts stories reel reels story
        chuches birra birras curro curras curran currar currando molar mola molan molaría
        rayada rayado rayarse petar petado petada pillar pillo pillas pal pa na to toa
    """.split(),
    "en": [],
    "pt": [],
}
EXTRA_MIN_ZIPF = 2.8

# Palabras que hunspell no conoce pero que se escriben a diario: hace falta una
# frecuencia alta para que no sean simples faltas.
UNKNOWN_MIN_ZIPF = 3.6
# Los préstamos del inglés ("zoom", "link") entran antes: corregirlos molesta mucho.
LOANWORD_MIN_ZIPF = 2.9


def fold(word):
    """Sin tildes, pero conservando la ñ (en español es otra letra)."""
    out = []
    for c in word:
        if c == "ñ":
            out.append(c)
        else:
            out.append(unicodedata.normalize("NFD", c)[0])
    return "".join(out)


def misspelled(words, dic):
    env = dict(os.environ, LC_ALL="C.UTF-8")
    run = subprocess.run(
        ["hunspell", "-i", "UTF-8", "-d", dic, "-l"],
        input="\n".join(words), capture_output=True, text=True, env=env, check=True,
    )
    return set(run.stdout.split("\n"))


# Grafías que los correctores ortográficos no conocen o dan solo como sigla.
SPELLED = {w.lower(): w for w in (
    "www http https wifi iOS iPad iPhone iPod iTunes eBay PhD YouTube LinkedIn PayPal PlayStation Xbox McDonald"
).split()}


# El corrector las acepta, pero casi siempre son la versión sin tilde de otra.
MISTAKES = {"es": {"salio"}}


def build(lang):
    dic, letters, singles, limit = LANGS[lang]
    letters = set(letters)
    candidates = [
        w for w in wordfreq.top_n_list(lang, 400000, wordlist="best")
        if len(w) <= 24 and set(w) <= letters and not w.startswith("'") and not w.endswith("'")
        and (len(w) > 1 or w in singles) and w not in MISTAKES.get(lang, ())
    ]
    bad_lower = misspelled(candidates, dic)
    rest = [w for w in candidates if w in bad_lower]
    title = {w: w[:1].upper() + w[1:] for w in rest}
    bad_title = misspelled(title.values(), dic)
    upper = {w: w.upper() for w in rest if len(w) <= 5}
    bad_upper = misspelled(upper.values(), dic)

    # Un nombre propio que falta en este idioma suele estar en el diccionario inglés.
    en_lower = misspelled(rest, "en_US")
    en_title = misspelled(title.values(), "en_US")

    accepted_folds = {}
    for w in candidates:
        if w not in bad_lower:
            f = fold(w)
            accepted_folds[f] = max(accepted_folds.get(f, 0), wordfreq.zipf_frequency(w, lang))

    out, dropped = {}, []
    for w in candidates:
        zipf = wordfreq.zipf_frequency(w, lang)
        if w in FORCED[lang]:
            shown = FORCED[lang][w]
        elif w in SPELLED:
            shown = SPELLED[w]
        elif w not in bad_lower:
            shown = w
        elif fold(w) in accepted_folds and accepted_folds[fold(w)] >= zipf - 0.3:
            dropped.append(w)          # falta de tilde: la versión buena ya está
            continue
        elif title[w] not in bad_title:
            shown = title[w]
        elif w in upper and upper[w] not in bad_upper:
            shown = upper[w]
        elif len(w) > 2 and zipf >= (UNKNOWN_MIN_ZIPF if w in en_lower else LOANWORD_MIN_ZIPF):
            # Entra, pero con menos confianza; si es inglés corriente, con mucha menos.
            is_name = w in en_lower and title[w] not in en_title
            shown = title[w] if is_name else w
            zipf -= 0.7 if w in en_lower else 1.5
        else:
            continue
        out.setdefault(shown, zipf)
        if len(out) >= limit:
            break

    for w in EXTRA[lang]:
        out.setdefault(w, max(EXTRA_MIN_ZIPF, wordfreq.zipf_frequency(w, lang) - 0.7))

    OUT.mkdir(parents=True, exist_ok=True)
    # Ordenadas en minúsculas: la app construye el árbol en una sola pasada.
    lines = sorted(out.items(), key=lambda kv: (kv[0].lower(), kv[0]))
    (OUT / f"{lang}.txt").write_text(
        "".join(f"{w}\t{round(z * 100)}\n" for w, z in lines), encoding="utf-8")
    print(f"{lang}: {len(out)} palabras, {len(dropped)} faltas descartadas, p. ej. {dropped[:8]}")


if __name__ == "__main__":
    for code in LANGS:
        build(code)
