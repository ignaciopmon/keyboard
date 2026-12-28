// Ajusta los pesos de GlideCosts con trazos de personas de verdad. Los pasos, en entrena.sh.
#include "model.hpp"
#include <map>
#include <random>
#include <set>
#include <thread>

const int FOLDS = 4, RIVALS = 24, HALVES = 2;
const float FORGIVE = 0.02f;  // un trazo que no se parece a su palabra (los hay) no debe arrastrar a los demás

string folder;
vector<Dict> dicts;
vector<Stroke> strokes;
map<int, int> foldOf;

int letters(const Dict &d, int node) { int n = 0; for (; node; node = d.parent[node]) n++; return n; }

template <class F> void split(F work) {
  vector<thread> t;
  for (int w = 0; w < HALVES; w++) t.emplace_back([=] { work(w); });
  for (auto &x : t) x.join();
}

// El mismo trazo un poco corrido, estirado y torcido, como si lo hiciera otra mano.
Stroke jitter(const Stroke &s, mt19937 &r, float much) {
  normal_distribution<float> N(0, much);
  Stroke o = s;
  float dx = 0.10f * N(r), dy = 0.08f * N(r), sx = 1 + 0.03f * N(r), sy = 1 + 0.05f * N(r), lean = 0.03f * N(r);
  for (size_t i = 0; i < s.x.size(); i++) {
    float x = s.x[i] - 5, y = s.y[i] - 1.5f;
    o.x[i] = 5 + dx + sx * x + lean * y;
    o.y[i] = 1.5f + dy + sy * y;
  }
  return o;
}

struct Adam {
  vector<float> mean, square;
  long step = 0;
  explicit Adam(int n) : mean(n, 0.f), square(n, 0.f) {}
  void move(vector<float> &w, const vector<float> &g, float rate, float decay, int free = 0) {
    step++;
    for (size_t i = 0; i < w.size(); i++) {
      mean[i] = 0.9f * mean[i] + 0.1f * g[i];
      square[i] = 0.999f * square[i] + 0.001f * g[i] * g[i];
      float a = mean[i] / (1 - powf(0.9f, step)), v = square[i] / (1 - powf(0.999f, step));
      w[i] -= rate * a / (sqrtf(v) + 1e-8f) + (i + free < w.size() ? rate * decay * w[i] : 0);
    }
  }
};

// ---- La búsqueda: se comparan los costes de la palabra buena y los de sus rivales

// El mejor camino de una palabra por el trazo, y lo que cambia cada peso si su coste cambia.
struct Align {
  vector<int> keys, twice, at, from;

  void word(const Dict &d, int node) {
    keys.clear(); twice.clear();
    vector<int> all;
    for (int n = node; n; n = d.parent[n]) if (d.key[n] < KEYS) all.push_back(d.key[n]);
    for (int i = all.size() - 1; i >= 0; i--)
      if (!keys.empty() && keys.back() == all[i]) twice.back()++; else { keys.push_back(all[i]); twice.push_back(0); }
  }

  float run(Costs &c, const Model &m) {
    int letters = keys.size(), n = c.n, end = -1;
    float best = NEVER;
    vector<float> here(n, NEVER), next(n);
    at.assign(letters, 0);
    from.assign(letters * n, -1);
    for (int i = 0; i < c.edges; i++) {
      int k = keys[0], rest = n - 1 - i;
      here[i] = c.before[i * KEYS + k] + c.first[i * KEYS + k] + (letters > 1 ? twice[0] * c.twice[i] : 0);
      if (letters > 1 || rest >= c.edges) continue;
      float v = here[i] + c.finish(rest, k) + m.w[m.alone] + twice[0] * c.twiceEnd[i];
      if (v < best) { best = v; end = i; }
    }
    for (int j = 1; j < letters; j++) {
      int k = keys[j], a = keys[j - 1];
      float going = NEVER;
      int since = -1;
      next.assign(n, NEVER);
      for (int i = 1; i < n; i++) {
        float out = here[i - 1];
        if (out < HOPE && j > 1) out += c.turn(i - 1, keys[j - 2], a, k);
        if (out < going) { going = out; since = i - 1; }
        if (going >= HOPE) continue;
        if (j < letters - 1) {
          next[i] = going + c.letter[i * KEYS + k] + twice[j] * c.twice[i];
          from[j * n + i] = since;
        } else if (n - 1 - i < c.edges) {
          float v = going + c.finish(n - 1 - i, k) + twice[j] * c.twiceEnd[i];
          if (v < best) { best = v; end = i; from[j * n + i] = since; }
        }
        going += c.way(i, a, k);
      }
      swap(here, next);
    }
    if (best >= HOPE) return NEVER;
    for (int j = letters - 1, i = end; j >= 0; j--) { at[j] = i; if (j) i = from[j * n + i]; }
    return best;
  }

