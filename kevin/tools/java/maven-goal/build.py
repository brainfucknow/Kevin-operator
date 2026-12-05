#!/usr/bin/env python3
"""Build the tracked Maven module-goal bundle and checksum for a Kevin release."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile


HERE = Path(__file__).resolve().parent
FLAGS = ["-source", "8", "-target", "8", "-Xlint:-options", "-encoding", "UTF-8", "-proc:none", "-g:none"]
BOOTSTRAP_FLAGS = ["-source", "17", "-target", "17", "-Xlint:-options", "-encoding", "UTF-8", "-proc:none", "-g:none"]
SOURCES = ("EffectiveModules.java", "plugin.xml", "pom.xml", "ProbeBootstrap.java", "ProbeAgent.java",
           "ProbeLauncher.java", "ProbeEnvironment.java", "components.xml",
           "build.py", "maven-api.sha256", "central.sha256", "THIRD-PARTY-NOTICES.txt", "EPL-2.0.md")
PLEXUS_UTILS = "org/codehaus/plexus/plexus-utils/4.0.1/plexus-utils-4.0.1.jar"


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def verified_files(directory, lock):
    files = {}
    for line in (HERE / lock).read_text().splitlines():
        expected, name = line.split()
        contents = (directory / name).read_bytes()
        if sha256(contents) != expected:
            raise ValueError(f"{directory / name}: SHA-256 mismatch")
        files[name] = contents
    return files


def archive(entries):
    output = io.BytesIO()
    with zipfile.ZipFile(output, "w") as out:
        for name, content in sorted(entries.items()):
            entry = zipfile.ZipInfo(name)
            entry.create_system = 3
            entry.external_attr = 0o100644 << 16
            out.writestr(entry, content)
    return output.getvalue()


def build(maven, repository, output, source_revision):
    api = verified_files(maven, "maven-api.sha256")
    upstream = verified_files(repository, "central.sha256")
    compiler = ["java", "--module", "jdk.compiler/com.sun.tools.javac.Main"]
    with tempfile.TemporaryDirectory(dir=output.parent) as scratch:
        classpath = os.pathsep.join(str(maven / name) for name in api)
        subprocess.run(compiler + FLAGS + ["-cp", classpath, "-d", scratch,
                                           str(HERE / "EffectiveModules.java")], check=True)
        class_file = "kevin/maven/EffectiveModules.class"
        plugin = archive({class_file: (Path(scratch) / class_file).read_bytes(),
                          "META-INF/maven/plugin.xml": (HERE / "plugin.xml").read_bytes()})

        probe_sources = ["ProbeBootstrap.java", "ProbeAgent.java", "ProbeLauncher.java", "ProbeEnvironment.java"]
        subprocess.run(compiler + BOOTSTRAP_FLAGS + ["-cp", classpath, "-d", scratch]
                       + [str(HERE / name) for name in probe_sources], check=True)
        bootstrap = archive({
            "kevin/maven/" + name + ".class": (Path(scratch) / "kevin/maven" / (name + ".class")).read_bytes()
            for name in ("ProbeBootstrap", "ProbeLauncher", "ProbeEnvironment")
        } | {"META-INF/plexus/components.xml": (HERE / "components.xml").read_bytes()})
        agent = archive({"kevin/maven/ProbeAgent.class":
                         (Path(scratch) / "kevin/maven/ProbeAgent.class").read_bytes(),
                         "META-INF/MANIFEST.MF": b"Manifest-Version: 1.0\r\nPremain-Class: kevin.maven.ProbeAgent\r\n\r\n"})

    entries = upstream.copy()
    coordinates = "io/github/brainfucknow/kevin-maven-modules/1.0.0/kevin-maven-modules-1.0.0"
    entries[coordinates + ".jar"] = plugin
    entries[coordinates + ".pom"] = (HERE / "pom.xml").read_bytes()
    bundle = {"repository/" + name: contents for name, contents in entries.items()}
    bundle["probe-bootstrap.jar"] = bootstrap
    bundle["probe-agent.jar"] = agent
    bundle["THIRD-PARTY-NOTICES.txt"] = (HERE / "THIRD-PARTY-NOTICES.txt").read_bytes()
    bundle["licenses/EPL-2.0.md"] = (HERE / "EPL-2.0.md").read_bytes()
    bundle["licenses/KEVIN-MIT.txt"] = (HERE.parents[3] / "LICENSE").read_bytes()
    with zipfile.ZipFile(io.BytesIO(upstream[PLEXUS_UTILS])) as plexus:
        for name in ("LICENSE", "NOTICE"):
            bundle["licenses/plexus-utils/" + name] = plexus.read("META-INF/" + name)

    provenance = {
        "source_repository": "https://github.com/brainfucknow/Kevin-operator",
        "source_revision": source_revision,
        "source_path": "kevin/tools/java/maven-goal",
        "compiler_version": subprocess.check_output(compiler + ["-version"], text=True).strip(),
        "java_version": subprocess.check_output(["java", "-version"],
                                                stderr=subprocess.STDOUT, text=True).strip(),
        "goal_compiler_flags": FLAGS,
        "bootstrap_compiler_flags": BOOTSTRAP_FLAGS,
        "bootstrap_sha256": sha256(bootstrap),
        "agent_sha256": sha256(agent),
        "maven_api": {name: sha256(data) for name, data in api.items()},
        "source_sha256": {name: sha256((HERE / name).read_bytes()) for name in SOURCES},
        "maven_central": {"https://repo.maven.apache.org/maven2/" + name: sha256(data)
                          for name, data in upstream.items()},
        "repository_sha256": {name: sha256(data) for name, data in entries.items()},
    }
    bundle["PROVENANCE.json"] = (json.dumps(provenance, indent=2, sort_keys=True) + "\n").encode()
    artifact = archive(bundle)
    output.write_bytes(artifact)
    output.with_suffix(".sha256").write_text(f"{sha256(artifact)}  {output.name}\n")


if __name__ == "__main__":
    if len(sys.argv) != 5:
        sys.exit("usage: build.py MAVEN_3_6_3_DIRECTORY MAVEN_REPOSITORY OUTPUT_ZIP SOURCE_REVISION")
    build(*(Path(argument).resolve() for argument in sys.argv[1:4]), sys.argv[4])
