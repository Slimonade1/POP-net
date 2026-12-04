package dk.pop.status.temp.view;

import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.services.ScriptCheckRunner;
import dk.pop.status.temp.services.ScriptCheckService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.util.NoSuchElementException;

@Controller
public class ScriptCheckController {
    private static final String SETTINGS = "redirect:/admin/scripts";

    private final ScriptCheckService scriptChecks;
    private final ScriptCheckRepository checks;
    private final ServiceEntityRepository services;
    private final ScriptCheckRunner runner;

    public ScriptCheckController(ScriptCheckService scriptChecks, ScriptCheckRepository checks,
                                 ServiceEntityRepository services, ScriptCheckRunner runner) {
        this.scriptChecks = scriptChecks;
        this.checks = checks;
        this.services = services;
        this.runner = runner;
    }

    @GetMapping("/admin/scripts")
    public String settings(Model model) {
        model.addAttribute("assignments", checks.findAllByServiceId());
        model.addAttribute("services", services.findAll());
        model.addAttribute("scripts", runner.installedScripts());
        model.addAttribute("intervals", ScriptCheckService.INTERVALS);
        return "script-checks";
    }

    @PostMapping("/admin/scripts")
    public String add(@RequestParam long serviceId, @RequestParam String scriptKey, @RequestParam int intervalSeconds,
                      RedirectAttributes redirect) {
        scriptChecks.add(serviceId, scriptKey, intervalSeconds);
        redirect.addFlashAttribute("success", "Script check added. Enable it when you are ready.");
        return SETTINGS;
    }

    @PostMapping("/admin/scripts/{id}/enabled")
    public String enabled(@PathVariable long id, @RequestParam boolean enabled, RedirectAttributes redirect) {
        scriptChecks.setEnabled(id, enabled);
        redirect.addFlashAttribute("success", enabled ? "Script check enabled." : "Monitoring paused for this service.");
        return SETTINGS;
    }

    @PostMapping("/admin/scripts/{id}/delete")
    public String remove(@PathVariable long id, RedirectAttributes redirect) {
        scriptChecks.remove(id);
        redirect.addFlashAttribute("success", "Script assignment removed. The original check will resume if configured.");
        return SETTINGS;
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public String invalid(IllegalArgumentException exception, RedirectAttributes redirect) {
        redirect.addFlashAttribute("error", exception.getMessage());
        return SETTINGS;
    }

    @ResponseStatus(HttpStatus.NOT_FOUND)
    @ExceptionHandler(NoSuchElementException.class)
    public void notFound() {
    }
}
