(ns kevin.record-spec
  (:require [speclj.core :refer [describe it should= should should-not should-be-nil should-not-contain]]
            [kevin.record :as record]))

(describe "slug"
  (it "lowercases the title and joins its words with -"
    (should= "add-login" (record/slug "Add login")))

  (it "makes each run of other characters one - and trims - at both ends"
    (should= "fix-the-api-s-2-bugs" (record/slug "Fix: the API's 2 bugs!")))

  (it "writes å as aa, ä and æ as ae, ö and ø as oe"
    (should= "aendra-inloggningen-foer" (record/slug "Ändra inloggningen för användare"))
    (should= "blaabaersyltetoey" (record/slug "Blåbærsyltetøy"))
    (should= "oel-og-aeble-paa-oen" (record/slug "ØL OG ÆBLE PÅ ÖN")))

  (it "drops the marks of other accented letters"
    (should= "creme-brulee" (record/slug "Crème brûlée"))
    (should= "tieng-viet" (record/slug "Tiếng Việt"))
    (should= "pinyin-a-u" (record/slug "Pīnyīn ǎ ǜ")))

  (it "makes letters with no decomposition one -"
    (should= "odz-stra-e" (record/slug "Łódź Straße")))

  (it "drops a combining mark after a plain letter"
    (should= "andra" (record/slug "A\u0308ndra")))

  (it "keeps a slug of 30 characters"
    (should= "twelve-chars-one-two-three-fou" (record/slug "twelve chars one two three fou")))

  (it "cuts a longer slug just before a -"
    (should= "twelve-chars-one-two-three" (record/slug "twelve chars one two three four")))

  (it "cuts a first word longer than 30 characters at 30"
    (should= "supercalifragilisticexpialidoc" (record/slug "Supercalifragilisticexpialidocious word")))

  (it "is task when nothing is left"
    (should= "task" (record/slug "!!!"))))

(def ^:private ids ["add-login-1111111" "add-logout-2222222"])

(describe "resolve"
  (it "takes the full id"
    (should= [:ok "add-login-1111111"] (record/resolve "add-login-1111111" ids)))

  (it "takes the hex part"
    (should= [:ok "add-logout-2222222"] (record/resolve "2222222" ids)))

  (it "takes a unique prefix"
    (should= [:ok "add-login-1111111"] (record/resolve "add-logi" ids)))

  (it "names every match of an ambiguous prefix, sorted"
    (should= [:ambiguous ["add-login-1111111" "add-logout-2222222"]]
             (record/resolve "add-log" (reverse ids))))

  (it "finds nothing"
    (should= [:none] (record/resolve "nothing" ids)))

  (it "prefers the full id over a longer id it prefixes"
    (should= [:ok "a-1111111"] (record/resolve "a-1111111" ["a-1111111" "a-1111111-2222222"]))))

(describe "free-text"
  (it "joins arguments with spaces and trims both ends"
    (should= "Which hash?" (record/free-text [" Which" "hash? "])))

  (it "keeps the newlines of one argument"
    (should= "a\n\nb" (record/free-text ["a\n\nb\n"]))))

(def ^:private question
  {:task "t-1" :record "question" :from "coder" :text "Which?\n1) a"
   :stage "coder" :route "coder,qa" :needs "operator"})

