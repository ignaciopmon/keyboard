"""Escribe GlideWeights.kt con los pesos de la búsqueda y los del repaso: weights.py BUSCA REPASA > GlideWeights.kt"""
import sys
import textwrap

weights = [round(float(x) * 1000) for path in sys.argv[1:3] for x in open(path).read().split()]
print(f'''package io.github.ignaciopmon.meaculpa.core

/** Los pesos de [GlideCosts], en milésimas: los escribe `tools/glide`, no se tocan a mano. */
internal object GlideWeights {{
    val values: FloatArray = """
{textwrap.fill(' '.join(map(str, weights)), 140, break_on_hyphens=False)}
""".trim().split(' ', '\\n').let {{ w -> FloatArray(w.size) {{ w[it].toInt() / 1000f }} }}
}}''')
