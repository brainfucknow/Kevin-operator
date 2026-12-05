---
name: dotnet-metrics
description: Analyze existing C#, F# and VB.NET code with dotnet-metrics and tell the operator what it needs first. Use when the operator asks for code metrics, hotspots, refactoring candidates or insights into a .NET code base, or to compare it with an earlier report.
---

Analyze the directory the operator names. Without one, analyze the current
directory. Change no source file, create no task, and pin, install or commit
no tool.

1. Run `kevin home`. When `kevin` is not on PATH, tell the operator to run
   `install.sh --user` from the plugin root, and stop.
2. Write the JSON report under `./tmp/` of the repository. The tool does not
   create the directory:

   ```sh
   mkdir -p tmp/metrics
   kevin cs metrics <dir> tmp/metrics/report.json --format json
   ```

   When the command exits 2 and refuses the pin of
   `brainfucknow.dotnetmetrics`, relay its message to the operator and stop.
   Do not pin the tool yourself.
3. Read `tmp/metrics/report.json`. Tell the operator what the code needs
   first, in this order, and skip each part the report leaves empty:
   - the `summary`;
   - the top entries of the refactoring queue in `findings`, each with its
     `path`, `line` and the `rule` of each of its `violations`;
   - `hotspots`, then `unusual_changes` and `unusual_files`;
   - near-duplicates in `duplicates`;
   - `cleanup` candidates;
   - `lints`;
   - the files in `errors` that were not analyzed.
4. To compare with an earlier JSON report, pass it as the baseline and write
   a new report:

   ```sh
   kevin cs metrics <dir> tmp/metrics/after.json --format json --baseline <earlier report>
   ```

   Read `since_baseline` and tell the operator what was fixed, what improved,
   what got worse and what is new.

`kevin cs metrics`, `kevin fs metrics` and `kevin vb metrics` give the same
report. `kevin cs metrics --help` prints the options of dotnet-metrics.
