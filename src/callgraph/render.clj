(ns callgraph.render
  "Graph data to a self-contained interactive HTML page.

  Knows nothing about Scheme. Consumes the map produced by callgraph.graph/build.

  Colour encodes node kind and uses the first four slots of the validated
  categorical palette, which are the ones that clear the all-pairs gate. A
  node-link graph is an all-pairs form, since any node can end up beside any
  other. Module identity is carried by spatial clustering and direct labels
  rather than by hue, because 46 modules cannot be encoded as 46 distinct
  colours. Node shape varies per kind as secondary encoding, which is required
  because the dark-mode yellow/green pair sits in the 6-8 CVD floor band."
  (:require [cheshire.core :as json]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def ^:private kind-order [:fn :ffi :external :struct-gen])

(def ^:private kind-labels
  {:external   "External cog"
   :ffi        "Rust FFI"
   :fn         "Repo function"
   :struct-gen "Struct-generated"})

(defn- payload
  "Index-based node and edge arrays, which keep the inlined JSON small and let
  the simulation address nodes by integer."
  [{:keys [nodes edges modules dropped]}]
  (let [ordered (vec (sort-by :id nodes))
        idx     (into {} (map-indexed (fn [i n] [(:id n) i])) ordered)
        mods    (vec (sort (distinct (map :module ordered))))
        mod-idx (into {} (map-indexed (fn [i m] [m i])) mods)]
    {:counts  (into {} (map (juxt :key :count)) modules)
     :dropped (mapv :name (take 40 dropped))
     :edges   (into []
                    (keep (fn [e]
                            (let [a (idx (:from e))
                                  b (idx (:to e))]
                              (when (and a b (not= a b))
                                [a b (if (= :call (:type e)) 0 1)]))))
                    edges)
     :modules mods
     :nodes   (mapv (fn [n]
                      {:f (mapv name (sort (:flags n)))
                       :i (:fan-in n)
                       :k (name (:kind n))
                       :l (:line n)
                       :m (get mod-idx (:module n))
                       :n (:name n)
                       :o (:fan-out n)})
                    ordered)}))

(def ^:private css
  "
:root { color-scheme: light dark; }
* { box-sizing: border-box; }
body {
  margin: 0;
  font: 13px/1.5 ui-sans-serif, system-ui, -apple-system, 'Segoe UI', sans-serif;
  background: var(--surface-1);
  color: var(--text-primary);
}
.viz-root {
  color-scheme: light;
  --surface-1: #fcfcfb;
  --surface-2: #f2f2ef;
  --text-primary: #0b0b0b;
  --text-secondary: #52514e;
  --text-muted: #85847d;
  --hairline: #d9d8d2;
  --k-fn: #2a78d6;
  --k-ffi: #008300;
  --k-external: #e87ba4;
  --k-struct-gen: #eda100;
  --edge: #b4b3ac;
  --flag: #e34948;
}
@media (prefers-color-scheme: dark) {
  :root:where(:not([data-theme='light'])) .viz-root {
    color-scheme: dark;
    --surface-1: #1a1a19;
    --surface-2: #242423;
    --text-primary: #ffffff;
    --text-secondary: #c3c2b7;
    --text-muted: #8a8980;
    --hairline: #3a3a37;
    --k-fn: #3987e5;
    --k-ffi: #008300;
    --k-external: #d55181;
    --k-struct-gen: #c98500;
    --edge: #4a4a46;
    --flag: #e66767;
  }
}
:root[data-theme='dark'] .viz-root {
  color-scheme: dark;
  --surface-1: #1a1a19;
  --surface-2: #242423;
  --text-primary: #ffffff;
  --text-secondary: #c3c2b7;
  --text-muted: #8a8980;
  --hairline: #3a3a37;
  --k-fn: #3987e5;
  --k-ffi: #008300;
  --k-external: #d55181;
  --k-struct-gen: #c98500;
  --edge: #4a4a46;
  --flag: #e66767;
}
.viz-root { background: var(--surface-1); min-height: 100vh; }
canvas { display: block; width: 100%; height: 100%; }
#stage { position: fixed; inset: 0; }
header {
  position: fixed; top: 0; left: 0; right: 0; z-index: 3;
  display: flex; gap: 16px; align-items: baseline; flex-wrap: wrap;
  padding: 10px 14px;
  background: color-mix(in srgb, var(--surface-1) 88%, transparent);
  border-bottom: 1px solid var(--hairline);
  backdrop-filter: blur(8px);
}
h1 { font-size: 13px; font-weight: 600; margin: 0; letter-spacing: .01em; }
.meta { color: var(--text-secondary); font-variant-numeric: tabular-nums; }
.legend { display: flex; gap: 14px; flex-wrap: wrap; align-items: center; }
.key { display: inline-flex; gap: 6px; align-items: center; color: var(--text-secondary); }
.swatch { width: 11px; height: 11px; flex: none; }
.swatch.fn { border-radius: 50%; background: var(--k-fn); }
.swatch.ffi { background: var(--k-ffi); }
.swatch.external { border-radius: 50%; border: 2px solid var(--k-external); }
.swatch.struct-gen { border-radius: 50%; border: 2px solid var(--k-struct-gen); }
.swatch.flag { border-radius: 50%; border: 2px dashed var(--flag); }
.note { color: var(--text-muted); }
.controls { display: flex; gap: 10px; align-items: center; margin-left: auto; }
input[type=search], button {
  font: inherit; color: var(--text-primary);
  background: var(--surface-2);
  border: 1px solid var(--hairline); border-radius: 6px;
  padding: 4px 8px;
}
input[type=search] { width: 190px; }
button { cursor: pointer; }
button[aria-pressed=true] { border-color: var(--k-fn); color: var(--k-fn); }
label.chk { display: inline-flex; gap: 5px; align-items: center; color: var(--text-secondary); cursor: pointer; }
#panel {
  position: fixed; top: 52px; left: 0; bottom: 0; width: 210px; z-index: 2;
  overflow-y: auto; padding: 10px 12px 40px;
  border-right: 1px solid var(--hairline);
  background: color-mix(in srgb, var(--surface-1) 92%, transparent);
}
#panel h2 { font-size: 11px; text-transform: uppercase; letter-spacing: .06em;
  color: var(--text-muted); margin: 0 0 8px; font-weight: 600; }
