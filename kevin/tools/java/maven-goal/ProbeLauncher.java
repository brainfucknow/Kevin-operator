package kevin.maven;

import java.net.URISyntaxException;
import java.nio.file.Path;

import org.apache.maven.cli.MavenCli;
import org.codehaus.plexus.classworlds.ClassWorld;

public final class ProbeLauncher {
    public static int main(String[] args, ClassWorld world) throws URISyntaxException {
        // Classworlds has read its configuration. Maven should see the original properties.
        String original = System.clearProperty("kevin.maven.originalClassworldsConfig");
        System.setProperty("classworlds.conf", original);

        Path bootstrap = Path.of(ProbeLauncher.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        // Take precedence over MAVEN_ARGS and .mvn/maven.config without rewriting either.
        String[] probeArgs = new String[args.length + 2];
        probeArgs[0] = "-l";
        probeArgs[1] = bootstrap.resolveSibling("probe.log").toString();
        System.arraycopy(args, 0, probeArgs, 2, args.length);
        return MavenCli.main(probeArgs, world);
    }
}
