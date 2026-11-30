# Python tools

Run `kevin py` in a uv project inside a Git worktree: from the project
directory, or with `--project PATH`. A uv workspace member works; uv finds the
lock at the workspace root. Run `kevin init` to exclude `tmp/` from Git.
Use a worktree and toolchain you trust. Tests run code from the project and its
dependencies with your user permissions.

## Setup

Use uv, Git, Bash, and Babashka. The examples use uv 0.11.32 and Python
3.13.18. DRY needs Node.js and npx.

```sh
kevin py tools
```

`tools` shows the uv, Python and Node.js versions and the available analysis
tools. It returns 2 if uv is unavailable.

Every Python tool runs through uv. The project's pytest and coverage.py run
when the environment that uv syncs can import them. Otherwise `kevin py` adds
the pinned version for that run only:

| Tool | Version | Used by |
| --- | --- | --- |
| pytest | 9.0.3 | `test`, `property`, `coverage`, `crap`, `mutate` |
| coverage.py | 7.18.0 | `coverage`, `crap` |
| radon | 6.0.1 | `crap`, `mutate` |
| mutmut | 3.9.0 | `mutate` |
| jscpd | 4.3.0, through npx | `dry` |

Runs use `uv run --frozen`, so they never change `pyproject.toml` or
`uv.lock`. Pass `--locked` to fail on a stale lock instead. uv syncs the
project dependencies and the default groups. Pass repeatable `--group NAME` and
`--extra NAME` to add others, for example the group that holds pytest.

## Tests

pytest is the only runner. It collects pytest tests and `unittest.TestCase`
tests in the files that the project's pytest configuration collects. pytest
skips names such as `tests.py` by default. Name those files in `python_files`:

```toml
[tool.pytest.ini_options]
python_files = ["test_*.py", "*_test.py", "tests.py"]
```

Mark each property case with `@pytest.mark.property`. The example uses
Hypothesis 6.170.26. The marker works on functions and on TestCase methods.

```python
import pytest
from hypothesis import given, strategies as st


@pytest.mark.property
@given(st.lists(st.integers()))
def test_reverse_twice(values):
    assert list(reversed(list(reversed(values)))) == values
```

`test` runs the ordinary tests: the cases without the marker. `property` runs
only marked cases. Test, coverage, CRAP, and mutation skip marked cases, also
when you pass your own `-m`. They accept pytest arguments after `--`.

```sh
kevin py test
kevin py test --group test -- -k calc
kevin py property
kevin py coverage -- --deselect tests/test_io.py::test_network
```

## Scope

Test files are `.py` files in a directory named `tests` or `test`, and files
named `test_*.py`, `*_test.py` or `conftest.py`. Every other `.py` file in the
project that Git does not ignore is production source.

Analyses use the merge base of `HEAD` and `--base REF`. The default is the
first available ref from `KEVIN_BASE`, `main`, and `master`. Scope includes
committed, staged, unstaged, and untracked changes. It excludes deleted files.

## Reports and exit status

| Command | Behavior |
| --- | --- |
| `coverage` | Runs the ordinary tests under coverage.py and writes `tmp/coverage/run-*/coverage.json` with production source only. Shows how many changed lines with coverage data ran. |
| `crap` | Scores each function, method and nested function that radon lists in changed production files. A function's lines exclude its nested functions. radon does not list a class defined inside a function, so its lines count toward that function and its methods get no score. Coverage is executed lines over measured lines: 1 with none measured, 0 when the file has no coverage data. Scores above 10 fail. Use `--all` to score all production source. |
| `dry` | Writes `tmp/jscpd/run-*/jscpd-report.json` and shows both paths and line ranges of each clone. A clone fails the check when either range touches a changed line. Use `--all` to report all clones. |
| `mutate` | Runs a baseline of the ordinary tests, then mutmut with four workers on the functions that changed lines touch, in a copy under `tmp/mutation/run-*/`. Writes `outcomes.json` there and shows the count per outcome. Any selected mutant that is not killed fails the check. Use `--list` to preview the selection. No eligible function passes. |

`crap` and `mutate` run no tests when nothing is in scope; they pass.

Exit 0 means pass. Exit 1 means a test or quality failure: failing tests, or a
run that selects zero tests. Exit 2 means invalid usage, a missing
prerequisite, a uv error, a pytest collection or usage error, or an analysis or
report error. A `property` run with zero marked cases passes.

A failed or zero-test run in `coverage`, `crap` or the mutation baseline writes
no report. Caches and data files stay under `tmp/`: the pytest cache, bytecode,
the coverage.py data file and the Hypothesis database.

mutmut needs `fork`, so `mutate` returns 2 on native Windows. Use WSL there.

## Scan source and dependencies

Scan changed Python files with the [shared pinned Semgrep rules](semgrep.md).
Use the Git merge base and include untracked, nonignored files. Pass only
existing `.py` files to Semgrep.

```sh
uvx semgrep@1.183.0 scan --config tmp/semgrep-rules/python \
  --metrics=off --disable-version-check --error --jobs 4 -- changed.py
```

For dependency changes, audit the requirements that uv exports from `uv.lock`
with pip-audit 2.10.1. It exits 1 on a finding.

```sh
uv export --frozen --format requirements-txt --no-emit-project > tmp/requirements.txt
uvx pip-audit@2.10.1 -r tmp/requirements.txt --require-hashes --disable-pip
```