.mod {
  display: flex; justify-content: space-between; gap: 8px; width: 100%;
  padding: 2px 4px; border: 0; background: none; border-radius: 4px;
  color: var(--text-secondary); text-align: left; font-variant-numeric: tabular-nums;
}
.mod:hover { background: var(--surface-2); }
.mod[aria-pressed=false] { color: var(--text-muted); opacity: .45; }
.mod b { font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
#tip {
  position: fixed; z-index: 5; pointer-events: none; display: none;
  max-width: 320px; padding: 7px 9px; border-radius: 7px;
  background: var(--surface-2); border: 1px solid var(--hairline);
  box-shadow: 0 6px 20px rgba(0,0,0,.18);
}
#tip .nm { font-weight: 600; }
#tip .sub { color: var(--text-secondary); }
#tip .fl { color: var(--flag); }
#table {
  position: fixed; inset: 52px 0 0 210px; z-index: 4; display: none;
  overflow: auto; background: var(--surface-1); padding: 14px 18px 60px;
}
table { border-collapse: collapse; width: 100%; font-variant-numeric: tabular-nums; }
th, td { text-align: left; padding: 4px 10px 4px 0; border-bottom: 1px solid var(--hairline); }
th { position: sticky; top: 0; background: var(--surface-1); color: var(--text-muted);
  font-size: 11px; text-transform: uppercase; letter-spacing: .05em; }
td.num { text-align: right; }
@media (max-width: 820px) {
  #panel { display: none; }
  #table { left: 0; }
}
</style>")

(defn- html
  [data title]
  (str
   "<title>"
   title
   " call graph</title>\n"
   "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
   "<style>"
   css
   "\n"
   "<div class=\"viz-root\">\n"
   "<header>\n"
   "  <h1>"
   title
   " call graph</h1>\n"
   "  <span class=\"meta\" id=\"counts\"></span>\n"
   "  <span class=\"legend\">"
   (str/join ""
             (for [k kind-order]
               (str "<span class=\"key\"><span class=\"swatch "
                    (name k)
                    "\"></span>"
                    (kind-labels k)
                    "</span>")))
   "<span class=\"key\"><span class=\"swatch flag\"></span>Runtime indirection</span>"
   "</span>\n"
   "  <span class=\"note\">solid = call &middot; dashed = reference</span>\n"
   "  <span class=\"controls\">\n"
   "    <input type=\"search\" id=\"q\" placeholder=\"Filter by name\" aria-label=\"Filter functions by name\">\n"
   "    <label class=\"chk\"><input type=\"checkbox\" id=\"showGen\" checked>Generated &amp; external</label>\n"
   "    <button id=\"tableBtn\" aria-pressed=\"false\">Table</button>\n"
   "    <button id=\"resetBtn\">Reset</button>\n"
   "  </span>\n"
   "</header>\n"
   "<div id=\"stage\"><canvas id=\"c\"></canvas></div>\n"
   "<aside id=\"panel\"><h2>Modules</h2><div id=\"mods\"></div></aside>\n"
   "<div id=\"tip\" role=\"status\"></div>\n"
   "<div id=\"table\">\n"
   "  <table><thead><tr>\n"
   "    <th>Function</th><th>Module</th><th>Kind</th>\n"
   "    <th class=\"num\">Line</th><th class=\"num\">Callers</th><th class=\"num\">Calls</th><th>Indirection</th>\n"
   "  </tr></thead><tbody id=\"tbody\"></tbody></table>\n"
   "</div>\n"
   "</div>\n"
   "<script type=\"application/json\" id=\"graph-data\">"
   (json/generate-string data)
   "</script>\n"
   "<script>\n"
   (slurp (io/resource "callgraph/graph.js"))
   "\n</script>\n"))

(defn write!
  "Render a graph to a self-contained HTML file."
  ([graph out-path] (write! graph out-path "Steel project"))
  ([graph out-path title] (spit out-path (html (payload graph) title))))
