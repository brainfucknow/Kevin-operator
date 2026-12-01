(ns kevincs.discovery-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincs.core-test :as support]
            [kevincs.discovery :as discovery]
            [speclj.core :refer :all]))

(defn- traces [prefix result]
  (filterv #(str/starts-with? % prefix) (:lines result)))

(defn- collector-runs [result]
  (traces "$ dotnet dotnet-coverage collect " result))

(defn- coverage-env []
  {"FAKE_COVERAGE" (str (fs/path support/fixtures "coverage" "coverage.cobertura.xml"))})

(def mtp-config
  (str "{ // Native SDK runner, }\n"
       " \"test\": {\"runner\": \"Microsoft.Testing.Platform\", /* runner, } */ },\n"
       " \"ignored\": \"escaped quote \\\" and // , }\", // final property\n}"))

(describe "SDK global.json syntax"
  (it "removes trailing commas while preserving strings, comments and separators"
    (let [source (str "{\"value\": [\",} // /*\", 2, /* ,] */ ], // ,}\n"
                      " \"escaped\": \"\\\" ,}\", // trailing\n}")]
      (should= (str "{\"value\": [\",} // /*\", 2 /* ,] */ ], // ,}\n"
                   " \"escaped\": \"\\\" ,}\" // trailing\n}")
               (#'discovery/without-trailing-commas source)))))

(describe "Selected .NET projects"
  (around [example] (#'support/seed-repo example))

  (it "uses SDK membership for all coverage wrappers, including hidden and external projects"
    (doseq [extension ["sln" "slnx"]]
      (let [suite (str "Suite." extension)]
        (#'support/in-tree {suite ""
                            "Loose.csproj" "<Project/>"
                            "../Shared Projects/Outside.csproj" "<Project/>"
                            ".listed/Listed.vbproj" "<Project/>"
                            "tests/Test.fsproj" support/xunit-fsproj}
          #(doseq [language ["csharp" "fsharp" "vbnet"]]
             (let [result (#'support/kevincs
                           (merge (coverage-env)
                                  {"LANGUAGE" language
                                   "FAKE_SOLUTION_LIST" (str "Project(s)\n----------\n"
                                                            "tests/Test.fsproj\n.listed/Listed.vbproj\n"
                                                            "../Shared Projects/Outside.csproj\nignored.vcxproj")})
                           "coverage")]
               (should= [0 ""] [(:status result) (:err result)])
               (should= ["$ dotnet restore ../Shared Projects/Outside.csproj"
                         "$ dotnet restore .listed/Listed.vbproj"
                         "$ dotnet restore tests/Test.fsproj"]
                        (traces "$ dotnet restore " result))
               (should-end-with (str "-- dotnet test " suite " --filter Category!=Property")
                                (first (collector-runs result)))))))))

  (it "refuses ambiguous, invalid, empty and test-only solution targets before collection"
    (#'support/in-tree {"A.sln" "" "B.slnx" "" "Loose.csproj" "<Project/>" "Test.fsproj" support/xunit-fsproj}
      #(doseq [[args env diagnostic] [[[] {} "multiple solutions"]
                                     [["missing.slnx"] {} "missing.slnx"]
                                     [["B.slnx"] {"FAKE_SOLUTION_EXIT" "1"} "could not list projects in B.slnx"]
                                     [["--include-test-assemblies" "B.slnx"]
                                      {"FAKE_SOLUTION_LIST" "No projects found in the solution."} "no project to measure"]
                                     [["B.slnx"] {"FAKE_SOLUTION_LIST" "Project(s)\n----------\nTest.fsproj"
                                                  "FAKE_TEST_PROJECTS" "Test.fsproj"} "only test projects"]]]
         (let [result (apply #'support/kevincs (merge (coverage-env) env) "coverage" args)]
           (should= 2 (:status result))
           (should-contain diagnostic (:err result))
           (should (empty? (collector-runs result)))))))

  (it "uses explicit projects, solutions and directories in either runner"
    (doseq [mtp? [false true]]
      (#'support/in-tree (cond-> {"A.sln" "" "B.slnx" "" "Space Dir/C.slnx" ""
                                  "Chosen/Chosen.csproj" "<Project/>" "Loose.csproj" "<Project/>"}
                           mtp? (assoc "global.json" mtp-config))
        #(let [env (merge (coverage-env) {"FAKE_SOLUTION_LIST" "Project(s)\n----------\n../Chosen/Chosen.csproj"})
               targets (concat [["Chosen/Chosen.csproj"] ["Chosen"] ["Space Dir/C.slnx"] ["Space Dir"]]
                               (when mtp? [["--project=Chosen/Chosen.csproj"] ["--project" "Chosen"]
                                           ["--solution" "Space Dir/C.slnx"] ["--solution=Space Dir"]
                                           ["--project=Space Dir/C.slnx"]]))]
           (doseq [target targets]
             (let [result (apply #'support/kevincs env "coverage"
                                 (concat ["--results-directory" "B.slnx"] target ["--" "A.sln"]))
                   run (first (collector-runs result))]
               (should= [0 ""] [(:status result) (:err result)])
               (should= ["$ dotnet restore Chosen/Chosen.csproj"] (traces "$ dotnet restore " result))
               (should-contain (str/join " " target) run)
               (should-contain "--results-directory B.slnx" run)
               (should-end-with "-- A.sln" run)))))))

  (it "uses only the selected directory's eligible files and rejects conflicting selectors"
    (doseq [mtp? [false true]]
      (#'support/in-tree (cond-> {"Same/Suite.slnx" "" "Same/Suite.csproj" "<Project/>"
                                  "Mixed/Suite.slnx" "" "Mixed/Loose.csproj" "<Project/>"
                                  "Chosen/Chosen.csproj" "<Project/>"}
                           mtp? (assoc "global.json" mtp-config))
        #(let [env (merge (coverage-env) {"FAKE_SOLUTION_LIST" "Project(s)\n----------\n../Chosen/Chosen.csproj"})
               same (#'support/kevincs env "coverage" "Same")
               mixed (#'support/kevincs env "coverage" "Mixed")]
           (should= 0 (:status same))
           (should= ["$ dotnet restore Chosen/Chosen.csproj"] (traces "$ dotnet restore " same))
           (should= 2 (:status mixed))
           (should-contain "ambiguous project or solution" (:err mixed))
           (should (empty? (collector-runs mixed)))
           (when mtp?
             (let [solution (#'support/kevincs env "coverage" "--solution=Mixed")
                   conflict (#'support/kevincs env "coverage" "--solution=Mixed" "--project=Chosen")]
               (should= 0 (:status solution))
               (should= 2 (:status conflict))
               (should-contain "multiple dotnet test targets" (:err conflict))
               (should (empty? (collector-runs conflict)))))))))

  (it "falls back to the recursive walk when solutions are only nested"
    (#'support/in-tree {"Nested/Suite.slnx" "" "Nested/Listed.csproj" "<Project/>"
                        "Loose.csproj" "<Project/>" ".hidden/Skip.csproj" "<Project/>"}
      #(let [result (#'support/kevincs (coverage-env) "coverage")]
         (should= 0 (:status result))
         (should (empty? (traces "$ dotnet sln " result)))
         (should= ["$ dotnet restore Loose.csproj" "$ dotnet restore Nested/Listed.csproj"]
                  (traces "$ dotnet restore " result)))))

  (it "consumes the original target when Expecto fans out and preserves other arguments"
    (doseq [mtp? [false true]]
      (#'support/in-tree (cond-> {"Nested/Suite.slnx" ""
                                  "../Outside Tests/Expecto.fsproj" (#'support/declared "Laws")
                                  "Tests/Trait.fsproj" support/xunit-fsproj
                                  "Loose.fsproj" (#'support/expecto-fsproj "")}
                           mtp? (assoc "global.json" mtp-config))
        #(let [env (merge (coverage-env)
                          {"LANGUAGE" "fsharp"
                           "FAKE_SOLUTION_LIST" "Project(s)\n----------\n../../Outside Tests/Expecto.fsproj\n../Tests/Trait.fsproj"})
               target (if mtp? ["--solution=Nested/Suite.slnx"] ["Nested"])
               project-prefix (if mtp? "--project " "")
               suffix " --results-directory Loose.fsproj -- Nested/Suite.slnx"]
           (doseq [[command expecto-filter trait-filter] [["test" "FullyQualifiedName!~Laws." "Category!=Property"]
                                                          ["property" "FullyQualifiedName~Laws." "Category=Property"]
                                                          ["coverage" "FullyQualifiedName!~Laws." "Category!=Property"]]]
             (let [result (apply #'support/kevincs env command (concat ["--results-directory" "Loose.fsproj"]
                                                                     target ["--" "Nested/Suite.slnx"]))
                   runs (if (= "coverage" command) (collector-runs result) (traces "$ dotnet test " result))]
               (should= [0 ""] [(:status result) (:err result)])
               (should= 2 (count runs))
               (should-end-with (str "dotnet test " project-prefix "../Outside Tests/Expecto.fsproj --filter " expecto-filter suffix)
                                (first runs))
               (should-end-with (str "dotnet test " project-prefix "Tests/Trait.fsproj --filter " trait-filter suffix)
                                (second runs))))
           (let [result (apply #'support/kevincs env "test" (if mtp? ["--project" "Tests"] ["Tests/Trait.fsproj"]))]
             (should= [0 ""] [(:status result) (:err result)])
             (should= 1 (count (traces "$ dotnet test " result)))))))))
