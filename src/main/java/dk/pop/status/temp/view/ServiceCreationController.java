package dk.pop.status.temp.view;

import dk.pop.status.temp.services.ScriptCheckRunner;
import dk.pop.status.temp.services.ScriptCheckService;
import dk.pop.status.temp.services.ServiceCreationService;
import dk.pop.status.temp.services.ServiceCreationService.CheckType;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@Controller
public class ServiceCreationController {
    private final ServiceCreationService services;
    private final ScriptCheckRunner scripts;

    public ServiceCreationController(ServiceCreationService services, ScriptCheckRunner scripts) {
        this.services = services;
        this.scripts = scripts;
    }

    @GetMapping("/admin/services/new")
    public String form(Model model) {
        model.addAttribute("serviceForm", new ServiceForm("", CheckType.PING, "", 3, "", 20));
        return showForm(model);
    }

    @PostMapping("/admin/services")
    public String create(@ModelAttribute("serviceForm") ServiceForm form, BindingResult errors,
                         Model model, RedirectAttributes redirect) {
        if (errors.hasErrors()) {
            errors.reject("serviceForm.invalid", "Check the selected fields and enter whole numbers for the retry threshold and interval.");
            return showForm(model);
        }
        try {
            services.create(form.name(), form.checkType(), form.target(), form.retryThreshold(),
                    form.scriptKey(), form.intervalSeconds());
        } catch (IllegalArgumentException e) {
            errors.reject("serviceForm.invalid", e.getMessage());
            return showForm(model);
        }
        redirect.addFlashAttribute("success", "Service added. Monitoring starts in the next check round.");
        return "redirect:/admin/services";
    }

    private String showForm(Model model) {
        model.addAttribute("scripts", scripts.installedScripts());
        model.addAttribute("intervals", ScriptCheckService.INTERVALS);
        return "service-new";
    }

    public record ServiceForm(String name, CheckType checkType, String target,
                              Integer retryThreshold, String scriptKey, Integer intervalSeconds) {
    }
}
