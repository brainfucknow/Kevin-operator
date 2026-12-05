# Maven module goal bundle

Kevin ships the ZIP and SHA-256 file in `../resources/kevinjava/` with
each release. The wrapper stages a core extension in a temporary directory.
Kevin checks the stock Maven POSIX launcher and stages a private copy.
The copy passes the probe agent to Java after Maven processes startup
files and selects Java. It uses the original launcher path and environment.
The agent adds the extension to a copy of Maven's Classworlds configuration.
The probe launcher restores the original configuration property before Maven
reads the model and routes probe output to a private log.

The extension uses Maven Resolver to place and register the bundle artifacts
in the active local repository, including split repositories. Maven resolves
the project model using the caller's settings and mirrors. The goal reads
the effective module list of the requested POM without running a lifecycle
phase. The check inspects the root before Maven applies reactor selection.

To rebuild, use Python 3, OpenJDK 21.0.12.1 and the Maven 3.6.3 binary
distribution. Place the four files listed in `central.sha256` in a
local Maven repository, using their listed paths. Run from this directory.
Use the revision in the existing bundle's `PROVENANCE.json` to reproduce
that bundle. Use the commit with the new source inputs for a new bundle.

```sh
python3 build.py /path/to/apache-maven-3.6.3 /path/to/repository \
  ../resources/kevinjava/maven-modules.zip SOURCE_REVISION
```

The build verifies its inputs. The ZIP contains the licenses, third-party
notices and `PROVENANCE.json` with the compiler version, source digests,
artifact origins and checksums. Compare the ZIP and checksum with a second
build on the same JDK. Update the goal coordinates in the build, Maven
descriptor, POM and wrapper together when releasing changed goal bytes.
