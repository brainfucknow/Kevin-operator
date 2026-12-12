(ns kevin.dispatch
  "Headless role runs on a backend CLI, or on a Mistral Workflow when no CLI is
  on PATH and MISTRAL_API_KEY is set."
  (:require [babashka.fs :as fs]
            [babashka.process :as p]
            [clojure.string :as str]
            [kevin.config :as config]
            [kevin.flow :as flow]
            [kevin.record :as record]
            [kevin.installed :as installed]
            [kevin.shell :as shell]
            [kevin.store :as store]
            [kevin.task :as task]))

(def backends
  "The backends dispatch runs: the CLI backends a record can name, plus the
  Mistral Workflow backend."
  record/backends)

(def cli-backends
  "The backends that need their CLI on PATH; mistral is detected by
  MISTRAL_API_KEY instead."
  (vec (remove #{"mistral"} record/backends)))

(defn- kevin-mistral-path []
  (str (fs/path (installed/home) "bin" "kevin-mistral")))

(defn- bb-bin []
  (or (fs/which "bb") "bb"))

(defn- mistral-command
  "The command that runs role on task id as one Mistral Workflow execution:
  kevin-mistral pushes the task branch, starts a kevin-role execution, waits
  for it, and fetches the branch back."
  [role id]
  [(bb-bin) (kevin-mistral-path) "dispatch" role id])

(defn- role-prompt [role short]
  (let [home (installed/home)
        prompt (config/prompt-file role)]
    (if (config/gate? role)
      (str "You are the Kevin '" role "' gate. Read " prompt ", then audit the specification of task " short " that waits for approval. Start with: kevin show " short ". Change nothing: no edits, no commits, no kevin command that records. End with your report.")
      (str "You are the Kevin '" role "' role. Read " home "/constitution.md and follow its reading instructions, then read " prompt ", then do your role's work for task " short ". Start with: kevin start " short))))

(defn- detect-backend []
  (or (shell/kevin-env "BACKEND" nil)
      (some #(when (fs/which %) %) cli-backends)
      (when (shell/env "MISTRAL_API_KEY" nil) "mistral")
      (shell/die "no backend found (claude, codex, copilot, mistral); set KEVIN_BACKEND or MISTRAL_API_KEY")))

(defn- extra-args
  "The words of KEVIN_<name> (or its legacy form), or nil."
  [name]
  (some-> (shell/kevin-env name nil) str/trim (str/split #"\s+")))

(defn- command-for
  "The backend command that runs role on prompt. A gate runs without edit
  permissions: claude in its default permission mode with the editing tools
  disallowed, codex in its read-only sandbox, copilot with the write tool
  denied."
  [backend role prompt]
  (let [tier (config/role-field role 2)
        model (config/tier-field tier ({"claude" 2 "codex" 3 "copilot" 4} backend 2))
        gate? (config/gate? role)]
    (case backend
      "claude" (concat ["claude" "-p" "--permission-mode" (if gate? "default" "acceptEdits")]
                       (when gate? ["--disallowedTools=Edit" "--disallowedTools=Write" "--disallowedTools=NotebookEdit"])
                       (when (and model (not= "inherit" model)) ["--model" model])
                       (extra-args "CLAUDE_ARGS")
                       [prompt])
      "codex" (concat ["codex" "exec" "--sandbox" (if gate? "read-only" "workspace-write")]
                      ["-c" (str "model_reasoning_effort=\"" model "\"")]
                      (extra-args "CODEX_ARGS")
                      [prompt])
      "copilot" (concat ["copilot" "-p" prompt "--model" (str model)]
                        (when gate? ["--deny-tool=write"])
                        (extra-args "COPILOT_ARGS"))
      (shell/die "unknown backend '" backend "'"))))

(defn- pipeline-command
  "The command that runs the whole task as one kevin-pipeline execution."
  [id]
  [(bb-bin) (kevin-mistral-path) "run" id])

(defn dispatch [[role id-arg backend]]
  (when (str/blank? role) (shell/die "dispatch needs a role"))
  (shell/quietly config/check)
  (config/require-agent role)
  (when (config/spec-judge? role)
    (shell/die "'" role "' is the spec-judge: it needs the spec revision's gate reports and runs only as a subagent of the session"))
  (when (config/advisor? role)
    (shell/die "'" role "' is the advisor: it advises the operator in the session and runs only as a subagent of the session"))
  (let [id (store/resolve-id id-arg)
        _ (store/refuse-unclosed! id)
        backend (or (not-empty backend) (detect-backend))
        command (vec (if (= "mistral" backend)
                       (mistral-command role id)
                       (command-for backend role (role-prompt role id))))
        dir (task/worktree! id)
        _ (flush)
        {:keys [exit]} (try (p/shell {:cmd command :dir dir :continue true
                                      :extra-env {"KEVIN_DISPATCHED" role "KEVIN_BACKEND" backend "KEVIN_ROLE" role}})
                            (catch java.io.IOException e
                              (shell/die backend ": " (ex-message e))))]
    (when-not (zero? exit) (shell/fail exit nil))))

(defn- gate-snapshot
  "What a gate must leave as it found it: the task's state, and the HEAD and
  status of the task worktree."
  [id]
  (let [dir (task/worktree! id)]
    [(store/state id)
     (shell/chomp (shell/must {:dir dir} "git" "rev-parse" "HEAD"))
     (shell/must {:dir dir} "git" "status" "--porcelain")]))

(defn- run-gates
  "Dispatches each of the task's gates on the specification of id that waits
  for approval; none when its gates are none. A gate reports; it must not
  record, commit or edit."
  [id backend]
  (let [before (gate-snapshot id)]
    (doseq [gate (flow/gates-list (:gates (first before)))]
      (dispatch [gate id backend])
      (when (not= before (gate-snapshot id))
        (shell/die "gate " gate " changed task " id "; a gate only reports")))))

(defn- report-done [id]
  (println (str "DONE: " id (when-not (store/spike? id) (str "; run: kevin finish " id)))))

(defn- run-mistral
  "One kevin-pipeline execution drives the task as far as it can without
  the operator: kevin-mistral run polls it, then fetches the task branch back.
  Exit 0 means done, 2 means the task waits on the operator."
  [id]
  (let [dir (task/worktree! id)
        _ (flush)
        {:keys [exit]} (try (p/shell {:cmd (pipeline-command id) :dir dir :continue true})
                            (catch java.io.IOException e
                              (shell/die "mistral: " (ex-message e))))]
    (cond
      (zero? exit) (report-done id)
      (= 2 exit) (do (println (str "BLOCKED: " id " needs:" (:needs (store/state id))))
                     (shell/fail 2 nil))
      :else (shell/fail (if (pos? exit) exit 1) nil))))

(defn- run-stages
  "Dispatches stage after stage until the task is done (exit 0) or waits on the
  operator (exit 2). When a stage it dispatched asked for approval, it first
  runs the task's gates on that specification. It stops when a stage it dispatched
  added a record of the operator's."
  [id backend]
  (loop [dispatched? false]
    (let [{:keys [stage needs] :as state} (store/state id)]
      (cond
        (= "done" stage)
        (report-done id)

        (flow/waiting? state)
        (do (when (and dispatched? (= "approval" needs))
              (run-gates id backend))
            (println (str "BLOCKED: " id " needs:" needs))
            (shell/fail 2 nil))

        :else
        (let [before (count (store/open-records id))]
          (dispatch [stage id backend])
          (when-let [{:keys [record]} (flow/operator-record (drop before (store/open-records id)))]
            (shell/die "stage:" stage " added the operator's " record " record; only the operator approves, rejects, answers and routes"))
          (when (let [after (store/state id)]
                  (and (= stage (:stage after)) (not (flow/waiting? after))))
            (shell/die "stage:" stage " made no progress"))
          (recur true))))))

(defn run
  "Dispatches stage after stage until the task is done (exit 0) or waits on the
  operator (exit 2). The backend is resolved before choosing the
  implementation, so an auto-detected mistral backend also takes the single
  pipeline execution."
  [[id-arg backend]]
  (let [id (store/resolve-id id-arg)
        _ (store/refuse-unclosed! id)
        backend (or (not-empty backend) (detect-backend))]
    (if (= "mistral" backend)
      (run-mistral id)
      (run-stages id backend))))
