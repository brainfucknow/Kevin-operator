(ns kevincs.mutation-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [kevincs.core-test :as support]
            [speclj.core :refer :all]))

(describe "C# differential mutation"
  (around [example] (#'support/seed-repo example))

  (it "passes the fork commit to Stryker after the base branch advances"
    (let [fork-sha (str/trim (:out (#'support/git "rev-parse" "main")))
          log (str (fs/path support/*repo* "dotnet.log"))]
      (#'support/git "switch" "--quiet" "main")
      (spit (str (fs/path support/*repo* "Bank" "Legacy.cs"))
            "namespace Bank { class Legacy { bool Enabled() => true; } }\n")
      (#'support/git "commit" "--quiet" "-am" "change Legacy on main")
      (#'support/git "switch" "--quiet" "swarm/abc1234")
      (let [base-tip (str/trim (:out (#'support/git "rev-parse" "main")))
            task-tip (str/trim (:out (#'support/git "rev-parse" "HEAD")))]
        (should= 3 (count (set [fork-sha base-tip task-tip]))))
      (#'support/kevincs {"FAKE_DOTNET_LOG" log} "mutate" "--base" "main" "--" "--concurrency" "4")
      (should= ["stryker" "--reporter" "json" "--reporter" "progress" "--output" "tmp/stryker"
                (str "--since:" fork-sha) "--concurrency" "4"]
               (last (#'support/dotnet-calls log))))))
