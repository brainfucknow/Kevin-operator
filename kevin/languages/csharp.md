# C# tooling

Run `kevin cs` from the task worktree. It needs Babashka, the
.NET SDK, and Node with `npx`; reports go under `./tmp/`.

The minimum supported .NET SDK is 10, the currently supported one. .NET 8 is
out of support; do not work around it. Ask `dotnet` and MSBuild for toolchain
facts (SDK version, project and MSBuild properties, packages) instead of
re-implementing their rules in `kevin cs`.

| Constitution tool | Command | Behind it |
|---|---|---|
| Startup tools | `kevin cs tools` | A check that `dotnet`, `node`, and `npx` are on PATH, `dotnet tool restore` (the pinned dotnet-coverage, dotnet-stryker and dotnet-metrics), then `npx --yes jscpd@4 --version`. It installs nothing and writes no tool manifest. |
| Unit and acceptance tests | `kevin cs test [dotnet test args]` | `dotnet test --filter Category!=Property`. |
| Property tests | `kevin cs property` | `dotnet test --filter Category=Property`. |
| Coverage | `kevin cs coverage [--include-test-assemblies] [dotnet test args]` | Check the dotnet-coverage pin, select projects, and replace earlier reports under `tmp/coverage/`. Restore and evaluate each selected project with MSBuild. Warn if a restore fails and skip that evaluation. Warn if an evaluation fails. Collect a Cobertura report per run in `tmp/coverage/run-<i>/`. Exit 2 for an empty selection or a test-only selection without the opt-in. Exit 1 for a test run status other than 0 or 8 (MTP: zero tests ran). |
| CRAP | `kevin cs crap [--all] [--base REF] [--no-executable-code PATH ...]` | CRAP per method from the Cobertura files: `comp² × (1 − line coverage)³ + comp`, using dotnet-coverage's own per-method complexity. Lists changed methods, or all with `--all`. Exit 1 when any is over 10; exit 2 for unmeasured source files. |
| DRY | `kevin cs dry [--all] [--base REF] [--min-tokens N]` | `npx jscpd@4 --format csharp` with a JSON report under `tmp/jscpd/`, then the clones that touch a changed line. Exit 1 when any. |
| Language mutation | `kevin cs mutate [--base REF] [--all] [-- stryker args]` | First `dotnet tool list --local dotnet-stryker --format json`: exit 2 unless it names a pin in a committed `dotnet-tools.json` or `.config/dotnet-tools.json` at the repository root. Then `dotnet stryker --help`: exit 2 when it fails (run `kevin cs tools`). Then run `dotnet stryker --since:<sha>` with the full SHA from `git merge-base <base> HEAD`. Write the JSON report under `tmp/stryker/` and list every `Survived` or `NoCoverage` mutant. Exit 1 when any; exit 2 when Stryker fails without a report. `--all` drops `--since`. |

Stryker.NET's and dotnet-coverage's versions are pinned by the project's
committed dotnet tool manifest at the repository root, not by
`kevin/tools.conf`; global and preinstalled copies are not used. Roles
never pin, install or commit them: when `kevin cs mutate` or `kevin cs coverage`
refuses the pin, the role reports and stops, and the operator
pins it from the repository root (`dotnet new tool-manifest` when the root has
no manifest, then `dotnet tool install <dotnet-stryker or dotnet-coverage> --version <version>`)
and commits the manifest. An untracked `dotnet-tools.json` left by an older
`kevin cs tools` must be committed or deleted by the operator.

Every command exits 0 when clean, 1 on a finding, and 2 on a usage or input
error such as a missing report. `--report-only` on `dry` and `mutate` re-reads
the last report without rerunning the tool.

"Changed" means the task: everything since the merge base with `--base`,
committed or not, plus untracked `.cs` files. `--base` defaults to
`KEVIN_BASE`, then `main`, then `master`. A method counts as changed when
any line from its signature (attributes and wrapped parameters included) to
its last coverable line changed.

Mutation must be differential: use `kevin cs mutate` without `--all`, so Stryker
mutates only files changed since the base branch.

## Code metrics