(describe "message"
  (it "is the subject, the free text and the snapshot trailers"
    (should= (str "kevin question: t-1\n\nWhich?\n1) a\n\n"
                  "Kevin-Task: t-1\nKevin-Record: question\nKevin-From: coder\n"
                  "Kevin-Stage: coder\nKevin-Route: coder,qa\nKevin-Needs: operator\n")
             (record/message question)))

  (it "has no text paragraph when the record has none"
    (should= (str "kevin approval: t-1\n\n"
                  "Kevin-Task: t-1\nKevin-Record: approval\nKevin-From: operator\n"
                  "Kevin-Stage: coder\nKevin-Route: coder\nKevin-Needs: none\n")
             (record/message {:task "t-1" :record "approval" :from "operator"
                              :stage "coder" :route "coder" :needs "none"})))

  (it "puts a Lore-id and one Rejected trailer per value, in order, above the snapshot trailers"
    (should= (str "kevin approval: t-1\n\n"
                  "Lore-id: 0a1b2c3d\nRejected: A | b\nRejected: C | x | d\n"
                  "Kevin-Task: t-1\nKevin-Record: approval\nKevin-From: operator\n"
                  "Kevin-Stage: coder\nKevin-Route: coder\nKevin-Needs: none\n")
             (record/message {:task "t-1" :record "approval" :from "operator" :stage "coder" :route "coder"
                              :needs "none" :lore-id "0a1b2c3d" :rejected ["A | b" "C | x | d"]})))

  (it "puts Fixes and Found-By after Needs"
    (should= (str "kevin created: t-1\n\nFix\n\nx\n\n"
                  "Kevin-Task: t-1\nKevin-Record: created\nKevin-From: operator\n"
                  "Kevin-Stage: coder\nKevin-Route: coder\nKevin-Needs: none\n"
                  "Kevin-Fixes: #115\nKevin-Found-By: ci\n")
             (record/message {:task "t-1" :record "created" :from "operator" :text "Fix\n\nx" :stage "coder"
                              :route "coder" :needs "none" :fixes "#115" :found-by "ci"})))

  (it "puts Gates after Route, and no Gates trailer for a task without gates"
    (let [rec {:task "t-1" :record "gates" :from "operator" :stage "coder" :route "coder"
               :needs "none" :gates "falsifier"}
          message (record/message rec)]
      (should= (str "kevin gates: t-1\n\n"
                    "Kevin-Task: t-1\nKevin-Record: gates\nKevin-From: operator\n"
                    "Kevin-Stage: coder\nKevin-Route: coder\nKevin-Gates: falsifier\n"
                    "Kevin-Needs: none\n")
               message)
      (should= (assoc rec :sha "abc1234" :commit "par1234")
               (record/parse {:sha "abc1234" :parents ["par1234"] :message message
                              :trailers (drop 2 (clojure.string/split-lines message))}))
      (should (record/recognized? rec))
      (should-not (clojure.string/includes? (record/message (dissoc rec :gates)) "Gates"))))

  (it "ends with Merged-Into for the finished record"
    (should= (str "kevin finished: t-1\n\n"
                  "Kevin-Task: t-1\nKevin-Record: finished\nKevin-From: operator\n"
                  "Kevin-Stage: done\nKevin-Route: coder\nKevin-Needs: none\n"
                  "Kevin-Merged-Into: main\n")
             (record/message {:task "t-1" :record "finished" :from "operator" :stage "done"
                              :route "coder" :needs "none" :merged-into "main"}))))

(describe "a review record"
  (it "names the commit it reviewed in a last trailer and reads it back"
    (let [review {:task "t-1" :record "review" :from "specifier" :stage "specifier" :route "specifier,coder"
                  :needs "approval" :reviewed "0123456789abcdef0123456789abcdef01234567"}
          message (record/message review)]
      (should= "Kevin-Reviewed: 0123456789abcdef0123456789abcdef01234567"
               (last (clojure.string/split-lines message)))
      (should= (assoc review :sha "abc1234" :commit "par1234")
               (record/parse {:sha "abc1234" :parents ["par1234"] :message message
                              :trailers (drop 2 (clojure.string/split-lines message))})))))

