(ns kevinjava.maven-model-spec
  (:require [kevinjava.maven-model :as maven-model]
            [speclj.core :refer [describe it should=]]))

(describe "Maven module output"
  (it "reads an empty list and decodes module paths"
    (should= [] (maven-model/effective-modules "<modules/>"))
    (should= ["a&b" "other"]
             (maven-model/effective-modules
              "<strings>\n<string>a&amp;b</string><string>other</string>\n</strings>\n<!-- end -->")))

  (it "rejects malformed content after a complete root"
    (doseq [output ["<modules/>trailing text"
                    "<modules/><modules/>"
                    "<strings><string>child</string></strings><!--"]]
      (should= nil (maven-model/effective-modules output))))

  (it "does not expand entities defined in a DTD"
    (should= nil
             (maven-model/effective-modules
              (str "<!DOCTYPE strings [<!ENTITY path 'child'>]>"
                   "<strings><string>&path;</string></strings>")))))