  void learn(const Costs &c, const Model &m, vector<float> &g, float by) const {
    const Path &p = *c.path;
    const float *w = m.w.data();
    int end = keys.size() - 1;
    float f[LETTER_IN];
    auto add = [&](const Net &net, float s) { net.learn(w, f, g.data(), &s); };
    auto x = [&](int j) { return c.x[keys[j]]; };
    auto y = [&](int j) { return c.y[keys[j]]; };
    for (int i = 0; i < at[0]; i++) { senseEdge(p, i, x(0), y(0), f); add(m.before, by); }
    for (int i = at[end] + 1; i < p.size; i++) { senseEdge(p, i, x(end), y(end), f); add(m.after, by); }
    for (int j = 0; j <= end; j++) if (twice[j]) { senseDouble(p, at[j], f); add(j == end ? m.twiceEnd : m.twice, by * twice[j]); }
    senseLetter(p, at[0], x(0), y(0), f);
    add(m.first, by);
    senseLetter(p, at[end], x(end), y(end), f);
    add(m.last, by);
    if (!end) g[m.alone] += by;
    for (int j = 1; j <= end; j++)
      for (int i = at[j - 1] + 1; i < at[j]; i++) { senseWay(p, i, x(j - 1), y(j - 1), x(j), y(j), f); add(m.way, by); }
    for (int j = 1; j < end; j++) {
      int corner = (keys[j - 1] * KEYS + keys[j]) * KEYS + keys[j + 1], t = int(c.expected[corner]), b;
      float part = c.expected[corner] - t, seen, out[TURNS] = {};
      out[t] = by * (1 - part);
      out[t + 1] = by * part;
      senseLetter(p, at[j], x(j), y(j), f);
      m.letter.learn(w, f, g.data(), out);
      Costs::seen(c.toRight[corner] ? p.angle[at[j]] : -p.angle[at[j]], b, seen);
      for (int s = 0; s < 2; s++) for (int e = 0; e < 2; e++)
        g[m.turn + (b + s) * TURNS + t + e] += by * (s ? seen : 1 - seen) * (e ? part : 1 - part);
    }
  }
};

// De dónde se parte: cerca de la tecla, girando y frenando es más barato.
Model sketch() {
  Model m;
  mt19937 r(1);
  normal_distribution<float> N(0, 1);
  for (const Net *n : {&m.first, &m.letter, &m.last, &m.way}) {
    float *q = &m.w[n->at + n->out * (n->in + 1)];
    for (int h = 0; h < n->h; h++, q += n->in + 1 + n->out) {
      for (int j = 0; j <= n->in; j++) q[j] = 0.3f * N(r);
      for (int o = 0; o < n->out; o++) q[n->in + 1 + o] = 0.02f * N(r);
    }
  }
  for (const Net *n : {&m.first, &m.letter, &m.last}) for (int o = 0; o < n->out; o++) {
    float *q = &m.w[n->at + o * (n->in + 1)];
    q[13] = 1; q[4] = 1.5f; q[7] = 0.5f;
    if (n == &m.letter) { q[8] = -1.5f; q[10] = -0.4f; q[LETTER_IN] = 1; }
  }
  const float way[] = {0.4f, 0.4f, 0.8f, 0.8f, 0.7f, 0.4f, 1, 0, 0.15f};
  copy(begin(way), end(way), &m.w[m.way.at]);
  for (int at : {m.before.at, m.after.at}) { m.w[at + 2] = 0.5f; m.w[at + EDGE_IN] = 0.3f; }
  for (int at : {m.twice.at, m.twiceEnd.at}) m.w[at + DOUBLE_IN] = 0.1f;
  m.w[m.language] = 1.2f;
  return m;
}

