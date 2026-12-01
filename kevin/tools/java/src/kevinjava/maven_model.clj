(ns kevinjava.maven-model
  "Reads the Maven Help Plugin's effective project module list."
  (:require [clojure.data.xml :as xml]
            [clojure.data.xml.tree :as xml-tree]
            [clojure.string :as str]))

(defn- module-name [element]
  (when (xml/element? element)
    (let [{:keys [tag attrs content]} element]
      (when (and (= :string tag) (empty? attrs) (every? string? content))
        (let [name (apply str content)]
          (when-not (str/blank? name) name))))))

(defn effective-modules
  "Reads the Maven Help Plugin's project.modules result. Returns nil for unusable output."
  [output]
  ;; Consume the entire document so trailing text or a second root is rejected.
  (let [events (try
                 (vec (xml/event-seq (java.io.StringReader. output) {:support-dtd false}))
                 (catch Exception _ nil))]
    (when (seq events)
      (let [{:keys [tag attrs content]} (xml-tree/event-tree events)
            children (remove #(and (string? %) (str/blank? %)) content)]
        (when (empty? attrs)
          (case tag
            :modules (when (empty? children) [])
            :strings (let [modules (mapv module-name children)]
                       (when (and (seq modules) (every? some? modules)) modules))
            nil))))))
