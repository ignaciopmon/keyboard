// Cuenta qué palabra sigue a cuál (y a cuáles dos) en un corpus y lo destila en un archivo pequeño.
//
//   count <dict.txt> <salida.bin> <pares> <tríos> <frases de prueba.txt>  < corpus
//
// El corpus llega por la entrada estándar, una frase por línea. De cada cien bloques de mil líneas,
// uno se aparta para medir. Lo que se guarda es lo que más mejora la predicción respecto a saber
// solo lo corriente que es cada palabra (poda por diferencia ponderada, Seymore y Rosenfeld, 1996).
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <fstream>
#include <iostream>
#include <string>
#include <unordered_map>
#include <vector>
using namespace std;

// Contextos que no son palabras, a continuación de la última del diccionario.
enum { START, QUESTION, SHOUT, NUMBER, UNKNOWN, SPECIAL };

struct Table {
    vector<uint64_t> keys; vector<uint32_t> counts; size_t used = 0, mask;
    explicit Table(int bits) : keys(1ull << bits, ~0ull), counts(1ull << bits), mask((1ull << bits) - 1) {}
    static uint64_t mix(uint64_t x) { x ^= x >> 31; x *= 0x9E3779B97F4A7C15ull; x ^= x >> 29; return x; }
    void add(uint64_t k) {
        size_t i = mix(k) & mask;
        while (keys[i] != ~0ull && keys[i] != k) i = (i + 1) & mask;
        if (keys[i] == ~0ull) {
            if (used > mask * 7 / 10) { shrink(); return add(k); }
            keys[i] = k; used++;
        }
        counts[i]++;
    }
    // Sin sitio: fuera lo visto una vez (y si no basta, dos…).
    int floor = 0;
    void shrink() {
        floor++;
        vector<pair<uint64_t, uint32_t>> kept;
        for (size_t i = 0; i <= mask; i++) if (keys[i] != ~0ull && counts[i] > (uint32_t) floor) kept.push_back({keys[i], counts[i]});
        fill(keys.begin(), keys.end(), ~0ull); fill(counts.begin(), counts.end(), 0); used = kept.size();
        for (auto &e : kept) { size_t i = mix(e.first) & mask; while (keys[i] != ~0ull) i = (i + 1) & mask; keys[i] = e.first; counts[i] = e.second; }
        fprintf(stderr, "  poda >%d: quedan %zu\n", floor, used);
        if (used > mask / 2) shrink();
    }
};

// Muchos textos vienen sin tildes ni eñes: "manana" cuenta como "mañana" si no es, de verdad, una palabra corriente.
unordered_map<string, int> bare;
string strip(const string &w) {
    static const char *plain = "aaaaaaaceeeeiiiidnooooo/ouuuuy y";
    string out;
    for (size_t i = 0; i < w.size(); i++) {
        unsigned char c = w[i];
        if (c == 0xC3 && i + 1 < w.size()) { unsigned char d = w[++i]; if (d >= 0xA0 && d <= 0xBF) { out += plain[d - 0xA0]; continue; } out += c; out += d; }
        else out += c;
    }
    return out;
}

unordered_map<string, int> ids; vector<string> words; vector<double> uni; int W;

// Trocea una frase en identificadores; −1 es una palabra que no está en el diccionario.
template <class F> void tokens(const string &line, F each) {
    string w; bool digit = false;
    auto flush = [&] {
        while (!w.empty() && w.back() == '\'') w.pop_back();
        if (digit) each(W + NUMBER);
        else if (!w.empty()) {
            auto it = ids.find(w); int id = it == ids.end() ? -1 : it->second;
            auto v = bare.find(w);
            if (v != bare.end() && (id < 0 || uni[v->second] > 30 * uni[id])) id = v->second;
            each(id < 0 ? W + UNKNOWN : id);
        }
        w.clear(); digit = false;
    };
    for (size_t i = 0; i < line.size(); i++) {
        unsigned char c = line[i];
        if (c >= 'A' && c <= 'Z') w += c + 32;
        else if (c >= 'a' && c <= 'z') w += c;
        else if (c >= '0' && c <= '9') digit = true;
        else if (c == '\'') { if (!w.empty()) w += c; }
        else if (c == 0xC3 && i + 1 < line.size()) {
            unsigned char d = line[++i];
            if (d >= 0x80 && d <= 0x9E && d != 0x97) d += 0x20;
            w += (char) c; w += (char) d;
        } else if (c == 0xC2 && i + 1 < line.size()) {
            unsigned char d = line[++i]; flush();
            if (d == 0xBF) each(W + QUESTION); else if (d == 0xA1) each(W + SHOUT);
        } else if (c == 0xE2 && i + 2 < line.size()) {
            unsigned char d = line[i + 1], e = line[i + 2]; i += 2;
            if (d == 0x80 && e == 0x99) { if (!w.empty()) w += '\''; } else { flush(); if (d == 0x80 && (e == 0xA6 || e == 0x94)) each(W + START); }
        } else { flush(); if (strchr(".!?;:\"-(", c)) each(W + START); }
    }
    flush();
}

