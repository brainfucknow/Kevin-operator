(ns kevinjava.maven-bundle
  "Stage the verified Maven module probe in a private directory."
  (:require [babashka.fs :as fs]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io ByteArrayInputStream]
           [java.security MessageDigest]
           [java.util.zip ZipInputStream]))

(def goal "io.github.brainfucknow:kevin-maven-modules:1.0.0:list")

(defn- sha256 [contents]
  (apply str (map #(format "%02x" (bit-and % 0xff))
                  (.digest (MessageDigest/getInstance "SHA-256") contents))))

(defn- release-bytes []
  (let [asset "kevinjava/maven-modules"
        archive (io/resource (str asset ".zip"))
        checksum (io/resource (str asset ".sha256"))]
    (when-not (and archive checksum)
      (throw (ex-info "missing Maven module goal release bundle" {})))
    (with-open [input (io/input-stream archive)]
      (let [contents (.readAllBytes input)
            expected (first (str/split (slurp checksum) #"\s+"))]
        (when-not (= expected (sha256 contents))
          (throw (ex-info "Maven module goal release bundle SHA-256 mismatch" {})))
        contents))))

(defn stage! [scratch]
  (let [contents (release-bytes)
        jars #{"probe-agent.jar" "probe-bootstrap.jar"}]
    (with-open [bundle (ZipInputStream. (ByteArrayInputStream. contents))]
      (loop [missing jars]
        (when (seq missing)
          (if-let [entry (.getNextEntry bundle)]
            (let [name (.getName entry)]
              (when (missing name)
                (with-open [output (io/output-stream (fs/file (fs/path scratch name)))]
                  (.write output (.readAllBytes bundle))))
              (recur (disj missing name)))
            (throw (ex-info "missing Maven module probe bootstrap" {}))))))
    (with-open [output (io/output-stream (fs/file (fs/path scratch "maven-modules.zip")))]
      (.write output contents))
    (str (fs/path scratch "probe-agent.jar"))))
