(ns kevincs.adapter
  "Whether an Expecto project's YoloDev.Expecto.TestSdk honors `dotnet test
  --filter`, read from `dotnet list <project> package --format json`."
  (:require [cheshire.core :as json]
            [clojure.string :as str]))

(def package "YoloDev.Expecto.TestSdk")

(def supported-versions "0.14.2 or later, except 1.0.0")

(defn list-args [project]
  ["list" project "package" "--format" "json"])

(defn- parse-version
  "{:parts [a b c d] :prerelease?} in NuGet order: build metadata ignored,
  missing numeric parts 0; nil when `text` is no version."
  [text]
  (let [[release prerelease] (str/split (first (str/split text #"\+" 2)) #"-" 2)
        parts (str/split release #"\.")]
    (when (and (<= 1 (count parts) 4) (every? #(re-matches #"\d+" %) parts))
      {:parts (into (mapv parse-long parts) (repeat (- 4 (count parts)) 0))
       :prerelease? (some? prerelease)})))

(defn- below? [{:keys [parts prerelease?]} bound]
  (let [order (compare parts bound)]
    (or (neg? order) (and (zero? order) prerelease?))))

(defn supported?
  "Whether adapter `version` honors --filter: 0.14.2 or later, except 1.0.0."
  [version]
  (boolean
   (when-let [parsed (parse-version version)]
     (not (or (below? parsed [0 14 2 0])
              (= parsed {:parts [1 0 0 0] :prerelease? false}))))))

(defn- parse-json [text]
  (try (json/parse-string text) (catch Exception _ nil)))

(defn adapter-versions
  "[framework resolved-version] for each framework that `listing` reports the
  adapter in; nil when `listing` is no package report."
  [listing]
  (let [report (parse-json listing)]
    (when (and (map? report) (sequential? (get report "projects")))
      (vec (for [project (get report "projects")
                 framework (get project "frameworks")
                 entry (get framework "topLevelPackages")
                 :when (.equalsIgnoreCase ^String package (str (get entry "id")))]
             [(get framework "framework") (get entry "resolvedVersion")])))))

(defn- failure-text [out exit]
  (let [report (parse-json out)
        problems (when (map? report) (keep #(get % "text") (get report "problems")))]
    (cond
      (seq problems) (str/join "; " problems)
      (str/blank? out) (str "dotnet list exited " exit)
      :else (str "dotnet list exited " exit ": " (str/trim out)))))

(defn findings
  "Lines refusing the Expecto project at `path` for the `dotnet list` `result`
  ({:exit :out}); empty when every framework resolves a supported adapter."
  [path {:keys [exit out]}]
  (if-let [versions (when (zero? exit) (adapter-versions out))]
    (vec (for [[framework version] versions
               :when (not (supported? version))]
           (str path ": " framework " resolves " package " " version
                ", which ignores --filter; supported: " supported-versions)))
    [(str path ": dotnet cannot report its " package " version: " (failure-text out exit))]))
