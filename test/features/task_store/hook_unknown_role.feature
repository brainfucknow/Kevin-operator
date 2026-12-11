Feature: kevin hook unknown role

  In a task worktree the commit-msg hook (kevin commit-msg) signs a commit
  only for a stage role of kevin/roles.conf, or for "orchestrator". For any
  other role it prints "kevin: unknown role '<role>' (see kevin/roles.conf)"
  on stderr, exits 1, and the commit is not made. Gate and spec-judge roles
  are not stage roles. The role "done" passes: the message is not signed.
  Commits in the main checkout are not checked.

  Background:
    Given a project with kevin initialized
    And task "A" titled "Add login" was started on route "coder"

  # kevin hook unknown role 1
  Scenario Outline: kevin hook unknown role 1: a task worktree commit with a role that is not a stage is refused
    When I commit "Fix" in the worktree of task "A" with KEVIN_ROLE "<role>"
    Then the exit status is 1
    And the error output has the line "kevin: unknown role '<role>' (see kevin/roles.conf)"
    And the branch of task "A" did not move

    Examples:
      | role       |
      | codr       |
      | operator   |
      | falsifier  |
      | spec-judge |

  # kevin hook unknown role 2
  Scenario Outline: kevin hook unknown role 2: kevin commit-msg signs for a stage role and for the orchestrator, and passes done unsigned
    Given the file "tmp/msg" in the worktree of task "A" is written with "Fix"
    When I run "kevin commit-msg <role> tmp/msg" in the worktree of task "A"
    Then the exit status is 0
    And the file "tmp/msg" in the worktree of task "A" still holds "<message>"

    Examples:
      | role         | message                  |
      | coder        | Fix\n\nBy coder.        |
      | qa           | Fix\n\nBy qa.           |
      | orchestrator | Fix\n\nBy orchestrator. |
      | done         | Fix                      |

  # kevin hook unknown role 3
  Scenario: kevin hook unknown role 3: kevin commit-msg refuses the message file and leaves it unchanged
    Given the file "tmp/msg" in the worktree of task "A" is written with "Fix"
    When I run "kevin commit-msg codr tmp/msg" in the worktree of task "A"
    Then the exit status is 1
    And the error output has the line "kevin: unknown role 'codr' (see kevin/roles.conf)"
    And the file "tmp/msg" in the worktree of task "A" still holds "Fix"

  # kevin hook unknown role 4
  Scenario: kevin hook unknown role 4: a commit in the main checkout is not checked
    Given the command environment sets "KEVIN_ROLE" to "codr"
    When I commit "Fix" in the main checkout
    Then the exit status is 0
