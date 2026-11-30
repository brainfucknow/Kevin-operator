(ns kevinpy.pytest
  "Which pytest cases a run selects, and what a pytest exit means for kevin py."
  (:require [clojure.string :as str]))

(def marker "property")

(def property-args ["-m" marker])

(defn- marker-expression [arg next-arg]
  (cond
    (= "-m" arg) next-arg
    (str/starts-with? arg "-m") (subs arg 2)))

(defn- split-markers
  "The caller's arguments without -m, and the last -m expression pytest would use."
  [args]
  (loop [kept [] expression nil [arg & more] args]
    (cond
      (nil? arg) [kept expression]
      (= "-m" arg) (recur kept (first more) (rest more))
      (marker-expression arg nil) (recur kept (marker-expression arg nil) more)
      :else (recur (conj kept arg) expression more))))

(defn ordinary-args
  "The caller's pytest arguments with one -m that leaves out marked cases."
  [user-args]
  (let [[kept expression] (split-markers user-args)]
    (conj kept "-m" (if expression
                      (str "not " marker " and (" expression ")")
                      (str "not " marker)))))

(defn outcome
  "The wrapper status for a pytest exit, with a line to print when it needs one."
  [command exit]
  (cond
    (zero? exit) {:status 0}
    (= 1 exit) {:status 1}
    (and (= 5 exit) (= "property" command)) {:status 0 :message "zero property cases ran"}
    (= 5 exit) {:status 1
                :message (str "pytest selected zero tests; check python_files and testpaths "
                              "in the project's pytest configuration")}
    :else {:status 2
           :message (str "pytest exit " exit ": a collection, usage or internal error")}))