(describe "a spec verdict record"
  (it "carries its spec verdict in a trailer that parse reads back"
    (let [rec {:task "t-1" :record "spec-verdict" :from "spec-judge" :spec-verdict "stuck" :stage "specifier"
               :route "specifier,coder" :needs "approval" :text "cap"}
          message (record/message rec)
          lines (clojure.string/split-lines message)]
      (should= ["Kevin-Spec-Verdict: stuck"] (filter #(re-find #"Verdict" %) lines))
      (should= ["spec-verdict" "stuck" "cap"]
               ((juxt :record :spec-verdict :text)
                (record/parse {:sha "s" :parents ["p"] :message message :trailers (drop 4 lines)})))))

  (it "is read from its old form: record verdict and the SwarmForge-Verdict trailer"
    (let [trailers ["Kevin-Task: t-1" "Kevin-Record: verdict" "Kevin-From: judge"
                    "Kevin-Stage: specifier" "Kevin-Needs: approval" "SwarmForge-Verdict: stuck"]
          message (str "kevin verdict: t-1\n\ncap\n\n" (clojure.string/join "\n" trailers) "\n")]
      (should= ["spec-verdict" "judge" "stuck" "cap"]
               ((juxt :record :from :spec-verdict :text)
                (record/parse {:sha "s" :parents ["p"] :message message :trailers trailers})))))

  (it "reads the old trailer on an automatic send-back, and leaves other record types as they are"
    (let [trailers ["Kevin-Task: t-1" "Kevin-Record: changes-requested" "Kevin-From: judge"
                    "SwarmForge-Verdict: continue"]]
      (should= ["changes-requested" "continue"]
               ((juxt :record :spec-verdict)
                (record/parse {:sha "s" :parents ["p"] :message "kevin changes-requested: t-1\n" :trailers trailers}))))))

(describe "backend"
  (it "uses the dispatched backend regardless of session markers"
    (doseq [name record/backends
            claudecode [nil "1"]
            thread [nil "thread-117"]]
      (should= {:backend name :dispatched "dispatched"}
               (record/backend "coder" name claudecode thread))))

  (it "does not fall back to session markers under dispatch"
    (doseq [name [nil "vibe" " claude"]
            claudecode [nil "1"]
            thread [nil "thread-117"]]
      (should-be-nil (record/backend "coder" name claudecode thread))))

  (it "detects Claude only when the Codex marker is blank"
    (doseq [dispatched [nil "" " "]
            thread [nil "" " "]]
      (should= {:backend "claude" :dispatched "session"}
               (record/backend dispatched "codex" "1" thread))))

  (it "detects Codex only when the Claude marker is inactive"
    (doseq [dispatched [nil "" " "]
            claudecode [nil "" "0" "true" " 1"]]
      (should= {:backend "codex" :dispatched "session"}
               (record/backend dispatched "claude" claudecode "thread-117"))))

  (it "omits metadata when both markers are active"
    (should-be-nil (record/backend nil nil "1" "thread-117")))

  (it "omits metadata when neither marker is active"
    (doseq [claudecode [nil "" "0" "true"]
            thread [nil "" " "]]
      (should-be-nil (record/backend nil "codex" claudecode thread)))))

(describe "a record that carries a backend"
  (it "writes the backend and dispatched trailers last and reads them back"
    (let [rec (assoc question :backend "codex" :dispatched "dispatched")
          message (record/message rec)
          lines (clojure.string/split-lines message)]
      (should= ["Kevin-Backend: codex" "Kevin-Dispatched: dispatched"] (take-last 2 lines))
      (should= (assoc rec :sha "abc1234" :commit "par1234")
               (record/parse {:sha "abc1234" :parents ["par1234"] :message message :trailers (drop 4 lines)}))))

  (it "writes neither trailer for a record that carries nothing"
    (should-not (re-find #"Backend|Dispatched" (record/message question))))

  (it "reads a session record"
    (should= ["claude" "session"]
             ((juxt :backend :dispatched)
              (record/parse {:sha "s" :parents ["p"] :message ""
                             :trailers ["Kevin-Record: answer" "Kevin-Backend: claude" "Kevin-Dispatched: session"]}))))

  (it "reads a record with one trailer missing or a value not listed as carrying nothing"
    (doseq [trailers [["Kevin-Backend: claude"]
                      ["Kevin-Dispatched: session"]
                      ["Kevin-Backend: vibe" "Kevin-Dispatched: session"]
                      ["Kevin-Backend: claude" "Kevin-Dispatched: yes"]]]
      (let [rec (record/parse {:sha "s" :parents ["p"] :message "" :trailers (cons "Kevin-Record: handoff" trailers)})]
        (should-be-nil (:backend rec))
        (should-be-nil (:dispatched rec))))))

(describe "same-commit?"
  (it "matches a full sha and its abbreviation either way round"
    (should (record/same-commit? "0123456789abcdef" "0123456"))
    (should (record/same-commit? "0123456" "0123456789abcdef"))
    (should (record/same-commit? "0123456" "0123456")))

  (it "tells different commits and missing ones apart"
    (should-not (record/same-commit? "0123456" "0123457"))
    (should-not (record/same-commit? nil "0123456"))
    (should-not (record/same-commit? "0123456" ""))))

(describe "parse"
  (it "reads a record commit back"
    (should= (assoc question :sha "abc1234" :commit "par1234")
             (record/parse {:sha "abc1234" :parents ["par1234"] :message (record/message question)
                            :trailers (drop 4 (clojure.string/split-lines (record/message question)))})))

  (it "takes the commit of a created record as its own"
    (should= "abc1234" (:commit (record/parse {:sha "abc1234" :parents ["p"] :message "kevin created: t\n\nT\n\nKevin-Record: created\n"
                                               :trailers ["Kevin-Record: created"]}))))

  (it "gives the record the author date of its commit in UTC and the author name"
    (let [rec (record/parse {:sha "s" :parents ["p"] :message "" :trailers ["Kevin-Record: handoff"]
                             :author-time "1772352000" :author-name "Codex Ünï"})]
      (should= "2026-03-01T08:00:00Z" (:time rec))
      (should= "Codex Ünï" (:recorded-by rec))))

  (it "reads the target and the detector of a created record"
    (should= ["add-1234567" "pr-review"]
             ((juxt :fixes :found-by)
              (record/parse {:sha "s" :parents [] :message ""
                             :trailers ["Kevin-Record: created" "Kevin-Fixes: add-1234567"
                                        "Kevin-Found-By: pr-review"]}))))

  (it "keeps a value with a colon"
    (should= "a: b" (:route (record/parse {:sha "s" :parents [] :message "" :trailers ["Kevin-Route: a: b"]}))))

  (it "reads the Rejected trailers of an approval in order, none as an empty list"
    (should= ["DEFECT, LOW: a | b | reason" "C | d"]
             (:rejected (record/parse {:sha "s" :parents ["p"] :message ""
                                       :trailers ["Lore-id: 0badc0de" "Rejected: DEFECT, LOW: a | b | reason"
                                                  "Rejected: C | d" "Kevin-Record: approval"]})))
    (should= [] (:rejected (record/parse {:sha "s" :parents ["p"] :message "" :trailers ["Kevin-Record: approval"]})))
    (should-be-nil (:rejected (record/parse {:sha "s" :parents ["p"] :message ""
                                             :trailers ["Rejected: x | y" "Kevin-Record: handoff"]}))))

  (it "reads an old record that carries an audit refusal count and ignores the count"
    (let [rec (record/parse {:sha "s" :parents ["c1"] :message (str "kevin handoff: t-1\n\ndone\n\nKevin-Audit-" "Refusals: 2\n")
                             :trailers ["Kevin-Task: t-1" "Kevin-Record: handoff" "Kevin-From: coder"
                                        "Kevin-Stage: qa" "Kevin-Route: coder,qa" "Kevin-Needs: none"
                                        (str "Kevin-Audit-" "Refusals: 2")]})]
      (should= {:task "t-1" :record "handoff" :from "coder" :stage "qa" :route "coder,qa" :needs "none"
                :sha "s" :commit "c1" :text "done"}
               rec)
      (should-not-contain "audit" (record/block (assoc rec :files "-"))))))

(describe "rejected-finding"
  (it "splits a Rejected value at its last ' | ' and reads the kind and severity of its prefix"
    (should= {:finding "DEFECT, LOW: a | b" :reason "accepted" :kind "DEFECT" :severity "LOW"}
             (record/rejected-finding "DEFECT, LOW: a | b | accepted"))
    (should= {:finding "PREMISE, CRITICAL: x" :reason "y" :kind "PREMISE" :severity "CRITICAL"}
             (record/rejected-finding "PREMISE, CRITICAL: x | y")))

  (it "has no kind or severity without the prefix"
    (doseq [value ["C | d" "DEFECT, SEVERE: x | y" "defect, low: x | y" "NOTE, LOW: x | y" "DEFECT LOW: x | y"]]
      (should= [nil nil] ((juxt :kind :severity) (record/rejected-finding value)))))

  (it "keeps a value without ' | ' whole as the finding"
    (should= {:finding "x" :reason nil :kind nil :severity nil} (record/rejected-finding "x"))))

(describe "role-commits"
  (it "takes the commit of a record made on another record from that record"
    (should= ["c0" "c0" "r1" "r1" "r1"]
             (map :commit (record/role-commits [{:record "created" :sha "c0" :commit "c0"}
                                                {:record "question" :sha "q1" :commit "c0"}
                                                {:record "review" :sha "v1" :commit "r1"}
                                                {:record "approval" :sha "a1" :commit "v1"}
                                                {:record "handoff" :sha "h1" :commit "a1"}])))))

(describe "with-files"
  (it "lists the paths since the commit of the previous created, review or handoff record"
    (let [diffs {["c0" "c1"] ["a.clj"] ["c1" "c2"] []}]
      (should= [nil nil "a.clj" "-"]
               (map :files (record/with-files [{:record "created" :commit "c0"}
                                               {:record "question"}
                                               {:record "review" :commit "c1"}
                                               {:record "handoff" :commit "c2"}]
                                              (fn [from to] (diffs [from to])))))))

  (it "lists at most 40 paths"
    (should= (str (clojure.string/join "," (map str (range 40))) ",+2 more")
             (record/files-value (map str (range 42)))))

  (it "lists exactly 40 paths in full"
    (should= (clojure.string/join "," (map str (range 40)))
             (record/files-value (map str (range 40))))))

(describe "block of a record with a spec verdict"
  (it "prints the spec verdict after from, and a spec verdict record's text as reason"
    (should= "type: spec-verdict\nfrom: spec-judge\nspec-verdict: stuck\nreason: cap\n  used"
             (record/block {:record "spec-verdict" :from "spec-judge" :spec-verdict "stuck" :text "cap\nused"}))
    (should= "type: changes-requested\nfrom: spec-judge\nspec-verdict: continue\nreason: new findings"
             (record/block {:record "changes-requested" :from "spec-judge" :spec-verdict "continue" :text "new findings"}))))

(describe "block"
  (it "renders the keys of the record type, later lines of a value indented"
    (should= "type: question\nfrom: coder\nquestion: Which?\n  1) a" (record/block question)))

  (it "renders a handoff"
    (should= "type: handoff\nfrom: coder\nto: qa\nbranch: swarm/t-1\ncommit: c1\nfiles: -\nsummary: done"
             (record/block {:task "t-1" :record "handoff" :from "coder" :stage "qa" :commit "c1"
                            :files "-" :text "done"})))

  (it "renders a created record"
    (should= "type: created\nfrom: operator\nbranch: swarm/t-1\ncommit: c0\nroute: coder"
             (record/block {:task "t-1" :record "created" :from "operator" :commit "c0" :route "coder"})))

  (it "renders the target and the detector of a created record after its route"
    (should= "type: created\nfrom: operator\nbranch: swarm/t-1\ncommit: c0\nroute: coder\nfixes: #7\nfound-by: ci"
             (record/block {:task "t-1" :record "created" :from "operator" :commit "c0" :route "coder"
                            :fixes "#7" :found-by "ci"}))
    (should= "type: created\nfrom: operator\nbranch: swarm/t-1\ncommit: c0\nroute: coder\nfixes: #7"
             (record/block {:task "t-1" :record "created" :from "operator" :commit "c0" :route "coder" :fixes "#7"})))

  (it "renders a finished record"
    (should= "type: finished\nfrom: operator\nmerged-into: main"
             (record/block {:record "finished" :from "operator" :merged-into "main"})))

  (it "renders an answer, a change request and a route change"
    (should= "type: answer\nfrom: operator\nanswer: yes"
             (record/block {:record "answer" :from "operator" :text "yes"}))
    (should= "type: changes-requested\nfrom: operator\nreason: vague"
             (record/block {:record "changes-requested" :from "operator" :text "vague"}))
    (should= "type: route\nfrom: operator\nroute: coder,qa"
             (record/block {:record "route" :from "operator" :route "coder,qa"})))

  (it "renders a gates change, none when it clears them"
    (should= "type: gates\nfrom: operator\ngates: falsifier"
             (record/block {:record "gates" :from "operator" :gates "falsifier"}))
    (should= "type: gates\nfrom: operator\ngates: none"
             (record/block {:record "gates" :from "operator"})))

  (it "ends the block of a record that carries a backend with a backend line"
    (should= "type: answer\nfrom: operator\nanswer: yes\nbackend: claude session"
             (record/block {:record "answer" :from "operator" :text "yes" :backend "claude" :dispatched "session"}))
    (should= "type: review\nfrom: specifier\ncommit: c1\nfiles: -\nsummary: ready\nbackend: codex dispatched"
             (record/block {:record "review" :from "specifier" :commit "c1" :files "-" :text "ready"
                            :backend "codex" :dispatched "dispatched"})))

  (it "renders only the type and the sender of a record without fields"
    (should= "type: approval\nfrom: operator"
             (record/block {:record "approval" :from "operator"}))))

(defn- created-message [title request]
  (record/message {:task "t-1" :record "created" :from "operator" :text (record/created-text title request)
                   :stage "coder" :route "coder" :needs "none"}))

(describe "title and request"
  (it "go in the created message as the title, a blank line and the request"
    (should= (str "kevin created: t-1\n\nAdd login\n\nUsers log in.\n\nWith email.\n\n"
                  "Kevin-Task: t-1\nKevin-Record: created\nKevin-From: operator\n"
                  "Kevin-Stage: coder\nKevin-Route: coder\nKevin-Needs: none\n")
             (created-message "Add login" "Users log in.\n\nWith email.\n")))

  (it "read back from the parsed created record, blank lines in the request kept"
    (let [message (created-message "Add login" "Users log in.\n\n\nWith email.")]
      (should= {:title "Add login" :request "Users log in.\n\n\nWith email."}
               (record/title-and-request
                (:text (record/parse {:sha "s" :parents ["p"] :message message
                                      :trailers (take-last 6 (clojure.string/split-lines message))}))))))

  (it "read back from the task file of a task made before kevin kept them in the created record"
    (should= {:title "Add login" :request "Users log in.\n\nWith email."}
             (record/read-task-file "---\nid: t-1\ncreated: 2026-10-27\n---\n\n# Add login\n\nUsers log in.\n\nWith email.\n")))

  (it "puts a title on one line"
    (should= "Add login now" (record/one-line " Add\n login \t now\n"))))

(describe "record-trailer"
  (it "is the first trailer key that starts with Kevin- in any case"
    (should= "kevin-needs" (record/record-trailer ["Tested" "kevin-needs" "Kevin-Task"])))

  (it "is the first trailer key that starts with the legacy SwarmForge- in any case"
    (should= "SWARMFORGE-TASK" (record/record-trailer ["Tested" "SWARMFORGE-TASK" "Kevin-Task"])))

  (it "is nil when there is none"
    (should= nil (record/record-trailer ["Tested" "KevinX" "SwarmForgeX"]))))

(describe "legacy records"
  (it "read each SwarmForge-<name> trailer as Kevin-<name>"
    (let [trailers ["SwarmForge-Task: t-1" "SwarmForge-Record: handoff" "SwarmForge-From: coder"
                    "SwarmForge-Stage: qa" "SwarmForge-Route: coder,qa" "SwarmForge-Needs: none"
                    "SwarmForge-Backend: codex" "SwarmForge-Dispatched: session"]]
      (should= ["t-1" "handoff" "coder" "qa" "coder,qa" "none" "codex" "session"]
               ((juxt :task :record :from :stage :route :needs :backend :dispatched)
                (record/parse {:sha "s" :parents ["p"] :message "sf handoff: t-1\n" :trailers trailers})))))

  (it "read the legacy SwarmForge-Verdict and SwarmForge-Spec-Verdict as Kevin-Spec-Verdict"
    (doseq [key ["SwarmForge-Verdict" "SwarmForge-Spec-Verdict"]]
      (should= "stuck" (:spec-verdict (record/parse {:sha "s" :parents ["p"] :message "x\n"
                                                     :trailers ["SwarmForge-Task: t-1" "SwarmForge-Record: spec-verdict"
                                                                (str key ": stuck")]})))))

  (it "keep the Kevin-<name> value when a record holds both forms"
    (should= "qa" (:stage (record/parse {:sha "s" :parents ["p"] :message "x\n"
                                         :trailers ["Kevin-Task: t-1" "Kevin-Record: handoff"
                                                    "SwarmForge-Stage: coder" "Kevin-Stage: qa"]}))))

  (it "match the grep pattern of either trailer family"
    (let [pattern (re-pattern (record/trailer-grep "Task" "t-1$"))]
      (should (re-find pattern "Kevin-Task: t-1"))
      (should (re-find pattern "SwarmForge-Task: t-1"))
      (should-not (re-find pattern "Other-Task: t-1"))
      (should-not (re-find pattern "Kevin-Task: t-10"))))

  (it "name a task trailer line and a record key in either family"
    (should (record/task-trailer? "SwarmForge-Task: t-1"))
    (should (record/task-trailer? "Kevin-Task: t-1"))
    (should-not (record/task-trailer? "Tested: Kevin-Task: t-1"))
    (should (record/record-key? "SwarmForge-Record"))
    (should (record/record-key? "Kevin-Record"))
    (should-not (record/record-key? "Kevin-Task"))
    (should-not (record/record-key? nil))))

(describe "new-id"
  (it "is the slug and the first hex that no task has"
    (should= "add-login-3333333"
             (record/new-id "Add login" ["1111111" "2222222"] ["1111111" "2222222" "3333333"]))))

(describe "milestone?"
  (it "is true for created, review and handoff records"
    (should= [true true true false false]
             (map #(record/milestone? {:record %}) ["created" "review" "handoff" "question" "approval"]))))

(defn- records [& kinds]
  (map-indexed (fn [i kind] {:record kind :text (str i)}) kinds))

(describe "brief"
  (it "keeps every record when there are at most limit other records"
    (let [all (records "created" "question" "answer" "route")]
      (should= {:records all :omitted 0} (record/brief all 2))))

  (it "leaves out the earliest other records beyond limit, in record order"
    (let [all (records "created" "route" "review" "handoff")]
      (should= {:records (drop 2 all) :omitted 2} (record/brief all 2))))

  (it "keeps every question, answer and changes-requested record"
    (let [all (vec (records "created" "question" "answer" "review" "changes-requested" "route" "handoff"))]
      (should= {:records [(all 1) (all 2) (all 4) (all 5) (all 6)] :omitted 2}
               (record/brief all 2))))

  (it "tells equal records apart by position"
    (let [route {:record "route" :route "a,b"}]
      (should= {:records [route] :omitted 2} (record/brief [route route route] 1)))))

(describe "rejected-refusal"
  (it "accepts a finding and a reason split at the last ' | '"
    (should-be-nil (record/rejected-refusal "DEFECT, LOW: a | b is wrong | accepted"))
    (should-be-nil (record/rejected-refusal "A | b")))

  (it "refuses a value with no ' | '"
    (should= "--rejected needs '<finding> | <reason>', got 'A|b'" (record/rejected-refusal "A|b"))
    (should= "--rejected needs '<finding> | <reason>', got 'A'" (record/rejected-refusal "A")))

  (it "refuses a blank finding or reason around the last ' | '"
    (doseq [value [" | b" "A | " "A |   " "A | b |  " "  |  "]]
      (should= (str "--rejected needs a finding and a reason around its last ' | ', got '" value "'")
               (record/rejected-refusal value))))

  (it "refuses a value of more than one line"
    (doseq [value ["A | b\nc" "A\n | b" "A | b\rc"]]
      (should= "--rejected takes one line" (record/rejected-refusal value)))))

(describe "link-refusal"
  (it "is nil without a link, for a pull request and for a task id"
    (should= nil (record/link-refusal {}))
    (should= nil (record/link-refusal {:fixes "#115" :found-by "ci"}))
    (should= nil (record/link-refusal {:fixes "add" :found-by "pr-review"}))
    (should= nil (record/link-refusal {:fixes "add" :found-by "operator"}))
    (should= nil (record/link-refusal {:fixes "#7"})))

  (it "refuses another detector before a missing target and a bad target"
    (should= "--found-by needs pr-review, ci or operator, got 'lint'" (record/link-refusal {:found-by "lint"}))
    (should= "--found-by needs pr-review, ci or operator, got 'lint'" (record/link-refusal {:fixes "#0" :found-by "lint"})))

  (it "refuses a detector without a target before a bad target"
    (should= "--found-by needs --fixes" (record/link-refusal {:found-by "ci"})))

  (it "refuses an empty target and a # target that is not a number without a leading 0"
    (doseq [target ["" "#" "#0" "#012" "#12a" "#-1"]]
      (should= (str "--fixes needs a task id or '#<number>', got '" target "'")
               (record/link-refusal {:fixes target})))))

(describe "lore-refusal"
  (it "accepts a Directive value without a ' | ' and a Rejected value with one"
    (should-be-nil (record/lore-refusal "Directive: Operator chose spike"))
    (should-be-nil (record/lore-refusal "Rejected: the advice | operator chose a feature")))

  (it "refuses a Rejected value without a finding and a reason"
    (should= "--lore Rejected needs '<finding> | <reason>', got 'only a finding'"
             (record/lore-refusal "Rejected: only a finding")))

  (it "writes the trailer with the value trimmed"
    (should= "Directive: Operator chose spike" (record/lore-trailer "Directive:   Operator chose spike  "))))