static inline uint64_t key3(uint64_t c2, uint64_t c1, uint64_t w) { return c1 << 40 | c2 << 20 | w; }
static int quant(double p) { return max(0, min(255, (int) lround(-log10(max(p, 1e-12)) * 25))); }
static double unquant(int q) { return pow(10, -q / 25.0); }

struct Entry { uint64_t ctx; int w; float p; float gain; uint32_t n; };

struct Model { unordered_map<uint64_t, double> bow; unordered_map<uint64_t, double> prob; unordered_map<uint64_t, vector<pair<double, int>>> top; };
Model bi, tri;

double p2(int c1, int w) {
    auto it = bi.prob.find((uint64_t) c1 << 20 | w); if (it != bi.prob.end()) return it->second;
    auto b = bi.bow.find(c1); return (b == bi.bow.end() ? 1 : b->second) * uni[w];
}
double p3(int c2, int c1, int w) {
    auto it = tri.prob.find(key3(c2, c1, w)); if (it != tri.prob.end()) return it->second;
    auto b = tri.bow.find((uint64_t) c1 << 20 | c2); return (b == tri.bow.end() ? 1 : b->second) * p2(c1, w);
}

void varint(string &out, uint32_t v) { while (v >= 128) { out += (char) (v | 128); v >>= 7; } out += (char) v; }

// Estima las probabilidades de cada contexto, elige las [limit] entradas que más aportan y calcula lo que queda para el resto.
void distill(Table &t, size_t limit, bool triples, Model &out, vector<Entry> &kept) {
    vector<pair<uint64_t, uint32_t>> all;
    for (size_t i = 0; i <= t.mask; i++) if (t.keys[i] != ~0ull) all.push_back({t.keys[i], t.counts[i]});
    sort(all.begin(), all.end());
    vector<Entry> entries;
    auto low = [&](uint64_t ctx, int w) { return triples ? p2(ctx >> 20, w) : uni[w]; };
    for (size_t i = 0; i < all.size();) {
        uint64_t ctx = all[i].first >> 20; size_t j = i; double total = 0; int types = 0;
        while (j < all.size() && all[j].first >> 20 == ctx) { total += all[j].second; types++; j++; }
        double D = 0.75, rest = D * types / total;
        if (total >= (triples ? 20 : 8)) for (size_t k = i; k < j; k++) {
            int w = all[k].first & 0xFFFFF; if (w >= W || all[k].second < 3) continue;
            double base = low(ctx, w), p = (all[k].second - D) / total + rest * base;
            double gain = all[k].second * log(p / base);
            if (p > base * 1.15) entries.push_back({ctx, w, (float) p, (float) gain, all[k].second});
        }
        i = j;
    }
    if (entries.size() > limit) {
        nth_element(entries.begin(), entries.begin() + limit, entries.end(), [](const Entry &a, const Entry &b) { return a.gain > b.gain; });
        entries.resize(limit);
    }
    sort(entries.begin(), entries.end(), [](const Entry &a, const Entry &b) { return a.ctx != b.ctx ? a.ctx < b.ctx : a.w < b.w; });
    kept = entries;
    for (size_t i = 0; i < kept.size();) {
        size_t j = i; double sum = 0, lower = 0; auto &list = out.top[kept[i].ctx];
        for (; j < kept.size() && kept[j].ctx == kept[i].ctx; j++) {
            Entry &e = kept[j]; e.p = unquant(quant(e.p)); sum += e.p; lower += low(e.ctx, e.w);
            out.prob[e.ctx << 20 | e.w] = e.p; list.push_back({e.p, e.w});
        }
        sort(list.rbegin(), list.rend());
        out.bow[kept[i].ctx] = unquant(quant(max(0.004, 1 - sum) / max(0.05, 1 - lower)));
        i = j;
    }
}

