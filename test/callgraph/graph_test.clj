(ns callgraph.graph-test
  (:require [callgraph.collect :as c]
            [callgraph.graph :as g]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(defn- collect [path] (c/collect-file path (slurp path)))

(def ^:private fx "test/fixtures/")

(def ^:private built
  (g/build [(collect (str fx "collide-a.scm"))
            (collect (str fx "collide-b.scm"))
            (collect (str fx "caller.scm"))]))

(defn- edge?
  [from to type]
  (contains? (set (:edges built))
             {:from (str fx from)
              :to   (str fx to)
              :type type}))

(deftest private-definition-wins-over-imported
  (testing "collide-b's own drop-prefix shadows the one collide-a provides"
    (is (edge? "collide-b::local-user" "collide-b::drop-prefix" :call))
    (is (not (edge? "collide-b::local-user" "collide-a::drop-prefix" :call)))))

(deftest imported-name-resolves-across-modules
  (is (edge? "caller::use-import" "collide-a::drop-prefix" :call)))

(deftest builtins-are-dropped-not-nodes
  (let [ids (set (map :id (:nodes built)))]
    (is (not (some #(str/ends-with? % "::string-length") ids)))
    (is (contains? (set (map :name (:dropped built))) "string-length"))))

(deftest fan-counts-are-computed
  (let [n (first (filter #(and (= "drop-prefix" (:name %))
                               (= (str fx "collide-a") (:module %)))
                         (:nodes built)))]
    (is (= 1 (:fan-in n)))))

(deftest node-ids-are-module-qualified (is (= "m::f" (g/node-id "m" "f"))))

(deftest flags-runtime-indirection
  (let [built (g/build [(collect (str fx "indirect.scm"))]
                       {:callback-prefixes ["enqueue-thread-local-callback"]})
        node  (fn [n] (first (filter #(= n (:name %)) (:nodes built))))]
    (is (contains? (:flags (node "runs-eval")) :eval-site))
    (is (contains? (:flags (node "adapter-do-thing")) :dispatcher))
    (is (contains? (:flags (node "schedules")) :event-callback))
    (testing "an ordinary function carries no flags"
      (is (empty? (:flags (node "plain")))))))

(deftest event-callback-flag-is-configurable
  (testing "a project configuring no callback prefixes gets no such flag"
    (let [built (g/build [(collect (str fx "indirect.scm"))])
          node  (fn [n] (first (filter #(= n (:name %)) (:nodes built))))]
      (is (empty? (:flags (node "schedules"))))
      (testing "while the dialect-independent flags still apply"
        (is (contains? (:flags (node "runs-eval")) :eval-site))
        (is (contains? (:flags (node "adapter-do-thing")) :dispatcher))))))

(deftest unscanned-detects-excluded-but-required-modules
  (testing "a complete file set has nothing unscanned"
    (is (empty? (g/unscanned [(collect (str fx "collide-a.scm"))
                              (collect (str fx "collide-b.scm"))]))))
  (testing "omitting a module that others require is reported"
    ;; collide-b requires collide-a. Collecting only collide-b mimics an
    ;; over-broad :exclude, which misses cannot detect on its own.
    (let [skipped (g/unscanned [(collect (str fx "collide-b.scm"))])]
      (is (= 1 (count skipped)))
      (is (= "test/fixtures/collide-a" (:target (first skipped)))))))

(deftest misses-detects-unresolved-project-names
  (testing "a clean project has no misses"
    (let [files [(collect (str fx "collide-a.scm"))
                 (collect (str fx "collide-b.scm"))]]
      (is (empty? (g/misses (g/build files) files)))))
  (testing "a file whose require cannot be resolved reports its callee"
    ;; caller.scm requires collide-a.scm; omitting it from the file set
    ;; means drop-prefix resolves nowhere despite being defined in the
    ;; project.
    (let [files  [(collect (str fx "caller.scm"))]
          orphan (g/misses (g/build files)
                           [(collect (str fx "caller.scm"))
                            (collect (str fx "collide-a.scm"))])]
      (is (some #(= "drop-prefix" (:name %)) orphan)))))