struct Worker { vector<Dict> dict = dicts; Search search[2]; Costs costs[2]; Path path; vector<Align> align; mt19937 random{99}; };

void read(Worker &k, const Stroke &s, const Stroke &context, const Model &m, bool own) {
  look(k.dict[s.lang], context);
  k.path.load(s);
  k.costs[s.lang].start(k.path, m, k.dict[s.lang], own ? context.dx.data() : 0, own ? context.dy.data() : 0);
}

void trainSearch(int fold, int epochs, const string &to) {
  const float RATE = 0.003f, DECAY = 0.03f, SMOOTH = 0.998f;
  const int BATCH = 48;
  Model m = sketch();
  vector<int> train;
  for (size_t i = 0; i < strokes.size(); i++) if (foldOf[strokes[i].person] != fold) train.push_back(i);
  vector<Worker> workers(HALVES);
  vector<vector<int>> rivals(strokes.size());
  mt19937 random(7);
  Adam adam(m.size);
  vector<float> smooth = m.w;
  for (int epoch = 0; epoch < epochs; epoch++) {
    // De vez en cuando se vuelven a buscar las palabras con las que se confunde.
    if (set<int>{0, 1, 3, 6, 10, 15}.count(epoch)) split([&](int w) {
      Worker &k = workers[w];
      for (size_t j = w; j < train.size(); j += HALVES) {
        const Stroke &s = strokes[train[j]];
        read(k, s, s, m, false);
        k.search[s.lang].run(k.dict[s.lang], k.costs[s.lang], m);
        vector<int> found;
        for (auto &f : k.search[s.lang].words) if (f.node != s.word && int(found.size()) < RIVALS) found.push_back(f.node);
        for (int old : rivals[train[j]])
          if (int(found.size()) < RIVALS + 8 && !count(found.begin(), found.end(), old)) found.push_back(old);
        rivals[train[j]] = found;
      }
    });
    shuffle(train.begin(), train.end(), random);
    double loss = 0, seen = 0;
    for (size_t b = 0; b < train.size(); b += BATCH) {
      size_t to = min(train.size(), b + BATCH);
      vector<vector<float>> g(HALVES, vector<float>(m.size, 0.f));
      double part[HALVES] = {}, weight[HALVES] = {};
      split([&](int w) {
        Worker &k = workers[w];
        for (size_t j = b + w; j < to; j += HALVES) {
          const Stroke &s = strokes[train[j]];
          Dict &d = k.dict[s.lang];
          Costs &c = k.costs[s.lang];
          bool own = uniform_real_distribution<float>(0, 1)(k.random) < 0.5f;
          read(k, jitter(s, k.random, 0.7f), s, m, own);
          vector<int> nodes{s.word};
          nodes.insert(nodes.end(), rivals[train[j]].begin(), rivals[train[j]].end());
          if (k.align.size() < nodes.size()) k.align.resize(nodes.size());
          vector<float> cost(nodes.size());
          for (size_t q = 0; q < nodes.size(); q++) {
            k.align[q].word(d, nodes[q]);
            cost[q] = k.align[q].run(c, m) + m.rank(d.freq[nodes[q]]);
          }
          if (cost[0] >= HOPE) continue;
          float least = *min_element(cost.begin(), cost.end());
          double total = 0;
          for (float v : cost) total += exp(least - v);
          // Hay ocho veces más trazos en inglés.
          double p = exp(least - cost[0]) / total, much = s.lang == 0 ? 2 : 1;
          part[w] -= much * log(p + FORGIVE);
          weight[w] += much;
          for (size_t q = 0; q < nodes.size(); q++) {
            if (cost[q] >= HOPE) continue;
            float by = much * p / (p + FORGIVE) * ((q == 0) - exp(least - cost[q]) / total);
            if (fabsf(by) < 1e-4f) continue;
            k.align[q].learn(c, m, g[w], by);
            g[w][m.language] += by * (800 - d.freq[nodes[q]]) / 100;
          }
        }
      });
      double sum = 0;
      for (int w = 0; w < HALVES; w++) { sum += weight[w]; loss += part[w]; }
      if (sum == 0) continue;
      seen += sum;
      for (int i = 0; i < m.size; i++) { float all = 0; for (auto &x : g) all += x[i]; g[0][i] = all / sum; }
      float done = (epoch + float(b) / train.size()) / epochs;
      float rate = RATE * min(1.f, (adam.step + 1) / 50.f) * (done < 0.3f ? 1 : (1 + cosf((done - 0.3f) / 0.7f * PI)) / 2);
      adam.move(m.w, g[0], rate, DECAY);
      float keep = min(SMOOTH, (1.f + adam.step) / (10.f + adam.step));
      for (int i = 0; i < m.size; i++) smooth[i] = keep * smooth[i] + (1 - keep) * m.w[i];
    }
    printf("vuelta %d: pérdida %.4f\n", epoch, loss / seen);
    fflush(stdout);
  }
  m.w = smooth;
  m.save(to);
}

