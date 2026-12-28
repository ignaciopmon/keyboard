// El modelo de core/Glider.kt, GlidePath.kt y GlideCosts.kt, tal cual, para poder entrenarlo.
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <string>
#include <vector>
using namespace std;

const int KEYS = 27, SILENT = 100, NONE = 101;  // de la a a la z, y la ñ
const float NEVER = 1e9f, HOPE = NEVER / 2, PI = float(M_PI);

const float STEP = 0.35f, TREMOR = 0.08f, REACH = 3.5f, SKIPPED = 8, WIDTH = 16;
const int MAX_STEPS = 200, EDGE = 7, BEAM = 300;
const int LETTER_IN = 24, LETTER_H = 12, WAY_IN = 14, WAY_H = 6, EDGE_IN = 6, DOUBLE_IN = 6;
const int TURNS = 5, SEEN = 9, REVIEW_IN = 48, REVIEW_H = 16;

inline float clampf(float v, float a, float b) { return v < a ? a : v > b ? b : v; }

// ---- Lo que vuelca GlideDump.kt

struct Dict {
  int size;
  vector<uint8_t> key;
  vector<int> child, sibling, parent;
  vector<short> freq, best, plainFreq, plainBest, rude;
  float x[KEYS], y[KEYS];
  vector<int> touched;
};

struct Stroke {
  int lang, person, word;
  vector<pair<int, int>> context;  // nodos con otra frecuencia por lo que hay escrito antes
  vector<float> x, y;
  vector<int> at;
  vector<float> dx, dy;  // lo aprendido de esa persona hasta aquí
};

inline void get(FILE *f, void *p, size_t n) {
  if (fread(p, 1, n, f) != n) { fputs("fichero cortado\n", stderr); exit(1); }
}
inline FILE *open(const string &path, const char *mode) {
  FILE *f = fopen(path.c_str(), mode);
  if (!f) { perror(path.c_str()); exit(1); }
  return f;
}

inline Dict loadDict(const string &path) {
  Dict d;
  FILE *f = open(path, "rb");
  get(f, &d.size, 4);
  int n = d.size;
  vector<uint16_t> c(n);
  get(f, c.data(), 2 * n);
  d.key.resize(n);
  for (int i = 0; i < n; i++) {
    bool mute = c[i] == '\'' || c[i] == 0x2019 || c[i] == '-' || c[i] == 0xB7 || c[i] == '.';
    d.key[i] = c[i] >= 'a' && c[i] <= 'z' ? c[i] - 'a' : c[i] == 0xF1 ? 26 : mute ? SILENT : NONE;
  }
  for (auto v : {&d.child, &d.sibling, &d.parent}) { v->resize(n); get(f, v->data(), 4 * n); }
  for (auto v : {&d.freq, &d.best}) { v->resize(n); get(f, v->data(), 2 * n); }
  for (int k = 0; k < KEYS; k++) { get(f, &d.x[k], 4); get(f, &d.y[k], 4); }
  d.rude.resize(n);
  get(f, d.rude.data(), 2 * n);
  fclose(f);
  d.plainFreq = d.freq;
  d.plainBest = d.best;
  return d;
}

inline void loadStrokes(const string &path, int lang, vector<Stroke> &out) {
  FILE *f = open(path, "rb");
  int person;
  while (fread(&person, 4, 1, f) == 1) {
    Stroke s;
    int n;
    s.lang = lang;
    s.person = person + 1000 * lang;
    get(f, &s.word, 4);
    get(f, &n, 4);
    s.context.resize(n);
    for (auto &c : s.context) { get(f, &c.first, 4); get(f, &c.second, 4); }
    get(f, &n, 4);
    s.x.resize(n); s.y.resize(n); s.at.resize(n);
    for (int i = 0; i < n; i++) { get(f, &s.x[i], 4); get(f, &s.y[i], 4); get(f, &s.at[i], 4); }
    out.push_back(move(s));
  }
  fclose(f);
}

// Pone en el diccionario las frecuencias que había al trazar [s].
inline void look(Dict &d, const Stroke &s) {
  for (int n : d.touched) { d.freq[n] = d.plainFreq[n]; d.best[n] = d.plainBest[n]; }
  d.touched.clear();
  for (auto &c : s.context) {
    d.freq[c.first] = c.second;
    d.touched.push_back(c.first);
    for (int n = c.first;; n = d.parent[n]) {
      if (d.best[n] < c.second) { d.best[n] = c.second; d.touched.push_back(n); }
      if (!n) break;
    }
  }
}

