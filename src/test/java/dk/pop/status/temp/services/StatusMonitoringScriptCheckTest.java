package dk.pop.status.temp.services;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.domain.StatusLog;
import dk.pop.status.temp.repository.ResponseTimeRepository;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.repository.StatusLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class StatusMonitoringScriptCheckTest {
    @TempDir private Path scripts;
    private final ServiceEntity service = new ServiceEntity(1L, "Gateway", "icmp://gateway.example.test", 2);
    private final StatusLogRepository logs = mock(StatusLogRepository.class);
    private final StatusChangeNotificationService notifications = mock(StatusChangeNotificationService.class);
    private ScriptCheckRepository checks;
    private ScriptCheckService settings;
    private StatusMonitoringService monitor;

    @BeforeEach
    void setUp() {
        var source = new DriverManagerDataSource(
                "jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("migrations/0000.sql"),
                new ClassPathResource("migrations/0005_script_checks.sql")).execute(source);
        var jdbc = JdbcClient.create(source);
        jdbc.sql("INSERT INTO services (id, name) VALUES (1, 'Gateway')").update();
        checks = new ScriptCheckRepository(jdbc);
        var services = mock(ServiceEntityRepository.class);
        when(services.findAll()).thenReturn(List.of(service));
        when(services.findById(1L)).thenReturn(Optional.of(service));
        var runner = new ScriptCheckRunner(scripts.toString());
        settings = new ScriptCheckService(checks, services, runner);
        monitor = new StatusMonitoringService(services, logs, new HealthStatusTracker(), notifications,
                mock(ResponseTimeRepository.class), checks, runner);
    }

    @Test
    void enabledScriptsReceiveTheTargetAndRespectTheIntervalAndRetryThreshold() throws Exception {
        var script = scripts.resolve("gateway.sh");
        Files.writeString(script, """
                if [ "$1" != gateway.example.test ]; then
                    echo "Wrong host"
                    exit 1
                fi
                echo "Gateway responds"
                """);
        settings.add(1, "gateway.sh", 60);
        monitor.monitorInfrastructure();
        assertThat(checks.findAllByServiceId().get(1L).lastCheckedAt()).isNull();
        verifyNoInteractions(notifications);

        settings.setEnabled(1, true);
        monitor.monitorInfrastructure();
        var passed = checks.findAllByServiceId().get(1L);
        assertThat(passed.lastExitOk()).isTrue();
        assertThat(passed.lastMessage()).isEqualTo("Gateway responds");
        assertThat(monitor.getLiveStatuses()).containsEntry(1L, "healthy");

        Files.writeString(script, "echo 'Gateway is down'\nexit 1\n");
        monitor.monitorInfrastructure();
        assertThat(checks.findAllByServiceId().get(1L)).isEqualTo(passed);

        makeCheckDue();
        monitor.monitorInfrastructure();
        assertThat(monitor.getLiveStatuses()).containsEntry(1L, "healthy");
        makeCheckDue();
        monitor.monitorInfrastructure();
        assertThat(monitor.getLiveStatuses()).containsEntry(1L, "down");
        verify(notifications).notifyStatusChange("Gateway", "healthy", "down", "Gateway is down");
        verify(logs, times(2)).create(any(StatusLog.class), eq(1L));
    }

    @Test
    void pausedOrReplacedAssignmentsRejectAnInFlightResult() throws Exception {
        Files.writeString(scripts.resolve("gateway.sh"), "exit 0\n");
        settings.add(1, "gateway.sh", 20);
        settings.setEnabled(1, true);
        var old = checks.findAllByServiceId().get(1L);

        settings.setEnabled(1, false);
        assertThat(checks.isActive(old)).isFalse();
        assertThat(checks.recordResult(old, Instant.now(), true, "Old result")).isFalse();
        settings.setEnabled(1, true);
        assertThat(checks.recordResult(old, Instant.now(), true, "Old result")).isFalse();
        assertThat(checks.findAllByServiceId().get(1L).lastCheckedAt()).isNull();
        settings.remove(1);
        assertThat(checks.findAllByServiceId()).isEmpty();
    }

    @Test
    void runnerOnlyUsesInstalledFilesAndDrainsLargeOutput() throws Exception {
        var script = scripts.resolve("verbose.sh");
        Files.writeString(script, "printf '%0100000d\\n' 0\nexit 0\n");
        Files.createSymbolicLink(scripts.resolve("linked.sh"), script);
        var runner = new ScriptCheckRunner(scripts.toString());

        assertThat(runner.installedScripts()).containsExactly("verbose.sh");
        assertThat(runner.runApproved("../verbose.sh", null).passed()).isFalse();
        assertThat(runner.runApproved("linked.sh", null).passed()).isFalse();
        var result = runner.runApproved("verbose.sh", null);
        assertThat(result.passed()).isTrue();
        assertThat(result.message()).hasSize(200);
    }

    private void makeCheckDue() {
        var check = checks.findAllByServiceId().get(1L);
        checks.recordResult(check, Instant.now().minusSeconds(120), check.lastExitOk(), check.lastMessage());
    }
}