// ---- Lo aprendido: dónde tendría cada persona sus teclas al hacer cada trazo (TouchModel.learn y fit)

struct Touch {
  double n[KEYS] = {}, x[KEYS] = {}, y[KEYS] = {}, xx[KEYS] = {}, yy[KEYS] = {};

  void learn(int k, double dx, double dy, double w) {
    n[k] += w; x[k] += w * dx; y[k] += w * dy; xx[k] += w * dx * dx; yy[k] += w * dy * dy;
    if (n[k] > 240) { double f = 240 / n[k]; for (auto v : {n, x, y, xx, yy}) v[k] *= f; }
  }
  void fit(const Dict &d, float *dx, float *dy) const { smooth(d, pooled(0.28, x, xx), x, dx); smooth(d, pooled(0.22, y, yy), y, dy); }

  double pooled(double factory, const double *s, const double *ss) const {
    double count = 60, own = 60 * factory * factory;
    for (int k = 0; k < KEYS; k++) if (n[k] >= 2) { count += n[k] - 1; own += max(0., ss[k] - s[k] * s[k] / n[k]); }
    return min(max(sqrt(own / count), 0.5 * factory), 1.6 * factory);
  }
  void smooth(const Dict &d, double sigma, const double *s, float *out) const {
    auto side = [&](int k) { return (d.x[k] - 5) / 5.; };
    auto alike = [&](int a, int b) {
      double u = d.x[a] - d.x[b], v = d.y[a] - d.y[b];
      return 0.022 + 0.010 * side(a) * side(b) + 0.012 * tanh(d.x[a] - 5.) * tanh(d.x[b] - 5.) +
             0.006 * exp(-(u * u + v * v) / (2 * 1.6 * 1.6)) + (a == b ? 0.0025 : 0);
    };
    vector<int> seen;
    for (int k = 0; k < KEYS; k++) if (n[k] > 0.01) seen.push_back(k);
    int m = seen.size();
    vector<vector<double>> a(m, vector<double>(m));
    vector<double> b(m);
    for (int i = 0; i < m; i++) {
      for (int j = 0; j <= i; j++) a[i][j] = alike(seen[i], seen[j]);
      a[i][i] += sigma * sigma / n[seen[i]];
      b[i] = s[seen[i]] / n[seen[i]];
    }
    for (int i = 0; i < m; i++) for (int j = 0; j <= i; j++) {
      double t = a[i][j];
      for (int k = 0; k < j; k++) t -= a[i][k] * a[j][k];
      a[i][j] = i == j ? sqrt(max(t, 1e-9)) : t / a[j][j];
    }
    for (int i = 0; i < m; i++) { for (int k = 0; k < i; k++) b[i] -= a[i][k] * b[k]; b[i] /= a[i][i]; }
    for (int i = m - 1; i >= 0; i--) { for (int k = i + 1; k < m; k++) b[i] -= a[k][i] * b[k]; b[i] /= a[i][i]; }
    for (int k = 0; k < KEYS; k++) { out[k] = 0; if (d.x[k] > -50) for (int j = 0; j < m; j++) out[k] += alike(k, seen[j]) * b[j]; }
  }
};

