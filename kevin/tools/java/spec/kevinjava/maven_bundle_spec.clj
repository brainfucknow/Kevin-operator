(ns kevinjava.maven-bundle-spec
  (:require [babashka.fs :as fs]
            [kevinjava.maven-bundle :as bundle]
            [speclj.core :refer :all]))

(def ^:private plugin-jar
  "io/github/brainfucknow/kevin-maven-modules/1.0.0/kevin-maven-modules-1.0.0.jar")
(def ^:private plexus-jar
  "org/codehaus/plexus/plexus-utils/4.0.1/plexus-utils-4.0.1.jar")

(describe "Maven module goal bundle"
  (it "restores a missing artifact and leaves existing files alone"
    (fs/with-temp-dir [repository {}]
      (let [plugin (fs/path repository plugin-jar)
            plexus (fs/path repository plexus-jar)
            caller-file (fs/path repository "caller-artifact.jar")]
        (spit (str caller-file) "caller")
        (bundle/seed! repository)
        (let [existing-time (fs/last-modified-time plexus)]
          (fs/delete plugin)
          (bundle/seed! repository)
          (should (fs/regular-file? plugin))
          (should= existing-time (fs/last-modified-time plexus))
          (should= "caller" (slurp (str caller-file)))))))
  (it "reports a conflicting cache file and retries once it is removed"
    (fs/with-temp-dir [repository {}]
      (let [artifact (fs/path repository plexus-jar)]
        (fs/create-dirs (fs/parent artifact))
        (spit (str artifact) "conflicting file")
        (should-throw Exception #"cache artifact differs.*plexus-utils-4.0.1.jar"
                      (bundle/seed! repository))
        (should= "conflicting file" (slurp (str artifact)))
        (fs/delete artifact)
        (should-not-throw (bundle/seed! repository))))))