`kevin cs metrics [dotnet-metrics args]` runs `dotnet dotnet-metrics` from
[dotnet-metrics](https://github.com/brainfucknow/dotnet-metrics) in the
current directory. It analyzes the whole existing project, not the task's
changes. It is not a gate.

- It passes every argument on unchanged and in order, `--help` included.
  With none, it prints the Markdown report of the current directory, git
  history included. `kevin cs metrics --help` lists the tool's options.
- `kevin cs`, `kevin fs` and `kevin vb` give the same report. It covers the
  `.cs`, `.fs` and `.vb` files together.
- First it checks the pin of `brainfucknow.dotnetmetrics` and the probe
  `dotnet dotnet-metrics --help`, as `mutate` does for Stryker, and exits 2
  when either fails. The operator pins it, as for Stryker:
  `dotnet tool install Brainfucknow.DotnetMetrics --version <version>` in the
  root manifest, then commits the manifest.
- Stdout, stderr and the exit status are those of dotnet-metrics. A report
  with findings exits 0. The command writes no file of its own; the tool
  writes the output file you name and does not create its directory.

The `dotnet-metrics` skill of the Kevin plugin runs this command and reports
what the code needs first.

## .NET project selection

Coverage for C#, F#, and VB.NET uses the target passed to `dotnet test`. Pass
a project, solution, or directory as a positional path. Native
Microsoft.Testing.Platform also accepts `--project PATH` and `--solution PATH`.
Use `--solution` to search a directory for solutions only.

With no target, Kevin uses the only `.sln` or `.slnx` in the current
directory. If there are multiple solutions, specify one. If there are none,
Kevin walks the current directory and skips hidden directories, `bin`, `obj`,
`tmp`, and `node_modules`. An explicit `.slnf` file, prebuilt assembly, or
native `--test-modules` target also uses this walk for coverage metadata.

Kevin uses `dotnet sln list` for solution membership. It restores and
evaluates listed projects even when they are outside the current directory.
Coverage reports include only sources under the current directory, excluding
`obj` and, by default, test assemblies.

## Coverage completeness

CRAP lists every in-scope existing source file without usable method data in
any report as `UNMEASURED source: <path>` and exits 2. `--all` checks all
tracked and nonignored untracked source files. This is file-level evidence;
it cannot detect an omitted method in an otherwise measured file. For an
interface, enum, constants-only file or other source with no executable code,
repeat `--no-executable-code PATH` for each file. This is your assertion, not
automatic analysis. Each literal path must exist inside the repository and
be in scope; every accepted exemption is displayed. A declaration never hides
a measured method or its score.

Use `coverage --include-test-assemblies [dotnet test args]` to measure test
helpers and test methods as well as production code; CRAP can then score their
assertions. Put the flag before an optional `--`. This also permits a test-only
selection that contains a project. An empty selection still fails. Including
test assemblies cannot measure a project the run never loads.

## Reading the output

```text
OVER crap   10.8  cc   4  cov  25%  Bank/Ledger.cs:10 Ledger.Withdraw
ok   crap    6.0  cc   2  cov   0%  Bank/Audit.cs:4 Audit<T>.Record
2 changed method(s), 1 over CRAP 10
```

Reduce CRAP by covering the method or splitting it. A single `switch` that
answers one question may stay above 10 (see your role prompt).

```text
64 tokens  Bank/Ledger.cs:13-15 (changed)  ==  Bank/Legacy.cs:30-32
2 of 3 clone(s) touch changed lines
```

A clone with only unchanged sides is pre-existing and not listed unless you
pass `--all`.

```text
Survived   Bank/Ledger.cs:14  Equality mutation  > replaced with >=
NoCoverage Bank/Ledger.cs:14  Boolean mutation  true
mutation score 50.0% (Killed 1, Survived 1, NoCoverage 1, Timeout 1, Ignored 1)
```

Kill a survivor with a test that fails under the replacement. `NoCoverage`
means no test reaches the line.

## Security scanners

- Code scanner: build the enclosing project or solution with the SDK's
  security analyzers and read only the warnings in changed `.cs` files:
  `mkdir -p tmp && dotnet build <project> --no-incremental -p:EnableNETAnalyzers=true -p:AnalysisModeSecurity=All -p:ReportAnalyzer=true -v:d > tmp/security-build.log`
  The log's analyzer summary must list a `NetAnalyzers` assembly; otherwise
  the analyzers did not run and the scan is Not-tested, not clean.
- Extra, encouraged but not blocking (not the code scanner): Semgrep on the
  changed `.cs` files. Read and follow the [shared Semgrep setup](semgrep.md)
  with `--config tmp/semgrep-rules/csharp`.

- Dependency audit, when the task changes a `*.csproj`,
  `Directory.Packages.props`, `Directory.Build.props` or `packages.lock.json`:
  `dotnet package list <project> --vulnerable --include-transitive`. It needs
  the NuGet feeds. Read its output, not only its exit status.

## Code-smell check

The SDK's CA1501 (inheritance depth over 5), CA1505 (maintainability index
under 10) and CA1506 (class coupling over 95 per type, 40 per member) are off
by default; `kevin/tools/csharp/resources/smell.targets` turns them on
without changing the project. Build the enclosing project or solution:
`mkdir -p tmp && dotnet build <project> --no-incremental -p:EnableNETAnalyzers=true -p:ReportAnalyzer=true -v:d -p:CustomAfterMicrosoftCommonTargets="$PWD/kevin/tools/csharp/resources/smell.targets" > tmp/smell-build.log`
Without a `NetAnalyzers` assembly in the analyzer summary and
`smell.globalconfig` in the compiler command, the check is Not-tested, not
clean. Read only CA1501, CA1505 and CA1506 lines in changed `.cs` files; a
project that treats warnings as errors reports them as errors.

## Conventions the tools rely on

- Test projects need no coverage package, whether they run on VSTest or on Microsoft.Testing.Platform (for example xUnit v3 with `"test": { "runner": "Microsoft.Testing.Platform" }` in `global.json`): dotnet-coverage, pinned in the committed root tool manifest, instruments `dotnet test` from outside. A test project is one MSBuild evaluates with `IsTestProject` or `IsTestingPlatformApplication` set to `true`; its assembly stays out of the coverage report by default, run or never run. `--include-test-assemblies` opts it in. A test-support library MSBuild does not evaluate as a test project is scored like production code, and so is a test project whose restore or evaluation failed (the warning names it). A source compiled only into a test assembly is not measured without that flag.
- Property tests (FsCheck, CsCheck, or similar) carry `[Trait("Category", "Property")]` so `kevin cs test` excludes them and `kevin cs property` runs them.
- Stryker needs a test project it can find; pass `-- --project <csproj>` or `-- --solution <sln>` when the repository holds more than one, or add a `stryker-config.json`.
- Gherkin acceptance tests use the Acceptance Pipeline Specification tools; the acceptance runtime and step handlers are C# and run through `kevin cs test`.
- There is no mutation scan/count mode for C#. Use the `cc` column of `kevin cs crap --all` as the hint that a file may mix jobs.
