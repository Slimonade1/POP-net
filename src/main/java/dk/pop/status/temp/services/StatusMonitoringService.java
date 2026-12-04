package dk.pop.status.temp.services;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.domain.ScriptCheck;
import dk.pop.status.temp.domain.StatusLog;
import dk.pop.status.temp.repository.ResponseTimeRepository;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.repository.StatusLogRepository;
import dk.pop.status.temp.utils.Log;
import dk.pop.status.temp.utils.StatusMessageUtils;

import org.slf4j.Logger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class StatusMonitoringService {

    private static final Logger log = Log.getLogger(StatusMonitoringService.class);
    private static final Pattern PING_TIME = Pattern.compile("(?i)time\\s*([=<])\\s*(\\d+(?:[.,]\\d+)?)\\s*ms");

    private final ServiceEntityRepository serviceRepository;
    private final StatusLogRepository statusLogRepository;
    private final HealthStatusTracker healthStatusTracker;
    private final StatusChangeNotificationService statusChangeNotifications;
    private final ResponseTimeRepository responseTimes;
    private final ScriptCheckRepository scriptChecks;
    private final ScriptCheckRunner scriptRunner;
    private final Set<Long> runningChecks = ConcurrentHashMap.newKeySet();
    private final Map<Long, CheckSource> lastSources = new ConcurrentHashMap<>();

    private record CheckSource(String target, String scriptRevision) {
    }
    
    private final Map<Long, String> liveStatuses = new ConcurrentHashMap<>();
    private final Map<Long, Integer> liveLatencies = new ConcurrentHashMap<>();
    private final Map<Long, String> previousStatuses = new ConcurrentHashMap<>();
    private final Map<Long, Instant> lastChecked = new ConcurrentHashMap<>();
    private boolean rememberedLastStatuses;

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    // Standard constructor injection setup
    public StatusMonitoringService(
            ServiceEntityRepository serviceRepository,
            StatusLogRepository statusLogRepository,
            HealthStatusTracker healthStatusTracker,
            StatusChangeNotificationService statusChangeNotifications,
            ResponseTimeRepository responseTimes,
            ScriptCheckRepository scriptChecks,
            ScriptCheckRunner scriptRunner) {
        this.serviceRepository = serviceRepository;
        this.statusLogRepository = statusLogRepository;
        this.healthStatusTracker = healthStatusTracker;
        this.statusChangeNotifications = statusChangeNotifications;
        this.responseTimes = responseTimes;
        this.scriptChecks = scriptChecks;
        this.scriptRunner = scriptRunner;
    }

    @Scheduled(fixedDelay = 20000)
    public void monitorInfrastructure() {
        rememberLastStatuses();
        Iterable<ServiceEntity> monitoredServices = serviceRepository.findAll();
        
        long taskCount = java.util.stream.StreamSupport.stream(monitoredServices.spliterator(), false).count();
        if (taskCount == 0) return;

        var scripts = scriptChecks.findAllByServiceId();
        Instant now = Instant.now();
        boolean isWindows = System.getProperty("os.name").toLowerCase().contains("win");
        ExecutorService executor = Executors.newFixedThreadPool(Math.min((int) taskCount, 15));

        for (ServiceEntity service : monitoredServices) {
            ScriptCheck script = scripts.get(service.id());
            if (script != null ? !script.isDue(now) : !(service.isIcmp() || service.isWeb() || service.isScript())) {
                continue;
            }
            if (!runningChecks.add(service.id())) {
                continue;
            }
            executor.execute(() -> {
                try {
                    runCheck(service, script, isWindows);
                } catch (RuntimeException e) {
                    log.atError().setCause(e).log("Could not complete monitoring for service {}", service.id());
                } finally {
                    runningChecks.remove(service.id());
                }
            });
        }

        executor.shutdown();
        try {
            executor.awaitTermination(15, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void runCheck(ServiceEntity service, ScriptCheck script, boolean isWindows) {
        if (script != null && !scriptChecks.isActive(script)) {
            return;
        }
        var source = new CheckSource(service.description(), script == null ? null : script.revision());
        if (!Objects.equals(lastSources.put(service.id(), source), source)) {
            healthStatusTracker.resetFailures(service.id());
        }

        if (script != null || service.isScript()) {
            checkScript(service, script);
        } else if (service.isIcmp()) {
            checkIcmp(service, service.description(), isWindows);
        } else {
            checkHttp(service, service.description());
        }
    }

    private void checkHttp(ServiceEntity service, String url) {
        long startTime = System.nanoTime();
        boolean healthy;
        String diagnosticMessage;

        try {
            HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).timeout(Duration.ofSeconds(3)).GET().build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            int statusCode = response.statusCode();

            if (statusCode >= 200 && statusCode < 400) {
                healthy = true;
                diagnosticMessage = "HTTP " + statusCode + " OK";
            } else {
                healthy = false;
                diagnosticMessage = "HTTP Fault: " + statusCode;
            }
        } catch (java.net.http.HttpConnectTimeoutException e) {
            healthy = false;
            diagnosticMessage = "Timeout Overload";
        } catch (Exception e) {
            healthy = false;
            diagnosticMessage = e.getMessage() != null ? e.getMessage() : "Connection Fault";
        }

        int durationMs = (int) ((System.nanoTime() - startTime) / 1_000_000);
        if (healthy) {
            saveResponseTime(service, durationMs);
        }
        saveLogEntry(service, healthStatusTracker.recordResult(service, healthy), diagnosticMessage, durationMs);
        if (!healthy) {
            liveLatencies.remove(service.id());
        }
    }

    private void rememberLastStatuses() {
        if (rememberedLastStatuses) {
            return;
        }
        try {
            for (Map.Entry<Long, StatusLog> last : statusLogRepository.findLatestByService().entrySet()) {
                previousStatuses.put(last.getKey(), last.getValue().status());
                healthStatusTracker.remember(last.getKey(), last.getValue().status());
            }
            rememberedLastStatuses = true;
        } catch (RuntimeException e) {
            log.atError().log("Could not read the last known statuses: " + e.getMessage());
        }
    }

    private void saveResponseTime(ServiceEntity service, int durationMs) {
        try {
            responseTimes.add(service.id(), LocalDateTime.now(), durationMs);
        } catch (RuntimeException e) {
            log.atError().log("Could not save response time for " + service.name() + ": " + e.getMessage());
        }
    }

    @Scheduled(fixedDelay = 3600000)
    public void forgetOldResponseTimes() {
        responseTimes.deleteBefore(LocalDateTime.now().minusDays(15));
    }

    private void checkIcmp(ServiceEntity service, String targetPath, boolean isWindows) {
        long startTime = System.nanoTime();
        String cleanHost = targetPath.replace("icmp://", "").replaceAll("/$", "");
        
        if (cleanHost.startsWith("[") && cleanHost.endsWith("]")) {
            cleanHost = cleanHost.substring(1, cleanHost.length() - 1);
        }

        boolean healthy;
        String diagnosticMessage;
        String output = "";

        try {
            String os = System.getProperty("os.name").toLowerCase();
            boolean isMac = os.contains("mac");
            boolean isIpv6 = cleanHost.contains(":");

            ProcessBuilder pb;
            if (isWindows) {
                pb = new ProcessBuilder("ping", "-n", "1", "-w", "1000", cleanHost);
            } else if (isMac && isIpv6) {
                pb = new ProcessBuilder("ping6", "-c", "1", cleanHost);
            } else if (isMac) {
                pb = new ProcessBuilder("ping", "-c", "1", "-t", "1", cleanHost);
            } else {
                pb = new ProcessBuilder("ping", "-c", "1", "-W", "1", cleanHost);
            }
            pb.redirectErrorStream(true);

            Process process = pb.start();
            boolean finished = process.waitFor(2, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
            }
            int exitCode = finished ? process.exitValue() : -1;

            if (exitCode == 0) {
                healthy = true;
                diagnosticMessage = "ICMP Alive Check Success";
                try (var reader = new BufferedReader(new InputStreamReader(process.getInputStream()))) {
                    output = reader.lines().collect(java.util.stream.Collectors.joining("\n"));
                }
            } else {
                healthy = false;
                diagnosticMessage = "Packet Loss Timeout Drop";
            }
        } catch (Exception e) {
            healthy = false;
            diagnosticMessage = e.getMessage() != null ? e.getMessage() : "Runtime Drop";
        }

        int durationMs = (int) ((System.nanoTime() - startTime) / 1_000_000);
        Integer pingLatency = healthy ? pingLatencyMs(output) : null;
        if (pingLatency != null) {
            saveResponseTime(service, pingLatency);
        }
        saveLogEntry(service, healthStatusTracker.recordResult(service, healthy), diagnosticMessage,
                pingLatency == null ? durationMs : pingLatency);
        if (pingLatency == null) {
            liveLatencies.remove(service.id());
        } else {
            liveLatencies.put(service.id(), pingLatency);
        }
    }

    static Integer pingLatencyMs(String output) {
        Matcher matcher = PING_TIME.matcher(output);
        if (!matcher.find()) {
            return null;
        }
        double milliseconds = Double.parseDouble(matcher.group(2).replace(',', '.'));
        return (int) Math.max(1, Math.round(milliseconds));
    }

    private void checkScript(ServiceEntity service, ScriptCheck script) {
        Instant startedAt = Instant.now();
        long startTime = System.nanoTime();
        ScriptCheckRunner.Result result;
        try {
            result = script == null
                    ? scriptRunner.runLegacy(service.description().substring("script://".length()))
                    : scriptRunner.runApproved(script.scriptKey(), ScriptCheckService.targetHost(service));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }

        if (script != null && !scriptChecks.recordResult(script, startedAt, result.passed(), result.message())) {
            // The assignment changed or was removed while this script was running.
            return;
        }
        int durationMs = (int) ((System.nanoTime() - startTime) / 1_000_000);
        saveLogEntry(service, healthStatusTracker.recordResult(service, result.passed()), result.message(), durationMs);
    }

    private void saveLogEntry(ServiceEntity service, String currentStatus, String msg, int latency) {
        liveStatuses.put(service.id(), currentStatus);
        liveLatencies.put(service.id(), latency);
        lastChecked.put(service.id(), Instant.now());
        
        String lastKnownStatus = previousStatuses.get(service.id());

        if (lastKnownStatus == null || !lastKnownStatus.equalsIgnoreCase(currentStatus)) {
            log.atInfo().log(String.format("STATE CHANGE DETECTED -> Service '%s' shifted to [%s]", service.name(), currentStatus));

            String sanitizedMessage;
            try {
                sanitizedMessage = StatusMessageUtils.normalize(msg);
            } catch (Exception e) {
                sanitizedMessage = msg.length() > StatusMessageUtils.MAX_MESSAGE_LENGTH 
                    ? msg.substring(0, StatusMessageUtils.MAX_MESSAGE_LENGTH) 
                    : "Status Fault Change Trigger";
            }

            StatusLog logRecord = new StatusLog(
                null,                   
                service.name(),         
                currentStatus,          
                LocalTime.now(),        // maps to time
                LocalDate.now(),        // maps to date
                sanitizedMessage,       
                latency                 // delay_ms
            );

            try {
                statusLogRepository.begin();           
                statusLogRepository.create(logRecord, service.id());
                statusLogRepository.commit();          
            } catch (Exception e) {
                try { statusLogRepository.rollback(); } catch (Exception rbEx) { log.atError().log("UnitOfWork Rollback failed: " + rbEx.getMessage()); }
                throw Log.giveUp(log, e, "Fatal status log data persistence infrastructure fault through Singleton context");
            } finally {
                try { statusLogRepository.close(); } catch (Exception clEx) { log.atError().log("UnitOfWork Connection close failed: " + clEx.getMessage()); }
            }

            // The change is committed and the database connection is released before delivery.
            // Keep the new baseline even if notification delivery fails.
            previousStatuses.put(service.id(), currentStatus);
            try {
                statusChangeNotifications.notifyStatusChange(
                        service.name(), lastKnownStatus, currentStatus, sanitizedMessage);
            } catch (RuntimeException e) {
                log.atError().log("Could not deliver status change notifications for service '{}' ({})",
                        service.name(), e.getClass().getSimpleName());
            }
        }
    }

    public Map<Long, String> getLiveStatuses() { return liveStatuses; }
    public Map<Long, Integer> getLiveLatencies() { return liveLatencies; }
    public Map<Long, Instant> getLastChecked() { return lastChecked; }
}
