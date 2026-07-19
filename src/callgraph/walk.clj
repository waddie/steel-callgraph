(ns callgraph.walk
  "Scope-aware traversal of a function body, yielding symbol occurrences.

  Tracks lexical bindings so that a parameter named `adapter` does not read
  as a call to the struct constructor `adapter`."
  (:require [clojure.string :as str]))

(def ^:private quoting '#{quote quasiquote})

(def ^:private binding-forms '#{let let* letrec})

(defn- binding-pairs
  "Names bound by a let-style binding list: ([a 1] [b 2]) -> #{\"a\" \"b\"}."
  [bindings]
  (if (vector? bindings)
    (into #{}
          (comp (filter vector?) (keep first) (filter symbol?) (map str))
          bindings)
    #{}))

(defn- literal?
  "True for atoms that can never name a function: numbers and the # family
  (#t, #f, #\\a, #:keyword). Filtering these keeps the dropped-name
  diagnostic readable, since it is the main signal that resolution is sound."
  [^String n]
  (or (str/starts-with? n "#") (some? (re-matches #"[+-]?\d+(\.\d+)?" n))))

(defn- lambda-params
  [lambda-list]
  (cond (vector? lambda-list)
        (into #{} (comp (filter symbol?) (map str) (remove #{"."})) lambda-list)
        (symbol? lambda-list) #{(str lambda-list)}
        :else #{}))

(defn occurrences
  "Set of {:name :type} for every free symbol in body.
  params seeds the bound set. :call means head position, :ref any other."
  [params body]
  (let [acc (volatile! #{})]
    (letfn
      [(emit! [sym type bound]
         (let [n (str sym)]
           (when-not (or (contains? bound n) (literal? n))
             (vswap! acc
                     conj
                     {:name n
                      :type type}))))

       (walk-seq [form bound]
         ;; Head of a sequence is a call, the remaining elements are refs.
         (let [h (first form)]
           (cond
             ;; ((f x) y) - the head is itself a form
             (vector? h) (do (walk h bound)
                             (doseq [x (rest form)]
                               (walk x bound)))
             (symbol? h) (do (emit! h :call bound)
                             (doseq [x (rest form)]
                               (walk x bound)))
             :else (doseq [x form]
                     (walk x bound)))))

       (walk-body [forms bound]
         (doseq [f forms]
           (walk f bound)))

       (walk [form bound]
         (cond (symbol? form) (emit! form :ref bound)
               (not (vector? form)) nil
               (empty? form) nil
               :else
               (let [h  (first form)
                     hs (when (symbol? h) h)]
                 (cond (quoting hs) nil
                       (= 'lambda hs)
                       (walk-body (drop 2 form)
                                  (into bound (lambda-params (second form))))
                       (= 'define hs)
                       ;; Nested define: bind its own name, then walk the
                       ;; body.
                       (let [target (second form)]
                         (if (vector? target)
                           (walk-body (drop 2 form)
                                      (into (conj bound (str (first target)))
                                            (lambda-params (vec (rest
                                                                 target)))))
                           (walk-body (drop 2 form) (conj bound (str target)))))
                       (and (= 'let hs) (symbol? (second form)))
                       ;; Named let: (let loop ([i 0]) body)
                       (let [loop-name (str (second form))
                             binds     (nth form 2 [])
                             bound'    (into (conj bound loop-name)
                                             (binding-pairs binds))]
                         (doseq [b     binds
                                 :when (vector? b)]
                           (walk (second b) bound))
                         (walk-body (drop 3 form) bound'))
                       (binding-forms hs)
                       (let [binds  (second form)
                             bound' (into bound (binding-pairs binds))]
                         (doseq [b     binds
                                 :when (vector? b)]
                           (walk (second b) bound))
                         (walk-body (drop 2 form) bound'))
                       :else (walk-seq form bound)))))]
      (walk-body body (set params)) @acc)))
