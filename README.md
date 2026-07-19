# callgraph

Function call graph for Steel Scheme projects. Extracts every function and every
call between them, and renders one self-contained interactive HTML page.

```sh
bb callgraph                        # current directory
bb callgraph ~/source/paredit.hx    # any Steel project
bb callgraph . --strict             # exit non-zero if resolution is unsound
```

Output defaults to `callgraph.html` in the project root. No server needed, no
external assets, no network access at render time.

## Options

```
  -o, --out PATH   Output HTML path (default: callgraph.html in the project)
      --edn PATH   Also write the intermediate graph as EDN
      --strict     Exit non-zero if resolution is unsound
  -h, --help
```

A project may carry a `.callgraph.edn` in its root:

```clojure
{:exclude ["vendor/" "scratch/"]     ; path fragments never scanned
 :exclude-files ["cog.scm"]          ; filenames never scanned
 :cogs-root "/opt/steel/cogs"        ; where external cogs are installed
 :callback-prefixes ["on-event"]     ; functions invoked by an event loop
 :out "docs/callgraph.html"
 :title "My Project"}
```

Defaults cover the common cases: `.git/`, `target/`, `node_modules/`,
`progress-docs/` and `test-files/` are skipped, and `cog.scm` is treated as a
package manifest rather than source. The title comes from `package-name` in
`cog.scm` when present, otherwise the directory name.

## Trusting the output

A call graph fails silently. Bad resolution does not crash, it produces a
plausible-looking graph that is wrong. Two checks run on every invocation, and
`--strict` turns either into a non-zero exit:

**`resolution: 0 project names dropped`** — no name the project defines was
mistaken for a builtin. Anything here means a require was misparsed or a provide
missed.

**`NOT SCANNED`** — a required module exists on disk but was excluded from the
scan, usually an over-broad `:exclude`. This is the more dangerous failure: every
name that module provides silently resolves to nothing, and the resolution check
cannot see it, because those definitions were never collected in the first place.

The `top dropped` line lists the most frequent unresolved symbols. They should
all be Steel builtins and special forms (`if`, `cond`, `car`, `string-append`).

Verified against nrepl.hx (45 files, 408 nodes), paredit.hx (19 files, 122
nodes) and nrepl-steel (17 files, 106 nodes), all clean under `--strict`.

## What is in the graph

Nodes are top-level `(define (name args) ...)` functions, the bindings Steel
generates for each `struct` (constructor, predicate, accessors), names imported
across `#%require-dylib` into Rust, and functions provided by external cogs.

Nested defines are not nodes; their calls are attributed to the enclosing
top-level function.

Edges are either **calls** (a symbol in head position, drawn solid) or
**references** (a symbol in argument position, drawn dashed: a function passed as
a value). References matter more than they sound: they are what recovers vtable
bindings in constructors and procedure registries built with `hash-insert`. A
call-only extractor loses both silently.

Colour encodes node kind, not module, because a project with forty-six modules
cannot have forty-six distinguishable hues. Module identity is carried by spatial
clustering, direct labels, and the module list. Shape varies with kind too, so
the encoding never rests on colour alone.

## What it cannot show

Three forms of indirection are unresolvable statically. Nodes involved carry a
dashed red ring so the gap is visible rather than absent:

- **Vtable dispatch** — calling a closure held in a struct field. The real target
  is chosen at runtime.
- **`eval` sites** — evaluating data.
- **Event-loop callbacks** — closures invoked by a host such as Helix, with no
  caller inside the project. Configure `:callback-prefixes` to detect these; the
  default is empty, so non-Helix projects see nothing spurious.

## Dialect support

Steel specifically. The require forms (`require`, `require-builtin`,
`#%require-dylib`, `only-in`, `prefix-in`), the `provide` model, and Steel's
exact `struct` code generation are all assumed.

The scope tracker handles `define`, `lambda`, `let`, `let*`, `letrec` and named
`let`. Code relying on other binding forms, or on `define-syntax` macros that
introduce bindings, will not crash: it will produce false edges. That is the
failure mode to watch for when pointing this at unfamiliar code.

R7RS `define-record-type` and Guile-style `define-module` are not recognised.

## Structure

| File                        | Role                                                      |
| --------------------------- | --------------------------------------------------------- |
| `src/callgraph/reader.clj`  | Tolerant s-expression reader                              |
| `src/callgraph/project.clj` | Config discovery, source enumeration, root-relative paths |
| `src/callgraph/collect.clj` | Provides, defines, structs, require table                 |
| `src/callgraph/walk.clj`    | Scope-aware body walk                                     |
| `src/callgraph/graph.clj`   | Resolution, nodes, edges, flags, diagnostics              |
| `src/callgraph/render.clj`  | Graph to self-contained HTML                              |
| `src/callgraph/graph.js`    | Force simulation, drawing, interaction                    |
| `src/callgraph/main.clj`    | CLI                                                       |

Every path is resolved against the project root. Nothing may depend on the
process working directory: resolving requires against the CWD reclassifies every
cross-module require as external, which is exactly the silent-wrongness this tool
is built to avoid.

```sh
bb test
```
