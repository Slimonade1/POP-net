package dk.pop.status.temp.view.status;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.domain.ScriptCheck;
import dk.pop.status.temp.domain.StatusLog;
import dk.pop.status.temp.repository.ResponseTimeRepository;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.repository.StatusLogRepository;
import dk.pop.status.temp.services.StatusMonitoringService;
import dk.pop.status.temp.utils.ServiceSlugUtils;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;

@Component
public class LiveData implements StatusSource {
    private static final String NETWORK = "Network and servers";
    private static final String WEB = "Web services";
    private static final String NOT_ANSWERING = "Not answering.";

    private final ServiceEntityRepository services;
    private final StatusLogRepository logs;
    private final ResponseTimeRepository responseTimes;
    private final StatusMonitoringService monitoring;
    private final ScriptCheckRepository scriptChecks;

    public LiveData(ServiceEntityRepository services, StatusLogRepository logs, ResponseTimeRepository responseTimes,
                    StatusMonitoringService monitoring, ScriptCheckRepository scriptChecks) {
        this.services = services;
        this.logs = logs;
        this.responseTimes = responseTimes;
        this.monitoring = monitoring;
        this.scriptChecks = scriptChecks;
    }

    @Override
    public List<ServiceGroup> groups(ZonedDateTime now) {
        LocalDate from = now.toLocalDate().minusDays(15);
        Map<String, List<ServiceView>> groups = new LinkedHashMap<>();
        groups.put(NETWORK, new ArrayList<>());
        groups.put(WEB, new ArrayList<>());
        var allServices = StreamSupport.stream(services.findAll().spliterator(), false).toList();
        Map<Long, String> slugs = ServiceSlugUtils.slugs(allServices);
        var scripts = scriptChecks.findAllByServiceId();
        allServices.stream()
                .filter(service -> slugs.containsKey(service.id()))
                .sorted(Comparator.comparing(ServiceEntity::id))
                .forEach(service -> {
                    List<StatusLog> history = new ArrayList<>();
                    history.addAll(logs.findLastBeforeByServiceId(service.id(), from));
                    history.addAll(logs.findSinceByServiceId(service.id(), from));
                    groups.get(service.isWeb() ? WEB : NETWORK)
                            .add(view(service, slugs.get(service.id()), history, scripts.get(service.id())));
                });

        return groups.entrySet().stream()
                .filter(group -> !group.getValue().isEmpty())
                .map(group -> new ServiceGroup(group.getKey(), group.getValue()))
                .toList();
    }

    @Override
    public List<Integer> latencies(ServiceView service, Range range, ZonedDateTime now) {
        List<ZonedDateTime> starts = range.starts(now);
        List<Integer> values = new ArrayList<>(starts.size());
        if (service.id() == null || !service.hasLatency()) {
            return values;
        }
        long[] totals = new long[starts.size()];
        long[] checks = new long[starts.size()];
        for (ResponseTimeRepository.Hour hour : responseTimes.hours(service.id(), local(starts.getFirst()), local(now))) {
            ZonedDateTime time = hour.start().atZone(ZoneId.systemDefault()).withZoneSameInstant(StatusPages.ZONE);
            int step = starts.size() - 1;
            while (step > 0 && time.isBefore(starts.get(step))) {
                step--;
            }
            totals[step] += hour.total();
            checks[step] += hour.checks();
        }
        for (int i = 0; i < starts.size(); i++) {
            values.add(checks[i] == 0 ? null : (int) Math.round((double) totals[i] / checks[i]));
        }
        return values;
    }

    @Override
    public Integer latencyNow(ServiceView service, ZonedDateTime now) {
        return service.hasLatency() ? service.latencyMs() : null;
    }

    private ServiceView view(ServiceEntity service, String slug, List<StatusLog> history, ScriptCheck script) {
        if (script != null) {
            Instant checked = script.lastCheckedAt();
            Status override = !script.enabled() ? Status.PAUSED : (checked == null ? Status.WAITING : null);
            return new ServiceView(service.id(), service.name(), slug, false, null, incidents(history),
                    checked == null ? null : checked.atZone(StatusPages.ZONE), override, script.intervalSeconds());
        }
        Instant checked = monitoring.getLastChecked().get(service.id());
        return new ServiceView(service.id(), service.name(), slug, service.isWeb() || service.isIcmp(),
                monitoring.getLiveLatencies().get(service.id()), incidents(history),
                checked == null ? null : checked.atZone(StatusPages.ZONE),
                history.isEmpty() ? Status.WAITING : null, 20);
    }

    static List<Incident> incidents(List<StatusLog> history) {
        List<Incident> incidents = new ArrayList<>();
        ZonedDateTime start = null;
        for (StatusLog log : history) {
            if (log.date() == null || log.time() == null) {
                continue;
            }
            ZonedDateTime at = LocalDateTime.of(log.date(), log.time())
                    .atZone(ZoneId.systemDefault())
                    .withZoneSameInstant(StatusPages.ZONE);
            boolean down = "down".equalsIgnoreCase(log.status());
            if (down && start == null) {
                start = at;
            } else if (!down && start != null) {
                incidents.add(new Incident(start, at, Status.DOWN, NOT_ANSWERING));
                start = null;
            }
        }
        if (start != null) {
            incidents.add(new Incident(start, null, Status.DOWN, NOT_ANSWERING));
        }
        return incidents;
    }

    private static LocalDateTime local(ZonedDateTime time) {
        return time.withZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime();
    }
}
