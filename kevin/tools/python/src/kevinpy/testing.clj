(ns kevinpy.testing
  (:require [kevinpy.pytest :as pytest]
            [kevinpy.uv :as uv]))

(defn test-run [command project]
  (:status (uv/pytest command project (if (= "property" command)
                                        pytest/property-args
                                        (pytest/ordinary-args (:pytest project))))))
