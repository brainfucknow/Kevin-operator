# VB.NET tooling

Run `kevin vb` from the task worktree for SDK-style `.vbproj`
projects. It reuses the .NET wrapper and writes reports under `./tmp/`.
Prerequisites: Babashka (`bb`), the .NET SDK, and Node with `npx` on PATH.
Coverage runs dotnet-coverage, which the project pins in a committed
`dotnet-tools.json` or `.config/dotnet-tools.json` at the repository root, as
for Stryker in [C#](csharp.md); `kevin vb tools` restores it. Test projects need
no coverage package, on VSTest or Microsoft.Testing.Platform.

| Command | Behavior |
|---|---|
| `tools` | Check prerequisites, `dotnet tool restore` (it installs nothing), and prepare jscpd. |
| `test [dotnet test args]` | `dotnet test --filter Category!=Property`. |
| `property [dotnet test args]` | `dotnet test --filter Category=Property`. Mark property tests with `<Trait("Category", "Property")>`. |
| `coverage [--include-test-assemblies] [dotnet test args]` | The C# `coverage` (see [C#](csharp.md)): each run of `test` under `dotnet dotnet-coverage collect`, each selected project restored and evaluated, a fresh Cobertura report per run in `tmp/coverage/`, test assemblies excluded by default; `--include-test-assemblies` includes helpers/test methods and permits test-only roots. Exit 2 for an empty selection. |
| `crap [--all] [--base REF] [--report DIR] [--no-executable-code PATH ...]` | Compiled `.vb` methods using dotnet-coverage's complexity, line coverage and coverable source span. CRAP = complexity² × (1 − coverage)³ + complexity; fail above 10. Missing or unusable method data is an input error. |
| `dry [--all] [--base REF] [--min-tokens N] [--report-only]` | `jscpd@4 --format visual-basic --formats-exts visual-basic:vb`; report clones touching changed `.vb` lines in `tmp/jscpd/`. Generated `*.Designer.vb` files are ignored. `--report-only` reuses the last report; new runs discard it first. |
| `mutate` | Unsupported: exit 2. Stryker.NET loads only C# and F# projects; there is no VB.NET mutation or scan/count mode. |
| `metrics [dotnet-metrics args]` | The C# `metrics` (see [C#](csharp.md#code-metrics)): dotnet-metrics on the whole existing project. Not a gate. |

Change scope includes committed, working-tree and untracked `.vb` changes
since the merge base with `--base` (default: `KEVIN_BASE`, `main`, then
`master`). `--all` examines every reported method or clone.

CRAP scores what the compiler emitted, not source procedures. It uses the
reported compiled-method span without C# signature expansion; VB marks the
`Function` or `Sub` line as coverable, so that span starts at the declaration.
`Async` and `Iterator` methods compile into state machines, scored as
`VB$StateMachine_*.MoveNext` rows. A multi-line lambda is scored as its own
`_Closure$__._Lambda$__*` row, starting at the line that opens it, so its
branches do not count toward the enclosing method. Use the CRAP `cc` column
as a complexity hint when reviewing module boundaries.

jscpd's `visual-basic` grammar reads VB.NET syntax; its older `vbnet` grammar
treats text after `!` as a comment and is not used.

Checks exit 0 when clean, 1 on findings, and 2 on usage/input errors; test and
external-tool failures retain their exit status. Acceptance tests use the shared
Acceptance Pipeline Specification tools and the project's runtime/handlers.

CRAP lists unmeasured in-scope `.vb` files and exits 2. For explicit
`--no-executable-code PATH` declarations, file-level limits and opt-in test
coverage, follow the [shared .NET coverage rules](csharp.md#coverage-completeness).

## Security scanners

As in [csharp.md](csharp.md#security-scanners), without the Semgrep extra
(Semgrep does not read VB.NET), reading warnings in changed `.vb` files, with
`*.vbproj` in place of `*.csproj` among the dependency files.

## Code-smell check

As in [csharp.md](csharp.md#code-smell-check), reading changed `.vb` files.
