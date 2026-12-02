package com.platform.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.identity.MembershipService;
import com.platform.application.identity.OrgRole;
import com.platform.application.identity.PlatformUser;
import com.platform.application.identity.PlatformUserDetails;
import com.platform.application.identity.PlatformUserDetailsService;
import com.platform.application.identity.SsoProvisioningService;
import com.platform.application.identity.UserAccountService;
import com.platform.application.org.OrganizationService;
import com.platform.application.org.OrganizationSummary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Full-context integration test of the Spring-Security-native auth stack against a real Postgres:
 * password login + session + lockout, /bff/session, org membership (404) and role (403)
 * enforcement, SSO config + SSO start redirect, and JIT provisioning rules.
 */
@Testcontainers
@SpringBootTest(properties = {
        "platform.auth.lockout.max-failures=3",
        "platform.public-base-url=http://app.test"
})
@AutoConfigureMockMvc
class AuthAndOrgAccessIT {

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg16");

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper objectMapper;
    @Autowired UserAccountService users;
    @Autowired MembershipService memberships;
    @Autowired OrganizationService orgs;
    @Autowired PlatformUserDetailsService userDetailsService;
    @Autowired SsoProvisioningService ssoProvisioning;
    @Autowired org.springframework.jdbc.core.JdbcTemplate jdbc;

    private String suffix;
    private PlatformUser owner;
    private PlatformUser member;
    private PlatformUser outsider;
    private OrganizationSummary org;

    @BeforeEach
    void setUp() {
        suffix = UUID.randomUUID().toString().substring(0, 8);
        owner = users.createUser("owner-" + suffix, "owner-" + suffix + "@acme.test", "Owner", "pw-owner", true);
        member = users.createUser("member-" + suffix, "member-" + suffix + "@acme.test", "Member", "pw-member", true);
        outsider = users.createUser("out-" + suffix, "out-" + suffix + "@other.test", "Out", "pw-out", true);
        org = orgs.create("Acme " + suffix, "acme-" + suffix, null, owner.id());
        memberships.ensureMember(org.id(), member.id(), OrgRole.MEMBER);
    }

    private RequestPostProcessor as(PlatformUser user) {
        PlatformUserDetails details = userDetailsService.loadUserByUsername(user.username());
        return authentication(UsernamePasswordAuthenticationToken.authenticated(details, null, details.getAuthorities()));
    }

