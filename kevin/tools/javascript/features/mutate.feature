Feature: kevin-js mutate

  kevin-js mutate runs StrykerJS through the package manager on the task's
  changed source files (test files and .d.ts files left out), incrementally,
  with the JSON report at tmp/stryker/mutation.json. Each changed file goes
  to --mutate as a pattern that matches only that file: each of the glob
  characters [ ] * ? { } ( ) is wrapped in a one-character class, so
  pages/[id].ts becomes pages/[[]id[]].ts. Stryker splits --mutate on commas,
  so a changed source file whose name has a comma fails the run with exit 2,
  naming each such file, before Stryker runs. It lists every Survived or
  NoCoverage mutant and exits 1 when there is any. Without --all it judges
  only the mutants in the changed source files, because an incremental
  report keeps mutants from earlier runs on other files. --report-only
  re-reads the last report with the same scope. The Stryker runner is jest
  when package.json lists it, else vitest when listed; when it lists neither,
  kevin-js asks the package manager to run "jest --version", then
  "vitest --version", and takes the first one that exits 0.

  Background:
    Given a task worktree branched from main
    And fake JavaScript tools on PATH
    And the worktree has the lockfile "package-lock.json"
    And package.json lists "vitest" in devDependencies

  # kevin-js mutate 1
  Scenario Outline: kevin-js mutate 1: a changed source file is mutated
    Given "<file>" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then kevin-js ran "npx --no-install stryker run"
    And the command line that runs "stryker" ends with "--mutate <pattern>"

    Examples:
      | file          | pattern       |
      | src/ledger.ts | src/ledger.ts |
      | src/ledger.js | src/ledger.js |
      | src/view.tsx  | src/view.tsx  |
      | src/view.jsx  | src/view.jsx  |
      | src/tool.mjs  | src/tool.mjs  |
      | src/tool.cts  | src/tool.cts  |

  # kevin-js mutate 2
  Scenario: kevin-js mutate 2: tests and declarations are not mutated
    Given "src/ledger.test.ts" is added on the task branch
    And "src/ledger.spec.js" is added on the task branch
    And "src/ledger.property.test.ts" is added on the task branch
    And "src/__tests__/ledger.ts" is added on the task branch
    And "src/types.d.ts" is added on the task branch
    And "README.md" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the exit status is 0
    And the output has the line "no changed source files to mutate"
    And kevin-js did not run "stryker"

  # kevin-js mutate 3
  Scenario: kevin-js mutate 3: several changed files go to one --mutate, sorted
    Given "src/b.ts" is added on the task branch
    And "src/a.ts" is added on the task branch
    And "src/a.test.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "--mutate src/a.ts,src/b.ts"

  # kevin-js mutate 4
  Scenario Outline: kevin-js mutate 4: Stryker runs incrementally with the project's runner
    Given "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "<argument>"

    Examples:
      | argument                                                     |
      | --testRunner vitest                                          |
      | --incremental --incrementalFile tmp/stryker/incremental.json |
      | --reporters json,progress                                    |
      | --concurrency 4                                              |

  # kevin-js mutate 4
  Scenario: kevin-js mutate 4: Stryker runs with jest when package.json lists it
    Given package.json lists "jest" in devDependencies
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "--testRunner jest"

  # kevin-js mutate 5
  Scenario: kevin-js mutate 5: the TypeScript checker runs with a tsconfig.json
    Given tsconfig.json is present
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "--checkers typescript"

  # kevin-js mutate 6
  Scenario: kevin-js mutate 6: no TypeScript checker without a tsconfig.json
    Given tsconfig.json is absent
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" does not contain "--checkers"

  # kevin-js mutate 7
  Scenario: kevin-js mutate 7: --all mutates what Stryker's own configuration names
    Given "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --all"
    Then kevin-js ran "npx --no-install stryker run"
    And the command line that runs "stryker" does not contain "--mutate"

  # kevin-js mutate 8
  Scenario Outline: kevin-js mutate 8: arguments after -- go to Stryker
    Given "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main -- <extra>"
    Then the command line that runs "stryker" ends with " <passed>"
    And the command line that runs "stryker" contains "--concurrency 4"

    Examples:
      | extra            | passed           |
      | --timeoutMS 9000 | --timeoutMS 9000 |
      | --logLevel debug | --logLevel debug |

  # kevin-js mutate 9
  Scenario Outline: kevin-js mutate 9: a caller's --concurrency replaces the default
    Given "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main -- --concurrency <workers>"
    Then the command line that runs "stryker" ends with "--concurrency <passed>"
    And the command line that runs "stryker" does not contain "--concurrency 4"

    Examples:
      | workers | passed |
      | 2       | 2      |
      | 1       | 1      |

  # kevin-js mutate 10
  Scenario Outline: kevin-js mutate 10: survivors are listed and fail the run
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a <status> "<mutator>" mutant in "src/ledger.ts" at line <line> replacing it with "<replacement>"
    When I run kevin-js with "mutate --report-only"
    Then the exit status is <exit>
    And the output has the line "<row>"

    Examples:
      | status     | mutator          | line | replacement     | exit | row                                                            |
      | Survived   | EqualityOperator | 14   | amount >= total | 1    | Survived   src/ledger.ts:14  EqualityOperator  amount >= total |
      | NoCoverage | BooleanLiteral   | 21   | true            | 1    | NoCoverage src/ledger.ts:21  BooleanLiteral  true              |

  # kevin-js mutate 10
  Scenario: kevin-js mutate 10: a killed mutant is not listed and passes the run
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a Killed "EqualityOperator" mutant in "src/ledger.ts" at line 14 replacing it with "amount >= total"
    When I run kevin-js with "mutate --report-only"
    Then the exit status is 0
    And the output does not mention "EqualityOperator"
    And the output ends with the line "mutation score 100.0% (Killed 1)"

  # kevin-js mutate 11
  Scenario Outline: kevin-js mutate 11: the score leaves out Ignored, CompileError and RuntimeError mutants
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has <killed> mutants with status "Killed"
    And the Stryker report has <survived> mutants with status "Survived"
    And the Stryker report has <nocoverage> mutants with status "NoCoverage"
    And the Stryker report has <timeout> mutants with status "Timeout"
    And the Stryker report has <runtime> mutants with status "RuntimeError"
    And the Stryker report has <compile> mutants with status "CompileError"
    And the Stryker report has <ignored> mutants with status "Ignored"
    When I run kevin-js with "mutate --report-only"
    Then the exit status is <exit>
    And the output ends with the line "<summary>"

    Examples:
      | killed | survived | nocoverage | timeout | runtime | compile | ignored | exit | summary                                                                                |
      | 2      | 1        | 1          | 0       | 0       | 0       | 0       | 1    | mutation score 50.0% (Killed 2, NoCoverage 1, Survived 1)                              |
      | 1      | 2        | 0          | 0       | 0       | 0       | 0       | 1    | mutation score 33.3% (Killed 1, Survived 2)                                            |
      | 1      | 0        | 0          | 1       | 1       | 1       | 1       | 0    | mutation score 100.0% (CompileError 1, Ignored 1, Killed 1, RuntimeError 1, Timeout 1) |
      | 0      | 0        | 0          | 0       | 0       | 0       | 2       | 0    | mutation score 100.0% (Ignored 2)                                                      |

  # kevin-js mutate 12
  Scenario: kevin-js mutate 12: --report-only needs an earlier report
    When I run kevin-js with "mutate --report-only"
    Then the exit status is 2
    And the error output contains "tmp/stryker/mutation.json not found"
    And kevin-js did not run "stryker"

  # kevin-js mutate 13
  Scenario Outline: kevin-js mutate 13: Stryker that leaves no report fails
    Given "src/ledger.ts" is added on the task branch
    And the fake stryker exits with status <stryker_status> without a report
    When I run kevin-js with "mutate --base main"
    Then the exit status is 2
    And the error output contains "<message>"

    Examples:
      | stryker_status | message                                            |
      | 1              | stryker exited 1 without tmp/stryker/mutation.json |
      | 3              | stryker exited 3 without tmp/stryker/mutation.json |

  # kevin-js mutate 14
  Scenario: kevin-js mutate 14: a run without --all leaves out a Survived mutant in an unchanged file
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a Killed "EqualityOperator" mutant in "src/ledger.ts" at line 3 replacing it with "a >= b"
    And the Stryker report has a Survived "BooleanLiteral" mutant in "src/old.ts" at line 5 replacing it with "true"
    When I run kevin-js with "mutate --base main"
    Then the exit status is 0
    And the output does not mention "src/old.ts"
    And the output ends with the line "mutation score 100.0% (Killed 1)"

  # kevin-js mutate 14
  Scenario: kevin-js mutate 14: a run without --all leaves out a NoCoverage mutant in an unchanged file
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a Killed "EqualityOperator" mutant in "src/ledger.ts" at line 3 replacing it with "a >= b"
    And the Stryker report has a NoCoverage "BooleanLiteral" mutant in "src/old.ts" at line 5 replacing it with "true"
    When I run kevin-js with "mutate --base main"
    Then the exit status is 0
    And the output does not mention "src/old.ts"
    And the output ends with the line "mutation score 100.0% (Killed 1)"

  # kevin-js mutate 14
  Scenario: kevin-js mutate 14: --report-only without --all leaves out a Survived mutant in an unchanged file
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a Killed "EqualityOperator" mutant in "src/ledger.ts" at line 3 replacing it with "a >= b"
    And the Stryker report has a Survived "BooleanLiteral" mutant in "src/old.ts" at line 5 replacing it with "true"
    When I run kevin-js with "mutate --report-only --base main"
    Then the exit status is 0
    And the output does not mention "src/old.ts"
    And the output ends with the line "mutation score 100.0% (Killed 1)"

  # kevin-js mutate 15
  Scenario Outline: kevin-js mutate 15: --all judges every mutant in the report
    Given "src/ledger.ts" is added on the task branch
    And the Stryker report has a Killed "EqualityOperator" mutant in "src/ledger.ts" at line 3 replacing it with "a >= b"
    And the Stryker report has a Survived "BooleanLiteral" mutant in "src/old.ts" at line 5 replacing it with "true"
    When I run kevin-js with "<command>"
    Then the exit status is 1
    And the output has the line "Survived   src/old.ts:5  BooleanLiteral  true"
    And the output ends with the line "mutation score 50.0% (Killed 1, Survived 1)"

    Examples:
      | command                    |
      | mutate --all               |
      | mutate --report-only --all |

  # kevin-js mutate 16
  Scenario Outline: kevin-js mutate 16: glob characters in a changed file name match only that file
    Given "<file>" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "--mutate <pattern>"

    Examples:
      | file                | pattern                 |
      | pages/[id].ts       | pages/[[]id[]].ts       |
      | pages/[...slug].tsx | pages/[[]...slug[]].tsx |
      | src/a*b.ts          | src/a[*]b.ts            |
      | src/a?b.ts          | src/a[?]b.ts            |
      | src/{a}.ts          | src/[{]a[}].ts          |
      | src/@(x).ts         | src/@[(]x[)].ts         |

  # kevin-js mutate 17
  Scenario: kevin-js mutate 17: a changed source file with a comma in its name fails before Stryker
    Given "src/a,b.ts" is added on the task branch
    And "src/c.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the exit status is 2
    And the error output contains "cannot mutate src/a,b.ts: Stryker splits --mutate on commas"
    And kevin-js did not run "stryker"

  # kevin-js mutate 18
  Scenario Outline: kevin-js mutate 18: an unlisted runner the package manager can run is Stryker's runner
    Given package.json lists the devDependencies ""
    And the package manager can run "<runner>"
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then kevin-js ran "<probe>" before "npx --no-install stryker"
    And the command line that runs "stryker" contains "<argument>"

    Examples:
      | runner | probe                             | argument            |
      | vitest | npx --no-install vitest --version | --testRunner vitest |
      | jest   | npx --no-install jest --version   | --testRunner jest   |

  # kevin-js mutate 18
  Scenario: kevin-js mutate 18: jest wins when the package manager can run both unlisted runners
    Given package.json lists the devDependencies ""
    And the package manager can run "vitest"
    And the package manager can run "jest"
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the command line that runs "stryker" contains "--testRunner jest"
    And kevin-js did not run "vitest"

  # kevin-js mutate 19
  Scenario: kevin-js mutate 19: no listed runner and no runner the package manager can run fails
    Given package.json lists the devDependencies ""
    And "src/ledger.ts" is added on the task branch
    When I run kevin-js with "mutate --base main"
    Then the exit status is 2
    And the error output contains "no test runner (vitest or jest) installed"
    And kevin-js ran "npx --no-install jest --version" before "npx --no-install vitest --version"
    And kevin-js did not run "stryker"