// Con pesos que no han visto a esa persona: [weights].0, [weights].1…
void learnPeople(const string &weights) {
  FILE *out = open(folder + "/aprendido.bin", "wb");
  map<int, Touch> people;
  vector<Model> models(FOLDS);
  for (int f = 0; f < FOLDS; f++) models[f].load(weights + "." + to_string(f));
  Worker k;
  vector<int> keys, steps;
  for (auto &s : strokes) {
    const Model &m = models[foldOf[s.person]];
    Dict &d = k.dict[s.lang];
    Touch &touch = people[s.person];
    float at[2 * KEYS] = {};
    touch.fit(d, at, at + KEYS);
    fwrite(at, 4, 2 * KEYS, out);
    read(k, s, s, m, false);
    Search &search = k.search[s.lang];
    search.run(d, k.costs[s.lang], m);
    for (size_t q = 0; q < search.words.size() && q < 4; q++) {
      if (search.words[q].node != s.word) continue;
      search.retrace(search.words[q], keys, steps);
      float stray = 0;
      auto off = [&](int j, float &dx, float &dy) { dx = k.path.x[steps[j]] - d.x[keys[j]]; dy = k.path.y[steps[j]] - d.y[keys[j]]; return hypotf(dx, dy); };
      float dx, dy;
      for (size_t j = 0; j < keys.size(); j++) stray += off(j, dx, dy);
      if (stray < 0.7f * keys.size()) for (size_t j = 0; j < keys.size(); j++) if (off(j, dx, dy) < 1) touch.learn(keys[j], dx, dy, 0.4);
    }
  }
  fclose(out);
}

void loadPeople() {
  FILE *f = open(folder + "/aprendido.bin", "rb");
  for (auto &s : strokes) for (auto v : {&s.dx, &s.dy}) { v->resize(KEYS); get(f, v->data(), 4 * KEYS); }
  fclose(f);
}

// ---- La segunda vuelta (GlideCosts.review)

void senseReview(const Path &p, const Costs &c, const vector<int> &keys, const vector<int> &at, int j, float *f) {
  int end = keys.size() - 1, i = at[j], k = keys[j];
  fill(f, f + REVIEW_IN, 0.f);
  senseLetter(p, i, c.x[k], c.y[k], f);
  auto detour = [&](int steps, float far) { return min(3.f, logf((steps * p.step + 0.3f) / (far + 0.3f))); };
  f[24] = j == 0; f[25] = j == end; f[26] = j > 0 && j < end; f[27] = 1.f / (end + 1);
  float ux = 0, uy = 0, vx = 0, vy = 0;
  if (j > 0) {
    int a = keys[j - 1];
    ux = c.x[k] - c.x[a]; uy = c.y[k] - c.y[a];
    float far = hypotf(ux, uy);
    f[28] = min(far, 5.f) / 3; f[29] = 1 - cosine(ux, uy, p.inX[i], p.inY[i]); f[30] = detour(i - at[j - 1], far);
    for (int q = at[j - 1] + 1; q < i; q++) {
      if (far > 1e-3f) f[31] = max(f[31], min(3.f, fabsf((p.x[q] - c.x[a]) * uy - (p.y[q] - c.y[a]) * ux) / far));
      f[32] = max(f[32], p.slow[q]); f[33] = max(f[33], p.turn[q]);
    }
  }
  if (j < end) {
    int b = keys[j + 1];
    vx = c.x[b] - c.x[k]; vy = c.y[b] - c.y[k];
    float far = hypotf(vx, vy);
    f[34] = min(far, 5.f) / 3; f[35] = 1 - cosine(vx, vy, p.outX[i], p.outY[i]); f[36] = detour(at[j + 1] - i, far);
    for (int q = i + 1; q < at[j + 1]; q++) { f[37] = max(f[37], p.slow[q]); f[38] = max(f[38], p.turn[q]); }
  }
  if (j > 0 && j < end) {
    f[39] = (1 - cosine(ux, uy, vx, vy)) / 2;
    float u = hypotf(ux, uy), v = hypotf(vx, vy);
    if (u > 1e-3f && v > 1e-3f) f[40] = (f[0] * (vx / v - ux / u) + f[1] * (vy / v - uy / u)) / 2;
    f[41] = f[39] * f[10]; f[42] = (1 - f[39]) * f[13]; f[43] = fabsf(f[39] - p.turn[i]);
  }
  for (int q = 0; q <= end; q++) if (q != j) { f[44] += p.x[at[q]] - c.x[keys[q]]; f[45] += p.y[at[q]] - c.y[keys[q]]; }
  f[44] /= end + 2; f[45] /= end + 2;
  f[46] = fabsf(f[0] - f[44]); f[47] = fabsf(f[1] - f[45]);
}

