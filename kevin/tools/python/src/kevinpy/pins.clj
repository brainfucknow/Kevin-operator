(ns kevinpy.pins
  "The tools kevin py runs, at the versions the Python guide pins."
  (:require [clojure.string :as str]))

(def requirements
  "The requirement for each module kevin py imports through uv run."
  {"pytest" "pytest==9.0.2"
   "coverage" "coverage==7.18.0"
   "mutmut" "mutmut==3.9.0"})

(defn version [module]
  (second (str/split (requirements module) #"==")))

(def radon ["uvx" "--from" "radon==6.0.1" "radon"])

(def jscpd ["npx" "--yes" "jscpd@4.3.0"])
