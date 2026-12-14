(ns kevin.cli-spec
  (:require [babashka.fs :as fs]
            [clojure.string :as str]
            [speclj.core :refer [around describe it should-contain should=]]
            [kevin.cli :as cli]
            [kevin.convert :as convert]
            [kevin.repo-support :as support :refer [with-repo]]
            [kevin.installed :as installed]
            [kevin.options :as options]
            [kevin.shell :as shell]
            [kevin.task :as task]))

(defn- kevin [& args]
  (support/captured #(cli/main (vec args))))

(describe "main"
  (around [it] (with-repo it))

  (it "prints the usage without a command and for help"
    (doseq [args [[] [""] ["-h"] ["--help"] ["help"]]]
      (should-contain "usage: kevin <command>" (:out (apply kevin args)))))

  (it "stops at an unknown command"
    (should= {:out "" :err "unknown command 'nope' (try kevin --help)" :status 1}
             (dissoc (kevin "nope") :result)))

  (it "prints the roles and the routes"
    (should= "specifier\ncoder\ncleaner" (:out (kevin "roles")))
    (should= (:out (kevin "roles")) (:out (kevin "pipeline")))
    (should= "feature    specifier,coder,cleaner\nquick      coder" (:out (kevin "routes"))))

  (it "prints the gates, none by default"
    (should= "" (:out (kevin "gates")))
    (spit (str support/*dir* "/kevin/roles/falsifier.md") "# falsifier\n\nAudits.\n")
    (support/write-conf! support/*dir* "roles.conf" "specifier frontier subagent\nfalsifier strong subagent gate\ncoder strong subagent\n")
    (should= "falsifier" (:out (kevin "gates")))
    (should= "specifier\ncoder" (:out (kevin "roles"))))

  (it "checks the catalogue"
    (should= "CHECK: ok (3 roles, 2 routes)" (:out (kevin "check"))))

  (it "runs a task command with the arguments after it"
    (let [id (:out (kevin "new" "Add login"))]
      (should= "specifier" (:out (kevin "stage" id)))
      (should-contain "REVIEW:" (:out (kevin "review" id "-m" "spec")))
      (should-contain (str "HANDOFF: " id " specifier -> coder") (:out (kevin "approve" id)))))

  (it "hands the rest to kevin tool and fails with its status"
    (should-contain "usage: kevin tool" (:out (kevin "tool" "--help")))
    (should= 1 (:status (kevin "tool" "nope")))))

(describe "runtime commands"
  (around [it] (with-repo #(with-redefs [installed/version (constantly "0.2.0")] (it))))

  (it "prints the runtime version and home"
    (should= "0.2.0" (:out (kevin "version")))
    (should= (installed/home) (:out (kevin "home"))))

  (it "lists the runtime commands in the usage"
    (doseq [entry ["  version " "  home " "  init [--convert] " "  cs|fs|vb|js|rb|java|cpp|mojo|rust|py|mistral "]]
      (should-contain entry (:out (kevin "help")))))

  (it "runs kevin init, or kevin init --convert, and refuses other arguments"
    (with-redefs [task/init (fn [args] (print "init" args))
                  convert/convert (fn [] (print "convert"))]
      (should= "init []" (:out (kevin "init")))
      (should= "convert" (:out (kevin "init" "--convert")))
      (should= {:out "" :err "init takes [--convert]" :status 1}
               (dissoc (kevin "init" "--force") :result))))

  (it "refuses a command when the project needs a newer runtime"
    (spit (str support/*dir* "/kevin/project.md") "# Mine\nMinimum Kevin version: 0.3.0\n")
    (should= {:out ""
              :err (str "this project needs Kevin 0.3.0 or newer; this runtime is 0.2.0 at " (installed/home) "."
                        " Run install.sh --user from a Kevin plugin at 0.3.0 or newer.")
              :status 1}
             (dissoc (kevin "ls") :result))
    (should= 1 (:status (kevin "commit-msg" "coder" "/no/such/file"))))

  (it "refuses a malformed minimum"
    (spit (str support/*dir* "/kevin/project.md") "Minimum Kevin version: soon\n")
    (should= "kevin/project.md: Minimum Kevin version must be <major>.<minor>.<patch>, not 'soon'"
             (:err (kevin "ls"))))

  (it "runs help, version and home whatever the project needs"
    (spit (str support/*dir* "/kevin/project.md") "Minimum Kevin version: 9.0.0\n")
    (doseq [command ["help" "version" "home"]]
      (should= 0 (:status (kevin command)))))

  (it "checks nothing outside a git repository"
    (spit (str support/*dir* "/kevin/project.md") "Minimum Kevin version: 9.0.0\n")
    (with-redefs [shell/main-root (constantly nil)]
      (should= 0 (:status (kevin "roles")))))

  (it "runs a runtime command as a subcommand, with its arguments and exit status"
    (let [bin (fs/path (installed/home) "bin")
          out (str (fs/path support/*dir* "args"))]
      (fs/create-dirs bin)
      (doseq [name ["cs" "fs" "vb" "js" "rb" "java" "cpp" "rust" "py" "mistral"]
              :let [script (fs/path bin (str "kevin-" name))]]
        (spit (str script) (str "#!/usr/bin/env bash\necho \"" name " $*\" > '" out "'\nexit 3\n"))
        (fs/set-posix-file-permissions script "rwxr-xr-x")
        (should= 3 (:status (kevin name "a b" "c")))
        (should= (str name " a b c\n") (slurp out))))))

(def ^:private new-entry
  "The new entry of the global usage, as the specification quotes it."
  (str/join "\n" ["  new <title> [-m text | -F file] [--route NAME|a,b,c] [--gates <gates>]"
                  "      [--fixes <id>|'#N' [--found-by pr-review|ci|operator]]"
                  "                                  create a task on a route; prints its id. <gates> is a"
                  "                                  comma list of gate roles, or none (the default)"]))

(def ^:private usage-lines
  {"ask" "  ask <id> <text>                 record a question and stop: needs operator"
   "answer" "  answer <id> <text>              answer a role's question and clear needs operator"
   "reject" "  reject <id> <text>              send the specification back to the specifier"})

(def ^:private option-refusals
  {"new" "new needs a title that does not start with '-'"
   "ask" "ask needs a question that does not start with '-'"
   "answer" "answer needs text that does not start with '-'"
   "reject" "reject needs a reason that does not start with '-'"})

(describe "option-like free arguments"
  (around [it] (with-repo it))

  (it "prints the new usage entry for new --help and -h and creates no task"
    (doseq [title ["--help" "-h" " --help "]]
      (let [{:keys [out err status]} (kevin "new" title)]
        (should= (str/trim new-entry) out)
        (should= "" err)
        (should= 0 status)))
    (should= (str new-entry "\n") (with-out-str (cli/main ["new" "--help"])))
    (should= "" (:out (kevin "ls"))))

  (it "refuses every other '-'-prefixed title and creates no task"
    (doseq [args [["-x"] ["--"] ["--bogus"] ["-m" "body"] [" -x "]]]
      (let [{:keys [out err status]} (apply kevin "new" args)]
        (should= "" out)
        (should= (option-refusals "new") err)
        (should= 1 status)))
    (should= "" (:out (kevin "ls"))))

  (it "prints the command's own usage line for ask/answer/reject <id> --help and -h, recording nothing"
    (let [id (:out (kevin "new" "Probe"))]
      (doseq [cmd ["ask" "answer" "reject"] title ["--help" "-h" " --help "]]
        (let [before (:out (kevin "show" id))
              {:keys [out err status]} (kevin cmd id title)]
          (should= (str/trim (usage-lines cmd)) out)
          (should= "" err)
          (should= 0 status)
          (should= before (:out (kevin "show" id)))))
      (should= (str (usage-lines "ask") "\n")
               (with-out-str (cli/main ["ask" id "--help"])))))

  (it "refuses every other '-'-prefixed text of ask/answer/reject, recording nothing"
    (let [id (:out (kevin "new" "Probe"))]
      (doseq [cmd ["ask" "answer" "reject"] text ["-x" "--help extra"]]
        (let [before (:out (kevin "show" id))
              {:keys [out err status]} (kevin cmd id text)]
          (should= "" out)
          (should= (option-refusals cmd) err)
          (should= 1 status)
          (should= before (:out (kevin "show" id)))))))

  (it "keeps the state checks after the text check"
    (let [id (:out (kevin "new" "Probe"))]
      (let [{:keys [out status]} (kevin "reject" id "--help")]
        (should= (str/trim (usage-lines "reject")) out)
        (should= 0 status)
        (should= (option-refusals "reject") (:err (kevin "reject" id "-x"))))))

  (it "keeps the unchanged behavior around the new checks"
    (let [id (:out (kevin "new" "Real title"))]
      (should= "specifier" (:out (kevin "stage" id)))
      (should-contain "ASKED" (:out (kevin "ask" id "why?")))
      (should-contain "ANSWERED" (:out (kevin "answer" id "see --gates")))
      (should= "new needs a title" (:err (kevin "new")))
      (should= "ask needs a question" (:err (kevin "ask" id)))
      (should-contain "usage: kevin <command>" (:out (kevin "--help"))))))

(def ^:private core-commands
  ["init" "new" "route" "gates" "ls" "show" "answer" "approve" "reject" "spec-verdict"
   "finish" "next" "start" "handoff" "ask" "review" "roles" "routes" "stage"
   "spec-revisions" "harvest" "dispatch" "run" "adapters" "agent" "check" "version"
   "home" "commit-msg"])

(defn- entries
  "Every usage entry of command in the full usage, by the entry rule: a line
  that starts with two spaces, the command and a space, and the lines right
  after it that start with three or more spaces."
  [command]
  (let [lines (vec (str/split-lines (:out (kevin "--help"))))]
    (->> (range (count lines))
         (filter #(str/starts-with? (lines %) (str "  " command " ")))
         (mapcat (fn [at] (cons (lines at) (take-while #(str/starts-with? % "   ") (subvec lines (inc at))))))
         (str/join "\n"))))

(defn- task-tree
  "Everything help must leave as it was: the refs, the worktrees, the status
  and the records of task id."
  [id]
  [(support/git support/*dir* "for-each-ref")
   (support/git support/*dir* "worktree" "list")
   (support/git support/*dir* "status" "--porcelain" "--ignored")
   (:out (kevin "show" id))])

(describe "command help"
  (around [it] (with-repo it))

  (it "prints each core command's usage entry, alone, for a help token in either help position"
    (let [id (:out (kevin "new" "Probe"))
          before (task-tree id)]
      (doseq [command core-commands token ["--help" "-h"]
              args [[token] [id token] ["nosuch" token]]]
        (let [entry (entries (if (= "pipeline" command) "roles" command))]
          (should-contain (str "  " command " ") entry)
          (should= {:out (str/trim entry) :err "" :status 0}
                   (dissoc (apply kevin command args) :result))))
      (should= before (task-tree id))))

  (it "prints the entry without trimming its first line"
    (should= (str (str/join "\n" (str/split-lines (entries "show"))) "\n")
             (with-out-str (cli/main ["show" "--help"]))))

  (it "prints both gates entries for gates, and the roles entry for pipeline"
    (should= (str/join "\n" ["gates <id> [<gates>]            print the task's gates, one per line, or change them"
                             "  gates                           print the gate roles of roles.conf: the gates a task can choose"])
             (:out (kevin "gates" "--help")))
    (should= (:out (kevin "roles" "-h")) (:out (kevin "pipeline" "-h")))
    (should= (str/trim (entries "roles")) (:out (kevin "pipeline" "x" "--help")))
    (should= "" (entries "pipeline")))

  (it "fails first for an unknown command, also when the project needs a newer runtime"
    (spit (str support/*dir* "/kevin/project.md") "Minimum Kevin version: 99.0.0\n")
    (should= {:out "" :err "unknown command 'nope' (try kevin --help)" :status 1}
             (dissoc (kevin "nope" "--help") :result)))

  (it "runs before the runtime check, the dispatch check and outside a git repository"
    (spit (str support/*dir* "/kevin/project.md") "Minimum Kevin version: 99.0.0\n")
    (should= 1 (:status (kevin "ls")))
    (should= [0 (str/trim (entries "ls"))] ((juxt :status :out) (kevin "ls" "--help")))
    (with-redefs [shell/kevin-env (fn [name default] (if (= "DISPATCHED" name) "coder" default))]
      (should= [0 (str/trim (entries "approve"))] ((juxt :status :out) (kevin "approve" "x" "-h"))))
    (with-redefs [shell/main-root (constantly nil)]
      (should= [0 (str/trim (entries "start"))] ((juxt :status :out) (kevin "start" "--help")))))

  (it "records nothing for handoff, review and start with a lone help token after the id"
    (let [id (:out (kevin "new" "Probe"))
          before (task-tree id)]
      (doseq [command ["handoff" "review" "start" "adapters"]]
        (should= 0 (:status (kevin command id "--help"))))
      (should= before (task-tree id))))

  (it "keeps a help token outside a help position as before"
    (let [id (:out (kevin "new" "Probe"))]
      (should-contain "ASKED" (:out (kevin "ask" id "why" "does" "--help" "fail")))
      (should-contain "why does --help fail" (:out (kevin "show" id)))
      (should-contain (str "TASK: " id) (:out (kevin "show" id "--help" "x")))
      (should-contain "REVIEW:" (:out (kevin "review" id "-m" "--help")))
      (should-contain "summary: --help" (:out (kevin "show" id)))))

  (it "passes help tokens to the wrapper commands' own programs"
    (let [bin (fs/path (installed/home) "bin")
          out (str (fs/path support/*dir* "args"))
          script (fs/path bin "kevin-cs")]
      (fs/create-dirs bin)
      (spit (str script) (str "#!/usr/bin/env bash\necho \"cs $*\" > '" out "'\n"))
      (fs/set-posix-file-permissions script "rwxr-xr-x")
      (doseq [args [["--help"] ["x" "-h"]]]
        (should= 0 (:status (apply kevin "cs" args)))
        (should= (str "cs " (str/join " " args) "\n") (slurp out))))
    (should= {:out "" :status 1} (select-keys (kevin "tool" "x" "--help") [:out :status])))

  (it "names both help positions and the wrapper exceptions in the usage header"
    (let [header (str/join "\n" (take 6 (str/split-lines options/usage)))]
      (should-contain "<command> <arg> --help" header)
      (should-contain "tool" header)
      (should-contain "cs|fs|vb|js|rb|java|cpp|mojo|rust|py|mistral" header))))

(describe "main-with"
  (it "is 0 and prints nothing after a command that succeeds"
    (should= {:out "" :err "" :status 0 :result 0} (support/captured #(shell/main-with "p: " (constantly nil)))))

  (it "prints the message after the prefix and gives the exit status of the failure"
    (let [{:keys [err result]} (support/captured #(shell/main-with "p: " (fn [] (shell/fail 3 "broke"))))]
      (should= ["p: broke" 3] [err result])))

  (it "is 1 for an exception without a status and stays quiet for a blank message"
    (let [{:keys [err result]} (support/captured #(shell/main-with "p: " (fn [] (throw (Exception. "boom")))))]
      (should= ["p: boom" 1] [err result]))
    (should= {:out "" :err "" :status 0 :result 3} (support/captured #(shell/main-with "p: " (fn [] (shell/fail 3 nil)))))))
