package dk.pop.status.temp.services;

import dk.pop.status.temp.utils.Log;
import dk.pop.status.temp.utils.StatusMessageUtils;
import org.slf4j.Logger;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

@Component
public class ScriptCheckRunner {
    private static final Logger log = Log.getLogger(ScriptCheckRunner.class);
    private static final Pattern SCRIPT_KEY = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9._-]{0,116}\\.sh");
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private final Path directory;

    public ScriptCheckRunner(@Value("${monitoring.scripts.directory:scripts}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    public List<String> installedScripts() {
        if (!Files.isDirectory(directory)) {
            return List.of();
        }
        try (var entries = Files.list(directory)) {
            return entries.map(path -> path.getFileName().toString())
                    .filter(key -> resolve(key).isPresent()).sorted().toList();
        } catch (IOException e) {
            log.atWarn().log("Could not list the configured monitoring scripts directory.");
            return List.of();
        }
    }

    Optional<Path> resolve(String key) {
        if (key == null || !SCRIPT_KEY.matcher(key).matches()) {
            return Optional.empty();
        }
        Path path = directory.resolve(key);
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.isReadable(path)
                ? Optional.of(path) : Optional.empty();
    }

    Result runApproved(String key, String host) throws InterruptedException {
        var path = resolve(key);
        if (path.isEmpty()) {
            return new Result(false, "Script is no longer installed.");
        }
        if (ScriptCheckService.PING_SCRIPT.equals(key) && host == null) {
            return new Result(false, "Ping script needs a service hostname or IP address.");
        }

        var command = new ArrayList<>(List.of("bash", "--", path.get().toString()));
        if (host != null) {
            command.add(host);
        }
        var builder = new ProcessBuilder(command).directory(directory.toFile());
        builder.environment().clear();
        builder.environment().put("PATH", "/usr/local/bin:/usr/bin:/bin");
        return run(builder);
    }

    Result runLegacy(String path) throws InterruptedException {
        return run(new ProcessBuilder("bash", "--", path));
    }

    private Result run(ProcessBuilder builder) throws InterruptedException {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        Process process;
        try {
            process = builder.redirectErrorStream(true).start();
        } catch (IOException e) {
            return new Result(false, "Script could not start.");
        }

        // Drain output while the script runs so a full pipe cannot block it.
        var output = new FutureTask<>(() -> firstLine(process));
        Thread.ofVirtual().start(output);
        boolean finished = false;
        try {
            process.getOutputStream().close();
            if (!process.waitFor(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) {
                return new Result(false, "Script timed out.");
            }
            String line = output.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
            finished = true;
            int exit = process.exitValue();
            String message = line.isBlank() ? (exit == 0 ? "Script OK." : "Script exited with code " + exit + ".") : line;
            return new Result(exit == 0, message);
        } catch (TimeoutException e) {
            return new Result(false, "Script timed out.");
        } catch (ExecutionException | IOException e) {
            return new Result(false, "Script output could not be read.");
        } finally {
            if (!finished) {
                process.descendants().forEach(ProcessHandle::destroyForcibly);
                process.destroyForcibly();
                output.cancel(true);
            }
        }
    }

    private static String firstLine(Process process) throws IOException {
        var line = new StringBuilder();
        boolean first = true;
        try (var reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[1024];
            int count;
            while ((count = reader.read(buffer)) != -1) {
                for (int i = 0; first && i < count; i++) {
                    char c = buffer[i];
                    if (c == '\n' || c == '\r' || line.length() == StatusMessageUtils.MAX_MESSAGE_LENGTH) {
                        first = false;
                    } else if (!Character.isISOControl(c)) {
                        line.append(c);
                    }
                }
            }
        }
        return line.toString().strip();
    }

    record Result(boolean passed, String message) {
    }
}
