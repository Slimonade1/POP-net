package dk.pop.status.temp.services;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URI;

@Service
public class ServiceCreationService {
    public enum CheckType {
        PING, HTTP, SCRIPT
    }

    private final ServiceEntityRepository services;
    private final ScriptCheckService scripts;

    public ServiceCreationService(ServiceEntityRepository services, ScriptCheckService scripts) {
        this.services = services;
        this.scripts = scripts;
    }

    @Transactional
    public ServiceEntity create(String name, CheckType checkType, String target, Integer retryThreshold,
                                String scriptKey, Integer intervalSeconds) {
        if (name == null || name.isBlank() || name.strip().length() > 255) {
            throw new IllegalArgumentException("Enter a service name of 1 to 255 characters.");
        }
        if (checkType == null) {
            throw new IllegalArgumentException("Choose a check type.");
        }
        if (retryThreshold == null || retryThreshold < 1) {
            throw new IllegalArgumentException("Enter a retry threshold of at least 1.");
        }
        String enteredTarget = target == null ? "" : target.strip();
        if (enteredTarget.length() > 511) {
            throw new IllegalArgumentException("The check target can have at most 511 characters.");
        }
        String description = switch (checkType) {
            case PING -> pingTarget(enteredTarget);
            case HTTP -> httpTarget(enteredTarget);
            case SCRIPT -> {
                if (intervalSeconds == null || !ScriptCheckService.INTERVALS.contains(intervalSeconds)) {
                    throw new IllegalArgumentException("Choose one of the listed script intervals.");
                }
                yield scriptTarget(enteredTarget);
            }
        };
        if (description != null && description.length() > 511) {
            throw new IllegalArgumentException("The check target can have at most 511 characters including its scheme.");
        }
        var saved = services.save(new ServiceEntity(null, name.strip(), description, retryThreshold));
        if (checkType == CheckType.SCRIPT) {
            scripts.add(saved.id(), scriptKey, intervalSeconds, true);
        }
        return saved;
    }

    private static String scriptTarget(String target) {
        if (target.isEmpty()) {
            return null;
        }
        if (target.regionMatches(true, 0, "http://", 0, 7) || target.regionMatches(true, 0, "https://", 0, 8)) {
            return httpTarget(target);
        }
        return pingTarget(target);
    }

    private static String pingTarget(String target) {
        String host = target.regionMatches(true, 0, "icmp://", 0, 7) ? target.substring(7) : target;
        // Accept an IPv6 literal with or without brackets.
        if (!host.startsWith("[") && !host.contains("/") && host.indexOf(':') != host.lastIndexOf(':')) {
            host = "[" + host + "]";
        }
        URI uri = parse("icmp://" + host);
        if (uri == null || uri.getRawUserInfo() != null || uri.getPort() != -1 || uri.getRawQuery() != null
                || uri.getRawFragment() != null || !uri.getRawPath().isEmpty()
                || !uri.getRawAuthority().equals(uri.getHost())) {
            throw new IllegalArgumentException("Enter a hostname or IP address for the ping target.");
        }
        return "icmp://" + uri.getHost();
    }

    private static String httpTarget(String target) {
        URI uri = parse(target);
        if (uri == null || (!"http".equalsIgnoreCase(uri.getScheme()) && !"https".equalsIgnoreCase(uri.getScheme()))
                || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                || uri.getPort() == 0 || uri.getPort() > 65535) {
            throw new IllegalArgumentException("Enter a valid HTTP or HTTPS URL without credentials or a fragment.");
        }
        String scheme = "http".equalsIgnoreCase(uri.getScheme()) ? "http" : "https";
        return scheme + target.substring(uri.getScheme().length());
    }

    private static URI parse(String target) {
        try {
            URI uri = URI.create(target);
            return uri.getHost() == null ? null : uri;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