// Las palabras entre las que se repasa, la buena primero. Lo que ve la red va en 16 bits: son cientos de megas.
struct Choice {
  int lang;
  vector<float> trace, language;
  vector<int> letters;
  vector<int16_t> seen;
  void see(const float *f) { for (int i = 0; i < REVIEW_IN; i++) seen.push_back(int16_t(clampf(f[i], -30, 30) * 1000)); }
  void letter(size_t at, float *f) const { for (int i = 0; i < REVIEW_IN; i++) f[i] = seen[at * REVIEW_IN + i] / 1000.f; }
};

void trainReview(const string &from, int fold, int epochs, const string &to) {
  const int WORDS = 12, COPIES = 4, BATCH = 32;
  const float RATE = 0.002f, DECAY = 0.03f;
  Model m;
  m.load(from);
  Net net{REVIEW_IN, REVIEW_H, 1, 0};
  int trust = net.size();
  vector<Choice> train, test;
  float f[REVIEW_IN];
  int all[2] = {}, before[2] = {}, sure[2] = {};
  Worker k;
  vector<int> keys, steps;
  for (auto &s : strokes) {
    bool mine = foldOf[s.person] == fold;
    if (letters(dicts[s.lang], s.word) < 2) continue;
    for (int copy = mine ? 0 : 1; copy <= (mine ? 0 : COPIES); copy++) {
      bool own = !mine && uniform_real_distribution<float>(0, 1)(k.random) < 0.5f;
      read(k, copy ? jitter(s, k.random, 1) : s, s, m, own);
      Dict &d = k.dict[s.lang];
      Search &search = k.search[s.lang];
      search.run(d, k.costs[s.lang], m);
      auto &found = search.words;
      if (found.size() > WORDS) found.resize(WORDS);
      int good = find_if(found.begin(), found.end(), [&](const Word &w) { return w.node == s.word; }) - found.begin();
      if (mine) { all[s.lang]++; before[s.lang] += good == 0 && !found.empty(); sure[s.lang] += good == 0 && found.size() == 1; }
      if (good == int(found.size()) || found.size() < 2) continue;
      swap(found[0], found[good]);
      Choice choice;
      choice.lang = s.lang;
      for (auto &w : found) {
        search.retrace(w, keys, steps);
        choice.language.push_back(m.rank(d.freq[w.node]));
        choice.trace.push_back(w.cost - choice.language.back());
        choice.letters.push_back(keys.size());
        for (size_t j = 0; j < keys.size(); j++) {
          senseReview(k.path, k.costs[s.lang], keys, steps, j, f);
          choice.see(f);
        }
      }
      choice.seen.shrink_to_fit();
      (mine ? test : train).push_back(move(choice));
    }
  }
  vector<float> w(trust + 2, 0.f);
  normal_distribution<float> N(0, 0.2f);
  mt19937 random(7);
  for (int h = 0, q = REVIEW_IN + 1; h < REVIEW_H; h++, q += REVIEW_IN + 2) for (int j = 0; j <= REVIEW_IN; j++) w[q + j] = N(random);
  w[trust] = w[trust + 1] = 1;
  auto judge = [&](const vector<float> &w, const Choice &c) {
    vector<float> cost;
    for (size_t q = 0, at = 0; q < c.trace.size(); q++) {
      float v = w[trust] * c.trace[q] + w[trust + 1] * c.language[q];
      for (int j = 0; j < c.letters[q]; j++) { c.letter(at++, f); v += net.run(w.data(), f); }
      cost.push_back(v);
    }
    return cost;
  };
  Adam adam(w.size());
  vector<float> smooth = w;
  for (int epoch = 0; epoch < epochs; epoch++) {
    shuffle(train.begin(), train.end(), random);
    double loss = 0;
    for (size_t b = 0; b < train.size(); b += BATCH) {
      vector<float> g(w.size(), 0.f);
      float sum = 0;
      for (size_t i = b; i < min(train.size(), b + BATCH); i++) {
        const Choice &c = train[i];
        vector<float> cost = judge(w, c);
        float least = *min_element(cost.begin(), cost.end());
        double total = 0;
        for (float v : cost) total += exp(least - v);
        double p = exp(least - cost[0]) / total, much = c.lang ? 1 : 2;
        sum += much;
        loss -= log(p + FORGIVE);
        for (size_t q = 0, at = 0; q < cost.size(); at += c.letters[q++]) {
          float by = much * p / (p + FORGIVE) * ((q == 0) - exp(least - cost[q]) / total);
          if (fabsf(by) < 1e-4f) continue;
          g[trust] += by * c.trace[q];
          g[trust + 1] += by * c.language[q];
          for (int j = 0; j < c.letters[q]; j++) { c.letter(at + j, f); net.learn(w.data(), f, g.data(), &by); }
        }
      }
      for (float &v : g) v /= sum;
      adam.move(w, g, RATE * (1 + cosf(PI * epoch / epochs)) / 2, DECAY, 2);
      for (size_t i = 0; i < w.size(); i++) smooth[i] += 0.003f * (w[i] - smooth[i]);
    }
    printf("vuelta %d: pérdida %.4f\n", epoch, loss / train.size());
    fflush(stdout);
  }
  if (fold >= 0) {
    int after[2] = {sure[0], sure[1]};
    for (auto &c : test) { auto cost = judge(smooth, c); after[c.lang] += *min_element(cost.begin() + 1, cost.end()) > cost[0]; }
    for (int l = 0; l < 2; l++)
      printf("%s: %d trazos de gente nueva, a la primera %.2f %% y tras repasar %.2f %%\n", l ? "en" : "es", all[l],
             100. * before[l] / max(1, all[l]), 100. * after[l] / max(1, all[l]));
  }
  FILE *out = open(to, "w");
  for (float v : smooth) fprintf(out, "%.5g\n", v);
  fclose(out);
}