// ---- GlidePath

struct Path {
  int size;
  float step, pace;
  vector<float> x, y, slow, pause, inX, inY, outX, outY, goX, goY, turn, bend, angle;

  void load(const Stroke &s) {
    vector<float> px, py, far, time;
    int n = s.x.size();
    for (int i = 0; i < n; i++) {
      float d = i ? hypotf(s.x[i] - px.back(), s.y[i] - py.back()) : 0;
      if (i && d < TREMOR && !(i == n - 1 && d > 1e-4f)) continue;
      far.push_back(i ? far.back() + d : 0);
      px.push_back(s.x[i]); py.push_back(s.y[i]); time.push_back(s.at[i]);
    }
    time.back() = max(time.back(), float(s.at[n - 1]));
    int points = px.size();
    float length = far.back();
    int steps = length > 0.02f ? min(MAX_STEPS - 1, max(1, int(lroundf(length / STEP)))) : 0;
    step = steps ? length / steps : STEP;
    size = steps + 1;
    for (auto v : {&x, &y, &slow, &pause, &inX, &inY, &outX, &outY, &goX, &goY, &turn, &bend, &angle}) v->assign(size, 0);
    for (int i = 0, q = 0; i < size; i++) {
      if (points == 1) { x[i] = px[0]; y[i] = py[0]; continue; }
      float at = i * step;
      while (q < points - 2 && far[q + 1] < at) q++;
      float t = clampf((at - far[q]) / (far[q + 1] - far[q]), 0, 1);
      x[i] = px[q] + t * (px[q + 1] - px[q]);
      y[i] = py[q] + t * (py[q + 1] - py[q]);
    }
    clock(far, time);
    for (int i = 0; i < size; i++) follow(i);
  }

  void clock(const vector<float> &far, const vector<float> &time) {
    int last = size - 1;
    float total = time.back() - time[0];
    pace = 0;
    if (!last || total <= 0) return;
    for (size_t s = 0; s + 1 < far.size(); s++) {
      float end = far[s + 1], from = far[s], rate = max(0.f, time[s + 1] - time[s]) / (end - from);
      for (int i = min(last, int(from / step + 0.5f));; i++) {
        float to = i == last ? end : min(end, (i + 0.5f) * step);
        if (to > from) { slow[i] += rate * (to - from); from = to; }
        if (i == last || to >= end) break;
      }
    }
    float mean = total / size;
    pace = clampf(logf(mean / step / 60), -1.4f, 2.5f);
    for (int i = 0; i <= last; i++) {
      float own = slow[i] * (i == 0 || i == last ? 2 : 1);
      slow[i] = clampf(logf((own + 0.05f * mean) / (1.05f * mean)), -2.5f, 2.5f);
    }
    for (int i = 0; i <= last; i++) pause[i] = slow[i] - (slow[max(0, i - 3)] + slow[min(last, i + 3)]) / 2;
  }

  void aim(int from, int to, float &dx, float &dy) {
    float u = x[to] - x[from], v = y[to] - y[from], d = hypotf(u, v);
    dx = d > 1e-4f ? u / d : 0;
    dy = d > 1e-4f ? v / d : 0;
  }

  void follow(int i) {
    int last = size - 1;
    if (i > 0) aim(max(0, i - 2), i, inX[i], inY[i]);
    if (i < last) aim(i, min(last, i + 2), outX[i], outY[i]);
    aim(max(0, i - 1), min(last, i + 1), goX[i], goY[i]);
    if (i == 0 || i == last) return;
    float c = inX[i] * outX[i] + inY[i] * outY[i];
    turn[i] = (1 - c) / 2;
    angle[i] = atan2f(inX[i] * outY[i] - inY[i] * outX[i], c);
    float ax, ay, bx, by;
    aim(max(0, i - 4), i, ax, ay);
    aim(i, min(last, i + 4), bx, by);
    bend[i] = (1 - ax * bx - ay * by) / 2;
  }
};

// ---- Las redes

// Parte lineal de cada salida y [h] neuronas: [out × (in pesos, sesgo)] [h × (in pesos, sesgo, out salidas)].
struct Net {
  int in, h, out, at;
  int size() const { return out * (in + 1) + h * (in + 1 + out); }

