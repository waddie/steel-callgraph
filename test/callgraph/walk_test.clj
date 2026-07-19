(ns callgraph.walk-test
  (:require [callgraph.collect :as c]
            [callgraph.walk :as w]
            [clojure.test :refer [deftest is testing]]))

(def ^:private defs
  (->> (c/collect-file "test/fixtures/scopes.scm"
                       (slurp "test/fixtures/scopes.scm"))
       :defs
       (filter :fn?)
       (map (juxt :name identity))
       (into {})))

(defn- occ
  [fn-name]
  (let [{:keys [params body]} (get defs fn-name)]
    (w/occurrences params body)))

(defn- names [fn-name] (set (map :name (occ fn-name))))

(deftest parameter-shadows-struct-constructor
  (testing "the `thing` parameter must not resolve to the `thing` constructor"
    (is (not (contains? (names "dispatch") "thing")))
    (is (contains? (names "dispatch") "thing-payload"))))

(deftest named-let-binding-is-local
  (testing "`loop` is bound by the named let, `i` by its bindings"
    (let [n (names "looper")]
      (is (not (contains? n "loop")))
      (is (not (contains? n "i")))
      (is (contains? n "finish")))))

(deftest head-position-is-a-call
  (is (contains? (occ "looper")
                 {:name "finish"
                  :type :call})))

(deftest argument-position-is-a-ref
  (testing "a function passed as a value is a ref, not a call"
    (is (contains? (occ "higher-order")
                   {:name "transform"
                    :type :ref}))
    (is (contains? (occ "higher-order")
                   {:name "map"
                    :type :call}))))

(deftest quoted-data-yields-nothing (is (empty? (names "quoted"))))

(deftest lambda-params-shadow
  (is (not (contains? (names "shadowed-by-lambda") "transform"))))

(deftest literals-are-not-occurrences
  (testing "numbers and the # family can never name a function"
    (let [n (set (map :name (w/occurrences [] (:body (get defs "looper")))))]
      (is (not (contains? n "1"))))
    (let [n (set (map :name
                      (w/occurrences []
                                     [['f (symbol "#t") (symbol "#f")
                                       (symbol "#\\a") (symbol "42")
                                       (symbol "-7") 'real-name]])))]
      (is (= #{"f" "real-name"} n)))))
