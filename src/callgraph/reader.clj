(ns callgraph.reader
  "Tolerant s-expression reader for Steel Scheme source.

  Not a complete reader. It preserves exactly enough structure to find
  definitions and call sites: nesting, identifiers, and string literals.
  Numbers, booleans and characters are kept as symbols because their
  values never matter to a call graph.")

(def ^:private ws #{\space \tab \newline \return \formfeed})
(def ^:private opener #{\( \[})
(def ^:private closer #{\) \]})

(defn- skip-junk
  "Advance past whitespace, ; line comments and #| block comments |#."
  [^String s i]
  (let [n (.length s)]
    (loop [i i]
      (cond (>= i n) i
            (ws (.charAt s i)) (recur (inc i))
            (= \; (.charAt s i))
            (recur
             (loop [j i]
               (if (or (>= j n) (= \newline (.charAt s j))) j (recur (inc j)))))
            (and (= \# (.charAt s i)) (< (inc i) n) (= \| (.charAt s (inc i))))
            (recur (loop [j (+ i 2)]
                     (cond (>= j n) j
                           (and (= \| (.charAt s j))
                                (< (inc j) n)
                                (= \# (.charAt s (inc j))))
                           (+ j 2)
                           :else (recur (inc j)))))
            :else i))))

(defn- read-str
  "s[i] is the opening double quote. Returns [string next-index]."
  [^String s i]
  (let [n  (.length s)
        sb (StringBuilder.)]
    (loop [j (inc i)]
      (cond (>= j n) [(.toString sb) j]
            (= \\ (.charAt s j)) (do (when (< (inc j) n)
                                       (.append sb (.charAt s (inc j))))
                                     (recur (+ j 2)))
            (= \" (.charAt s j)) [(.toString sb) (inc j)]
            :else (do (.append sb (.charAt s j)) (recur (inc j)))))))

(defn- atom-end
  "Index one past the end of the atom starting at i."
  [^String s i]
  (let [n (.length s)]
    (if (and (= \# (.charAt s i)) (< (inc i) n) (= \\ (.charAt s (inc i))))
      ;; Character literal: #\x, #\space, #\(. Always consume the char
      ;; after #\ unconditionally, then any trailing letters for named
      ;; chars.
      (loop [j (min (+ i 3) n)]
        (if (and (< j n) (Character/isLetter (.charAt s j))) (recur (inc j)) j))
      (loop [j i]
        (if (or (>= j n)
                (ws (.charAt s j))
                (opener (.charAt s j))
                (closer (.charAt s j))
                (= \" (.charAt s j))
                (= \; (.charAt s j)))
          j
          (recur (inc j)))))))

(declare ^:private read-form)

(defn- read-seq
  "s[i] is an opening delimiter. Returns [vector next-index]."
  [^String s i]
  (let [n (.length s)]
    (loop [j   (inc i)
           acc []]
      (let [j (skip-junk s j)]
        (cond (>= j n) [(with-meta acc {:idx i}) j]
              (closer (.charAt s j)) [(with-meta acc {:idx i}) (inc j)]
              :else (let [[form j'] (read-form s j)]
                      (recur j' (conj acc form))))))))

(defn- prefixed
  "Read the form after a reader-macro character and wrap it in sym."
  [^String s i sym skip]
  (let [j (skip-junk s (+ i skip))]
    (if (>= j (.length s))
      [sym j]
      (let [[form j'] (read-form s j)]
        [[sym form] j']))))

(defn- read-form
  [^String s i]
  (let [n (.length s)
        c (.charAt s i)]
    (cond (opener c) (read-seq s i)
          (= \" c) (read-str s i)
          (= \' c) (prefixed s i 'quote 1)
          (= \` c) (prefixed s i 'quasiquote 1)
          (= \, c) (if (and (< (inc i) n) (= \@ (.charAt s (inc i))))
                     (prefixed s i 'unquote-splicing 2)
                     (prefixed s i 'unquote 1))
          :else (let [j (max (atom-end s i) (inc i))]
                  [(symbol (subs s i j)) j]))))

(defn read-forms
  "Parse Scheme source into a vector of top-level forms."
  [^String s]
  (let [n (.length s)]
    (loop [i   (skip-junk s 0)
           acc []]
      (if (>= i n)
        acc
        (let [[form i'] (read-form s i)]
          (recur (skip-junk s i') (conj acc form)))))))

(defn line-at
  "1-based line number of character offset idx."
  [^String s idx]
  (inc (count (filter #(= \newline %) (take idx s)))))
