(ns kevinjava.maven-model
  (:require [clojure.data.xml :as xml]
            [clojure.data.xml.event :as xml-event]
            [clojure.data.xml.tree :as xml-tree]
            [clojure.string :as str]))

(defn- module-name [element]
  (when (xml/element? element)
    (let [{:keys [tag attrs content]} element]
      (when (and (= :string tag) (empty? attrs) (every? string? content))
        (let [name (apply str content)]
          (when-not (str/blank? name) name))))))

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

(defn effective-modules
  "Reads the Maven Help Plugin's project.modules result. Returns nil for unusable output."
  [output]
  (when-let [{:keys [tag attrs content]} (read-document output)]
    (let [children (remove #(and (string? %) (str/blank? %)) content)]
      (when (empty? attrs)
        (case tag
          :modules (when (empty? children) [])
          :strings (let [modules (mapv module-name children)]
                     (when (every? some? modules) (not-empty modules)))
          nil)))))
