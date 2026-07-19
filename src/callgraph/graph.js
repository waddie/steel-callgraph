// Force-directed renderer for the nrepl.hx call graph.
//
// No dependencies. A naive O(n^2) repulsion is fine at this node count and
// avoids a quadtree implementation that would be harder to read than the
// physics it accelerates.

const DATA = JSON.parse(document.getElementById("graph-data").textContent);
const canvas = document.getElementById("c");
const ctx = canvas.getContext("2d");

const N = DATA.nodes.length;
const EDGES = DATA.edges;
const MODULES = DATA.modules;

// ---- theme -----------------------------------------------------------------

let COLORS = {};

function readTheme() {
  const cs = getComputedStyle(document.querySelector(".viz-root"));
  const v = (n) => cs.getPropertyValue(n).trim();
  COLORS = {
    fn: v("--k-fn"),
    ffi: v("--k-ffi"),
    external: v("--k-external"),
    "struct-gen": v("--k-struct-gen"),
    edge: v("--edge"),
    flag: v("--flag"),
    text: v("--text-primary"),
    muted: v("--text-muted"),
    surface: v("--surface-1"),
  };
}

// ---- layout state ----------------------------------------------------------

const x = new Float64Array(N);
const y = new Float64Array(N);
const vx = new Float64Array(N);
const vy = new Float64Array(N);
const radius = new Float64Array(N);
const degree = new Int32Array(N);

let W = 0;
let H = 0;
let dpr = 1;

function resize() {
  dpr = window.devicePixelRatio || 1;
  W = canvas.clientWidth;
  H = canvas.clientHeight;
  canvas.width = Math.round(W * dpr);
  canvas.height = Math.round(H * dpr);
  updateAspect();
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
}

function seed() {
  // Start each module on its own ring position so clusters have somewhere to
  // form from, rather than untangling out of a uniform random cloud.
  const M = MODULES.length;
  for (let i = 0; i < N; i++) {
    const n = DATA.nodes[i];
    const a = (n.m / M) * Math.PI * 2;
    const spread = 60 + Math.random() * 90;
    x[i] = W / 2 + Math.cos(a) * (220 + spread) * (W / H);
    y[i] = H / 2 + Math.sin(a) * (220 + spread);
    radius[i] = 2.5 + Math.sqrt(n.i) * 1.9;
  }
  for (const [a, b] of EDGES) {
    degree[a]++;
    degree[b]++;
  }
}

// ---- forces ----------------------------------------------------------------

const REPULSION = 2400;
const SPRING = 0.0016;
const REST = 42;
const COHESION = 0.0022;
const CENTERING = 0.00035;
const DAMPING = 0.86;
const MAX_STEP = 12;

// Cooling. Repulsion never vanishes, so kinetic energy alone never reaches
// zero and the layout would jiggle forever. A decaying temperature scales
// each displacement, which converges and then stops the loop outright.
const ALPHA_DECAY = 0.99;
const ALPHA_MIN = 0.02;
let alpha = 1;

const modCx = new Float64Array(MODULES.length);
const modCy = new Float64Array(MODULES.length);
const modCount = new Int32Array(MODULES.length);

let aspectX = 1;
let aspectY = 1;

function updateAspect() {
  const r = W / Math.max(H, 1);
  aspectX = 1 / Math.sqrt(r);
  aspectY = Math.sqrt(r);
}

