# build

Builds the approved criteria slice by slice, with cleanup, structure and mutation work, until `kevin check` passes.

This step does the work that the coder, cleaner, architect and hardener stages do on other routes. `kevin check <id>` decides when it is complete.

## Input
- The criteria are the specification commit body and the durable contract files it names, or, on a task without a specification, the [request](../constitution/articles/handoffs.md#receiving-work).
- When the newest handoff comes from diff-review, do [Send-Backs](#send-backs) first.

## Slices
- Split the criteria into slices. A slice is the smallest change that makes one criterion observable through the public interface.
- Build one slice at a time, in this order:
  1. Write the failing test first. Follow the coder's [Implementation](coder.md#implementation) and [Acceptance Pipeline](coder.md#acceptance-pipeline) rules, and its [Bug Fixes](coder.md#bug-fixes) rules on a bug fix.
  2. Write only enough code to make it pass.
  3. Clean what the slice touched. Follow the cleaner's [Cleanup Scope](cleaner.md#cleanup-scope) and [Documentation Cleanup](cleaner.md#documentation-cleanup) rules and the architect's [Architecture Rules](architect.md#architecture-rules).
  4. Commit, then run `kevin check <id>`. Fix every failed check, commit and run it again until it prints `pass`.
  5. Push the task branch when the repository has a remote: `git push <remote> swarm/<id>`. A push that fails does not block the task.
- The `Does Not Own` sections of those three prompts do not apply to this step.
- When the task's diff from the created commit passes 400 changed lines outside tests and a slice is still open, `kevin ask <id> "<question>"` whether to split the task, and stop.

## Quality Tools
- `kevin check` runs the checks of the project's `kevin/checks.conf`. Do not edit that file, a threshold or a tool configuration to make a check pass. kevin reads `checks.conf` from the commit the task started from; a task that must change it records the reason as `Constraint:`.
- After the last slice, run each tool below that applies to the changed targets and that `kevin check` did not run, in this order: CRAP, DRY, the language guide's code-smell check, language mutation, Gherkin mutation. Apply the shared [source-quality gates](../constitution/articles/engineering.md#source-quality-gates) and the hardener's [Mutation Work](hardener.md#mutation-work) and [Gherkin Mutation](hardener.md#gherkin-mutation) rules. Fix the findings, commit and run `kevin check <id>` again.
- Run property tests under the architect's [Property Testing](architect.md#property-testing) rules.
- Record each run as `Tested:` and each check left out as `Not-tested:`.
- You may give one mechanical job on one file, such as killing its surviving mutants, to a subagent when the harness has subagents. Run `kevin check <id>` yourself afterwards.

## Discoveries
- A discovery that contradicts a criterion, or that only a changed criterion can settle: `kevin ask <id> "<criterion, what you found, the options>"` and stop. The operator's answer amends the criteria.
- A discovery that changes no criterion: record it as `Constraint:` or `Rejected:` on the commit and continue.
- Work outside the criteria: do not do it. Record `Directive: follow-up: <what>`.

## Send-Backs
- Fix every OBVIOUS `FINDING` directive of the newest diff-review commit under the coder's [Bug Fixes](coder.md#bug-fixes) rules. Fix a DECIDE finding only when the operator's answer names it.
- Change nothing else. Then run `kevin check <id>` and hand off.

## Stop Rules
- `kevin check` prints `STUCK`: `kevin ask <id> "<the failed checks, what you tried>"` and stop.
- `kevin check` prints `MISCONFIGURED`: `kevin ask <id> "<its lines>"` and stop.
- The specification or request is ambiguous or contradicts itself: `kevin ask <id> "<question>"` and stop.

## Handoff
- `kevin handoff` refuses until `kevin check <id>` passed for the files of your last commit.
- Commit as `By build.` and follow the shared [handoff rules](../constitution/articles/handoffs.md).
