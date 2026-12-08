package kevin.maven;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.apache.maven.plugin.AbstractMojo;
import org.apache.maven.plugin.MojoExecutionException;
import org.apache.maven.project.MavenProject;

public final class EffectiveModules extends AbstractMojo {
    @Override
    public void execute() throws MojoExecutionException {
        MavenProject project = (MavenProject) getPluginContext().get("project");
        if (project == null) {
            throw new MojoExecutionException("Maven did not supply the selected project");
        }

        List<String> modules = project.getModules();
        StringBuilder result = new StringBuilder("kevin-maven-modules-v1=").append(modules.size());
        for (String module : modules) {
            result.append(':').append(Base64.getEncoder().encodeToString(module.getBytes(StandardCharsets.UTF_8)));
        }
        // The wrapper reads this frame independently of Maven's logger.
        System.out.println(result);
    }
}