    private MvcResult login(MockHttpSession session, String username, String password, int expectedStatus) throws Exception {
        return mvc.perform(post("/auth/login").session(session).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(java.util.Map.of("username", username, "password", password))))
                .andExpect(status().is(expectedStatus))
                .andReturn();
    }

    @Test
    void passwordLogin_sessionAndBffSession_thenLogout() throws Exception {
        MockHttpSession session = new MockHttpSession();
        login(session, "wrong-" + suffix, "nope", 401);
        MvcResult ok = login(session, owner.username(), "pw-owner", 200);
        assertThat(ok.getResponse().getContentAsString()).contains("\"ok\":true");
        // Spring Session JDBC: the session travels in the SESSION cookie (persisted in Postgres).
        jakarta.servlet.http.Cookie loggedIn = ok.getResponse().getCookie("SESSION");
        assertThat(loggedIn).isNotNull();
        assertThat(loggedIn.isHttpOnly()).isTrue();

        mvc.perform(get("/bff/session").cookie(loggedIn))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(owner.id().toString()))
                .andExpect(jsonPath("$.user.email").value(owner.email()))
                .andExpect(jsonPath("$.orgs[0]").value(org.slug()))
                .andExpect(jsonPath("$.roles[0]").value("ROLE_ORG_" + org.slug() + "_OWNER"));

        // login by email works too
        login(new MockHttpSession(), owner.email(), "pw-owner", 200);

        mvc.perform(post("/auth/logout").cookie(loggedIn).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.redirect").value("/login"));
        mvc.perform(get("/bff/session").cookie(loggedIn)).andExpect(status().isUnauthorized());
    }

    @Test
    void badRequest_and_unauthenticatedApiIs401() throws Exception {
        mvc.perform(post("/auth/login").with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("invalid_request"));
        mvc.perform(get("/api/v1/orgs")).andExpect(status().isUnauthorized());
        mvc.perform(get("/bff/session")).andExpect(status().isUnauthorized());
    }

    @Test
    void lockout_afterMaxFailures_rejectsEvenTheRightPasswordWithSame401() throws Exception {
        for (int i = 0; i < 3; i++) {
            login(new MockHttpSession(), member.username(), "wrong", 401);
        }
        MvcResult locked = login(new MockHttpSession(), member.username(), "pw-member", 401);
        assertThat(locked.getResponse().getContentAsString()).contains("invalid_credentials");
        // other users unaffected
        login(new MockHttpSession(), owner.username(), "pw-owner", 200);
    }

    @Test
    void orgList_isFilteredByMembership() throws Exception {
        mvc.perform(get("/api/v1/orgs").with(as(member)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].slug").value(org.slug()));
        mvc.perform(get("/api/v1/orgs").with(as(outsider)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void memberAllowed_outsider404_memberOnAdminRoute403() throws Exception {
        // member: read routes OK
        mvc.perform(get("/api/v1/orgs/" + org.id()).with(as(member))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/projects").with(as(member))).andExpect(status().isOk());
        // outsider: 404 (indistinguishable from a nonexistent org)
        mvc.perform(get("/api/v1/orgs/" + org.id()).with(as(outsider))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/projects").with(as(outsider))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/orgs/" + UUID.randomUUID()).with(as(owner))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/projects/" + UUID.randomUUID()).with(as(owner))).andExpect(status().isNotFound());
        // member on ADMIN / OWNER routes: 403
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/api-keys").with(as(member))).andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/orgs/" + org.id()).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"domain\":\"x.test\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/sso-config").with(as(member))).andExpect(status().isForbidden());
        // owner passes the role checks
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/api-keys").with(as(owner))).andExpect(status().isOk());
        // ADMIN is not enough for sso-config (OWNER only)
        memberships.ensureMember(org.id(), outsider.id(), OrgRole.ADMIN);
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/api-keys").with(as(outsider))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/orgs/" + org.id() + "/sso-config").with(as(outsider))).andExpect(status().isForbidden());
    }

    @Test
    void environmentProtection_isAdminOnly_auditedWithTheOrg() throws Exception {
        UUID projectId = UUID.randomUUID();
        UUID envId = UUID.randomUUID();
        jdbc.update("INSERT INTO projects (id, organization_id, name, slug) VALUES (?, ?, 'Bot', ?)", projectId, org.id(), "bot-" + suffix);
        jdbc.update("INSERT INTO environments (id, project_id, name, branch_name, is_default) VALUES (?, ?, 'main', 'main', true)",
                envId, projectId);
        String protect = "{\"isProtected\":true}";

        mvc.perform(patch("/api/v1/environments/" + envId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(protect))
                .andExpect(status().isForbidden());
        mvc.perform(patch("/api/v1/environments/" + envId).with(as(outsider)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(protect))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/v1/environments/" + UUID.randomUUID()).with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(protect))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/environments/" + envId).with(as(member)))
                .andExpect(jsonPath("$.isProtected").value(false));

        mvc.perform(patch("/api/v1/environments/" + envId).with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(protect))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(envId.toString()))
                .andExpect(jsonPath("$.isProtected").value(true));
        assertThat(jdbc.queryForObject("SELECT protected FROM environments WHERE id = ?", Boolean.class, envId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT organization_id FROM audit_log WHERE action = 'environment.protection.changed' "
                + "AND environment_id = ?", UUID.class, envId)).isEqualTo(org.id());
        assertThat(jdbc.queryForObject("SELECT actor_id FROM audit_log WHERE action = 'environment.protection.changed' "
                + "AND environment_id = ?", String.class, envId)).isEqualTo(owner.id().toString());

        // A main-agent-only body stays a MEMBER operation (no protection change, no 403).
        mvc.perform(patch("/api/v1/environments/" + envId).with(as(member)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.isProtected").value(true));
    }

    @Test
    void createOrg_makesCreatorOwner() throws Exception {
        MvcResult created = mvc.perform(post("/api/v1/orgs").with(as(outsider)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"New\",\"slug\":\"new-" + suffix + "\"}"))
                .andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(objectMapper.readTree(created.getResponse().getContentAsString()).path("id").asText());
        assertThat(memberships.roleIn(outsider.id(), id)).contains(OrgRole.OWNER);
    }

    @Test
    void ssoConfig_explicitEndpoints_thenSsoStartRedirectsToSpringAuthorizationEndpoint() throws Exception {
        String body = """
                {"providerId":"oidc","domains":["acme-%s.test"],"config":{
                  "issuer":"https://idp.example.test/",
                  "clientId":"cid","clientSecret":"s3cret",
                  "authorizationUrl":"https://idp.example.test/authorize",
                  "tokenUrl":"https://idp.example.test/token",
                  "jwksUrl":"https://idp.example.test/jwks"}}
                """.formatted(suffix);
        MvcResult saved = mvc.perform(put("/api/v1/orgs/" + org.id() + "/sso-config").with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn();
        JsonNode json = objectMapper.readTree(saved.getResponse().getContentAsString());
        String regId = "org-" + org.slug() + "-oidc";
        assertThat(json.path("configured").asBoolean()).isTrue();
        assertThat(json.path("registrationId").asText()).isEqualTo(regId);
        assertThat(json.path("alias").asText()).isEqualTo(regId);
        assertThat(json.path("clientSecretSet").asBoolean()).isTrue();
        assertThat(json.toString()).doesNotContain("s3cret");
        assertThat(json.at("/serviceProvider/oidc/redirectUri").asText())
                .isEqualTo("http://app.test/login/oauth2/code/" + regId);

        mvc.perform(get("/auth/sso-discovery").param("email", "someone@acme-" + suffix + ".test"))
                .andExpect(jsonPath("$.sso").value(true))
                .andExpect(jsonPath("$.loginUrl").value("/auth/sso/" + org.slug()));
        mvc.perform(get("/auth/sso/" + org.slug()))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "/oauth2/authorization/" + regId));
        MvcResult authz = mvc.perform(get("/oauth2/authorization/" + regId)).andExpect(status().isFound()).andReturn();
        assertThat(authz.getResponse().getHeader("Location"))
                .startsWith("https://idp.example.test/authorize?")
                .contains("client_id=cid", "code_challenge=", "nonce=", "state=");
        mvc.perform(get("/auth/sso/no-such-org"))
                .andExpect(header().string("Location", "/login?error=sso_not_configured"));

        // SAML is explicitly not supported yet
        mvc.perform(put("/api/v1/orgs/" + org.id() + "/sso-config").with(as(owner)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"providerId\":\"saml\",\"config\":{}}"))
                .andExpect(status().isBadRequest());

        // JIT provisioning: new federated user -> MEMBER of the org
        var created = ssoProvisioning.provision(regId, "sub-1-" + suffix, "fed-" + suffix + "@acme-" + suffix + ".test",
                true, "Fed User", "fed");
        assertThat(memberships.roleIn(created.user().id(), org.id())).contains(OrgRole.MEMBER);
        // same subject again -> same user
        assertThat(ssoProvisioning.provision(regId, "sub-1-" + suffix, null, false, null, null).user().id())
                .isEqualTo(created.user().id());
        // existing local account with a foreign domain is never auto-linked
        assertThatThrownBy(() -> ssoProvisioning.provision(regId, "sub-2-" + suffix, outsider.email(), true, "x", "x"))
                .isInstanceOf(SsoProvisioningService.SsoProvisioningException.class);
    }
}
