(ns kevinjava.maven-model
  (:require [clojure.string :as str])
  (:import [java.util Base64]))

(def ^:private frame "kevin-maven-modules-v1=")

(defn- decode-module [encoded]
  (try
    (let [decoded (String. (.decode (Base64/getDecoder) encoded) "UTF-8")]
      (when (and (not (str/blank? decoded))
                 (= encoded (.encodeToString (Base64/getEncoder) (.getBytes decoded "UTF-8"))))
        decoded))
    (catch IllegalArgumentException _ nil)))

(defn effective-modules
  "Reads one complete module list emitted by the Kevin Maven goal."
  [output]
  (let [[result & duplicates] (filter #(str/starts-with? % frame) (str/split-lines output))]
    (when (and result (empty? duplicates))
      (let [[size & entries] (str/split (subs result (count frame)) #":" -1)
            names (mapv decode-module entries)]
        (when (and (= size (str (count names))) (every? some? names))
          names)))))
