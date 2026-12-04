package dk.pop.status.temp.view;

import dk.pop.status.temp.domain.ServiceEntity;
import dk.pop.status.temp.repository.ResponseTimeRepository;
import dk.pop.status.temp.repository.ScriptCheckRepository;
import dk.pop.status.temp.repository.ServiceEntityRepository;
import dk.pop.status.temp.services.StatusMonitoringService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:service-creation;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE;DB_CLOSE_DELAY=-1",
        "spring.datasource.username=sa", "spring.datasource.password=",
        "spring.sql.init.schema-locations=classpath:migrations/0000.sql,classpath:migrations/0005_script_checks.sql",
        "example-data=false", "monitoring.scripts.directory=scripts"
})
@AutoConfigureMockMvc
class ServiceCreationIntegrationTest {
    @Autowired private MockMvc mvc;
    @Autowired private ServiceEntityRepository services;
    @Autowired private ScriptCheckRepository scripts;
    @MockitoBean private StatusMonitoringService monitor;
    @MockitoBean private ResponseTimeRepository responseTimes;
    @MockitoBean private ClientRegistrationRepository clientRegistrations;

    @BeforeEach
    void clearServices() {
        services.deleteAll();
    }

    @Test
    void createsPingAndHttpServicesAndListsThemForScriptAssignment() throws Exception {
        mvc.perform(get("/admin/services/new").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("check-ping.sh")))
                .andExpect(content().string(containsString("value=\"3\"")));

        mvc.perform(addService("Gateway", "PING", "2001:db8::1"))
                .andExpect(redirectedUrl("/admin/services"));
        mvc.perform(addService("Web health", "HTTP", "HTTPS://example.test/health"))
                .andExpect(redirectedUrl("/admin/services"));
        assertThat(services.findAll()).extracting(ServiceEntity::description)
                .containsExactlyInAnyOrder("icmp://[2001:db8::1]", "https://example.test/health");
        mvc.perform(get("/admin/scripts").with(user("admin").roles("ADMIN")))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">Gateway</option>")))
                .andExpect(content().string(containsString(">Web health</option>")));
        mvc.perform(get("/services/gateway"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Awaiting check")))
                .andExpect(content().string(not(containsString("Working now"))));
    }

    @Test
    void createsScriptServiceWithAnEnabledAssignment() throws Exception {
        mvc.perform(addService("Script gateway", "SCRIPT", "gateway.example.test")
                        .param("scriptKey", "check-ping.sh").param("intervalSeconds", "60"))
                .andExpect(redirectedUrl("/admin/services"));
        assertThat(services.findAll()).singleElement().satisfies(service -> {
            assertThat(service.description()).isEqualTo("icmp://gateway.example.test");
            var assignment = scripts.findAllByServiceId().get(service.id());
            assertThat(assignment.scriptKey()).isEqualTo("check-ping.sh");
            assertThat(assignment.intervalSeconds()).isEqualTo(60);
            assertThat(assignment.enabled()).isTrue();
        });
        mvc.perform(get("/services/script-gateway"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Awaiting check")));
    }

    @Test
    void validationPreservesTheFormAndRollsBackAnInvalidScriptAssignment() throws Exception {
        mvc.perform(addService("Bad script service", "SCRIPT", "")
                        .param("scriptKey", "check-ping.sh").param("intervalSeconds", "60"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("The ping script needs a service with a hostname or IP address.")))
                .andExpect(content().string(containsString("value=\"Bad script service\"")));
        mvc.perform(addService("Bad HTTP service", "HTTP", "file:///tmp/health"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Enter a valid HTTP or HTTPS URL")));
        assertThat(services.findAll()).isEmpty();
        assertThat(scripts.findAllByServiceId()).isEmpty();
    }

    @Test
    void onlyAdminsWithCsrfProtectionCanCreateServices() throws Exception {
        mvc.perform(get("/admin/services/new").with(user("member").roles("USER")))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/services").with(user("member").roles("USER")).with(csrf()))
                .andExpect(status().isForbidden());
        mvc.perform(post("/admin/services").with(user("admin").roles("ADMIN")))
                .andExpect(status().isForbidden());
        assertThat(services.findAll()).isEmpty();
    }

    private static MockHttpServletRequestBuilder addService(String name, String type, String target) {
        return post("/admin/services").with(user("admin").roles("ADMIN")).with(csrf())
                .param("name", name).param("checkType", type).param("target", target).param("retryThreshold", "3");
    }
}