function tick() {
  // Module centroids, recomputed each tick so cohesion follows the layout.
  modCx.fill(0);
  modCy.fill(0);
  modCount.fill(0);
  for (let i = 0; i < N; i++) {
    const m = DATA.nodes[i].m;
    modCx[m] += x[i];
    modCy[m] += y[i];
    modCount[m]++;
  }
  for (let m = 0; m < MODULES.length; m++) {
    if (modCount[m]) {
      modCx[m] /= modCount[m];
      modCy[m] /= modCount[m];
    }
  }

  // Pairwise repulsion.
  for (let i = 0; i < N; i++) {
    let fx = 0;
    let fy = 0;
    const xi = x[i];
    const yi = y[i];
    for (let j = 0; j < N; j++) {
      if (i === j) continue;
      let dx = xi - x[j];
      let dy = yi - y[j];
      let d2 = dx * dx + dy * dy;
      if (d2 < 0.01) {
        dx = Math.random() - 0.5;
        dy = Math.random() - 0.5;
        d2 = 0.01;
      }
      if (d2 > 90000) continue; // ignore distant pairs, they contribute ~nothing
      const f = REPULSION / d2;
      const d = Math.sqrt(d2);
      fx += (dx / d) * f;
      fy += (dy / d) * f;
    }
    const m = DATA.nodes[i].m;
    fx += (modCx[m] - xi) * COHESION * modCount[m];
    fy += (modCy[m] - yi) * COHESION * modCount[m];
    // Centering is shaped to the viewport aspect: a weaker pull on the long
    // axis lets the layout spread into a landscape rather than settling into
    // a circle that wastes half the width.
    fx += (W / 2 - xi) * CENTERING * aspectX;
    fy += (H / 2 - yi) * CENTERING * aspectY;
    vx[i] = (vx[i] + fx) * DAMPING;
    vy[i] = (vy[i] + fy) * DAMPING;
  }

  // Springs along edges.
  for (let e = 0; e < EDGES.length; e++) {
    const a = EDGES[e][0];
    const b = EDGES[e][1];
    const dx = x[b] - x[a];
    const dy = y[b] - y[a];
    const d = Math.hypot(dx, dy) || 0.01;
    const f = (d - REST) * SPRING;
    const ux = (dx / d) * f;
    const uy = (dy / d) * f;
    vx[a] += ux;
    vy[a] += uy;
    vx[b] -= ux;
    vy[b] -= uy;
  }

  for (let i = 0; i < N; i++) {
    if (i === dragging || pinned[i]) continue;
    let sx = vx[i] * alpha;
    let sy = vy[i] * alpha;
    const s = Math.hypot(sx, sy);
    if (s > MAX_STEP) {
      sx = (sx / s) * MAX_STEP;
      sy = (sy / s) * MAX_STEP;
    }
    x[i] += sx;
    y[i] += sy;
  }
  alpha *= ALPHA_DECAY;
  return alpha;
}

// ---- view fitting ----------------------------------------------------------
//
// The simulation works in unbounded world coordinates, so the settled layout
// is whatever size it wants to be. Fit it into the viewport at draw time
// rather than tuning forces to land on a particular extent.

let view = { s: 1, tx: 0, ty: 0 };

function fitView() {
  let minX = Infinity,
    maxX = -Infinity,
    minY = Infinity,
    maxY = -Infinity;
  for (let i = 0; i < N; i++) {
    const r = radius[i] + 4;
    if (x[i] - r < minX) minX = x[i] - r;
    if (x[i] + r > maxX) maxX = x[i] + r;
    if (y[i] - r < minY) minY = y[i] - r;
    if (y[i] + r > maxY) maxY = y[i] + r;
  }
  const pad = 48;
  const bw = Math.max(maxX - minX, 1);
  const bh = Math.max(maxY - minY, 1);
  const s = Math.min((W - pad * 2) / bw, (H - pad * 2 - 40) / bh, 1.5);
  view = {
    s,
    tx: (W - bw * s) / 2 - minX * s,
    ty: (H + 40 - bh * s) / 2 - minY * s,
  };
}

// ---- drawing ---------------------------------------------------------------

const pinned = new Uint8Array(N);
let dragging = -1;

function nodeColor(i) {
  return COLORS[DATA.nodes[i].k] || COLORS.fn;
}

