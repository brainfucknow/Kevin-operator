(ns kevinpy.tools
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]
            [kevincore.outcome :as outcome]
            [kevinpy.pins :as pins]))

(defn windows? []
  (str/starts-with? (str (System/getProperty "os.name")) "Windows"))

(defn- probe [[program & args]]
  (when (fs/which program)
    (let [{:keys [out err exit]} (apply process/shell {:out :string :err :string :continue true}
                                        program args)]
      (when (zero? exit)
        (let [text (str/trim (if (str/blank? out) err out))]
          (if (str/blank? text) "available" (first (str/split-lines text))))))))

(defn- python-version []
  (when-let [path (probe ["uv" "python" "find"])]
    (probe [path "--version"])))

(def ^:private probes
  [["uv" #(probe ["uv" "--version"])]
   ["Python" python-version]
   ["Node.js" #(probe ["node" "--version"])]
   ["npx" #(probe ["npx" "--version"])]
   ["jscpd" #(probe (conj pins/jscpd "--version"))]
   ["radon" #(probe (conj pins/radon "--version"))]
   ["pytest" #(when (fs/which "uv") (str "the project's own, else " (pins/version "pytest") " through uv"))]
   ["coverage.py" #(when (fs/which "uv") (str "the project's own, else " (pins/version "coverage") " through uv"))]
   ["mutmut" #(when (and (fs/which "uv") (not (windows?))) (str (pins/version "mutmut") " through uv"))]])

(def ^:private checks (into {} probes))

(defn- available [label]
  ((checks label)))

(defn require-tools [command labels]
  (doseq [label labels]
    (when-not (available label)
      (throw (outcome/usage-error (str command " requires " label ". Run kevin py tools"))))))

(defn show []
  (let [rows (mapv (fn [[label check]] [label (check)]) probes)]
    (doseq [[label version] rows]
      (println (str label ": " (or version "unavailable"))))
    (if (second (first rows)) 0 2)))
