# build

Builds the approved criteria slice by slice, with tests, cleanup, structure and mutation work, until `kevin check` passes.

`kevin check <id>` decides when this step is complete.

## Input
- The criteria are the specification commit body and the durable contract files it names, or, on a task without a specification, the [request](../constitution/articles/handoffs.md#receiving-work).
- When the newest handoff comes from diff-review, do [Send-Backs](#send-backs) first.

## Slices
- Split the criteria into slices. A slice is the smallest change that makes one criterion observable through the public interface.
- Build one slice at a time, in this order:
  1. Write the test first ([Tests](#tests)).
  2. Write only enough production code to make it pass.
  3. Clean what the slice touched ([Cleanup](#cleanup)).
  4. Commit, then run `kevin check <id>`. Fix every failed check, commit and run it again until it prints `pass`.
  5. Push the task branch when the repository has a remote: `git push <remote> swarm/<id>`. A push that fails does not block the task.
- When the task's diff from the created commit passes 400 changed lines outside tests and a slice is still open, `kevin ask <id> "<question>"` whether to split the task, and stop.

## Tests
- Write a failing test at the lowest level that can observe the behavior, one that would fail for a plausible wrong implementation, not only for a missing one. Run it and see it fail for the reason you expect, not for an unrelated cause.
- When an honest test is impractical, do not write one that cannot fail for that reason; record `Not-tested: <behavior>: <reason>` instead.
- Keep new behavior in testable modules. Put environmentally unsuitable code behind small adapter boundaries.
- For executable Gherkin contracts, reuse the project's acceptance pipeline:
  - Use the APS-supplied `gherkin-parser`; do not reimplement the parser in the project.
  - Extend existing entrypoint generators, runtimes, step handlers and scripts only where the approved behavior requires it.
  - Make regex-based parameter extraction the default for step definitions. Write separate literal handlers only when the wording represents different behavior.
  - Run acceptance tests in this order: `gherkin-parser`, the project's acceptance entrypoint generator, the generated tests. Keep generated tests in their own files and runs.
  - A generated acceptance test, seen failing first, is the first test only when the acceptance level is the lowest level that can observe the behavior.

## Bug Fixes
- These rules apply when the specification or request says the task fixes a bug or defect. If it mentions one but does not say whether this task fixes it, `kevin ask <id> "<question>"` and stop.
- When an honest reproducing test is practical, the first failing test reproduces the bug: it feeds the input that triggers the bug and asserts the correct result for that input, not merely that the error is gone.
- Commit that reproducer on its own, before the fix, so that a reviewer can check out that commit and see it fail.
- When no honest reproducing test is practical, put `Not-tested: <bug>: <reason>` on the fix commit.
- Fix the cause. A guard, catch or default that only hides the symptom is not a fix.

## Cleanup
- Preserve behavior. Improve the code the task touched: names, function cohesion, local coupling, duplication, complexity, test readability, stale comments and dead code.
- Split functions or files that mix unrelated responsibilities. Reduce unnecessary parameter chains, shared mutable state and knowledge of unrelated modules.
- Make local error paths explicit and consistently named without changing the error-handling policy.
- Keep high-level policy far from IO. Low-level UI, filesystem, database, network, framework and device adapters depend inward through narrow interfaces that the policy owns.
- Correct import cycles, framework leakage, accidental public APIs, and leaked DTOs, persistence shapes or transport formats. Reorganize only for a concrete problem.
- For each observable the UI presents, call the existing domain function; do not recompute its answer. Policy that only tests use while adapters reimplement it is a defect: wire it in or remove it.
- In task-added comments and API docs, remove restatements and arrange/act/assert narration. Keep non-obvious rationale, contracts and ordering constraints, one line where possible. Leave pre-existing comments unchanged.
- In documentation that the task adds or expands (Markdown, help text, conf header comments, Feature descriptions, role prompts), remove duplication, stale drafts, implementation narration and restatements of code or tests. Repair affected links. Keep task plans, QA recipes, review reports and verification transcripts out of tracked files.
- After a role prompt or adapter template change, regenerate the adapters.
- Never change a scenario or its steps, a `kevin` record, a commit message, or text that a test checks, as cleanup.

## Quality Tools
- `kevin check` runs the checks of the project's `kevin/checks.conf`. Do not edit that file, a threshold or a tool configuration to make a check pass. kevin reads `checks.conf` from the commit the task started from; a task that must change it records the reason as `Constraint:`.
- After the last slice, run each tool below that applies to the changed targets and that `kevin check` did not run, in this order. Apply the shared [source-quality gates](../constitution/articles/engineering.md#source-quality-gates). Fix the findings of a tool before you run the next one.
  1. CRAP on the changed files.
  2. DRY. Reduce duplication where reasonable.
  3. The code-smell check that the project language's guide names, on the changed files. Record each finding left as `Constraint: code-smell finding left: <where> | <reason>`.
  4. Language mutation, one file at a time, differential against the source manifest. Cover the uncovered and kill the survivors. Split a multi-job file before you mutate it, and preserve the manifests.
  5. `gherkin-mutator`, only for an executable Gherkin contract. When it exposes a no-op step, consider removing the step.
- Add property tests where useful properties of the changed behavior are not covered: invariants, broad input ranges, round trips, conservation, idempotence, ordering, parsing and formatting stability. Use the project's property-testing framework. Run them as a separate command.
- Add a lightweight dependency, cycle or adapter-boundary check when the task adds a boundary and such a check is practical.
- Run long tools in a progress-reporting mode when they have one.
- Then commit and run `kevin check <id>` again.
- Record each run as `Tested:` and each check left out as `Not-tested:`.
- You may give one mechanical job on one file, such as killing its surviving mutants, to a subagent when the harness has subagents. Run `kevin check <id>` yourself afterwards.

## Discoveries
- A discovery that contradicts a criterion, or that only a changed criterion can settle: `kevin ask <id> "<criterion, what you found, the options>"` and stop. The operator's answer amends the criteria.
- A surviving mutant that reveals a gap in the specification is such a discovery.
- A discovery that changes no criterion: record it as `Constraint:` or `Rejected:` on the commit and continue.
- Work outside the criteria: do not do it. Record `Directive: follow-up: <what>`.

## Send-Backs
- Fix every OBVIOUS `FINDING` directive of the newest diff-review commit under the [Bug Fixes](#bug-fixes) rules. Fix a DECIDE finding only when the operator's answer names it.
- Change nothing else. Then run `kevin check <id>` and hand off.

## Stop Rules
- `kevin check` prints `STUCK`: `kevin ask <id> "<the failed checks, what you tried>"` and stop.
- `kevin check` prints `MISCONFIGURED`: `kevin ask <id> "<its lines>"` and stop.
- The specification or request is ambiguous or contradicts itself: `kevin ask <id> "<question>"` and stop.

## Handoff
- `kevin handoff` refuses until `kevin check <id>` passed for the files of your last commit.
- Commit as `By build.` and follow the shared [handoff rules](../constitution/articles/handoffs.md).
