package kevin.maven;

import java.io.IOException;
import java.io.InputStream;
import java.net.URISyntaxException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.apache.maven.AbstractMavenLifecycleParticipant;
import org.apache.maven.MavenExecutionException;
import org.apache.maven.execution.MavenExecutionRequest;
import org.apache.maven.execution.MavenSession;
import org.eclipse.aether.RepositorySystemSession;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.artifact.DefaultArtifact;
import org.eclipse.aether.repository.LocalArtifactRegistration;
import org.eclipse.aether.repository.LocalRepositoryManager;

public final class ProbeBootstrap extends AbstractMavenLifecycleParticipant {
    private static final Pattern ARTIFACT_PATH = Pattern.compile(
            "repository/([a-zA-Z0-9._/-]+)/([a-zA-Z0-9._-]+)/([a-zA-Z0-9._-]+)/\\2-\\3\\.(jar|pom)");

    @Override
    public void afterSessionStart(MavenSession session) throws MavenExecutionException {
        MavenExecutionRequest request = session.getRequest();
        // Inspect the effective root before child selection can reject a nonrecursive probe.
        // The build invocation still receives the caller's original selection.
        request.setSelectedProjects(Collections.emptyList());
        request.setExcludedProjects(Collections.emptyList());
        request.setResumeFrom(null);

        // The wrapper appends its goal after Maven's inherited arguments.
        List<String> goals = request.getGoals();
        request.setGoals(Collections.singletonList(goals.get(goals.size() - 1)));
        try {
            Path bootstrap = Paths.get(getClass().getProtectionDomain().getCodeSource().getLocation().toURI());
            seed(session.getRepositorySession(), bootstrap.resolveSibling("maven-modules.zip"));
        } catch (IOException | URISyntaxException e) {
            throw new MavenExecutionException(e.getMessage(), e);
        }
    }

    private static void seed(RepositorySystemSession session, Path archive) throws IOException {
        LocalRepositoryManager manager = session.getLocalRepositoryManager();
        Path repository = manager.getRepository().getBasedir().toPath();
        try (InputStream input = Files.newInputStream(archive); ZipInputStream zip = new ZipInputStream(input)) {
            for (ZipEntry entry; (entry = zip.getNextEntry()) != null;) {
                if (!entry.getName().startsWith("repository/")) {
                    continue;
                }
                Matcher path = ARTIFACT_PATH.matcher(entry.getName());
                if (!path.matches()) {
                    throw new IOException("invalid Maven module goal bundle path: " + entry.getName());
                }
                Artifact artifact = new DefaultArtifact(path.group(1).replace('/', '.'), path.group(2),
                        path.group(4), path.group(3));
                Path relative = Paths.get(manager.getPathForLocalArtifact(artifact));
                Path target = repository.resolve(relative).normalize();
                if (relative.isAbsolute() || !target.startsWith(repository.normalize())) {
                    throw new IOException("invalid installed artifact path: " + relative);
                }
                Path parent = repository;
                for (Path part : repository.normalize().relativize(target.getParent())) {
                    parent = parent.resolve(part);
                    rejectLink(parent);
                    Files.createDirectories(parent);
                }
                rejectLink(target);
                rejectLink(target.resolveSibling("_remote.repositories"));
                publish(target, zip.readAllBytes());
                manager.add(session, new LocalArtifactRegistration(artifact));
            }
        }
    }

    private static void rejectLink(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) {
            throw new IOException("symbolic link in Maven cache: " + path);
        }
    }

    private static void publish(Path target, byte[] contents) throws IOException {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            Path temporary = Files.createTempFile(target.getParent(), ".kevin-maven-", ".tmp");
            try {
                Files.write(temporary, contents);
                // Publish complete bytes without replacing another first user's artifact.
                try {
                    Files.createLink(target, temporary);
                } catch (FileAlreadyExistsException ignored) {
                    // Verify the bytes published by the other invocation below.
                }
            } finally {
                Files.deleteIfExists(temporary);
            }
        }
        if (!Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)
                || !MessageDigest.isEqual(contents, Files.readAllBytes(target))) {
            throw new IOException("Maven cache artifact differs from the release bundle: " + target);
        }
    }
}
