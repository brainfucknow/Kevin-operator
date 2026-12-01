(ns kevinjava.maven-model-spec
  (:require [kevinjava.maven-model :as maven-model]
            [speclj.core :refer [describe it should=]]))

(defn- project [body]
  (str "<project xmlns=\"http://maven.apache.org/POM/4.0.0\">" body "</project>"))

(describe "Maven effective POM"
  (it "reads only the selected project's top-level modules"
    (should= [] (maven-model/effective-modules (project "")))
    (should= [] (maven-model/effective-modules
                 (project "<profiles><profile><modules><module>inactive</module></modules></profile></profiles>")))
    (should= ["a&b" "other"]
             (maven-model/effective-modules
              (str (project "<modules>\n<module>a&amp;b</module><module>other</module>\n</modules>")
                   "\n<!-- end -->"))))

  (it "rejects malformed content after a complete root"
    (doseq [trailing ["trailing text" (project "") "<!--"]]
      (should= nil (maven-model/effective-modules (str (project "") trailing)))))

  (it "does not expand entities defined in a DTD"
    (should= nil
             (maven-model/effective-modules
              (str "<!DOCTYPE project [<!ENTITY path 'child'>]>"
                   (project "<modules><module>&path;</module></modules>")))))

  (it "keeps the whole XML payload and ignores other logged XML"
    (let [payload (str (project "") "\ntrailing text")
          log (str "[DEBUG] Configuration: <?xml version=\"1.0\"?>\n"
                   "[INFO] \nEffective POMs, after inheritance, interpolation, and profiles are applied:\n\n"
                   payload "\n\n[INFO] ----------------\n[INFO] BUILD SUCCESS\n")]
      (should= payload (maven-model/effective-pom log))
      (should= nil (maven-model/effective-modules (maven-model/effective-pom log))))))
