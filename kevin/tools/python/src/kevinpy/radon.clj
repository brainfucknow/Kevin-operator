(ns kevinpy.radon
  "radon cc -j reports, read into the functions kevin py scores and mutates."
  (:require [kevincore.outcome :as outcome]))

(defn- entries [file report]
  (if (map? report)
    (throw (outcome/usage-error (str "radon could not analyse " file ": " (get report "error"))))
    report))

(defn- closure-units [prefix entry]
  (let [name (str prefix (get entry "name"))
        closures (get entry "closures")]
    (cons {:name name
           :line (get entry "lineno")
           :last-line (get entry "endline")
           :complexity (get entry "complexity")
           :nested (mapv (juxt #(get % "lineno") #(get % "endline")) closures)}
          (mapcat #(closure-units (str name ".") %) closures))))

(defn- top-level? [entry]
  (#{"function" "method"} (get entry "type")))

(defn- class-prefix [entry]
  (if-let [class-name (get entry "classname")] (str class-name ".") ""))

(defn functions
  "Each file's functions, methods and nested functions, without class entries.
  :nested holds the line ranges of a unit's directly nested functions."
  [report]
  (into {}
        (map (fn [[file listed]]
               [file (vec (mapcat #(closure-units (class-prefix %) %)
                                  (filter top-level? (entries file listed))))]))
        report))

(defn mutation-units
  "Each file's top-level functions and methods, which mutmut names."
  [report]
  (into {}
        (map (fn [[file listed]]
               [file (mapv (fn [entry]
                             {:name (get entry "name")
                              :classname (get entry "classname")
                              :line (get entry "lineno")
                              :last-line (get entry "endline")})
                           (filter top-level? (entries file listed)))]))
        report))
