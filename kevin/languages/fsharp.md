# F# tooling

Run `kevin fs` from the task worktree for SDK-style `.fsproj`
projects. It reuses the .NET wrapper and writes reports under `./tmp/`.
Prerequisites: Babashka (`bb`), the .NET SDK, and Node with `npx` on PATH.
Coverage runs dotnet-coverage, which the project pins in a committed
`dotnet-tools.json` or `.config/dotnet-tools.json` at the repository root, as
for Stryker in [C#](csharp.md); `kevin fs tools` restores it. Test projects need
no coverage package, on VSTest or Microsoft.Testing.Platform.

| Command | Behavior |
|---|---|
| `tools` | Check prerequisites, `dotnet tool restore` (it installs nothing), and prepare jscpd. |
| `test [dotnet test args]` | `dotnet test --filter Category!=Property`; with Expecto, one run per test project (below). |
| `property [dotnet test args]` | `dotnet test --filter Category=Property`. Mark FsCheck/xUnit properties with `[<Trait("Category", "Property")>]`. With Expecto, one run per test project (below). |
| `coverage [--include-test-assemblies] [dotnet test args]` | The C# `coverage` (see [C#](csharp.md)): each run of `test` under `dotnet dotnet-coverage collect`, each selected project restored and evaluated, a fresh Cobertura report per run in `tmp/coverage/`, test assemblies excluded by default; `--include-test-assemblies` includes helpers/test methods and permits test-only roots. Exit 2 for an empty selection. |
| `crap [--all] [--base REF] [--report DIR] [--no-executable-code PATH ...]` | Compiled `.fs` methods using dotnet-coverage's complexity, line coverage and coverable source span. CRAP = complexity² × (1 − coverage)³ + complexity; fail above 10. Missing or unusable method data is an input error. |
| `dry [--all] [--base REF] [--min-tokens N] [--report-only]` | `jscpd@4 --format fsharp`; report clones touching changed `.fs` lines in `tmp/jscpd/`. `--report-only` reuses the last report; new runs discard it first. |
| `mutate` | Unsupported: exit 2. Stryker.NET supports C#; there is no F# mutation or scan/count mode. |
| `metrics [dotnet-metrics args]` | The C# `metrics` (see [C#](csharp.md#code-metrics)): dotnet-metrics on the whole existing project. Not a gate. |

## Property tests in Expecto projects

Expecto tests have no traits, so each Expecto test project declares the
`testList` that holds its property tests, at any depth, in a `<PropertyGroup>`:
`<KevinPropertyTestList>Laws</KevinPropertyTestList>`. A project without it
may keep the old `<SwarmForgePropertyTestList>` element.

```fsharp
[<Tests>]
let laws = testList "Laws" [ testProperty "reverse twice" <| fun (xs: int list) -> List.rev (List.rev xs) = xs ]
```

Expecto discovery follows the [shared .NET project selection rules](csharp.md#net-project-selection).
`test`, `property` and `coverage` run `dotnet restore <project>` on each
selected project, then one `dotnet msbuild <project>` query. Kevin reads no
project file. The query reads `IsTestProject`, `IsTestingPlatformApplication`,
`AssemblyName`, both list properties and the `PackageReference` items:

- A test project evaluates `IsTestProject` or `IsTestingPlatformApplication`
  as `true`, or is an `.fsproj` that references `YoloDev.Expecto.TestSdk`.
- An Expecto project is an `.fsproj` with that reference. Its list is the
  trimmed `KevinPropertyTestList`, else the trimmed `SwarmForgePropertyTestList`.
- `coverage` leaves out the assemblies of projects that evaluate either
  property as `true`, as in [C#](csharp.md#coverage-completeness). The Expecto
  reference alone does not leave an assembly out.
- Values set in imported files, such as `Directory.Build.props`, and
  conditions count as MSBuild evaluates them with default properties. The
  caller's `-c`, `-f`, `-r` and `-p` do not reach the restore or the query.
- For a project with several target frameworks, the outer evaluation decides.
- `test` and `property` evaluate no project when the target is a `.slnf`, a
  prebuilt assembly or `--test-modules`.

Kevin restores also under `--no-restore` and `--no-build`. Its restore replaces
a restore you made with `-r RID`, so `--no-restore -r RID` fails with
NETSDK1047. Drop `--no-restore` there.

A project whose restore or query fails is no test project. Kevin warns on
stderr and names it, then runs the other projects. On the per-project runs of
`test` and `property`, the first failing run's status wins; when every run
passed, the failed project is an input error: exit 2. Elsewhere it is only the
warning: in the single whole run and in `coverage`. The whole run may not
include it, and a failed Expecto project leaves no Expecto project in the
selection, so its tests do not run. To keep a broken sample project out, add a
solution without it or pass a target.

If the selection includes an Expecto project, Kevin runs `dotnet test` once
per selected test project:

| Project | `test`, `coverage` | `property` |
|---|---|---|
| Expecto | `FullyQualifiedName!~NAME.` | `FullyQualifiedName~NAME.` |
| other (xUnit traits) | `Category!=Property` | `Category=Property` |

`FullyQualifiedName~` matches `NAME.` anywhere in a test name; pick a name no
unit-test list shares. Write `Laws&amp;Properties` for `Laws&Properties`. A
missing or blank declaration is exit 2 before tests run. A run that prints
"No test matches the given testcase filter" found no test in the declared list;
kevin-fs keeps dotnet's exit status.

Only a `YoloDev.Expecto.TestSdk` adapter that honors `--filter` is supported:
0.14.2 or later, except 1.0.0. Kevin reads the version each target framework
resolves from `dotnet list <project> package --format json`, after the
project restored. An unsupported version is exit 2 before tests run. So is a
failed `dotnet list package` on a restored Expecto project, also in
`coverage`. A project whose restore fails gets no lookup: it is no test
project, and only the restore warning above applies. A framework that
resolves no adapter is not checked. The lookup ignores `dotnet test`
arguments such as `-f` and `-p`. A `.slnf` or prebuilt-assembly target runs
whole, without the lookup.

## Change scope and exit status

Change scope includes committed, working-tree and untracked `.fs` changes
since the merge base with `--base` (default: `KEVIN_BASE`, `main`, then
`master`). `--all` examines every reported method or clone. CRAP uses the
reported compiled-method span without C# signature expansion: compiler-generated
methods need not map one-to-one to source functions. `.fsx` analysis is unsupported.
Use the CRAP `cc` column as a complexity hint when reviewing module boundaries.

Checks exit 0 when clean, 1 on findings, and 2 on usage/input errors; test and
external-tool failures retain their exit status. Acceptance tests use the shared
Acceptance Pipeline Specification tools and the project's runtime/handlers.

CRAP lists unmeasured in-scope `.fs` files and exits 2. For explicit
`--no-executable-code PATH` declarations, file-level limits and opt-in test
coverage, follow the [shared .NET coverage rules](csharp.md#coverage-completeness).

## Security scanners

- Code scanner: none. The SDK's security analyzers skip F# and no maintained
  F# scanner exists, so an F# project adds
  `Security code scanner absent: <reason>` to `project.md`.
- Dependency audit: as in [csharp.md](csharp.md#security-scanners), with
  `*.fsproj` in place of `*.csproj` among the dependency files.

## Code-smell check

FSharpLint 0.27.0 (MIT) with only the size and nesting rules in
`kevin/tools/csharp/resources/fsharplint.json`, installed under `./tmp`
(needs nuget.org) and run on the enclosing project or solution:
`mkdir -p tmp && { [ -x tmp/fsharplint/dotnet-fsharplint ] || dotnet tool install dotnet-fsharplint --version 0.27.0 --tool-path tmp/fsharplint; }`
`tmp/fsharplint/dotnet-fsharplint lint --format msbuild --lint-config kevin/tools/csharp/resources/fsharplint.json <project> > tmp/fsharplint.log`
It exits non-zero on any warning, so read the log, keeping only warnings in
changed `.fs` files. A "Lint failed" line leaves that file Not-tested.
