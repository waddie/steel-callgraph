(ns callgraph.project
  "Discovering what a Steel project contains, and where its root is.

  Everything downstream addresses files by a path relative to the project
  root. Nothing may depend on the process working directory: resolving a
  require against the CWD silently reclassifies every cross-module require as
  external, which produces a plausible but badly wrong graph."
  (:require [callgraph.reader :as reader]
            [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(def default-config
  {;; Directories and path fragments never scanned. Build output, vendored
   ;; code, scratch work, and this tool's own fixtures.
   :exclude       [".git/" "target/" "node_modules/" ".steel/" ".jj/"
                   "progress-docs/" "test-files/" "/fixtures/"]
   ;; cog.scm is a package manifest rather than program source. Its defines
   ;; are metadata (package-name, version, dependencies) and would
   ;; otherwise appear as functions.
   :exclude-files ["cog.scm"]
   ;; Where external cogs are installed. Read to resolve imported names.
   :cogs-root     nil
   ;; Functions whose registered closures are invoked by an event loop
   ;; rather than by any caller in the project. Helix projects use the
   ;; first; other. Steel projects can add their own or leave it, since a
   ;; prefix that never matches costs nothing.
   :callback-prefixes ["enqueue-thread-local-callback"]
   :out           nil
   :title         nil})

(defn- read-config-file
  "Optional .callgraph.edn in the project root, merged over the defaults."
  [root]
  (let [f (io/file root ".callgraph.edn")]
    (when (.isFile f) (edn/read-string (slurp f)))))

(defn package-name
  "The package-name a Forge cog.scm declares, if there is one.

  Parsed with our own reader rather than a regex, since cog.scm is Scheme and
  we already have a reader for it."
  [root]
  (let [f (io/file root "cog.scm")]
    (when (.isFile f)
      (->> (reader/read-forms (slurp f))
           (keep (fn [form]
                   (when (and (vector? form)
                              (= 'define (first form))
                              (= 'package-name (second form)))
                     ;; (define package-name 'paredit.hx) reads the value
                     ;; as
                     ;; [quote paredit.hx].
                     (let [v (nth form 2 nil)]
                       (str (if (and (vector? v) (= 'quote (first v)))
                              (second v)
                              v))))))
           first))))

(defn- excluded?
  [{:keys [exclude exclude-files]} rel]
  (or (some #(str/includes? rel %) exclude)
      (some #(= rel %) exclude-files)
      (some #(str/ends-with? rel (str "/" %)) exclude-files)))

(defn scm-files
  "Project-root-relative paths of every Scheme source file, sorted."
  [root config]
  (->> (file-seq (io/file root))
       (filter #(.isFile %))
       (map #(str/replace (.getPath %) (str (.getPath (io/file root)) "/") ""))
       (filter #(str/ends-with? % ".scm"))
       (remove #(excluded? config %))
       sort
       vec))

(defn resolve-project
  "Build the effective configuration for a project directory."
  [dir overrides]
  (let [root   (.getCanonicalFile (io/file (or dir ".")))
        config (merge default-config (read-config-file root) overrides)
        title  (or (:title config) (package-name root) (.getName root))]
    (assoc config
           :root root
           :title title
           :cogs-root (or (:cogs-root config)
                          (str (System/getProperty "user.home") "/.steel/cogs"))
           :out (or (:out config) "callgraph.html")
           :files (scm-files root config))))