  void run(const float *w, const float *x, float *y) const {
    const float *q = w + at;
    for (int o = 0; o < out; o++, q += in + 1) y[o] = dot(q, x);
    for (int i = 0; i < h; i++, q += in + 1 + out) {
      float a = dot(q, x);
      if (a > 0) for (int o = 0; o < out; o++) y[o] += a * q[in + 1 + o];
    }
  }
  float run(const float *w, const float *x) const { float y; run(w, x, &y); return y; }

  // Suma en [g] lo que cambia cada peso si las salidas cambian [by].
  void learn(const float *w, const float *x, float *g, const float *by) const {
    const float *q = w + at;
    float *z = g + at;
    for (int o = 0; o < out; o++, q += in + 1, z += in + 1) if (by[o] != 0) push(z, x, by[o]);
    for (int i = 0; i < h; i++, q += in + 1 + out, z += in + 1 + out) {
      float a = dot(q, x), c = 0;
      if (a <= 0) continue;
      for (int o = 0; o < out; o++) { z[in + 1 + o] += by[o] * a; c += by[o] * q[in + 1 + o]; }
      push(z, x, c);
    }
  }
  float dot(const float *q, const float *x) const { float v = q[in]; for (int j = 0; j < in; j++) v += q[j] * x[j]; return v; }
  void push(float *z, const float *x, float s) const { z[in] += s; for (int j = 0; j < in; j++) z[j] += s * x[j]; }
};

// Los pesos, en el orden de GlideCosts.
struct Model {
  Net first{LETTER_IN, LETTER_H, 1, 0};
  Net letter{LETTER_IN, LETTER_H, TURNS, first.at + first.size()};
  Net last{LETTER_IN, LETTER_H, 1, letter.at + letter.size()};
  Net way{WAY_IN, WAY_H, 1, last.at + last.size()};
  Net before{EDGE_IN, 0, 1, way.at + way.size()};
  Net after{EDGE_IN, 0, 1, before.at + before.size()};
  Net twice{DOUBLE_IN, 0, 1, after.at + after.size()};
  Net twiceEnd{DOUBLE_IN, 0, 1, twice.at + twice.size()};
  int turn = twiceEnd.at + twiceEnd.size();
  int language = turn + SEEN * TURNS;
  int alone = language + 4;
  int size = alone + 1;
  vector<float> w = vector<float>(size, 0.f);

  float rank(int freq) const { return w[language] * (800 - freq) / 100; }

  void save(const string &path) const {
    FILE *f = open(path, "w");
    for (float v : w) fprintf(f, "%.5g\n", v);
    fclose(f);
  }
  void load(const string &path) {
    FILE *f = open(path, "r");
    for (float &v : w) if (fscanf(f, "%f", &v) != 1) { fputs("pesos cortados\n", stderr); exit(1); }
    fclose(f);
  }
};

inline float cosine(float ax, float ay, float bx, float by) {
  float d = hypotf(ax, ay) * hypotf(bx, by);
  return d > 1e-4f ? (ax * bx + ay * by) / d : 0;
}

inline void senseLetter(const Path &p, int i, float kx, float ky, float *f) {
  int end = p.size - 1, a = max(0, i - 1), b = min(end, i + 1), c = max(0, i - 2), d = min(end, i + 2);
  float dx = p.x[i] - kx, dy = p.y[i] - ky, far = hypotf(dx, dy), near = min(far, 3.f);
  auto away = [&](int j) { return min(3.f, hypotf(p.x[j] - kx, p.y[j] - ky)) - near; };
  f[0] = dx; f[1] = dy; f[2] = fabsf(dx); f[3] = fabsf(dy); f[4] = min(far * far, 6.f) / 2;
  f[5] = (dx * (p.outX[i] - p.inX[i]) + dy * (p.outY[i] - p.inY[i])) / 2;
  f[6] = (dx * (p.outX[i] + p.inX[i]) + dy * (p.outY[i] + p.inY[i])) / 2;
  f[7] = fabsf(f[6]);
  f[8] = p.turn[i]; f[9] = p.bend[i]; f[10] = p.slow[i]; f[11] = p.pause[i]; f[12] = p.pace; f[13] = far;
  f[14] = p.slow[a]; f[15] = p.slow[b]; f[16] = p.slow[c]; f[17] = p.slow[d];
  f[18] = max(p.turn[a], p.turn[b]); f[19] = max(p.turn[c], p.turn[d]);
  f[20] = away(c); f[21] = away(d); f[22] = away(max(0, i - 4)); f[23] = away(min(end, i + 4));
}

