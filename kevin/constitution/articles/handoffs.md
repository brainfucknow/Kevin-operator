# Handoff Rules

A task is its branch, `swarm/<id>`. Roles pass work by committing on the task
branch, and `kevin` records each handoff as a commit on it. All task bookkeeping
goes through `kevin`; never write a `Kevin-*` trailer by
hand. `kevin start` and `kevin show` print the records;
`kevin/handoff-protocol.md` describes the task branch.

## Receiving Work
- `kevin next <role>` prints the ids of tasks waiting at `stage:<role>`, or `NO_TASK`. If it prints `NO_TASK`, stop; there is nothing for your role.
- `kevin start <id>` prints the request, stage, branch, `DIR:`, recent records, all operator questions/answers/change requests, and decision Lore. Use this as the task; the latest handoff's `files:` names the received changes. Follow answers and `Directive:` trailers. `RECORDS:` and `LORE-OMITTED:` mark omissions; use `kevin show <id>` for full history and evidence. The [protocol](../../handoff-protocol.md#what-kevin-start-leaves-out) defines the brief.
- When the task has no specification commit, the request that `kevin start` prints, with every `answer` record, is the approved criteria. The checks the request names are its QA.
- Work in the printed `DIR:`. The branch already carries every earlier role's commits.
- If you were given a task id in your prompt, start that task. Do not take another.

## Sending Work
- Record decisions and verification evidence under the shared [Lore rules](workflow.md#lore-trailers).
- Commit first. `kevin handoff` refuses an uncommitted worktree.
- `kevin handoff <id> -m "<one line>"` records your HEAD and moves the task to the next role on its route (`ROUTE:` from `kevin start`). After the last role on the route it moves the task to `stage:done`. A role not on the route is not consulted; do not do its work for it.
- At a stage whose role has the `checked` flag in `roles.conf`, `kevin handoff` refuses until `kevin check <id>` passed for the files of the commit you hand off. `kevin check <id>` runs the checks of `kevin/checks.conf` that the task's changed files call for, with their output on stderr, and records the result.
- Always hand off after completing a task, regardless of what changed. Formatting-only, manifest-only, audit-only, and other non-functional churn still move forward.
- Pass `--to <role>` only when your role prompt says so. Do not send work backwards unless your role has the `send-back` flag in `roles.conf`. `kevin` accepts only your stage or a later role on the route, and `done` only from the route's last role. A `send-back` role may also name an earlier role on the route, other than the specifier, at most twice per task.
- Do not write long handoff summaries. One line. The commits are the content.
- After `kevin handoff`, stop and report its one-line output. Do not take another task unless your prompt tells you to.
- If `kevin handoff` or `kevin review` prints `MISSING_TOOL`, nothing was recorded. Follow the [missing-tool rule](engineering.md#startup-tools), commit, and run the command again. If it prints `ALLOW_REFUSED`, ask the operator about each listed tool with `kevin ask` before passing `--allow-missing-tool` again.

## Questions
- When blocked by ambiguity, contradiction, or a test/specification conflict, run `kevin ask <id> "<question>"`, stop, and report the question verbatim. The task then needs the operator; nobody can hand it off until the operator answers with `kevin answer`.
- Ask one clear question with the options you see. Do not guess and continue.
- When resumed after an answer, `kevin start <id>` shows the `type: answer` record. Follow it.
- A role the orchestrator plays in chat (`session` in `roles.conf`) asks the operator directly, then records the exchange with `kevin ask` and `kevin answer` so the task carries it.

## Specification Gate
- The specifier does not hand off. It commits the specification, runs `kevin review <id>`, and stops. The orchestrator shows the operator the criteria and QA from that commit or durable contract files; `kevin approve <id>` records the approval and performs the handoff to the next role; `kevin reject <id> "<reason>"` keeps the task with the specifier.
- Gate roles (`gate` in `roles.conf`, listed by `kevin gates`) audit the specification between `kevin review` and approval, on a task that chose them. `kevin gates <id>` prints the task's gates; a task has none unless the operator chose them. They are not stages and record nothing; the orchestrator shows their reports with the specification.
