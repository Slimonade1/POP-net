package dk.pop.status.temp.view;

import dk.pop.status.temp.SecurityConfig;
import dk.pop.status.temp.domain.ScriptCheck;
import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.services.ScriptCheckRunner;
import dk.pop.status.temp.services.ScriptCheckService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ScriptCheckController.class)
@Import(SecurityConfig.class)
class ScriptCheckControllerTest {
    @Autowired private MockMvc mvc;
    @MockitoBean private ScriptCheckRepository checks;
    @MockitoBean private ServiceEntityRepository services;
    @MockitoBean private ScriptCheckRunner runner;
    @MockitoBean private ScriptCheckService settings;
    @MockitoBean private ClientRegistrationRepository clientRegistrations;

    @Test
    void pageRendersAnAssignmentAndItsLastResult() throws Exception {
        when(services.findAll()).thenReturn(List.of(new ServiceEntity(1L, "Gateway", "icmp://gateway.test", 2)));
        when(runner.installedScripts()).thenReturn(List.of("gateway.sh"));
        when(checks.findAllByServiceId()).thenReturn(Map.of(1L, new ScriptCheck(
                1L, "gateway.sh", 300, true, "revision", Instant.parse("2026-11-05T10:00:00Z"), false, "No reply")));

        mvc.perform(get("/admin/scripts").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Every 5 minutes")))
                .andExpect(content().string(containsString("No reply")))
                .andExpect(content().string(containsString("name=\"_csrf\"")));
    }

    @Test
    void scriptSettingsRequireAdminAccessAndCsrf() throws Exception {
        mvc.perform(get("/admin/scripts")).andExpect(status().is3xxRedirection());
        mvc.perform(post("/admin/scripts/1/enabled").with(user("member").roles("USER")).with(csrf())
                        .param("enabled", "true"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/scripts/1/delete").with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
        verifyNoInteractions(settings);

        mvc.perform(post("/admin/scripts").with(user("admin").roles("ADMIN")).with(csrf())
                        .param("serviceId", "1").param("scriptKey", "gateway.sh").param("intervalSeconds", "60"))
                .andExpect(redirectedUrl("/admin/scripts"));
        verify(settings).add(1, "gateway.sh", 60);
    }
}