inline void senseDouble(const Path &p, int i, float *f) {
  f[0] = p.slow[i]; f[1] = p.pause[i]; f[2] = p.turn[i]; f[3] = p.bend[i]; f[4] = p.pace; f[5] = p.slow[i] + p.pace;
}

inline void senseEdge(const Path &p, int i, float kx, float ky, float *f) {
  float dx = p.x[i] - kx, dy = p.y[i] - ky;
  f[0] = fabsf(dx); f[1] = fabsf(dy); f[2] = min(3.f, hypotf(dx, dy)); f[3] = p.slow[i]; f[4] = p.turn[i]; f[5] = p.pace;
}

inline void senseWay(const Path &p, int i, float ax, float ay, float cx, float cy, float *f) {
  float ux = cx - ax, uy = cy - ay, far = hypotf(ux, uy), x = p.x[i] - ax, y = p.y[i] - ay;
  float toX = cx - p.x[i], toY = cy - p.y[i], left = hypotf(toX, toY), gone = hypotf(x, y), along = 0, aside = gone;
  if (far > 1e-3f) { ux /= far; uy /= far; along = x * ux + y * uy; aside = fabsf(x * uy - y * ux); }
  f[0] = aside; f[1] = min(aside * aside, 6.f) / 2; f[2] = max(0.f, -along); f[3] = max(0.f, along - far);
  f[4] = far > 1e-3f ? 1 - (p.goX[i] * ux + p.goY[i] * uy) : 1;
  f[5] = (1 - (left > 1e-3f ? (p.goX[i] * toX + p.goY[i] * toY) / left : 0)) * min(1.f, left);
  f[6] = p.turn[i]; f[7] = p.bend[i]; f[8] = p.slow[i]; f[9] = p.pause[i];
  f[10] = min(far, 4.f) / 4; f[11] = p.pace; f[12] = min(1.5f, gone); f[13] = min(1.5f, left);
}

// ---- GlideCosts: todos los costes de un trazo

struct Costs {
  const Path *path;
  const Model *model;
  int n, edges;
  float x[KEYS], y[KEYS];
  vector<float> first, letter, excess, last, before, after, twice, twiceEnd, table, ways;
  vector<char> known;
  vector<float> expected;  // giro que toca al pasar de a a c por b: casilla y parte de la siguiente
  vector<char> toRight;

  void start(const Path &p, const Model &m, const Dict &d, const float *dx, const float *dy) {
    path = &p; model = &m; n = p.size; edges = min(n, EDGE + 1);
    if (expected.empty()) corners(d);
    for (int k = 0; k < KEYS; k++) { x[k] = d.x[k] + (dx ? dx[k] : 0); y[k] = d.y[k] + (dy ? dy[k] : 0); }
    const float *w = m.w.data();
    float f[LETTER_IN];
    first.assign(edges * KEYS, NEVER); last.assign(edges * KEYS, NEVER); letter.assign(n * KEYS, NEVER);
    excess.resize(n * KEYS * TURNS); twice.resize(n); twiceEnd.resize(n); table.resize(n * 2 * TURNS);
    before.assign((edges + 1) * KEYS, 0); after.assign((edges + 1) * KEYS, 0);
    ways.resize(n * KEYS * KEYS); known.assign(n * KEYS * KEYS, 0);
    for (int i = 0; i < n; i++) {
      senseDouble(p, i, f);
      twice[i] = m.twice.run(w, f);
      twiceEnd[i] = m.twiceEnd.run(w, f);
      for (int k = 0; k < KEYS; k++) {
        if (d.x[k] < -50 || hypotf(p.x[i] - x[k], p.y[i] - y[k]) >= REACH) continue;
        senseLetter(p, i, x[k], y[k], f);
        float *out = &excess[(i * KEYS + k) * TURNS];
        m.letter.run(w, f, out);
        float least = *min_element(out, out + TURNS);
        letter[i * KEYS + k] = least;
        for (int t = 0; t < TURNS; t++) out[t] -= least;
        if (i < edges) first[i * KEYS + k] = m.first.run(w, f);
        if (n - 1 - i < edges) last[(n - 1 - i) * KEYS + k] = m.last.run(w, f);
      }
      for (int side = 0; side < 2; side++) {
        int b; float part;
        seen(side ? p.angle[i] : -p.angle[i], b, part);
        for (int t = 0; t < TURNS; t++)
          table[(i * 2 + side) * TURNS + t] = w[m.turn + b * TURNS + t] * (1 - part) + w[m.turn + (b + 1) * TURNS + t] * part;
      }
    }
    for (int e = 1; e <= edges; e++) for (int k = 0; k < KEYS; k++) {
      senseEdge(p, e - 1, x[k], y[k], f);
      before[e * KEYS + k] = before[(e - 1) * KEYS + k] + m.before.run(w, f);
      senseEdge(p, n - e, x[k], y[k], f);
      after[e * KEYS + k] = after[(e - 1) * KEYS + k] + m.after.run(w, f);
    }
  }

