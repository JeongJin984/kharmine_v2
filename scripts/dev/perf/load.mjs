// 동시 사용자 20명이 화면을 옮겨 다니는 부하. 화면을 열 때마다 시세 갱신을 요청한다(ARCH 7장 측정 조건).
//   PERF_BASE_URL=http://localhost:18088 PERF_PASSWORD=... node scripts/dev/perf/load.mjs [초] [동시 사용자]
const BASE = `${process.env.PERF_BASE_URL}/api/v1`;
const SECONDS = Number(process.argv[2] ?? 45);
const USERS = Number(process.argv[3] ?? 20);
const id = (kind, n) => `018f0000-a${kind}-7000-8000-${n.toString(16).padStart(12, "0")}`;
const samples = new Map();
const failures = new Map();

class Client {
  cookies = new Map();
  csrf = null;
  async call(name, method, path, body) {
    const headers = { Accept: "application/json", Cookie: [...this.cookies].map(([k, v]) => `${k}=${v}`).join("; ") };
    if (body) headers["Content-Type"] = "application/json";
    if (method !== "GET" && this.csrf) headers[this.csrf.headerName] = this.csrf.token;
    const started = performance.now();
    const response = await fetch(BASE + path, { method, headers, body: body && JSON.stringify(body) });
    const text = await response.text();
    const ms = performance.now() - started;
    for (const cookie of response.headers.getSetCookie()) {
      const [pair] = cookie.split(";");
      this.cookies.set(pair.slice(0, pair.indexOf("=")), pair.slice(pair.indexOf("=") + 1));
    }
    if (name) {
      if (!samples.has(name)) samples.set(name, []);
      samples.get(name).push(ms);
      if (!response.ok) failures.set(`${name} ${response.status}`, (failures.get(`${name} ${response.status}`) ?? 0) + 1);
    } else if (!response.ok) {
      throw new Error(`${method} ${path} -> ${response.status} ${text.slice(0, 200)}`);
    }
    return text ? JSON.parse(text).data : undefined;
  }
  async login(n) {
    this.csrf = await this.call(null, "GET", "/csrf-token");
    await this.call(null, "POST", "/sessions", { email: `perf-${n}@example.com`, password: process.env.PERF_PASSWORD });
    this.csrf = await this.call(null, "GET", "/csrf-token");
  }
}

const refresh = (c, scope, targetId) =>
  c.call("POST refreshes", "POST", "/market-data/refreshes", { scope, trigger: "PAGE_OPEN", ...(targetId && { targetId }) });

async function visit(c, n) {
  const account = id("005", n * 5 + Math.floor(Math.random() * 5));
  const portfolio = id("009", n);
  await refresh(c, "ASSETS");
  await c.call("GET /assets", "GET", "/assets");
  await c.call("GET /assets?view=INSTRUMENT", "GET", "/assets?view=INSTRUMENT");
  await refresh(c, "ACCOUNT", account);
  await c.call("GET /accounts", "GET", "/accounts");
  await c.call("GET /assets?accountId", "GET", `/assets?accountId=${account}`);
  const page = await c.call("GET /transactions?accountId", "GET", `/transactions?accountId=${account}&limit=20`);
  const all = await c.call("GET /transactions", "GET", "/transactions?limit=20");
  const cursor = (all ?? page)?.nextCursor;
  if (cursor) await c.call("GET /transactions (다음 쪽)", "GET", `/transactions?limit=20&cursor=${encodeURIComponent(cursor)}`);
  await c.call("GET /transactions?instrumentId", "GET", `/transactions?limit=20&instrumentId=${id("003", (n * 20) % 2000)}`);
  await refresh(c, "PORTFOLIO", portfolio);
  await c.call("GET /portfolios", "GET", "/portfolios");
  await c.call("GET /portfolios/{id}", "GET", `/portfolios/${portfolio}`);
  await c.call("GET /portfolios/{id}/allocations", "GET", `/portfolios/${portfolio}/allocations`);
  await c.call("GET /portfolios/{id}/snapshots", "GET", `/portfolios/${portfolio}/snapshots`);
  await c.call("GET /reports", "GET", "/reports");
  await c.call("GET /reports?tag", "GET", `/reports?tag=${id("00b", n * 5 + 1)}`);
  await c.call("GET /posts", "GET", "/posts");
  await c.call("GET /posts?instrumentId", "GET", `/posts?instrumentId=${id("003", 1)}`);
  await c.call("GET /posts?q", "GET", `/posts?q=${encodeURIComponent("글 1999")}`);
  await c.call("GET /instruments", "GET", `/instruments?q=${encodeURIComponent("P019")}`);
}

// 로그인은 준비 단계라 재지 않는다. 비밀번호 계산이 동시에 2건으로 묶여 있어 차례로 한다.
const clients = [];
for (let n = 0; n < USERS; n++) {
  const c = new Client();
  await c.login(n);
  clients.push(c);
}
const end = Date.now() + SECONDS * 1000;
const started = Date.now();
await Promise.all(clients.map(async (c, n) => { while (Date.now() < end) await visit(c, n); }));
const elapsed = (Date.now() - started) / 1000;

const at = (sorted, q) => sorted[Math.min(sorted.length - 1, Math.ceil(sorted.length * q) - 1)];
let total = 0;
console.log("| 요청 | 건수 | p50 ms | p95 ms | 최대 ms |\n|---|---:|---:|---:|---:|");
for (const [name, values] of [...samples].sort()) {
  values.sort((a, b) => a - b);
  total += values.length;
  console.log(`| \`${name}\` | ${values.length} | ${at(values, 0.5).toFixed(0)} | ${at(values, 0.95).toFixed(0)} | ${at(values, 1).toFixed(0)} |`);
}
const failed = [...failures.values()].reduce((a, b) => a + b, 0);
console.log(`\n${USERS}명, ${elapsed.toFixed(0)}초, ${total}건(${(total / elapsed).toFixed(0)}/초), 오류 ${failed}건(${((failed / total) * 100).toFixed(2)}%)`, Object.fromEntries(failures));