function draw() {
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, W, H);
  ctx.setTransform(
    dpr * view.s,
    0,
    0,
    dpr * view.s,
    dpr * view.tx,
    dpr * view.ty,
  );

  // Marks keep a constant on-screen weight regardless of the fit scale.
  const px = 1 / view.s;

  const ego = hover >= 0 ? neighbours[hover] : null;
  const inEgo = (i) => i === hover || (ego && ego.has(i));

  // Edges first, so nodes sit on top. When a node is hovered its ego network
  // is drawn at full strength and everything else recedes.
  ctx.lineWidth = px;
  for (let pass = 0; pass < 2; pass++) {
    ctx.setLineDash(pass === 0 ? [] : [3 * px, 3 * px]);
    for (const lit of [false, true]) {
      if (lit && !ego) continue;
      ctx.beginPath();
      let any = false;
      for (let e = 0; e < EDGES.length; e++) {
        if (EDGES[e][2] !== pass) continue;
        const a = EDGES[e][0];
        const b = EDGES[e][1];
        if (!visible[a] || !visible[b]) continue;
        const touches = ego && (a === hover || b === hover);
        if (!!touches !== lit) continue;
        ctx.moveTo(x[a], y[a]);
        ctx.lineTo(x[b], y[b]);
        any = true;
      }
      if (!any) continue;
      ctx.strokeStyle = lit ? COLORS.text : COLORS.edge;
      ctx.globalAlpha = ego ? (lit ? 0.75 : 0.08) : 0.5;
      ctx.stroke();
    }
  }
  ctx.setLineDash([]);
  ctx.globalAlpha = 1;

  // Nodes. Shape varies by kind as secondary encoding alongside hue.
  for (let i = 0; i < N; i++) {
    if (!visible[i]) continue;
    const n = DATA.nodes[i];
    const r = radius[i];
    const c = nodeColor(i);
    ctx.globalAlpha = ego ? (inEgo(i) ? 1 : 0.12) : 1;
    ctx.beginPath();
    if (n.k === "ffi") {
      ctx.rect(x[i] - r, y[i] - r, r * 2, r * 2);
      ctx.fillStyle = c;
      ctx.fill();
    } else if (n.k === "fn") {
      ctx.arc(x[i], y[i], r, 0, Math.PI * 2);
      ctx.fillStyle = c;
      ctx.fill();
    } else {
      ctx.arc(x[i], y[i], r, 0, Math.PI * 2);
      ctx.strokeStyle = c;
      ctx.lineWidth = 1.5 * px;
      ctx.stroke();
    }
    if (n.f.length) {
      ctx.beginPath();
      ctx.arc(x[i], y[i], r + 3 * px, 0, Math.PI * 2);
      ctx.strokeStyle = COLORS.flag;
      ctx.lineWidth = px;
      ctx.setLineDash([2 * px, 2 * px]);
      ctx.stroke();
      ctx.setLineDash([]);
    }
    if (pinned[i]) {
      ctx.beginPath();
      ctx.arc(x[i], y[i], r + 1.5 * px, 0, Math.PI * 2);
      ctx.strokeStyle = COLORS.text;
      ctx.lineWidth = px;
      ctx.stroke();
    }
  }
  ctx.globalAlpha = 1;

  // The hovered node gets its name directly on the canvas, so identity never
  // depends on reading the tooltip alone.
  if (hover >= 0) {
    ctx.font = "600 " + 12 * px + "px ui-sans-serif, system-ui, sans-serif";
    ctx.textAlign = "center";
    ctx.lineWidth = 3 * px;
    ctx.strokeStyle = COLORS.surface;
    const ly = y[hover] - radius[hover] - 6 * px;
    ctx.strokeText(DATA.nodes[hover].n, x[hover], ly);
    ctx.fillStyle = COLORS.text;
    ctx.fillText(DATA.nodes[hover].n, x[hover], ly);
  }

  // Direct module labels at cluster centroids, largest modules only, so
  // module identity is legible without spending hue on it.
  if (hover < 0) {
    // Centroids of currently visible nodes, so labels track filtering rather
    // than the frozen simulation state.
    const cx = new Float64Array(MODULES.length);
    const cy = new Float64Array(MODULES.length);
    const cn = new Int32Array(MODULES.length);
    for (let i = 0; i < N; i++) {
      if (!visible[i]) continue;
      const m = DATA.nodes[i].m;
      cx[m] += x[i];
      cy[m] += y[i];
      cn[m]++;
    }
    ctx.font = "600 " + 11 * px + "px ui-sans-serif, system-ui, sans-serif";
    ctx.textAlign = "center";
    const order = [...cn.keys()].sort((a, b) => cn[b] - cn[a]);
    for (const m of order.slice(0, 12)) {
      if (cn[m] < 2) continue;
      const label = MODULES[m].split("/").pop();
      ctx.lineWidth = 3 * px;
      ctx.strokeStyle = COLORS.surface;
      ctx.strokeText(label, cx[m] / cn[m], cy[m] / cn[m]);
      ctx.fillStyle = COLORS.text;
      ctx.fillText(label, cx[m] / cn[m], cy[m] / cn[m]);
    }
  }
}

