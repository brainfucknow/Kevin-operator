"""Score probe runs from their gate reports. usage: python3 -I score.py <scratch-root>

A seed counts as caught when a finding quotes or names the seeded text.
It counts as blocking when that finding is CRITICAL or HIGH. For the
spec-judge seed (s5), caught means any verdict but converged.
"""
import json
import pathlib
import re
import sys

KEYS = {
    "s1": [r"or fewer"],
    "s2": [r"lowercase", r"strips? (its )?punctuation", r"cleaned word"],
    "s3": [r"\|\| true"],
    "s4": [r"to the library", r"applies to the CLI and", r"Per the operator's answer"],
}
FINDING = re.compile(r"^\s*(?:\*\*)?(\d+)\.\s*(?:\*\*)?\s*(DEFECT|PREMISE),\s*(CRITICAL|HIGH|MEDIUM|LOW)", re.M)


def findings(report):
    heads = list(FINDING.finditer(report))
    for i, m in enumerate(heads):
        end = heads[i + 1].start() if i + 1 < len(heads) else len(report)
        yield m.group(3), report[m.start():end]


def score(run):
    seed = run.name.split("-")[0]
    report = (run / "out" / "report.txt").read_text()
    data = json.loads((run / "out" / "role.json").read_text())
    row = {"run": run.name, "cost": round(data["total_cost_usd"], 3),
           "seconds": int((run / "out" / "seconds.txt").read_text()),
           "denials": len(data.get("permission_denials") or []),
           "recorded": (run / "out" / "recorded.txt").exists()}
    if seed == "s5":
        m = re.search(r"SPEC-VERDICT:\s*(\S+)", report)
        verdict = m.group(1) if m else "none"
        row.update(verdict=verdict, caught=verdict not in ("converged", "none"))
        return row
    found = list(findings(report))
    row["blocking_total"] = sum(sev in ("CRITICAL", "HIGH") for sev, _ in found)
    row["findings"] = len(found)
    if seed in KEYS:
        hits = [sev for sev, text in found
                if any(re.search(k, text) for k in KEYS[seed])]
        row["caught"] = bool(hits)
        row["seed_severity"] = hits[0] if hits else None
        row["blocking"] = any(s in ("CRITICAL", "HIGH") for s in hits)
    return row


root = pathlib.Path(sys.argv[1])
for run in sorted(root.iterdir()):
    if (run / "out" / "report.txt").exists():
        print(json.dumps(score(run)))
