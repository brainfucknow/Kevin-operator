(ns kevinjava.maven-model-spec
  (:require [speclj.core :refer :all]
            [kevinjava.maven-model :as maven-model]))

(describe "Maven module goal output"
  (it "reads an empty result without depending on Maven log formatting"
    (should= [] (maven-model/effective-modules
                 "120 [main] [INFO] Building\r\nkevin-maven-modules-v1=0\r\n")))
  (it "preserves module order and names containing punctuation, whitespace and Unicode"
    (should= ["b" "a, é" "x\ny"] (maven-model/effective-modules
                                   "kevin-maven-modules-v1=3:Yg==:YSwgw6k=:eAp5")))
  (it "rejects missing, duplicate, malformed and partial results"
    (doseq [log ["" "[INFO] kevin-maven-modules-v1=0" "kevin-maven-modules-v1=0 "
                 "kevin-maven-modules-v1=0\nkevin-maven-modules-v1=0"
                 "kevin-maven-modules-v1=0\nkevin-maven-modules-v1=broken"
                 "kevin-maven-modules-v1=0:"
                 "kevin-maven-modules-v1=2:YQ=="
                 "kevin-maven-modules-v1=1:!"
                 "kevin-maven-modules-v1=1:/w=="
                 "kevin-maven-modules-v1=1:IA=="]]
      (should= nil (maven-model/effective-modules log)))))
