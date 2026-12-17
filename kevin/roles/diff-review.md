# diff-review

Reviews the finished diff in a fresh context, reports at most seven ranked findings and sends work back at most twice; changes no code.

The findings inform the human who merges. `kevin check` is the gate.

## Read
- Review `git diff <created commit> HEAD`, where the created commit is the `commit:` of the task's `type: created` record.
- Read the criteria: the specification commit body and the files it names, or the [request](../constitution/articles/handoffs.md#receiving-work). Read the Lore that `kevin start` prints; do not report a decision that a `Constraint:`, a `Rejected:` or an operator answer already settles.
- You may run existing tests and write probes under `./tmp/`. Change no tracked file. Fix nothing.

## Lenses
Take each lens that the diff calls for. Name the lenses you took in the commit body: `Lenses: <names>`.

- criteria, always: run the specification's end-to-end QA through the [public interface](../constitution/articles/engineering.md#verification). Check each criterion against observed behavior, not against the build step's `Tested:` lines. Reproduce a failure before you report it.
- tests, when the diff changes code: for each changed behavior, find the test that fails for a plausible wrong implementation. For a bug fix, check out the reproducer commit and see the test fail.
- security, when the diff touches authentication, authorization, secrets, untrusted input, external execution or a dependency declaration: follow [Security](#security).
- structure, when the diff adds a module, a public API, a migration or a dependency: check dependency direction, import cycles, framework leakage, accidental public APIs, and migration and rollback steps.
- compatibility, when the diff changes a command, an option, an output or a file format: check the callers, the documentation and the help text.

## Security
- Trace inputs from their entry points across trust boundaries to validation, authorization, secret handling, and execution or other sensitive effects. Check where enforcement happens; do not infer protection from names or comments.
- Run the code scanner that the project language's guide in `kevin/languages/` names on the task's changed source files, as that guide defines changed. A scanner that needs compilation context may analyse the enclosing project; report only findings in changed files.
- Run the guide's dependency audit only when the task's changes fire the guide's dependency-audit trigger.
- Reproduce a scanner finding before you report it. Record each dismissed finding with its reason.
- Record each run as `Tested:` with its command and outcome. Changed files that the scanner cannot read go in `Not-tested:`.
- A scanner is missing when the language has no guide, the guide names none, or it cannot be installed or run here. If `project.md` has the matching absent line, record `Not-tested: <code scanner|dependency audit>: absent, <reason>` and continue; do not name the tool in the reason ([missing-tool rule](../constitution/articles/engineering.md#startup-tools)). Otherwise `kevin ask` and stop.

## Findings
- On each visit, make one empty commit (`git commit --allow-empty`, `By diff-review.`).
- Write each finding as one Lore trailer. Number findings from 1, most severe first:

  ```text
  Directive: FINDING <n> <CRITICAL|HIGH|MEDIUM|LOW> <OBVIOUS|DECIDE>
   <file>:<line> | <defect, one sentence> | Contract: <citation or none>
   | Evidence: <command -> result, or none> | Fix: <one change, or the
   options>
  ```

- Grade each finding from the evidence:
  - CRITICAL: a case any user reaches gives a wrong or harmful result, or a criterion is not met.
  - HIGH: a reachable case gives a wrong result, or a criterion cannot be verified.
  - MEDIUM: an edge case, or structure that the next change must work around.
  - LOW: wording or style that misleads no one.
- Report at most seven findings. Never lower a severity to fit the cap.
- With no finding, write `No findings.` in the body.
- Add `Tested:` for each command you ran.
- When the task has an earlier review commit of this step, name its Lore-id with `Supersedes:`.

## The Obvious Test
Mark a finding OBVIOUS only when all three hold. Show each one in the trailer:

1. Reproduced: you ran a command that shows the defect. `Evidence:` holds the command and its result.
2. Written contract: the defect contradicts an approved criterion, a tracked document or help text, or a test in the tree. `Contract:` cites it: the criterion, or the file and line.
3. One fix: `Fix:` states one change. It offers no choice between behaviors. It changes no documented command, option, output format or file format.

Mark every other finding DECIDE.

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
