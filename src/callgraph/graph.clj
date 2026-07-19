(ns callgraph.graph
  "Resolve call sites against require tables and assemble nodes and edges."
  (:require [callgraph.collect :as collect]
            [callgraph.walk :as walk]
            [clojure.string :as str]))

(defn node-id [module name] (str module "::" name))

(def ^:private external-provides
  "Provides of an external cog, read from the configured cogs root when it is
  installed. Returns nil when the cog is absent. Memoised, since the same cog
  is required by many modules."
  (memoize (fn [cogs-root spec]
             (let [f (java.io.File. (str cogs-root "/" spec))]
               (when (.isFile f)
                 (:provides (collect/collect-file (str f) (slurp f))))))))

(defn- own-names
  "Every name a file defines, including struct-generated ones."
  [file]
  (merge (into {}
               (for [d     (:defs file)
                     :when (:fn? d)]
                 [(:name d)
                  {:kind   :fn
                   :line   (:line d)
                   :module (:module file)
                   :name   (:name d)}]))
         (into {}
               (for [s (:structs file)
                     b (collect/struct-bindings s)]
                 [(:name b)
                  {:kind   :struct-gen
                   :line   (:line b)
                   :module (:module file)
                   :name   (:name b)}]))))

(defn- import-table
  "name -> node descriptor for everything a file imports."
  [file by-module cogs-root]
  (reduce (fn [acc {:keys [kind spec target only prefix]}]
            (let [visible    (case kind
                               :file (:provides (get by-module target) #{})
                               :external (or (external-provides cogs-root spec)
                                             #{})
                               :dylib (or only #{})
                               #{})
                  visible    (if (and only (not= kind :dylib))
                               (filter only visible)
                               visible)
                  descriptor (fn [n]
                               (case kind
                                 :file {:kind   :fn
                                        :module target
                                        :name   n}
                                 :dylib {:kind   :ffi
                                         :module "ffi"
                                         :name   n}
                                 {:kind   :external
                                  :module (str "external:" spec)
                                  :name   n}))]
              (into acc
                    (for [n visible]
                      [(str prefix n) (descriptor n)]))))
          {}
          (:requires file)))

(defn- resolve-name
  "Descriptor for sym inside a file, or nil if it is a builtin."
  [sym own imports]
  (or (get own sym) (get imports sym)))

(defn- flags-for
  "Marks for indirection that static resolution cannot follow.

  :dispatcher     calls a closure held in a struct field, so the real target
                  is chosen at runtime (the adapter vtable)
  :eval-site      calls eval on data
  :event-callback registers a closure with an event loop, so it is invoked
                  from outside the project entirely

  Runs on occurrences before builtin dropping, so `eval` is still visible
  even though it resolves to no node."
  [file occs callback-prefixes]
  (let [called (into #{} (map :name) occs)
        struct-accessors (into #{}
                               (for [s (:structs file)
                                     f (:fields s)]
                                 (str (:name s) "-" f)))]
    (cond-> #{}
      (contains? called "eval") (conj :eval-site)
      (some struct-accessors called) (conj :dispatcher)
      (some (fn [n] (some #(str/starts-with? n %) callback-prefixes)) called)
      (conj :event-callback))))

(defn build
  "Nodes and edges for a set of collected files.

  `config` supplies :cogs-root and :callback-prefixes; both have defaults so
  that tests and ad-hoc calls can pass a single argument."
  ([files] (build files {}))
  ([files config]
   (let [{:keys [cogs-root callback-prefixes]}
         (merge {:callback-prefixes []
                 :cogs-root         (str (System/getProperty "user.home")
                                         "/.steel/cogs")}
                config)
         by-module (into {} (map (juxt :module identity)) files)
         dropped (volatile! {})
         node-index (volatile! {})
         add-node! (fn [{:keys [module name kind line flags]}]
                     (let [id (node-id module name)]
                       (vswap! node-index
                               update
                               id
                               (fn [existing]
                                 (-> (or existing
                                         {:flags  #{}
                                          :id     id
                                          :kind   kind
                                          :line   line
                                          :module module
                                          :name   name})
                                     (update :flags into (or flags #{})))))
                       id))
         edges
         (into
          []
          (comp cat (remove nil?) (distinct))
          (for [file files
                :let [own     (own-names file)
                      imports (import-table file by-module cogs-root)]]
            (for [d     (:defs file)
                  :when (:fn? d)
                  :let  [occs (walk/occurrences (:params d) (:body d))
                         from (add-node!
                               {:flags  (flags-for file occs callback-prefixes)
                                :kind   :fn
                                :line   (:line d)
                                :module (:module file)
                                :name   (:name d)})]
                  occ   occs]
              (if-let [target (resolve-name (:name occ) own imports)]
                {:from from
                 :to   (add-node! target)
                 :type (:type occ)}
                (do (vswap! dropped update (:name occ) (fnil inc 0)) nil)))))
         fan-out (frequencies (map :from edges))
         fan-in (frequencies (map :to edges))]
     {:dropped (->> @dropped
                    (map (fn [[n c]]
                           {:count c
                            :name  n}))
                    (sort-by (comp - :count))
                    vec)
      :edges   edges
      :modules (mapv (fn [f]
                       {:count (count (filter :fn? (:defs f)))
                        :key   (:module f)
                        :label (last (str/split (:module f) #"/"))})
                     files)
      :nodes   (mapv (fn [[id n]]
                       (assoc n
                              :fan-in (get fan-in id 0)
                              :fan-out (get fan-out id 0)))
                     @node-index)})))

(defn unscanned
  "Requires pointing at a real file in the project that was never collected.

  Almost always an over-broad :exclude, or a source directory left out. The
  failure is silent and severe: every name that module provides resolves to
  nothing, so `misses` cannot see it either, since the definitions were never
  collected in the first place."
  [files]
  (let [known (into #{} (map :module) files)]
    (->> (for [f     files
               r     (:requires f)
               :when (and (= :file (:kind r))
                          (not (contains? known (:target r))))]
           {:from   (:module f)
            :target (:target r)})
         distinct
         vec)))

(defn misses
  "Names dropped as builtins that the project actually defines.

  This is the tool's own correctness signal. Resolution is sound only when it
  is empty: anything here means a require was misparsed or a provide missed,
  and the graph will look plausible while being wrong."
  [graph files]
  (let [defined   (into #{}
                        (for [f     files
                              d     (:defs f)
                              :when (:fn? d)]
                          (:name d)))
        generated (into #{}
                        (for [f files
                              s (:structs f)
                              b (collect/struct-bindings s)]
                          (:name b)))
        all       (into defined generated)]
    (filterv #(contains? all (:name %)) (:dropped graph))))