int main(int n, char **arg) {
  string what = n > 2 ? arg[1] : "";
  if (n > 2) folder = arg[2];
  if (!(what == "busca" && n == 6) && !(what == "aprende" && n == 4) && !(what == "repasa" && n == 7)) {
    puts("glide busca CARPETA PARTE VUELTAS PESOS | aprende CARPETA PESOS | repasa CARPETA PESOS PARTE VUELTAS REPASO");
    return 1;
  }
  for (string lang : {"es", "en"}) {
    dicts.push_back(loadDict(folder + "/" + lang + ".dict"));
    loadStrokes(folder + "/" + lang + ".bin", dicts.size() - 1, strokes);
  }
  // Se reparte por personas: las de la parte apartada no se han visto nunca.
  set<int> people;
  for (auto &s : strokes) people.insert(s.person);
  vector<int> order(people.begin(), people.end());
  shuffle(order.begin(), order.end(), mt19937(7));
  int count[2] = {};
  for (int p : order) foldOf[p] = count[p >= 1000]++ % FOLDS;

  if (what == "aprende") { learnPeople(arg[3]); return 0; }
  if (FILE *f = fopen((folder + "/aprendido.bin").c_str(), "rb")) { fclose(f); loadPeople(); }
  else for (auto &s : strokes) { s.dx.assign(KEYS, 0); s.dy.assign(KEYS, 0); }
  if (what == "busca") trainSearch(atoi(arg[3]), atoi(arg[4]), arg[5]);
  else trainReview(arg[3], atoi(arg[4]), atoi(arg[5]), arg[6]);
}
