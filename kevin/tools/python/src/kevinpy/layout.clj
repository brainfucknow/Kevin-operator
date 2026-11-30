(ns kevinpy.layout
  "Which Python files are tests and which are production source, and the
  module names mutmut gives them. Paths are relative to the project directory."
  (:require [clojure.string :as str]))

(def ^:private test-dirs #{"tests" "test"})

(defn- parts [path]
  (str/split path #"/"))

(defn test-file? [path]
  (let [segments (parts path)
        name (last segments)]
    (boolean (or (some test-dirs (butlast segments))
                 (re-matches #"test_.*\.py" name)
                 (re-matches #".*_test\.py" name)
                 (= "conftest.py" name)))))

(defn production-file? [path]
  (and (str/ends-with? path ".py") (not (test-file? path))))

(defn module-name
  "mutmut's module name: the dotted path without .py, a leading src and __init__."
  [path]
  (let [dotted (str/replace (subs path 0 (- (count path) 3)) "/" ".")
        dotted (if (str/starts-with? dotted "src.") (subs dotted 4) dotted)]
    (str/replace dotted #"\.__init__$" "")))
