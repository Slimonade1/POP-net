package dk.pop.status.temp.services;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.util.List;
import java.util.NoSuchElementException;

@Service
public class ScriptCheckService {
    public static final List<Integer> INTERVALS = List.of(20, 60, 300);
    static final String PING_SCRIPT = "check-ping.sh";

    private final ScriptCheckRepository checks;
    private final ServiceEntityRepository services;
    private final ScriptCheckRunner runner;

    public ScriptCheckService(ScriptCheckRepository checks, ServiceEntityRepository services, ScriptCheckRunner runner) {
        this.checks = checks;
        this.services = services;
        this.runner = runner;
    }

    public void add(long serviceId, String scriptKey, int intervalSeconds) {
        add(serviceId, scriptKey, intervalSeconds, false);
    }

    void add(long serviceId, String scriptKey, int intervalSeconds, boolean enabled) {
        if (!INTERVALS.contains(intervalSeconds)) {
            throw new IllegalArgumentException("Choose one of the listed check intervals.");
        }
        var service = services.findById(serviceId).orElseThrow();
        validate(service, scriptKey);
        try {
            checks.add(serviceId, scriptKey, intervalSeconds, enabled);
        } catch (DuplicateKeyException e) {
            throw new IllegalArgumentException("This service already has a script check.");
        }
    }

    public void setEnabled(long serviceId, boolean enabled) {
        var check = checks.findAllByServiceId().get(serviceId);
        if (check == null) {
            throw new NoSuchElementException("Script check not found.");
        }
        if (enabled) {
            validate(services.findById(serviceId).orElseThrow(), check.scriptKey());
        }
        if (check.enabled() != enabled && !checks.setEnabled(check, enabled)) {
            throw new IllegalArgumentException("The assignment changed. Reload the page and try again.");
        }
    }

    public void remove(long serviceId) {
        checks.delete(serviceId);
    }

    private void validate(ServiceEntity service, String scriptKey) {
        if (runner.resolve(scriptKey).isEmpty()) {
            throw new IllegalArgumentException("Choose an installed script.");
        }
        if (PING_SCRIPT.equals(scriptKey) && targetHost(service) == null) {
            throw new IllegalArgumentException("The ping script needs a service with a hostname or IP address.");
        }
    }

    static String targetHost(ServiceEntity service) {
        if (!service.isIcmp() && !service.isWeb()) {
            return null;
        }
        try {
            String host = URI.create(service.description()).getHost();
            if (host == null) {
                return null;
            }
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            // Only a hostname or IP literal goes to the script. Exclude options and URL data.
            return host.matches("[A-Za-z0-9:][A-Za-z0-9.:%_-]*") ? host : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