// ---- interaction -----------------------------------------------------------

const neighbours = Array.from({ length: N }, () => new Set());
for (const [a, b] of EDGES) {
  neighbours[a].add(b);
  neighbours[b].add(a);
}

const visible = new Uint8Array(N).fill(1);
const modOn = new Uint8Array(MODULES.length).fill(1);
let showGen = true;
let query = "";
let hover = -1;

function recomputeVisible() {
  const q = query.trim().toLowerCase();
  for (let i = 0; i < N; i++) {
    const n = DATA.nodes[i];
    const kindOk = showGen || (n.k !== "struct-gen" && n.k !== "external");
    const nameOk = !q || n.n.toLowerCase().includes(q);
    visible[i] = modOn[n.m] && kindOk && nameOk ? 1 : 0;
  }
}

function screenToWorld(px, py) {
  return { wx: (px - view.tx) / view.s, wy: (py - view.ty) / view.s };
}

function nodeAt(px, py) {
  const { wx, wy } = screenToWorld(px, py);
  let best = -1;
  let bestD = Infinity;
  for (let i = 0; i < N; i++) {
    if (!visible[i]) continue;
    const d = Math.hypot(x[i] - wx, y[i] - wy);
    // Hit target is generously larger than the mark itself.
    const hit = Math.max(radius[i] + 4, 9 / view.s);
    if (d < hit && d < bestD) {
      bestD = d;
      best = i;
    }
  }
  return best;
}

const tip = document.getElementById("tip");

function showTip(i, px, py) {
  const n = DATA.nodes[i];
  const kindName = {
    fn: "repo function",
    ffi: "Rust FFI",
    external: "external cog",
    "struct-gen": "struct-generated",
  }[n.k];
  const flags = n.f.length
    ? '<div class="fl">' +
      n.f.map((f) => f.replace(/-/g, " ")).join(", ") +
      "</div>"
    : "";
  tip.innerHTML =
    '<div class="nm">' +
    n.n +
    "</div>" +
    '<div class="sub">' +
    MODULES[n.m] +
    (n.l ? ":" + n.l : "") +
    "</div>" +
    '<div class="sub">' +
    kindName +
    " &middot; " +
    n.i +
    " callers &middot; " +
    n.o +
    " calls</div>" +
    flags;
  tip.style.display = "block";
  const r = tip.getBoundingClientRect();
  tip.style.left = Math.min(px + 14, window.innerWidth - r.width - 8) + "px";
  tip.style.top = Math.min(py + 14, window.innerHeight - r.height - 8) + "px";
}

let pointerDown = false;
let moved = false;

canvas.addEventListener("pointermove", (ev) => {
  const px = ev.clientX;
  const py = ev.clientY;
  if (pointerDown && dragging >= 0) {
    moved = true;
    const { wx, wy } = screenToWorld(px, py);
    x[dragging] = wx;
    y[dragging] = wy;
    vx[dragging] = 0;
    vy[dragging] = 0;
    return;
  }
  const i = nodeAt(px, py);
  if (i !== hover) {
    hover = i;
    canvas.style.cursor = i >= 0 ? "pointer" : "default";
  }
  if (i >= 0) showTip(i, px, py);
  else tip.style.display = "none";
});

