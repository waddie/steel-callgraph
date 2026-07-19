(ns callgraph.collect-test
  (:require [callgraph.collect :as c]
            [clojure.test :refer [deftest is testing]]))

(def ^:private fixture
  (c/collect-file "test/fixtures/simple.scm"
                  (slurp "test/fixtures/simple.scm")))

(deftest derives-module-key (is (= "test/fixtures/simple" (:module fixture))))

(deftest collects-provides
  (is (= #{"exported-fn" "helper-struct" "helper-struct?"}
         (:provides fixture))))

(deftest collects-function-defs
  (let [names (set (map :name (filter :fn? (:defs fixture))))]
    (is (= #{"exported-fn" "private-fn"} names))))

(deftest records-value-defs-as-non-functions
  (let [d (first (filter #(= "max-depth" (:name %)) (:defs fixture)))]
    (is (some? d))
    (is (false? (:fn? d)))))

(deftest strips-variadic-dot-from-params
  (let [d (first (filter #(= "private-fn" (:name %)) (:defs fixture)))]
    (testing "the . in (define (f . rest) ...) is not a parameter"
      (is (= ["rest"] (:params d))))))

(deftest records-def-line-numbers
  (let [d (first (filter #(= "exported-fn" (:name %)) (:defs fixture)))]
    (is (= 13 (:line d)))))

(deftest collects-struct-fields
  (is (= [{:fields ["alpha" "beta"]
           :line   7
           :name   "helper-struct"}]
         (map #(select-keys % [:name :fields :line]) (:structs fixture)))))

(deftest synthesises-struct-bindings
  (testing "constructor, predicate and accessors only, no mutators"
    (is (= #{"helper-struct" "helper-struct?" "helper-struct-alpha"
             "helper-struct-beta"}
           (set (map :name (c/struct-bindings (first (:structs fixture)))))))))

;;;; Require forms ;;;;

(def ^:private reqs
  (:requires (c/collect-file "test/fixtures/requires.scm"
                             (slurp "test/fixtures/requires.scm"))))

(defn- req-for [spec] (first (filter #(= spec (:spec %)) reqs)))

(deftest resolves-sibling-require
  (let [r (req-for "sibling.scm")]
    (is (= :file (:kind r)))
    (is (= "test/fixtures/sibling" (:target r)))))

(deftest captures-only-in
  (let [r (req-for "other.scm")]
    (is (= #{"alpha" "beta"} (:only r)))
    (is (= :file (:kind r)))))

(deftest captures-prefix-in
  (let [r (req-for "helix/commands.scm")]
    (is (= "helix." (:prefix r)))
    (testing "unresolvable inside the repo, so it is external"
      (is (= :external (:kind r))))))

(deftest extensionless-spec-is-external
  (is (= :external (:kind (req-for "steel/result")))))

(deftest require-builtin-is-builtin
  (is (= :builtin (:kind (req-for "helix/components")))))

(deftest dylib-carries-prefix-and-names
  (let [r (req-for "libsteel_nrepl")]
    (is (= :dylib (:kind r)))
    (is (= "ffi." (:prefix r)))
    (is (= #{"connect" "close"} (:only r)))))

(deftest resolve-require-path-handles-parent-relative
  (is (= "cogs/nrepl/core"
         (c/resolve-require-path "tests/test-x.scm" "../cogs/nrepl/core.scm"))))