  static void seen(float angle, int &b, float &part) {
    float v = (angle / PI + 1) / 2 * (SEEN - 1);
    b = min(SEEN - 2, max(0, int(v)));
    part = clampf(v - b, 0, 1);
  }

  void corners(const Dict &d) {
    expected.resize(KEYS * KEYS * KEYS); toRight.resize(KEYS * KEYS * KEYS);
    for (int a = 0; a < KEYS; a++) for (int b = 0; b < KEYS; b++) for (int c = 0; c < KEYS; c++) {
      float ux = d.x[b] - d.x[a], uy = d.y[b] - d.y[a], vx = d.x[c] - d.x[b], vy = d.y[c] - d.y[b];
      float angle = atan2f(ux * vy - uy * vx, ux * vx + uy * vy), v = fabsf(angle) / PI * (TURNS - 1);
      int t = min(TURNS - 2, int(v)), j = (a * KEYS + b) * KEYS + c;
      toRight[j] = angle >= 0;
      expected[j] = t + clampf(v - t, 0, 0.999f);
    }
  }

  float way(int i, int a, int c) {
    int j = (i * KEYS + a) * KEYS + c;
    if (!known[j]) {
      float f[WAY_IN];
      senseWay(*path, i, x[a], y[a], x[c], y[c], f);
      ways[j] = model->way.run(model->w.data(), f);
      known[j] = 1;
    }
    return ways[j];
  }

  float turn(int i, int a, int b, int c) const {
    int j = (a * KEYS + b) * KEYS + c, t = int(expected[j]);
    float part = expected[j] - t;
    const float *r = &table[(i * 2 + toRight[j]) * TURNS], *e = &excess[(i * KEYS + b) * TURNS];
    return (r[t] + e[t]) * (1 - part) + (r[t + 1] + e[t + 1]) * part;
  }

  float finish(int rest, int k) const { return last[rest * KEYS + k] + after[rest * KEYS + k]; }
};

// ---- Glider: la búsqueda

struct Mark { int step, key, previous; };
struct Word { int node; float cost; int mark; };

struct Search {
  struct Token { int node; float going, here; int from, mark; };
  vector<Token> now, next;
  vector<int> slot, wordSlot;
  vector<Word> words;
  vector<Mark> marks;
  Dict *d;
  Costs *c;
  const Model *m;
  float least;

  int add(int i, int key, int previous) { marks.push_back({i, key, previous}); return marks.size() - 1; }
  int keyBefore(int mark) const {
    for (int q = marks[mark].previous; q >= 0; q = marks[q].previous) if (marks[q].key != marks[mark].key) return marks[q].key;
    return -1;
  }
  Token &at(int node) {
    int j = slot[node];
    if (j < int(next.size()) && next[j].node == node) return next[j];
    slot[node] = next.size();
    next.push_back({node, NEVER, NEVER, -1, -1});
    return next.back();
  }
  float cost(const Token &t) const { return min(t.going, t.here) + m->rank(d->best[t.node]); }

  void finish(int node, float cost, int i, int key, int from) {
    if (cost >= HOPE) return;
    if (d->freq[node] >= 0 && !d->rude[node]) {
      float v = cost + m->rank(d->freq[node]);
      int j = wordSlot[node];
      if (j < int(words.size()) && words[j].node == node) {
        if (v < words[j].cost) words[j] = {node, v, add(i, key, from)};
      } else {
        wordSlot[node] = words.size();
        words.push_back({node, v, add(i, key, from)});
      }
    }
    finishDouble(node, cost + c->twiceEnd[i], i, key, from);
  }
  void finishDouble(int parent, float cost, int i, int key, int from) {
    for (int n = d->child[parent]; n; n = d->sibling[n])
      if (d->key[n] == key) finish(n, cost, i, key, from);
      else if (d->key[n] == SILENT) finishDouble(n, cost, i, key, from);
  }

