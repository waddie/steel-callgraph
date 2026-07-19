(ns callgraph.main
  "CLI entry point."
  (:require [callgraph.collect :as collect]
            [callgraph.graph :as graph]
            [callgraph.project :as project]
            [callgraph.render :as render]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def ^:private usage
  "callgraph - function call graph for Steel Scheme projects

Usage: bb callgraph [project-dir] [options]

  project-dir      Defaults to the current directory.

Options:
  -o, --out PATH   Output HTML path (default: callgraph.html in the project)
      --edn PATH   Also write the intermediate graph as EDN
      --strict     Exit non-zero if any project-defined name fails to resolve
  -h, --help       Show this message

A project may also carry a .callgraph.edn with :exclude, :exclude-files,
:cogs-root, :callback-prefixes, :out or :title.")

(defn- parse-args
  [args]
  (loop [[a & more] args
         opts       {}
         positional []]
    (cond (nil? a) (assoc opts :dir (first positional))
          (#{"-h" "--help"} a) (assoc opts :help true)
          (#{"-o" "--out"} a)
          (recur (rest more) (assoc opts :out (first more)) positional)
          (= "--edn" a)
          (recur (rest more) (assoc opts :edn (first more)) positional)
          (= "--strict" a) (recur more (assoc opts :strict true) positional)
          (str/starts-with? a "-")
          (assoc opts :error (str "unknown option: " a))
          :else (recur more opts (conj positional a)))))

(defn -main
  [& args]
  (let [{:as   opts
         :keys [dir help error strict edn]}
        (parse-args args)]
    (cond
      help (println usage)
      error (do (println error) (println) (println usage) (System/exit 2))
      :else
      (let [cfg   (project/resolve-project
                   dir
                   (into {} (filter val (select-keys opts [:out]))))
            root  (:root cfg)
            files (mapv
                   (fn [rel]
                     (collect/collect-file root rel (slurp (io/file root rel))))
                   (:files cfg))]
        (when (empty? files)
          (println "No .scm files found under" (str root))
          (System/exit 1))
        (let [g       (graph/build files cfg)
              missed  (graph/misses g files)
              skipped (graph/unscanned files)
              out     (let [o (io/file (:out cfg))]
                        (if (.isAbsolute o) o (io/file root (:out cfg))))]
          (io/make-parents out)
          (render/write! g (str out) (:title cfg))
          (when edn (io/make-parents (io/file edn)) (spit edn (pr-str g)))
          (println (format "%s: %d files, %d nodes, %d edges"
                           (:title cfg)
                           (count files)
                           (count (:nodes g))
                           (count (:edges g))))
          (println "wrote" (str out))
          (println "top dropped:"
                   (->> g
                        :dropped
                        (take 12)
                        (map :name)
                        (str/join " ")))
          (when (seq skipped)
            (println)
            (println
             (format
              "NOT SCANNED: %d required module(s) exist but were excluded."
              (count skipped)))
            (println
             "Every name they provide resolves to nothing. Check :exclude for:")
            (doseq [s (take 10 skipped)]
              (println
               (format "  %s  (required by %s)" (:target s) (:from s)))))
          (if (seq missed)
            (do (println)
                (println
                 (format
                  "RESOLUTION: %d project-defined name(s) dropped as builtins."
                  (count missed)))
                (println "The graph is wrong. Names:"
                         (->> missed
                              (take 15)
                              (map :name)
                              (str/join " "))))
            (println "resolution: 0 project names dropped"))
          (when (and strict (or (seq missed) (seq skipped)))
            (System/exit 1)))))))
