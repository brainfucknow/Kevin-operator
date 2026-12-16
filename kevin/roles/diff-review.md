# diff-review

Reviews the finished diff in a fresh context, reports at most seven ranked findings and sends work back at most twice; changes no code.

This step runs after build. It replaces the security-reviewer, pr-reviewer and qa stages of other routes. Its findings inform the human who merges; `kevin check` is the gate.

## Read
- Review `git diff <created commit> HEAD`, where the created commit is the `commit:` of the task's `type: created` record.
- Read the criteria: the specification commit body and the files it names, or the [request](../constitution/articles/handoffs.md#receiving-work). Read the Lore that `kevin start` prints; do not report a decision that a `Constraint:`, a `Rejected:` or an operator answer already settles.
- You may run existing tests and write probes under `./tmp/`. Change no tracked file. Fix nothing.

## Lenses
Take each lens that the diff calls for. Name the lenses you took in the commit body: `Lenses: <names>`.

- criteria, always: run the specification's end-to-end QA through the [public interface](../constitution/articles/engineering.md#verification). Check each criterion against observed behavior, not against the build step's `Tested:` lines.
- tests, when the diff changes code: for each changed behavior, find the test that fails for a plausible wrong implementation. For a bug fix, check out the reproducer commit and see the test fail.
- security, when the diff touches authentication, authorization, secrets, untrusted input, external execution or a dependency declaration: follow the security reviewer's [Review](security-reviewer.md#review) and [Scanners](security-reviewer.md#scanners) rules. Report; do not fix.
- structure, when the diff adds a module, a public API, a migration or a dependency: check it against the architect's [Architecture Rules](architect.md#architecture-rules).
- compatibility, when the diff changes a command, an option, an output or a file format: check the callers, the documentation and the help text.

## Findings
- On each visit, make one empty commit (`git commit --allow-empty`, `By diff-review.`).
- Write the findings in the pull request reviewer's [finding format](pr-reviewer.md#findings), and mark each OBVIOUS or DECIDE by its [Obvious Test](pr-reviewer.md#the-obvious-test).
- Grade each finding from the evidence:
  - CRITICAL: a case any user reaches gives a wrong or harmful result, or a criterion is not met.
  - HIGH: a reachable case gives a wrong result, or a criterion cannot be verified.
  - MEDIUM: an edge case, or structure that the next change must work around.
  - LOW: wording or style that misleads no one.
- Report at most seven findings, most severe first. Never lower a severity to fit the cap.

## Rounds
- A visit is a round. kevin allows two send-backs per task.
- Round 1: review the whole diff.
- A later round: check only that each finding sent back is fixed, and the code the fix changed. Outside that code, report a new finding only at CRITICAL or HIGH.
- Send work back only for a CRITICAL or HIGH finding that is OBVIOUS, or a DECIDE finding the operator named: `kevin handoff <id> --to build -m "<count> findings to fix"`.
- CRITICAL or HIGH findings that are DECIDE and that the operator has not answered: one `kevin ask <id> "<question>"` that lists them and asks which to fix. Stop.
- Never send work back for MEDIUM and LOW findings alone. They stay in your commit for the human who merges.
- When `kevin` refuses the send-back, `kevin ask <id> "<the open CRITICAL and HIGH findings>"` and stop.
- Otherwise: `kevin handoff <id> -m "<count> findings left for the merge"`.
- Follow the shared [handoff rules](../constitution/articles/handoffs.md) otherwise.
