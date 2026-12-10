Feature: kevin-js tests

  kevin-js test runs the unit and acceptance tests without property tests;
  kevin-js property runs only the property tests (files named *.property.test.*).
  The runner is vitest when package.json lists it in dependencies or
  devDependencies, else jest when listed. When package.json lists neither,
  kevin-js asks the package manager to run "vitest --version", then
  "jest --version", and takes the first one that exits 0.

  Background:
    Given a task worktree branched from main
    And fake JavaScript tools on PATH
    And the worktree has the lockfile "package-lock.json"

  # kevin-js tests 1
  Scenario Outline: kevin-js tests 1: package.json picks the runner
    Given package.json lists "<package>" in <section>
    When I run kevin-js with "test"
    Then the exit status is 0
    And kevin-js ran "<command>"

    Examples:
      | package | section         | command                     |
      | vitest  | devDependencies | npx --no-install vitest run |
      | vitest  | dependencies    | npx --no-install vitest run |
      | jest    | devDependencies | npx --no-install jest       |
      | jest    | dependencies    | npx --no-install jest       |

  # kevin-js tests 2
  Scenario: kevin-js tests 2: vitest wins when both runners are listed
    Given package.json lists "jest" in devDependencies
    And package.json lists "vitest" in devDependencies
    When I run kevin-js with "test"
    Then the exit status is 0
    And kevin-js ran "npx --no-install vitest run"
    And kevin-js did not run "jest"

  # kevin-js tests 3
  Scenario Outline: kevin-js tests 3: no listed runner and no runner the package manager can run fails
    Given package.json lists "mocha" in devDependencies
    When I run kevin-js with "<command>"
    Then the exit status is 2
    And the error output contains "no test runner (vitest or jest) installed"
    And kevin-js ran "npx --no-install vitest --version" before "npx --no-install jest --version"
    And kevin-js did not run "vitest run"

    Examples:
      | command  |
      | test     |
      | property |
      | coverage |

  # kevin-js tests 4
  Scenario Outline: kevin-js tests 4: test leaves out property tests
    Given package.json lists "<runner>" in devDependencies
    When I run kevin-js with "test"
    Then the command line that runs "<runner>" contains "<flag>"
    And the command line that runs "<runner>" contains "<pattern>"

    Examples:
      | runner | flag                     | pattern              |
      | vitest | --exclude                | **/*.property.test.* |
      | jest   | --testPathIgnorePatterns | \.property\.test\.   |

  # kevin-js tests 5
  Scenario Outline: kevin-js tests 5: test passes extra arguments to the runner
    Given package.json lists "<runner>" in devDependencies
    When I run kevin-js with "test <extra>"
    Then the exit status is 0
    And the command line that runs "<runner>" ends with " <passed>"

    Examples:
      | runner | extra          | passed         |
      | vitest | --reporter=dot | --reporter=dot |
      | jest   | --ci --silent  | --ci --silent  |

  # kevin-js tests 6
  Scenario Outline: kevin-js tests 6: property runs only property tests
    Given package.json lists "<runner>" in devDependencies
    When I run kevin-js with "property"
    Then the exit status is 0
    And kevin-js ran "<command>"
    And the command line that runs "<runner>" contains "<pattern>"
    And the command line that runs "<runner>" does not contain "--exclude"
    And the command line that runs "<runner>" does not contain "--testPathIgnorePatterns"

    Examples:
      | runner | command                     | pattern            |
      | vitest | npx --no-install vitest run | .property.test.    |
      | jest   | npx --no-install jest       | \.property\.test\. |

  # kevin-js tests 7
  Scenario Outline: kevin-js tests 7: a failing runner exits 1
    Given package.json lists "<runner>" in devDependencies
    And the fake <runner> exits with status 1
    When I run kevin-js with "<command>"
    Then the exit status is 1

    Examples:
      | runner | command  |
      | vitest | test     |
      | vitest | property |
      | jest   | test     |
      | jest   | property |

  # kevin-js tests 8
  Scenario Outline: kevin-js tests 8: an unlisted runner the package manager can run is used
    Given package.json lists "mocha" in devDependencies
    And the package manager can run "<runner>"
    When I run kevin-js with "<command>"
    Then the exit status is 0
    And kevin-js ran "<probe>" before "<run>"

    Examples:
      | runner | command  | probe                             | run                         |
      | vitest | test     | npx --no-install vitest --version | npx --no-install vitest run |
      | vitest | property | npx --no-install vitest --version | npx --no-install vitest run |
      | vitest | coverage | npx --no-install vitest --version | npx --no-install vitest run |
      | jest   | test     | npx --no-install jest --version   | npx --no-install jest       |
      | jest   | property | npx --no-install jest --version   | npx --no-install jest       |
      | jest   | coverage | npx --no-install jest --version   | npx --no-install jest       |

  # kevin-js tests 9
  Scenario: kevin-js tests 9: vitest wins when the package manager can run both unlisted runners
    Given the package manager can run "vitest"
    And the package manager can run "jest"
    When I run kevin-js with "test"
    Then the exit status is 0
    And kevin-js ran "npx --no-install vitest run"
    And kevin-js did not run "jest"

  # kevin-js tests 10
  Scenario Outline: kevin-js tests 10: a listed runner wins over an unlisted one without asking the package manager
    Given package.json lists "<listed>" in <section>
    And the package manager can run "<unlisted>"
    When I run kevin-js with "test"
    Then the exit status is 0
    And kevin-js ran "<run>"
    And kevin-js did not run "--version"
    And kevin-js did not run "<unlisted>"

    Examples:
      | listed | section         | unlisted | run                         |
      | jest   | devDependencies | vitest   | npx --no-install jest       |
      | jest   | dependencies    | vitest   | npx --no-install jest       |
      | vitest | devDependencies | jest     | npx --no-install vitest run |