int main(int argc, char **argv) {
    ios::sync_with_stdio(false); cin.tie(nullptr);
    { ifstream in(argv[1]); string l; while (getline(in, l)) { size_t t = l.find('\t'); string w; int id = words.size();
        for (size_t i = 0; i < t; i++) { unsigned char c = l[i]; if (c >= 'A' && c <= 'Z') c += 32; else if (i && (unsigned char) l[i-1] == 0xC3 && c >= 0x80 && c <= 0x9E && c != 0x97) c += 0x20; w += c; }
        words.push_back(w); ids.emplace(w, id); uni.push_back(pow(10, stoi(l.substr(t + 1)) / 100.0 - 9)); } }
    W = words.size();
    for (int i = 0; i < W; i++) { string b = strip(words[i]); if (b == words[i]) continue; auto it = bare.find(b); if (it == bare.end() || uni[it->second] < uni[i]) bare[b] = i; }
    Table t2(26), t3(27); vector<vector<int>> held; string line; long n = 0, tok = 0; vector<int> s;
    while (getline(cin, line)) {
        long block = n++ / 1000; bool test = block % 100 == 7;
        if (test && (n % 10 || held.size() > 40000)) continue;
        s.clear(); s.push_back(W + START);
        tokens(line, [&](int id) { if (id == W + START && s.back() == W + START) return; if ((id == W + QUESTION || id == W + SHOUT) && s.back() == W + START) s.back() = id; else s.push_back(id); });
        if (test) { held.push_back(s); continue; }
        for (size_t i = 1; i < s.size(); i++) { if (s[i] >= W && s[i] != W + UNKNOWN) continue; tok++;
            t2.add((uint64_t) s[i-1] << 20 | s[i]); if (i > 1 && s[i-1] < W) t3.add(key3(s[i-2], s[i-1], s[i])); }
    }
    vector<vector<int>> everyday; { ifstream in(argv[5]); while (getline(in, line)) { s.clear(); s.push_back(W + START);
        tokens(line, [&](int id) { if (id == W + START && s.back() == W + START) return; if ((id == W + QUESTION || id == W + SHOUT) && s.back() == W + START) s.back() = id; else s.push_back(id); }); everyday.push_back(s); } }
    fprintf(stderr, "%s: %ld frases, %ld palabras, %zu pares, %zu tríos\n", argv[1], n, tok, t2.used, t3.used);
    vector<Entry> e2, e3;
    distill(t2, stoul(argv[3]), false, bi, e2);
    distill(t3, stoul(argv[4]), true, tri, e3);

    vector<int> common(W); for (int i = 0; i < W; i++) common[i] = i;
    partial_sort(common.begin(), common.begin() + 3, common.end(), [](int a, int b) { return uni[a] > uni[b]; });
    for (int set = 0; set < 2; set++) {
        double l1 = 0, l2 = 0, l3 = 0; long m = 0, h1 = 0, h2 = 0, h3 = 0;
        for (auto &s : set ? everyday : held) for (size_t i = 1; i < s.size(); i++) {
            int w = s[i], c = s[i-1], d = i > 1 ? s[i-2] : -1; if (w >= W) continue; m++;
            l1 -= log2(uni[w]); l2 -= log2(p2(c, w)); l3 -= log2(d >= 0 && c < W ? p3(d, c, w) : p2(c, w));
            vector<int> best; auto take = [&](Model &x, uint64_t k) { auto it = x.top.find(k); if (it != x.top.end()) for (auto &q : it->second) if (best.size() < 3 && find(best.begin(), best.end(), q.second) == best.end()) best.push_back(q.second); };
            for (int k = 0; k < 3; k++) h1 += common[k] == w;
            take(bi, c); h2 += count(best.begin(), best.end(), w); best.clear();
            if (d >= 0 && c < W) take(tri, (uint64_t) c << 20 | d);
            take(bi, c); h3 += count(best.begin(), best.end(), w);
        }
        fprintf(stderr, "  %s: %ld palabras | bits por palabra: sola %.2f, par %.2f, trío %.2f | entre las 3 predichas: %.1f %% → %.1f %% → %.1f %%\n",
            set ? "diario" : "diálogos", m, l1 / m, l2 / m, l3 / m, 100. * h1 / m, 100. * h2 / m, 100. * h3 / m);
    }

    // Formato: ver core/Context.kt.
    string out = "MCX1"; varint(out, W);
    size_t i = 0;
    for (uint64_t c = 0; c < (uint64_t) W + SPECIAL; c++) {
        size_t j = i; while (j < e2.size() && e2[j].ctx == c) j++;
        varint(out, j - i); if (j == i) continue;
        out += (char) quant(bi.bow[c]); int last = 0;
        for (size_t k = i; k < j; k++) { varint(out, e2[k].w - last); last = e2[k].w; }
        for (size_t k = i; k < j; k++) out += (char) quant(e2[k].p);
        i = j;
    }
    size_t contexts = tri.bow.size(); varint(out, contexts); uint64_t lastC = 0; i = 0;
    while (i < e3.size()) {
        size_t j = i; uint64_t c = e3[i].ctx; while (j < e3.size() && e3[j].ctx == c) j++;
        uint32_t c1 = c >> 20, c2 = c & 0xFFFFF; uint32_t p1 = lastC >> 20, q2 = lastC & 0xFFFFF;
        varint(out, c1 - p1); varint(out, c1 == p1 ? c2 - q2 : c2); lastC = c;
        varint(out, j - i); out += (char) quant(tri.bow[c]); int last = 0;
        for (size_t k = i; k < j; k++) { varint(out, e3[k].w - last); last = e3[k].w; }
        for (size_t k = i; k < j; k++) out += (char) quant(e3[k].p);
        i = j;
    }
    ofstream(argv[2], ios::binary).write(out.data(), out.size());
    fprintf(stderr, "  %zu pares, %zu tríos en %zu contextos, %.2f MB\n", e2.size(), e3.size(), contexts, out.size() / 1e6);
}