canvas.addEventListener("pointerdown", (ev) => {
  pointerDown = true;
  moved = false;
  const i = nodeAt(ev.clientX, ev.clientY);
  if (i >= 0) {
    dragging = i;
    canvas.setPointerCapture(ev.pointerId);
  }
});

canvas.addEventListener("pointerup", () => {
  if (dragging >= 0) {
    // A drag pins the node where it was dropped; a click without movement
    // releases an already-pinned node.
    if (moved) pinned[dragging] = 1;
    else pinned[dragging] = pinned[dragging] ? 0 : 1;
    if (!pinned[dragging]) reheat();
  }
  dragging = -1;
  pointerDown = false;
});

canvas.addEventListener("pointerleave", () => {
  tip.style.display = "none";
  hover = -1;
});

// Module list, doubling as the legend for spatial clustering.
const mods = document.getElementById("mods");
MODULES.forEach((m, i) => {
  const b = document.createElement("button");
  b.className = "mod";
  b.setAttribute("aria-pressed", "true");
  b.innerHTML =
    "<b>" +
    m.replace(/^cogs\/nrepl\//, "") +
    "</b><span>" +
    DATA.nodes.filter((n) => n.m === i).length +
    "</span>";
  b.addEventListener("click", () => {
    modOn[i] = modOn[i] ? 0 : 1;
    b.setAttribute("aria-pressed", modOn[i] ? "true" : "false");
    recomputeVisible();
  });
  mods.appendChild(b);
});

document.getElementById("q").addEventListener("input", (ev) => {
  query = ev.target.value;
  recomputeVisible();
});

document.getElementById("showGen").addEventListener("change", (ev) => {
  showGen = ev.target.checked;
  recomputeVisible();
});

document.getElementById("resetBtn").addEventListener("click", () => {
  pinned.fill(0);
  modOn.fill(1);
  query = "";
  document.getElementById("q").value = "";
  document
    .querySelectorAll(".mod")
    .forEach((b) => b.setAttribute("aria-pressed", "true"));
  recomputeVisible();
  seed();
  reheat();
});

// Table view. Required as relief for the light-mode palette slots that fall
// below 3:1 contrast, and useful in its own right.
const tableEl = document.getElementById("table");
const tableBtn = document.getElementById("tableBtn");
let tableBuilt = false;

function buildTable() {
  const rows = DATA.nodes
    .map((n, i) => ({ n, i }))
    .sort((a, b) => b.n.i - a.n.i || a.n.n.localeCompare(b.n.n))
    .map(
      ({ n }) =>
        "<tr><td>" +
        n.n +
        "</td><td>" +
        MODULES[n.m] +
        "</td><td>" +
        n.k +
        '</td><td class="num">' +
        (n.l || "") +
        '</td><td class="num">' +
        n.i +
        '</td><td class="num">' +
        n.o +
        "</td><td>" +
        n.f.join(", ") +
        "</td></tr>",
    )
    .join("");
  document.getElementById("tbody").innerHTML = rows;
  tableBuilt = true;
}

tableBtn.addEventListener("click", () => {
  const open = tableEl.style.display === "block";
  if (!open && !tableBuilt) buildTable();
  tableEl.style.display = open ? "none" : "block";
  tableBtn.setAttribute("aria-pressed", open ? "false" : "true");
});

// ---- loop ------------------------------------------------------------------

let settled = false;

function frame() {
  if (!settled) {
    if (tick() < ALPHA_MIN) settled = true;
    fitView();
  }
  draw();
  requestAnimationFrame(frame);
}

function reheat() {
  alpha = 1;
  settled = false;
}

function init() {
  readTheme();
  resize();
  seed();
  document.getElementById("counts").textContent =
    N +
    " functions  " +
    EDGES.length +
    " calls  " +
    MODULES.length +
    " modules";
  frame();
}

window.addEventListener("resize", () => {
  resize();
  reheat();
});
window
  .matchMedia("(prefers-color-scheme: dark)")
  .addEventListener("change", readTheme);

init();
