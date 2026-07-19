(ns callgraph.project-test
  (:require [callgraph.project :as p]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]))

(def ^:private sample "test/fixtures/sample-project")

(deftest reads-package-name-from-cog
  (is (= "sample.hx" (p/package-name sample))))

(deftest package-name-absent-is-nil
  (is (nil? (p/package-name "test/fixtures"))))

(deftest title-falls-back-to-directory-name
  (let [cfg (p/resolve-project "test/fixtures" {})]
    (is (= "fixtures" (:title cfg)))))

(deftest title-prefers-cog-package-name
  (is (= "sample.hx" (:title (p/resolve-project sample {})))))

(deftest finds-sources-relative-to-root
  (let [cfg (p/resolve-project sample {})]
    (testing "paths are project-relative, not absolute or CWD-relative"
      (is (every? #(not (str/starts-with? % "/")) (:files cfg)))
      (is (contains? (set (:files cfg)) "src/lib.scm"))
      (is (contains? (set (:files cfg)) "main.scm")))))

(deftest excludes-manifest-and-build-output
  (let [files (set (:files (p/resolve-project sample {})))]
    (testing "cog.scm is a manifest, not program source"
      (is (not (contains? files "cog.scm"))))
    (testing "build output is skipped"
      (is (not-any? #(str/includes? % "target/") files)))))

(deftest config-file-overrides-defaults
  (testing ".callgraph.edn in the project root is merged over the defaults"
    (let [cfg (p/resolve-project sample {})]
      (is (= ["on-event"] (:callback-prefixes cfg))
          "config file replaces the default callback prefixes")
      (is (= "graph.html" (:out cfg))))))

(deftest explicit-overrides-beat-config-file
  (is (= "elsewhere.html"
         (:out (p/resolve-project sample {:out "elsewhere.html"})))))

(deftest root-is-canonical
  (let [cfg (p/resolve-project sample {})]
    (is (.isAbsolute (io/file (:root cfg))))))
