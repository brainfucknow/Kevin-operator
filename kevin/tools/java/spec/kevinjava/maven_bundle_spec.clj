(ns kevinjava.maven-bundle-spec
  (:require [babashka.fs :as fs]
            [kevinjava.maven-bundle :as bundle]
            [speclj.core :refer :all])
  (:import [java.util.zip ZipFile]))

(describe "Maven module goal bundle"
  (it "stages the bootstrap and its verified archive in the probe directory"
    (fs/with-temp-dir [scratch {}]
      (let [agent (bundle/stage! scratch)]
        (should= (str (fs/path scratch "probe-agent.jar")) agent)
        (should (fs/regular-file? agent))
        (should (fs/regular-file? (fs/path scratch "maven-modules.zip")))
        (with-open [jar (ZipFile. (str (fs/path scratch "probe-bootstrap.jar")))]
          (should (.getEntry jar "kevin/maven/ProbeBootstrap.class"))
          (should (.getEntry jar "META-INF/plexus/components.xml")))))))
