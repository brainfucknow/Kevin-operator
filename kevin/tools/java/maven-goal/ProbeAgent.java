package kevin.maven;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Adds the probe to the stock Maven launcher's core realm for this process. */
public final class ProbeAgent {
    private static final Pattern MAIN = Pattern.compile(
            "(?m)^\\h*main\\h+is\\h+org\\.apache\\.maven\\.cli\\.MavenCli\\h+from\\h+plexus\\.core\\h*$");
    private static final Pattern CORE = Pattern.compile("(?m)^\\h*\\[plexus\\.core]\\h*$");

    public static void premain(String unused) {
        String original = System.getProperty("classworlds.conf");
        if (original == null) {
            // Maven 3.9 first runs java -version to check for JVM option support.
            return;
        }
        try {
            Path agent = Path.of(ProbeAgent.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path bootstrap = agent.resolveSibling("probe-bootstrap.jar");
            String config = Files.readString(Path.of(original));
            Matcher main = MAIN.matcher(config);
            Matcher core = CORE.matcher(config);
            if (!main.find() || !core.find()) {
                throw new IOException("unrecognized Maven Classworlds configuration: " + original);
            }

            String withBootstrap = core.replaceFirst(Matcher.quoteReplacement(
                    core.group() + "\nload " + bootstrap.toUri().toASCIIString()));
            Path staged = agent.resolveSibling("probe-m2.conf");
            Files.writeString(staged, MAIN.matcher(withBootstrap).replaceFirst(
                    "main is kevin.maven.ProbeLauncher from plexus.core"));
            System.setProperty("kevin.maven.originalClassworldsConfig", original);
            System.setProperty("classworlds.conf", staged.toString());
        } catch (IOException | URISyntaxException e) {
            System.err.println("Error: cannot load Maven module probe: " + e.getMessage());
            System.exit(1);
        }
    }
}
