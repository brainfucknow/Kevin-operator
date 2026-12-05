package kevin.maven;

import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.Properties;

import org.apache.maven.eventspy.AbstractEventSpy;

public final class ProbeEnvironment extends AbstractEventSpy {
    private static final String JVM_OPTIONS = "JDK_JAVA_OPTIONS";
    private static final String MAVEN_PROPERTY = "env." + JVM_OPTIONS;

    @Override
    public void init(Context context) throws URISyntaxException {
        Properties user = (Properties) context.getData().get("userProperties");
        if (user.containsKey(MAVEN_PROPERTY) || System.getProperty(MAVEN_PROPERTY) != null) {
            return;
        }

        Path bootstrap = Path.of(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
        String option = "-javaagent:\"" + bootstrap.resolveSibling("probe-agent.jar") + "\"";
        String actual = System.getenv(JVM_OPTIONS);
        Properties system = (Properties) context.getData().get("systemProperties");

        // Match the exact option Kevin appended. A separator means the original
        // environment variable existed, even if its value was empty.
        if (option.equals(actual)) {
            system.remove(MAVEN_PROPERTY);
        } else if (actual != null && actual.endsWith(" " + option)) {
            system.setProperty(MAVEN_PROPERTY, actual.substring(0, actual.length() - option.length() - 1));
        }
    }
}
