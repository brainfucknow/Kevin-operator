(ns kevinjava.maven-model
  (:require [clojure.data.xml :as xml]
            [clojure.data.xml.event :as xml-event]
            [clojure.data.xml.tree :as xml-tree]
            [clojure.string :as str]))

(def ^:private pom-namespace "http://maven.apache.org/POM/4.0.0")

(defn- pom-tag [name]
  (xml/qname pom-namespace name))

(defn- module-name [{:keys [tag attrs content]}]
  (when (and (= (pom-tag "module") tag) (empty? attrs) (every? string? content))
    (let [name (apply str content)]
      (when-not (str/blank? name) name))))

(defn- read-document [output]
  ;; Consume the entire document so trailing text or a second root is rejected.
  (let [events (try
                 (vec (xml/event-seq (java.io.StringReader. output) {:support-dtd false}))
                 (catch Exception _ nil))]
    (when (seq events)
      ;; seq-tree returns the root nodes followed by any remaining events.
      (ffirst (xml-tree/seq-tree xml-event/event-element
                                xml-event/event-exit?
                                xml-event/event-node
                                events)))))

(defn effective-pom
  "Extracts the Help Plugin's XML payload between its heading and Maven's summary."
  [log]
  (some-> (re-find #"(?ms)^Effective POMs, after inheritance, interpolation, and profiles are applied:\r?\n(.*)\r?\n\[INFO\] -+\r?\n\[INFO\] BUILD SUCCESS\r?$"
                   log)
          second str/trim))

(defn effective-modules
  "Reads the selected project's top-level modules from its effective POM."
  [output]
  (let [{:keys [tag content]} (read-document output)]
    (when (= (pom-tag "project") tag)
      (let [[modules & duplicates] (filter #(= (pom-tag "modules") (:tag %)) content)
            entries (remove #(and (string? %) (str/blank? %)) (:content modules))
            names (mapv module-name entries)]
        (when (and (empty? duplicates) (empty? (:attrs modules)) (every? some? names))
          names)))))
