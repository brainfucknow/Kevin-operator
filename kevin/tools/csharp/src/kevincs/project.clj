(ns kevincs.project
  "What MSBuild's evaluation of a restored .NET project says about testing:
  the one query kevin runs per project, and the answers read from its JSON."
  (:require [cheshire.core :as json]
            [clojure.string :as str]))

(def property-list-element "KevinPropertyTestList")

(def ^:private legacy-property-list-element
  "The property's name before the rename to Kevin, read when the new one is blank."
  "SwarmForgePropertyTestList")

(def ^:private test-project-properties ["IsTestProject" "IsTestingPlatformApplication"])

(def ^:private expecto-sdk "yolodev.expecto.testsdk")

(defn evaluate-args
  "The `dotnet` arguments that evaluate everything kevin reads about `project`."
  [project]
  (-> ["msbuild" project]
      (into (map #(str "-getProperty:" %))
            (conj test-project-properties "AssemblyName" property-list-element legacy-property-list-element))
      (conj "-getItem:PackageReference")))

(defn- evaluation-json
  "The JSON object of a captured evaluation that exited 0, or nil; nil when there is no evaluation."
  [{:keys [exit out]}]
  (let [parsed (when (= 0 exit)(try (json/parse-string out) (catch Exception _ nil)))]
    (when (map? parsed) parsed)))

(defn- evaluated-properties
  "The Properties map of a captured evaluation, or nil."
  [evaluation]
  (let [properties (get (evaluation-json evaluation) "Properties")]
    (when (map? properties) properties)))

(defn evaluated?
  "Whether a captured evaluation exited 0 with readable properties."
  [evaluation]
  (some? (evaluated-properties evaluation)))

(defn- property [evaluation property-name]
  (some-> (get (evaluated-properties evaluation) property-name) str str/trim not-empty))

(defn test-project?
  "Whether a captured evaluation reads \"true\" for either test-project property;
  a failed or unreadable evaluation is not one."
  [evaluation]
  (boolean (some #(= "true" (some-> (property evaluation %) str/lower-case)) test-project-properties)))

(defn test-assembly
  "The AssemblyName of a captured evaluation of a test project, or nil."
  [evaluation]
  (when (test-project? evaluation)
    (property evaluation "AssemblyName")))

(defn- references-expecto? [evaluation]
  (let [references (get-in (evaluation-json evaluation) ["Items" "PackageReference"])]
    (boolean (when (and (evaluated? evaluation) (sequential? references))
               (some #(and (map? %) (= expecto-sdk (some-> (get % "Identity") str str/trim str/lower-case)))
                     references)))))

(defn test-project
  "{:expecto? :property-list} for an evaluated test project, nil for any other
  project. Only an F# project (`fsharp?`) is an Expecto one; it is a test
  project by its Expecto reference alone."
  [evaluation fsharp?]
  (let [expecto? (and fsharp? (references-expecto? evaluation))]
    (when (or expecto? (test-project? evaluation))
      {:expecto? expecto?
       :property-list (when expecto?
                        (or (property evaluation property-list-element)
                            (property evaluation legacy-property-list-element)))})))
