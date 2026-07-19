(ns callgraph.reader-test
  (:require [callgraph.reader :as r]
            [clojure.test :refer [deftest is testing]]))

;; The reader keeps every non-string atom as a symbol, including numbers and
;; Scheme tokens such as #t, #:transparent and #\( which are not valid Clojure
;; literals. Expected values therefore build atoms with `s` rather than
;; quoting.
(defn- s [x] (symbol x))

(deftest reads-basic-forms
  (is (= [['define ['f 'x] ['+ 'x (s "1")]]]
         (r/read-forms "(define (f x) (+ x 1))"))))

(deftest brackets-are-lists
  (testing "let binding brackets parse as ordinary sequences"
    (is (= [['let [['plen (s "3")]] 'plen]]
           (r/read-forms "(let ([plen 3]) plen)")))))

(deftest strips-line-comments
  (is (= [['define ['f] (s "1")]]
         (r/read-forms ";; leading\n(define (f) 1) ; trailing\n"))))

(deftest keeps-string-literals-as-strings
  (let [[form] (r/read-forms "(provide \"a;b\")")]
    (testing "a ; inside a string is not a comment"
      (is (= "a;b" (second form)))
      (is (string? (second form))))))

(deftest reads-hash-keywords-and-booleans
  (is (= [['struct 'adapter ['a 'b] (s "#:transparent")]]
         (r/read-forms "(struct adapter (a b) #:transparent)")))
  (is (= [['f (s "#t") (s "#f")]] (r/read-forms "(f #t #f)"))))

(deftest reads-char-literals-including-delimiters
  (testing "#\\( must not be read as an opening paren"
    (is (= [[(s "char=?") 'c (s "#\\(")]] (r/read-forms "(char=? c #\\()")))
    (is (= [['f (s "#\\space")]] (r/read-forms "(f #\\space)")))))

(deftest reads-variadic-dot
  (is (= [['define ['nrepl-connect (s ".") 'args] (s "1")]]
         (r/read-forms "(define (nrepl-connect . args) 1)"))))

(deftest quote-expands
  (is (= [['quote [".clj" ".cljc"]]] (r/read-forms "'(\".clj\" \".cljc\")"))))

(deftest tracks-line-numbers
  (let [src    "\n\n(define (f) 1)"
        [form] (r/read-forms src)]
    (is (= 3 (r/line-at src (:idx (meta form)))))))