  void leave(int parent, float cost, int mark, int before, int i, int rest, bool skipped) {
    int key = marks[mark].key;
    for (int n = d->child[parent]; n; n = d->sibling[n]) {
      int k = d->key[n];
      if (k == NONE || cost + m->rank(d->best[n]) > least + WIDTH) continue;
      if (k == SILENT) { leave(n, cost, mark, before, i, rest, skipped); continue; }
      if (k == key) leave(n, cost + c->twice[i - 1], mark, before, i, rest, skipped);
      else if (!skipped) leave(n, cost + SKIPPED, mark, before, i, rest, true);
      float out = cost + (before >= 0 && k != key ? c->turn(i - 1, before, key, k) : 0);
      Token &t = at(n);
      float v = out + c->way(i, key, k);
      if (v < t.going) { t.going = v; t.from = mark; }
      v = out + c->letter[i * KEYS + k];
      if (v < t.here) { t.here = v; t.mark = add(i, k, mark); }
      if (rest < c->edges) finish(n, out + c->finish(rest, k), i, k, mark);
    }
  }

  void begin(int parent, int i, int rest) {
    for (int n = d->child[parent]; n; n = d->sibling[n]) {
      int k = d->key[n];
      if (k == SILENT) { begin(n, i, rest); continue; }
      if (k == NONE) continue;
      float v = c->before[i * KEYS + k] + c->first[i * KEYS + k];
      if (v > HOPE) continue;
      Token &t = at(n);
      if (v < t.here) { t.here = v; t.mark = add(i, k, -1); }
      if (rest < c->edges) finish(n, v + c->finish(rest, k) + m->w[m->alone], i, k, -1);
    }
  }

  // Las palabras quedan en [words], la mejor primero.
  void run(Dict &dict, Costs &costs, const Model &model) {
    d = &dict; c = &costs; m = &model;
    if (int(slot.size()) < d->size) { slot.assign(d->size, 0); wordSlot.assign(d->size, 0); }
    now.clear(); next.clear(); words.clear(); marks.clear();
    least = 0;
    for (int i = 0; i < c->n; i++) {
      int rest = c->n - 1 - i;
      next.clear();
      for (auto &t : now) {
        int k = d->key[t.node];
        if (t.going < HOPE) {
          Token &u = at(t.node);
          float v = t.going + c->way(i, marks[t.from].key, k);
          if (v < u.going) { u.going = v; u.from = t.from; }
          v = t.going + c->letter[i * KEYS + k];
          if (v < u.here) { u.here = v; u.mark = add(i, k, t.from); }
          if (rest < c->edges) finish(t.node, t.going + c->finish(rest, k), i, k, t.from);
        }
        if (t.here + m->rank(d->best[t.node]) < least + WIDTH) leave(t.node, t.here, t.mark, keyBefore(t.mark), i, rest, false);
      }
      if (i < c->edges) begin(0, i, rest);
      prune();
    }
    sort(words.begin(), words.end(), [](const Word &a, const Word &b) { return a.cost < b.cost; });
  }

  void prune() {
    least = NEVER;
    for (auto &t : next) least = min(least, cost(t));
    int share[64] = {}, total = 0;
    for (auto &t : next) { float over = cost(t) - least; if (over < WIDTH) share[int(over / WIDTH * 64)]++; }
    float limit = least + WIDTH;
    for (int b = 0; b < 64; b++) if ((total += share[b]) > BEAM) { limit = least + WIDTH * b / 64; break; }
    now.clear();
    for (auto &t : next) if (cost(t) <= limit) now.push_back(t);
  }

  // Por qué teclas y en qué pasos va una palabra.
  void retrace(const Word &w, vector<int> &keys, vector<int> &steps) const {
    keys.clear(); steps.clear();
    for (int q = w.mark; q >= 0; q = marks[q].previous) { keys.push_back(marks[q].key); steps.push_back(marks[q].step); }
    reverse(keys.begin(), keys.end());
    reverse(steps.begin(), steps.end());
  }
};
