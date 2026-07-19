(ns callgraph.collect
  "Per-file facts extracted from parsed Steel source."
  (:require [callgraph.reader :as reader]
            [clojure.java.io :as io]
            [clojure.string :as str]))

(defn- head [form] (when (and (vector? form) (seq form)) (first form)))

(defn- form-line [src form] (reader/line-at src (:idx (meta form) 0)))

(defn- param-names
  "Parameter symbols from a lambda list, dropping the variadic dot."
  [lambda-list]
  (into []
        (comp (filter symbol?) (map str) (remove #(= "." %)))
        (rest lambda-list)))

(defn- define->def
  "(define (name args) body...) or (define name value)."
  [src form]
  (let [target (second form)]
    (cond (and (vector? target) (symbol? (first target)))
          {:body   (vec (drop 2 form))
           :fn?    true
           :line   (form-line src form)
           :name   (str (first target))
           :params (param-names target)}
          (symbol? target) {:body   (vec (drop 2 form))
                            :fn?    false
                            :line   (form-line src form)
                            :name   (str target)
                            :params []}
          :else nil)))

(defn- struct->struct
  "(struct name (field ...) #:transparent)."
  [src form]
  (let [fields (nth form 2 [])]
    (when (symbol? (second form))
      {:fields (into [] (comp (filter symbol?) (map str)) fields)
       :line   (form-line src form)
       :name   (str (second form))})))

(defn struct-bindings
  "Names Steel generates for a struct: constructor, predicate, accessors.
  This codebase uses no struct mutators, so none are synthesised."
  [{:keys [name fields line]}]
  (concat [{:kind   :struct-gen
            :line   line
            :name   name
            :origin name}
           {:kind   :struct-gen
            :line   line
            :name   (str name "?")
            :origin name}]
          (for [f fields]
            {:kind   :struct-gen
             :line   line
             :name   (str name "-" f)
             :origin name})))

(defn module-key
  "Repo-relative path minus the .scm extension."
  [path]
  (-> path
      (str/replace #"^\./" "")
      (str/replace #"\.scm$" "")))

(defn- normalise-path
  "Collapse . and .. segments in a slash-separated path."
  [path]
  (let [segs (remove #{"" "."} (str/split path #"/"))]
    (str/join "/"
              (reduce (fn [acc s]
                        (if (and (= ".." s) (seq acc) (not= ".." (peek acc)))
                          (pop acc)
                          (conj acc s)))
                      []
                      segs))))

(defn resolve-require-path
  "Module key for a require spec, resolved relative to the requiring file's
  directory. Returns nil for specs that are not repo-relative .scm paths."
  [requiring-path spec]
  (when (str/ends-with? spec ".scm")
    (let [clean  (str/replace requiring-path #"^\./" "")
          i      (str/last-index-of clean "/")
          dir    (if i (subs clean 0 i) "")
          joined (if (str/blank? dir) spec (str dir "/" spec))
          key    (module-key (normalise-path joined))]
      (when-not (str/starts-with? key "..") key))))

(defn- names->set [forms] (into #{} (comp (filter symbol?) (map str)) forms))

(defn- unwrap-require
  "Peel (prefix-in p ...) and only-in wrappers.

  only-in has two shapes. Under `require` it names a target first:
  (only-in \"other.scm\" alpha beta). Under `#%require-dylib` there is no
  target, every element is an imported name: (only-in connect close).
  Returns {:spec ... :only #{} :prefix \"...\"} with the innermost payload."
  [form]
  (loop [f      form
         prefix nil
         only   nil]
    (cond (and (vector? f) (= 'prefix-in (first f)))
          (recur (nth f 2 nil) (str (second f)) only)
          (and (vector? f) (= 'only-in (first f)) (string? (second f)))
          (recur (second f) prefix (names->set (drop 2 f)))
          (and (vector? f) (= 'only-in (first f))) {:only   (names->set (rest
                                                                         f))
                                                    :prefix prefix
                                                    :spec   nil}
          :else {:only   only
                 :prefix prefix
                 :spec   (if (string? f) f (str f))})))

(defn- require->entry
  [root requiring-path form]
  (let [{:keys [spec only prefix]} (unwrap-require (second form))]
    (case (str (first form))
      "require"
      (let [target  (resolve-require-path requiring-path spec)
            ;; Resolved against the project root, never the process working
            ;; directory. Getting this wrong reclassifies every
            ;; cross-module require as external and quietly halves the
            ;; graph.
            exists? (and target
                         (.isFile (java.io.File.
                                   (str (io/file root (str target ".scm"))))))]
        {:kind   (if exists? :file :external)
         :only   only
         :prefix prefix
         :spec   spec
         :target (when exists? target)})
      "require-builtin" {:kind   :builtin
                         :only   only
                         :prefix prefix
                         :spec   spec
                         :target nil}
      "#%require-dylib" (let [inner (unwrap-require (nth form 2 nil))]
                          {:kind   :dylib
                           :only   (:only inner)
                           :prefix (:prefix inner)
                           :spec   spec
                           :target nil})
      nil)))

(def ^:private require-heads
  #{'require 'require-builtin (symbol "#%require-dylib")})

(defn collect-file
  "Facts about one source file.

  `path` is relative to the project root; `root` is where require targets are
  resolved from, defaulting to the working directory for callers that have
  already arranged for those to coincide."
  ([path src] (collect-file "." path src))
  ([root path src]
   (let [forms (reader/read-forms src)]
     {:defs     (into []
                      (keep #(when (= 'define (head %)) (define->def src %)))
                      forms)
      :module   (module-key path)
      :path     path
      :provides (into #{}
                      (comp (filter #(= 'provide (head %)))
                            (mapcat rest)
                            (filter symbol?)
                            (map str))
                      forms)
      :requires (into []
                      (keep #(when (require-heads (head %))
                               (require->entry root path %)))
                      forms)
      :structs  (into []
                      (keep #(when (= 'struct (head %)) (struct->struct src %)))
                      forms)})))
