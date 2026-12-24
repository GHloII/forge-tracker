package dev.forge.tracker;

import static org.assertj.core.api.Assertions.*;

import com.fasterxml.jackson.databind.*;
import dev.forge.tracker.auth.*;
import dev.forge.tracker.common.Problem;
import dev.forge.tracker.integrations.github.MarkdownImport;
import dev.forge.tracker.persistence.Database;
import dev.forge.tracker.projects.ProjectService;
import dev.forge.tracker.tasks.*;
import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.info.BuildProperties;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "tracker.bootstrap-password=test-password-12345",
      "server.servlet.session.cookie.secure=false"
    })
@org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc
class TrackerIntegrationTest {
  static final Path DATA;

  static {
    try {
      DATA = Files.createTempDirectory("forge-integration-");
    } catch (Exception ex) {
      throw new ExceptionInInitializerError(ex);
    }
  }

  @DynamicPropertySource
  static void properties(DynamicPropertyRegistry registry) {
    registry.add("tracker.data-dir", () -> DATA.toString());
    registry.add(
        "spring.datasource.url",
        () ->
            "jdbc:sqlite:"
                + DATA.resolve("test.db")
                + "?journal_mode=WAL&foreign_keys=on&busy_timeout=5000&transaction_mode=IMMEDIATE");
  }

  @Autowired TaskService tasks;
  @Autowired ProjectService projects;
  @Autowired AgentTokens tokens;
  @Autowired Invitations invitations;
  @Autowired dev.forge.tracker.projects.ProjectRoles roles;
  @Autowired Access access;
  @Autowired Database db;
  @Autowired MarkdownImport importer;
  @Autowired Attachments attachments;
  @Autowired ObjectMapper json;
  @Autowired BuildProperties build;
  @Autowired org.springframework.test.web.servlet.MockMvc mvc;
  @LocalServerPort int port;
  Actor owner, developer, other, agent;
  long project, isolated;
  String token;
  static int sequence = 0;

  @BeforeEach
  void setup() {
    int n = ++sequence;
    owner =
        new Actor(
            db.one(Long.class, "SELECT id FROM users WHERE username='owner'"),
            "owner",
            "OWNER",
            null,
            null,
            null);
    project =
        projects.create(
            owner, "P" + n, "Project " + n, "Project context", "https://github.com/team/game");
    isolated = projects.create(owner, "X" + n, "Isolated " + n, "Private", " ".strip());
    long developerId =
        projects.user(owner, "dev" + n, "Developer " + n, "DEVELOPER", "password-123456");
    long otherId = projects.user(owner, "other" + n, "Other " + n, "DEVELOPER", "password-123456");
    long agentId = projects.user(owner, "agent" + n, "Agent " + n, "AGENT", null);
    developer = new Actor(developerId, "dev" + n, "DEVELOPER", null, null, null);
    other = new Actor(otherId, "other" + n, "DEVELOPER", null, null, null);
    projects.member(owner, project, developerId, "WRITE");
    projects.member(owner, project, otherId, "WRITE");
    projects.member(owner, project, agentId, "WRITE");
    token =
        (String) tokens.create(owner, agentId, project, "Coding agent", "WRITE", null).get("token");
    agent = tokens.authenticate(token);
  }

  @Test
  void projectContextLooksUpKeysAndIdsWithoutExposingPrivateKeys() throws Exception {
    var requester = org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
        .user(developer.username());
    String key = db.one(String.class, "SELECT key FROM projects WHERE id=?", project);
    for (String reference : List.of(String.valueOf(project), key.toLowerCase(Locale.ROOT))) {
      mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
          .get("/api/projects/{reference}", reference).with(requester))
          .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
          .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.project.key").value(key));
    }
    String privateKey = db.one(String.class, "SELECT key FROM projects WHERE id=?", isolated);
    for (String reference : List.of(privateKey, "NOPE999999")) {
      mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
          .get("/api/projects/{reference}", reference).with(requester))
          .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isNotFound())
          .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("NOT_FOUND"));
    }
  }

  @Test
  void agentAccessIsCappedByLinkedHumanAccount() {
    projects.bindAgent(owner, agent.id(), developer.id());
    projects.member(owner, project, agent.id(), "MANAGE");
    db.execute("UPDATE tokens SET permission='MANAGE' WHERE id=?", agent.tokenId());
    access.require(agent, project, Access.Permission.WRITE);
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.MANAGE)).isInstanceOf(Problem.class);
    projects.member(owner, project, developer.id(), "READ");
    access.require(agent, project, Access.Permission.READ);
    assertThatThrownBy(() -> tasks.create(agent, project, input("Denied write"))).isInstanceOf(Problem.class);
    projects.member(owner, project, developer.id(), "REMOVE");
    assertThat(projects.list(agent)).isEmpty();
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.READ)).isInstanceOf(Problem.class);
    projects.member(owner, project, developer.id(), "MANAGE");
    access.require(agent, project, Access.Permission.MANAGE);
    projects.updateUser(owner, developer.id(), false, null);
    assertThatThrownBy(() -> tokens.authenticate(token)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.READ)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> projects.bindAgent(owner, agent.id(), agent.id())).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> projects.bindAgent(developer, agent.id(), owner.id())).isInstanceOf(Problem.class);
    projects.bindAgent(owner, agent.id(), owner.id());
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.APPROVE)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> access.admin(agent)).isInstanceOf(Problem.class);
    db.execute("UPDATE tokens SET permission='READ' WHERE id=?", agent.tokenId());
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.WRITE)).isInstanceOf(Problem.class);
  }

  @Test
  void mcpChecksLinkedAccountOnExistingSessions() throws Exception {
    projects.bindAgent(owner, agent.id(), developer.id());
    String session = mcpSession(token);
    assertThat(call(session, "create_task", Map.of("project", project, "title", "Allowed")).path("isError").asBoolean()).isFalse();
    projects.member(owner, project, developer.id(), "READ");
    assertThat(call(session, "create_task", Map.of("project", project, "title", "Blocked")).path("isError").asBoolean()).isTrue();
    assertThat(call(session, "list_tasks", Map.of("project", project)).path("isError").asBoolean()).isFalse();
    projects.updateUser(owner, developer.id(), false, null);
    assertThat(rpc(token, session, "tools/list", Map.of(), 5).status()).isEqualTo(401);
    assertThatThrownBy(() -> projects.user(owner, "unbound", "Unbound", "AGENT", null, null)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> projects.user(owner, "nested", "Nested", "AGENT", null, agent.id())).isInstanceOf(Problem.class);
  }

  @Test
  void oneClickMcpCreatesLinkedIdentityAndUsesHumanPermissions() {
    var result = tokens.connect(developer, developer.id(), project);
    Actor connected = tokens.authenticate((String) result.get("token"));
    assertThat(db.one(Long.class, "SELECT account_id FROM users WHERE id=?", connected.id())).isEqualTo(developer.id());
    access.require(connected, project, Access.Permission.WRITE);
    assertThatThrownBy(() -> access.require(connected, project, Access.Permission.MANAGE)).isInstanceOf(Problem.class);
    var again = tokens.connect(owner, developer.id(), project);
    assertThat(tokens.authenticate((String) again.get("token")).id()).isEqualTo(connected.id());
    assertThatThrownBy(() -> tokens.connect(developer, other.id(), project)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tokens.connect(developer, developer.id(), isolated)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tokens.connect(agent, agent.id(), project)).isInstanceOf(Problem.class);
    assertThat(tokens.list(developer)).extracting(row -> ((Number) row.get("id")).longValue()).contains(((Number) result.get("id")).longValue());
    assertThat(tokens.list(other)).extracting(row -> ((Number) row.get("id")).longValue()).doesNotContain(((Number) result.get("id")).longValue());
    assertThatThrownBy(() -> tokens.revoke(other, ((Number) result.get("id")).longValue())).isInstanceOf(Problem.class);
    tokens.revoke(developer, ((Number) again.get("id")).longValue());
    assertThatThrownBy(() -> tokens.authenticate((String) again.get("token"))).isInstanceOf(Problem.class);
    projects.member(owner, project, developer.id(), "READ");
    assertThatThrownBy(() -> tasks.create(connected, project, input("Blocked"))).isInstanceOf(Problem.class);
    Actor reader = tokens.authenticate((String) tokens.connect(developer, developer.id(), project).get("token"));
    access.require(reader, project, Access.Permission.READ);
    assertThatThrownBy(() -> access.require(reader, project, Access.Permission.WRITE)).isInstanceOf(Problem.class);
    projects.updateUser(owner, developer.id(), false, null);
    assertThatThrownBy(() -> tokens.connect(owner, developer.id(), project)).isInstanceOf(Problem.class);
  }

  @Test
  void oneClickMcpEndpointRequiresCsrfAndDistinguishesExpiredToken() throws Exception {
    var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/mcp-connections")
        .contentType("application/json").content("{\"account\":" + owner.id() + ",\"project\":" + project + "}")
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user("owner").roles("OWNER"));
    mvc.perform(request.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf().useInvalidToken()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isForbidden())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.code").value("CSRF_EXPIRED"));
    mvc.perform(request.with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.token").isString());
  }

  @Test
  void mcpProjectTagsScopeListsAndRevokeAccessWithoutNewToken() {
    Task first = tasks.create(owner, project, input("First scoped task"));
    Task second = tasks.create(owner, isolated, input("Second scoped task"));
    projects.member(owner, isolated, developer.id(), "READ");
    var connection = tokens.connect(developer, developer.id(), List.of(project, isolated));
    long id = ((Number) connection.get("id")).longValue();
    Actor scoped = tokens.authenticate((String) connection.get("token"));
    assertThat(projects.list(scoped)).hasSize(2);
    assertThat(tasks.get(scoped, first.identifier()).id()).isEqualTo(first.id());
    assertThat(tasks.get(scoped, second.identifier()).id()).isEqualTo(second.id());
    assertThatThrownBy(() -> tasks.create(scoped, isolated, input("Read only"))).isInstanceOf(Problem.class);
    var filter = new dev.forge.tracker.tasks.TaskRepository.Filter(null,null,null,null,null,null,null,null,null,false,false,"updated",0,100);
    assertThat(tasks.list(scoped, filter).total()).isEqualTo(2);
    tokens.projects(developer, id, List.of(project));
    assertThatThrownBy(() -> tasks.get(scoped, second.identifier())).isInstanceOf(Problem.class);
    assertThat(projects.list(scoped)).hasSize(1);
    assertThat(tasks.list(scoped, filter).total()).isEqualTo(1);
    assertThatThrownBy(() -> tokens.projects(other, id, List.of(isolated))).isInstanceOf(Problem.class);
    tokens.projects(developer, id, List.of(project,isolated));
    access.require(scoped, isolated, Access.Permission.READ);
    projects.member(owner, isolated, developer.id(), "REMOVE");
    assertThat(tasks.list(scoped, filter).total()).isEqualTo(1);
    assertThatThrownBy(() -> tokens.projects(developer,id,List.of(isolated))).isInstanceOf(Problem.class);
    assertThat(projects.list(scoped)).hasSize(1);
    tokens.projects(developer,id,List.of());
    assertThat(tasks.list(scoped, filter).total()).isZero();
    assertThat(projects.list(scoped)).isEmpty();
    assertThatThrownBy(() -> tokens.connect(developer,developer.id(),List.of())).isInstanceOf(Problem.class);
  }

  TaskInput input(String title) {
    return new TaskInput(
        title, "## Scope\nBuild the feature", "FEATURE", "HIGH", "Gameplay", List.of("core"));
  }

  long defaultRole(String permission) {
    return db.one(Long.class, "SELECT id FROM project_roles WHERE project_id=? AND builtin=1 AND permission=?", project, permission);
  }

  @Test
  void invitationsAreRestrictedSingleUseAndTransactional() {
    assertThatThrownBy(() -> invitations.create(agent, project, defaultRole("WRITE"))).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> invitations.create(developer, project, defaultRole("WRITE"))).isInstanceOf(Problem.class);
    @SuppressWarnings("unchecked")
    var invite = (Map<String, Object>) invitations.create(owner, project, defaultRole("WRITE"));
    String raw = (String) invite.get("token");
    long id = ((Number) invite.get("id")).longValue();
    assertThat(db.one(String.class, "SELECT hash FROM invitations WHERE id=?", id)).isNotEqualTo(raw);
    String name = "invited" + sequence;
    assertThatThrownBy(() -> invitations.register(raw, name, "New developer", "short"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> invitations.register(raw, developer.username(), "Duplicate", "password-123456"))
        .isInstanceOf(Problem.class);
    invitations.register(raw, name, "New developer", "password-123456");
    long user = db.one(Long.class, "SELECT id FROM users WHERE username=?", name);
    assertThat(db.one(String.class, "SELECT kind FROM users WHERE id=?", user)).isEqualTo("DEVELOPER");
    assertThat(db.one(Long.class, "SELECT count(*) FROM members WHERE user_id=?", user)).isEqualTo(1L);
    assertThat(db.one(Long.class, "SELECT used_by FROM invitations WHERE id=?", id)).isEqualTo(user);
    assertThatThrownBy(() -> invitations.register(raw, name + "again", "Replay", "password-123456"))
        .isInstanceOf(Problem.class);
    assertThat(db.one(Long.class, "SELECT count(*) FROM users WHERE username=?", name + "again")).isZero();
  }

  @Test
  @SuppressWarnings("unchecked")
  void revokedExpiredAndDisabledIssuerInvitationsCannotRegister() {
    var revoked = (Map<String, Object>) invitations.create(owner, project, defaultRole("WRITE"));
    invitations.revoke(owner, ((Number) revoked.get("id")).longValue());
    assertThatThrownBy(() -> invitations.register((String) revoked.get("token"), "revoked", "Revoked", "password-123456"))
        .isInstanceOf(Problem.class);
    var expired = (Map<String, Object>) invitations.create(owner, project, defaultRole("WRITE"));
    db.execute("UPDATE invitations SET expires_at='2000-01-01T00:00:00Z' WHERE id=?", expired.get("id"));
    assertThatThrownBy(() -> invitations.register((String) expired.get("token"), "expired", "Expired", "password-123456"))
        .isInstanceOf(Problem.class);
    var disabled = (Map<String, Object>) invitations.create(owner, project, defaultRole("WRITE"));
    try {
      db.execute("UPDATE users SET enabled=0 WHERE id=?", owner.id());
      assertThatThrownBy(() -> invitations.register((String) disabled.get("token"), "disabled", "Disabled", "password-123456"))
          .isInstanceOf(Problem.class);
    } finally {
      db.execute("UPDATE users SET enabled=1 WHERE id=?", owner.id());
    }
  }

  Task approvedAssigned(Actor assignee) {
    Task task = tasks.create(developer, project, input("A feature"));
    task = tasks.approve(owner, task.identifier(), task.version(), "APPROVED", "Looks good");
    return tasks.assign(owner, task.identifier(), task.version(), assignee.id());
  }

  @Test
  void customProjectRolesApplyToMembersAndRemainProjectScoped() {
    assertThat(roles.list(owner, project)).hasSize(3);
    assertThatThrownBy(() -> roles.create(developer, project, "Lead", "MANAGE"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> roles.create(agent, project, "Lead", "MANAGE"))
        .isInstanceOf(Problem.class);
    long role = roles.create(owner, project, "Designer", "READ");
    assertThatThrownBy(() -> roles.create(owner, project, "designer", "WRITE"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> roles.create(owner, project, "Administrator", "ADMIN"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> roles.assign(owner, isolated, developer.id(), role))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> invitations.create(owner, isolated, role))
        .isInstanceOf(Problem.class);
    roles.assign(owner, project, developer.id(), role);
    access.require(developer, project, Access.Permission.READ);
    assertThatThrownBy(() -> tasks.create(developer, project, input("Blocked")))
        .isInstanceOf(Problem.class);
    roles.update(owner, project, role, "Lead designer", "MANAGE");
    access.require(developer, project, Access.Permission.MANAGE);
    access.require(developer, project, Access.Permission.APPROVE);
    tasks.create(developer, project, input("Allowed"));
    assertThatThrownBy(() -> access.require(developer, isolated, Access.Permission.APPROVE))
        .isInstanceOf(Problem.class);
    roles.assign(owner, project, agent.id(), role);
    access.require(agent, project, Access.Permission.WRITE);
    roles.update(owner, project, role, "Designer", "READ");
    assertThatThrownBy(() -> access.require(agent, project, Access.Permission.WRITE))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> roles.create(agent, project, "Escalation", "WRITE"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> roles.update(owner, project, defaultRole("READ"), "Changed", "WRITE"))
        .isInstanceOf(Problem.class);
  }

  @Test
  void projectInvitationsJoinExistingAccountsAndKeepTheirCurrentRole() {
    long role = roles.create(owner, project, "Tester", "READ");
    var first = invitations.create(owner, project, role);
    var result = invitations.accept(other, (String) first.get("token"));
    assertThat(((Number) result.get("project_id")).longValue()).isEqualTo(project);
    assertThat(db.one(String.class, "SELECT permission FROM members WHERE project_id=? AND user_id=?", project, other.id()))
        .isEqualTo("WRITE");
    assertThatThrownBy(() -> invitations.accept(agent, (String) first.get("token")))
        .isInstanceOf(Problem.class);
    long newcomer = projects.user(owner, "newcomer" + sequence, "Newcomer", "DEVELOPER", "password-123456");
    var second = invitations.create(owner, project, role);
    roles.update(owner, project, role, "Tester", "WRITE");
    invitations.accept(new Actor(newcomer, "", "DEVELOPER", null, null, null), (String) second.get("token"));
    assertThat(db.one(String.class, "SELECT permission FROM members WHERE project_id=? AND user_id=?", project, newcomer))
        .isEqualTo("WRITE");
    assertThat(db.one(Long.class, "SELECT count(*) FROM members WHERE project_id=? AND user_id=?", isolated, newcomer))
        .isZero();
    assertThatThrownBy(() -> invitations.revoke(owner, isolated, ((Number) first.get("id")).longValue()))
        .isInstanceOf(Problem.class);
    assertThat((List<?>) invitations.list(owner, isolated)).isEmpty();
  }

  @Test
  void legacyInvitationRemainsRedeemableWithoutGrantingProjectAccess() {
    String raw = "a".repeat(43);
    db.execute("INSERT INTO invitations(hash,creator_id,created_at,expires_at) VALUES(?,?,?,?)",
        AgentTokens.hash(raw), owner.id(), Instant.now().toString(), Instant.now().plusSeconds(3600).toString());
    String username = "legacy" + sequence;
    invitations.register(raw, username, "Legacy", "password-123456");
    assertThat(db.one(Long.class, "SELECT count(*) FROM members WHERE user_id=(SELECT id FROM users WHERE username=?)", username)).isZero();
  }

  @Test
  void approvalAndWorkflowInvariants() throws Exception {
    Task pending = tasks.create(agent, project, input("Agent proposal"));
    assertThat(pending.approval()).isEqualTo("PENDING");
    assertThat(pending.status()).isEqualTo("BACKLOG");
    assertThatThrownBy(
            () -> tasks.transition(agent, pending.identifier(), pending.version(), "READY"))
        .isInstanceOf(Problem.class)
        .hasMessageContaining("human approval");
    assertThatThrownBy(
            () -> tasks.approve(agent, pending.identifier(), pending.version(), "APPROVED", ""))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(
            () -> tasks.approve(developer, pending.identifier(), pending.version(), "REJECTED", ""))
        .isInstanceOf(Problem.class);
    roles.assign(owner, project, developer.id(), defaultRole("MANAGE"));
    Task offProject = tasks.create(owner, isolated, input("Another project's issue"));
    Task approvedOffProject = tasks.approve(owner, offProject.identifier(), offProject.version(), "APPROVED", "");
    assertThatThrownBy(() -> tasks.transition(developer, approvedOffProject.identifier(), approvedOffProject.version(), "DONE"))
        .isInstanceOf(Problem.class);
    projects.bindAgent(owner, agent.id(), developer.id());
    projects.member(owner, project, agent.id(), "MANAGE");
    db.execute("UPDATE tokens SET permission='MANAGE' WHERE id=?", agent.tokenId());
    Task managerReview = tasks.create(agent, project, input("Proposal for the project manager"));
    assertThat(db.list(Long.class, "SELECT user_id FROM notifications WHERE task_id=?", managerReview.id()))
        .containsExactlyInAnyOrder(owner.id(), developer.id());
    assertThatThrownBy(
            () -> tasks.approve(agent, managerReview.identifier(), managerReview.version(), "APPROVED", ""))
        .isInstanceOf(Problem.class);
    Task task =
        tasks.approve(developer, pending.identifier(), pending.version(), "APPROVED", "Proceed");
    task = tasks.assign(agent, task.identifier(), task.version(), agent.id());
    task = tasks.transition(agent, task.identifier(), task.version(), "READY");
    task = tasks.transition(agent, task.identifier(), task.version(), "IN_PROGRESS");
    tasks.link(agent, task.identifier(), "PR", "https://github.com/team/game/pull/42");
    assertThat(tasks.get(agent, task.identifier()).status()).isEqualTo("IN_PROGRESS");
    task = tasks.transition(agent, task.identifier(), task.version(), "IN_REVIEW");
    Task review = task;
    assertThatThrownBy(() -> tasks.transition(agent, review.identifier(), review.version(), "DONE"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tasks.transition(other, review.identifier(), review.version(), "DONE"))
        .isInstanceOf(Problem.class);
    task = tasks.transition(owner, task.identifier(), task.version(), "IN_PROGRESS");
    assertThat(task.status()).isEqualTo("IN_PROGRESS");
    task = tasks.transition(agent, task.identifier(), task.version(), "IN_REVIEW");
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
        .post("/api/tasks/" + task.identifier() + "/status")
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("version", task.version(), "status", "DONE")))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.status").value("DONE"));
    task = tasks.get(owner, task.identifier());
    assertThat(tasks.transition(owner, task.identifier(), task.version(), "READY").status())
        .isEqualTo("READY");
  }

  @Test
  void effortIsOptionalPlanningMetadataAndOlderClientsPreserveIt() {
    TaskInput input = input("Estimate work");
    Task task = tasks.create(owner, project, new TaskInput(
        input.title(), input.description(), input.type(), input.priority(), input.category(),
        input.labels(), "SMALL"));
    assertThat(task.effort()).isEqualTo("SMALL");
    task = tasks.approve(owner, task.identifier(), task.version(), "APPROVED", "");
    int revision = task.revision();
    task = tasks.update(owner, task.identifier(), task.version(), input);
    assertThat(task.effort()).isEqualTo("SMALL");
    task = tasks.update(owner, task.identifier(), task.version(), new TaskInput(
        input.title(), input.description(), input.type(), input.priority(), input.category(),
        input.labels(), "NONE"));
    assertThat(task.effort()).isNull();
    assertThat(task.approval()).isEqualTo("APPROVED");
    assertThat(task.revision()).isEqualTo(revision);
  }

  @Test
  void requirementsCanBeUndoneAndRedoneWithoutReusingApproval() throws Exception {
    var undo = TaskService.RevisionDirection.UNDO;
    var redo = TaskService.RevisionDirection.REDO;
    Task first = tasks.create(developer, project,
        new TaskInput("First", "Original requirements", "BUG", "LOW", "Planning", List.of()));
    Task second = tasks.update(developer, first.identifier(), first.version(), input("Second"));
    Task third = tasks.update(developer, first.identifier(), second.version(),
        new TaskInput("Third", "Final requirements", "FEATURE", "HIGH", "", List.of("keep"), "LARGE"));
    Task approved = tasks.approve(owner, first.identifier(), third.version(), "APPROVED", "");
    assertThatThrownBy(() -> tasks.moveRevision(developer, first.identifier(), third.version(), undo))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tasks.moveRevision(other, first.identifier(), approved.version(), undo))
        .isInstanceOf(Problem.class);

    String endpoint = "/api/tasks/" + first.identifier() + "/revisions";
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(endpoint)
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("version", approved.version(), "direction", "UNDO")))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.title").value("Second"))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.approval").value("PENDING"));

    Task undone = tasks.get(developer, first.identifier());
    assertThat(undone.revision()).isEqualTo(third.revision() + 1);
    assertThat(undone.status()).isEqualTo("BACKLOG");
    assertThat(undone.priority()).isEqualTo("HIGH");
    assertThat(undone.effort()).isEqualTo("LARGE");
    assertThat(undone.labels()).contains("keep");
    Task oldest = tasks.moveRevision(developer, first.identifier(), undone.version(), undo);
    assertThat(oldest.title()).isEqualTo("First");
    assertThat(oldest.description()).isEqualTo("Original requirements");
    assertThat(oldest.type()).isEqualTo("BUG");
    assertThat(oldest.category()).isEqualTo("Planning");
    assertThatThrownBy(() -> tasks.moveRevision(developer, first.identifier(), oldest.version(), undo))
        .isInstanceOf(Problem.class).hasMessage("Nothing to undo.");

    Task replayed = tasks.moveRevision(developer, first.identifier(), oldest.version(), redo);
    assertThat(replayed.title()).isEqualTo("Second");
    Task newest = tasks.moveRevision(developer, first.identifier(), replayed.version(), redo);
    assertThat(newest.title()).isEqualTo("Third");
    assertThat(tasks.details(developer, first.identifier()).get("approvals").toString())
        .contains("APPROVED");
    assertThatThrownBy(() -> tasks.moveRevision(developer, first.identifier(), newest.version(), redo))
        .isInstanceOf(Problem.class).hasMessage("Nothing to redo.");

    Task rewind = tasks.moveRevision(developer, first.identifier(), newest.version(), undo);
    Task branch = tasks.update(developer, first.identifier(), rewind.version(), input("New direction"));
    assertThatThrownBy(() -> tasks.moveRevision(developer, first.identifier(), branch.version(), redo))
        .isInstanceOf(Problem.class).hasMessage("Nothing to redo.");
    assertThat(tasks.moveRevision(developer, first.identifier(), branch.version(), undo).title())
        .isEqualTo("Second");
    assertThat(tasks.revision(developer, first.identifier(), third.revision()))
        .containsEntry("title", "Third");
  }

  @Test
  void anySavedRevisionCanBeRestoredAndTheRestoreCanBeUndone() throws Exception {
    Task first = tasks.create(developer, project, input("First requirements"));
    Task second = tasks.update(developer, first.identifier(), first.version(), input("Second requirements"));
    Task third = tasks.update(developer, first.identifier(), second.version(), input("Third requirements"));
    String path = "/api/tasks/" + first.identifier() + "/revisions/" + first.revision() + "/restore";
    var request = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("version", third.version())))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf());
    mvc.perform(request)
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.title").value(first.title()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.revision").value(third.revision() + 1));
    Task restored = tasks.get(developer, first.identifier());
    Task undone = tasks.moveRevision(developer, first.identifier(), restored.version(), TaskService.RevisionDirection.UNDO);
    assertThat(undone.title()).isEqualTo(third.title());
    assertThat(tasks.moveRevision(developer, first.identifier(), undone.version(), TaskService.RevisionDirection.REDO).title())
        .isEqualTo(first.title());
    assertThat(tasks.revision(developer, first.identifier(), second.revision()))
        .containsEntry("title", second.title());
  }

  @Test
  void issueDescriptionsAcceptLongMarkdownAndReportTheirOwnLimit() {
    String markdown = "## Requirements\n".repeat(62_500);
    Task task = tasks.create(owner, project,
        new TaskInput("Long issue", markdown, null, null, null, null));
    assertThat(task.description()).isEqualTo(markdown);
    assertThatThrownBy(() -> new TaskInput("Too long", markdown + "!", null, null, null, null))
        .isInstanceOf(Problem.class)
        .hasMessageContaining("Description must contain at most 1,000,000 characters");
  }

  @Test
  void significantChangesInvalidateApprovalButLabelsDoNot() {
    Task task = approvedAssigned(developer);
    int revision = task.revision();
    task =
        tasks.update(
            developer,
            task.identifier(),
            task.version(),
            new TaskInput(
                task.title(),
                task.description(),
                task.type(),
                "LOW",
                task.category(),
                List.of("new-label")));
    assertThat(task.approval()).isEqualTo("APPROVED");
    assertThat(task.revision()).isEqualTo(revision);
    task = tasks.transition(developer, task.identifier(), task.version(), "READY");
    task = tasks.transition(developer, task.identifier(), task.version(), "IN_PROGRESS");
    task = tasks.update(developer, task.identifier(), task.version(), input("Changed scope"));
    assertThat(task.approval()).isEqualTo("PENDING");
    assertThat(task.status()).isEqualTo("BACKLOG");
    assertThat(task.revision()).isEqualTo(revision + 1);
    assertThat(db.one(Long.class, "SELECT count(*) FROM approvals WHERE task_id=?", task.id()))
        .isEqualTo(1);
    assertThat(tasks.revision(developer, task.identifier(), revision).get("title"))
        .isEqualTo("A feature");
    assertThat(tasks.revision(developer, task.identifier(), revision + 1).get("title"))
        .isEqualTo("Changed scope");
  }

  @Test
  void directTransitionsAndDoneSortAcrossPages() {
    Task task = tasks.create(owner, project, input("Direct move"));
    task = tasks.approve(owner, task.identifier(), task.version(), "APPROVED", "");
    task = tasks.transition(owner, task.identifier(), task.version(), "IN_PROGRESS");
    task = tasks.transition(owner, task.identifier(), task.version(), "DONE");
    Task active = tasks.create(owner, project, input("Active"));
    for (String sort : List.of("updated", "created", "title", "priority")) {
      var first = new TaskRepository.Filter(project, null, null, null, null, null, null,
          null, null, false, false, sort, 0, 1);
      var last = new TaskRepository.Filter(project, null, null, null, null, null, null,
          null, null, false, false, sort, 1, 1);
      assertThat(tasks.listForUi(owner, first).items().getFirst().get("identifier")).isEqualTo(active.identifier());
      assertThat(tasks.listForUi(owner, last).items().getFirst().get("identifier")).isEqualTo(task.identifier());
    }
    assertThat(tasks.transition(owner, task.identifier(), task.version(), "IN_REVIEW").status()).isEqualTo("IN_REVIEW");
  }

  @Test
  void rejectedTasksSortLastBeforePagination() {
    Task active = tasks.create(developer, project, input("Z active"));
    Task rejected = tasks.create(developer, project, input("A rejected"));
    tasks.approve(owner, rejected.identifier(), rejected.version(), "REJECTED", "Out of scope");
    for (String sort : List.of("updated", "created", "title", "priority")) {
      var filter = new TaskRepository.Filter(project, null, null, null, null, null, null,
          null, null, false, false, sort, 0, 1);
      assertThat(tasks.listForUi(owner, filter).items().getFirst().get("identifier"))
          .isEqualTo(active.identifier());
      var last = new TaskRepository.Filter(project, null, null, null, null, null, null,
          null, null, false, false, sort, 1, 1);
      assertThat(tasks.listForUi(owner, last).items().getFirst().get("identifier"))
          .isEqualTo(rejected.identifier());
    }
  }

  @Test
  void rejectedTaskMustBeRevisedAndChangesRequestedCanBeResubmitted() {
    Task task = tasks.create(developer, project, input("Rejected"));
    task = tasks.approve(owner, task.identifier(), task.version(), "REJECTED", "Out of scope");
    Task rejected = task;
    assertThatThrownBy(() -> tasks.resubmit(developer, rejected.identifier(), rejected.version()))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(
            () -> tasks.transition(developer, rejected.identifier(), rejected.version(), "READY"))
        .isInstanceOf(Problem.class);
    task = tasks.update(developer, task.identifier(), task.version(), input("Revised scope"));
    assertThat(task.approval()).isEqualTo("PENDING");
    task = tasks.approve(owner, task.identifier(), task.version(), "CHANGES_REQUESTED", "Clarify");
    assertThat(tasks.resubmit(developer, task.identifier(), task.version()).approval())
        .isEqualTo("PENDING");
  }

  @Test
  void subscriptionsMentionsAssignmentsAndNotificationsAreDeduplicated() {
    Task task = tasks.create(developer, project, input("Notifications"));
    assertThat(tasks.details(developer, task.identifier()).get("subscribed")).isEqualTo(true);
    tasks.subscribe(other, task.identifier(), true);
    tasks.subscribe(other, task.identifier(), true);
    tasks.comment(
        developer, task.identifier(), "Hello @" + other.username() + " and @" + other.username());
    assertThat(
            db.one(
                Long.class,
                "SELECT count(*) FROM notifications WHERE user_id=? AND task_id=?",
                other.id(),
                task.id()))
        .isEqualTo(1);
    tasks.subscribe(other, task.identifier(), false);
    tasks.comment(developer, task.identifier(), "No mention");
    assertThat(
            db.one(
                Long.class,
                "SELECT count(*) FROM notifications WHERE user_id=? AND task_id=?",
                other.id(),
                task.id()))
        .isEqualTo(1);
    tasks.assign(owner, task.identifier(), task.version(), other.id());
    assertThat(
            db.one(
                Long.class,
                "SELECT count(*) FROM notifications WHERE user_id=? AND task_id=?",
                other.id(),
                task.id()))
        .isEqualTo(2);
    assertThat(
            db.one(
                Long.class,
                "SELECT count(*) FROM notifications WHERE user_id=? AND task_id=?",
                owner.id(),
                task.id()))
        .isGreaterThan(0);
  }

  @Test
  void permissionsTokenScopeExpirationAndRevocation() {
    assertThatThrownBy(
            () ->
                tokens.create(
                    owner, agent.id(), project, "Invalid expiration", "WRITE", "not-a-date"))
        .isInstanceOf(Problem.class)
        .hasMessageContaining("ISO-8601");
    Task privateTask = tasks.create(owner, isolated, input("Private"));
    assertThatThrownBy(() -> tasks.get(agent, privateTask.identifier()))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tasks.create(agent, isolated, input("Escape")))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(
            () -> projects.user(agent, "intruder", "Intruder", "OWNER", "password-12345"))
        .isInstanceOf(Problem.class);
    String readToken =
        (String) tokens.create(owner, agent.id(), project, "Read only", "READ", null).get("token");
    Actor reader = tokens.authenticate(readToken);
    assertThatThrownBy(() -> tasks.create(reader, project, input("Denied")))
        .isInstanceOf(Problem.class);
    db.execute(
        "UPDATE tokens SET expires_at=? WHERE hash=?",
        Instant.now().minusSeconds(10).toString(),
        AgentTokens.hash(readToken));
    assertThatThrownBy(() -> tokens.authenticate(readToken)).isInstanceOf(Problem.class);
    tokens.revoke(owner, agent.tokenId());
    assertThatThrownBy(() -> tokens.authenticate(token)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> tasks.create(agent, project, input("Revoked in flight")))
        .isInstanceOf(Problem.class);
    assertThat(db.one(String.class, "SELECT hash FROM tokens WHERE id=?", agent.tokenId()))
        .isNotEqualTo(token);
  }

  @Test
  void concurrentUpdatesCannotSilentlyOverwrite() throws Exception {
    Task task = tasks.create(developer, project, input("Original"));
    try (var pool = Executors.newFixedThreadPool(2)) {
      var gate = new CountDownLatch(1);
      var calls = new ArrayList<Future<Boolean>>();
      for (String title : List.of("First writer", "Second writer"))
        calls.add(
            pool.submit(
                () -> {
                  gate.await();
                  try {
                    tasks.update(developer, task.identifier(), task.version(), input(title));
                    return true;
                  } catch (Problem ex) {
                    assertThat(ex.code).isEqualTo("CONFLICT");
                    return false;
                  }
                }));
      gate.countDown();
      int winners = 0;
      for (var call : calls) if (call.get(10, TimeUnit.SECONDS)) winners++;
      assertThat(winners).isEqualTo(1);
      assertThat(tasks.get(developer, task.identifier()).version()).isEqualTo(2);
    }
  }

  @Test
  void identifiersAreAtomicAndArchiveDoesNotReuseThem() throws Exception {
    try (var pool = Executors.newFixedThreadPool(4)) {
      var calls = new ArrayList<Future<Task>>();
      for (int i = 0; i < 8; i++)
        calls.add(pool.submit(() -> tasks.create(developer, project, input("Concurrent task"))));
      Set<String> ids = new HashSet<>();
      for (var call : calls) ids.add(call.get(10, TimeUnit.SECONDS).identifier());
      assertThat(ids).hasSize(8);
    }
    Task task = tasks.create(developer, project, input("Archive"));
    Task archived = tasks.archive(owner, task.identifier(), task.version(), true);
    assertThat(tasks.get(owner, task.identifier()).identifier()).isEqualTo(task.identifier());
    Task next = tasks.create(developer, project, input("Next"));
    assertThat(next.identifier()).isNotEqualTo(task.identifier());
    assertThat(tasks.archive(owner, task.identifier(), archived.version(), false).archived())
        .isFalse();
  }

  @Test
  void projectManagersCanAssignAndApproveOnlyInTheirProjects() throws Exception {
    long leadRole = roles.create(owner, project, "Team lead", "MANAGE");
    roles.assign(owner, project, developer.id(), leadRole);
    Task proposal = tasks.create(other, project, input("Managed assignment"));
    String response = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks/" + proposal.identifier() + "/assign")
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("version", proposal.version(), "assignee", other.id())))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andReturn().getResponse().getContentAsString();
    Task assigned = json.readValue(response, Task.class);
    assertThat(assigned.assigneeId()).isEqualTo(other.id());
    assertThat(assigned.approval()).isEqualTo("PENDING");
    assertThatThrownBy(() -> tasks.assign(developer, proposal.identifier(), proposal.version(), agent.id())).isInstanceOf(Problem.class);
    Task reassigned = tasks.assign(developer, proposal.identifier(), assigned.version(), agent.id());
    Task unassigned = tasks.assign(developer, proposal.identifier(), reassigned.version(), null);
    assertThat(unassigned.assigneeId()).isNull();
    assertThatThrownBy(() -> tasks.assign(other, proposal.identifier(), unassigned.version(), developer.id())).isInstanceOf(Problem.class);
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/tasks/" + proposal.identifier() + "/approval")
        .contentType("application/json")
        .content(json.writeValueAsString(Map.of("version", unassigned.version(), "decision", "APPROVED")))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf()))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.approval").value("APPROVED"));
    Task privateTask = tasks.create(owner, isolated, input("Other project"));
    assertThatThrownBy(() -> tasks.assign(developer, privateTask.identifier(), privateTask.version(), other.id())).isInstanceOf(Problem.class);
    projects.member(owner, isolated, developer.id(), "WRITE");
    assertThatThrownBy(() -> tasks.approve(developer, privateTask.identifier(), privateTask.version(), "APPROVED", ""))
        .isInstanceOf(Problem.class);
    int approvedVersion = tasks.get(developer, proposal.identifier()).version();
    roles.update(owner, project, leadRole, "Team lead", "READ");
    assertThatThrownBy(() -> tasks.assign(developer, proposal.identifier(), approvedVersion, other.id())).isInstanceOf(Problem.class);
  }

  @Test
  void issueListIncludesActorSpecificSubscriptionsAndBothPeople() throws Exception {
    Task proposal = tasks.create(developer, project, input("List review proposal"));
    tasks.create(owner, isolated, input("Private proposal"));
    var filter = new TaskRepository.Filter(project, null, null, null, null, null, null,
        null, null, false, false, "updated", 0, 1);
    var authorPage = tasks.listForUi(developer, filter);
    assertThat(authorPage.total()).isEqualTo(1);
    assertThat(authorPage.items().getFirst()).containsEntry("subscribed", true)
        .containsEntry("creatorId", developer.id()).containsEntry("assigneeId", null);
    assertThat(tasks.listForUi(other, filter).items().getFirst()).containsEntry("subscribed", false);
    tasks.subscribe(other, proposal.identifier(), true);
    assertThat(tasks.listForUi(other, filter).items().getFirst()).containsEntry("subscribed", true);
    tasks.subscribe(other, proposal.identifier(), false);
    assertThat(tasks.listForUi(other, filter).items().getFirst()).containsEntry("subscribed", false);
    assertThat(tasks.listForUi(developer, filter).items().getFirst()).containsEntry("subscribed", true);
    assertThat(tasks.listForUi(other, new TaskRepository.Filter(null, null, null, null, null,
        null, null, null, null, false, false, "updated", 0, 50)).items())
        .allSatisfy(item -> assertThat(item).containsEntry("projectId", project));
    mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/tasks")
        .param("project", String.valueOf(project))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username())))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].subscribed").value(true))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].creatorId").value(developer.id()));
    Task reviewed = tasks.approve(owner, proposal.identifier(), proposal.version(), "CHANGES_REQUESTED", "Clarify the scope");
    assertThatThrownBy(() -> tasks.approve(owner, proposal.identifier(), proposal.version(), "APPROVED", ""))
        .isInstanceOf(Problem.class);
    assertThat(reviewed.approval()).isEqualTo("CHANGES_REQUESTED");
  }

  @Test
  void issueListFiltersCreatedIssuesIndependentlyOfAssignee() throws Exception {
    Task authored = tasks.create(developer, project, input("My unassigned issue"));
    Task assigned = tasks.create(owner, project, input("Someone else's issue"));
    tasks.assign(owner, assigned.identifier(), assigned.version(), developer.id());
    tasks.create(owner, isolated, input("Private issue"));

    var list = org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get("/api/tasks")
        .param("creator", String.valueOf(developer.id()))
        .with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user(developer.username()));
    mvc.perform(list)
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.total").value(1))
        .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.items[0].identifier").value(authored.identifier()));
  }

  @Test
  void sqliteConstraintsMigrationsSearchAndPagination() {
    assertThat(db.one(String.class, "PRAGMA journal_mode")).isEqualToIgnoringCase("wal");
    assertThat(db.one(Integer.class, "PRAGMA foreign_keys")).isEqualTo(1);
    assertThat(db.one(Long.class, "SELECT count(*) FROM flyway_schema_history WHERE success=1"))
        .isGreaterThan(0);
    Task first = tasks.create(developer, project, input("Unique hydrology waterfall"));
    tasks.create(developer, project, input("Another task"));
    var page =
        tasks.list(
            developer,
            new TaskRepository.Filter(
                project,
                "hydrology",
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                false,
                false,
                "updated",
                0,
                1));
    assertThat(page.total()).isEqualTo(1);
    assertThat(page.items().getFirst().identifier()).isEqualTo(first.identifier());
    var all =
        tasks.list(
            developer,
            new TaskRepository.Filter(
                project, null, null, null, null, null, null, null, null, false, false, "updated", 0,
                1));
    assertThat(all.total()).isEqualTo(2);
    assertThat(all.items()).hasSize(1);
    assertThatThrownBy(
            () ->
                db.execute(
                    "INSERT INTO subscriptions(task_id,user_id) VALUES(-1,?)", developer.id()))
        .isInstanceOf(org.springframework.dao.DataAccessException.class);
  }

  @Test
  void markdownImportPreservesContentCompletionAndIsIdempotent() {
    String markdown =
        "# Gameplay\n"
            + "- [ ] Build a bridge\n"
            + "  A **stable** crossing.\n"
            + "- [x] Fix water\n"
            + "# UI\n"
            + "- [ ] Add shortcuts\n";
    var preview = importer.preview(owner, project, "TODO.md", markdown);
    assertThat(preview).hasSize(3);
    assertThat(preview.getFirst().description()).contains("**stable**");
    importer.apply(owner, project, "TODO.md", markdown);
    importer.apply(owner, project, "TODO.md", markdown);
    assertThat(db.one(Long.class, "SELECT count(*) FROM tasks WHERE project_id=?", project))
        .isEqualTo(3);
    assertThat(
            db.one(
                String.class,
                "SELECT status FROM tasks WHERE project_id=? AND title='Fix water'",
                project))
        .isEqualTo("DONE");
    assertThat(importer.preview(owner, project, "TODO.md", markdown))
        .allMatch(MarkdownImport.Entry::duplicate);
    assertThatThrownBy(() -> importer.apply(agent, project, "TODO.md", markdown))
        .isInstanceOf(Problem.class);
  }

  @Test
  void attachmentsValidateImageContentsAndEnforceProjectAccess() throws Exception {
    Task task = tasks.create(developer, project, input("Images"));
    byte[] png =
        Base64.getDecoder()
            .decode(
                "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+aX1sAAAAASUVORK5CYII=");
    var file =
        new org.springframework.mock.web.MockMultipartFile(
            "file", "../unsafe.png", "image/png", png);
    @SuppressWarnings("unchecked")
    var uploaded = (Map<String, Object>) attachments.upload(developer, task.identifier(), file);
    String id = (String) uploaded.get("id");
    assertThat(attachments.download(developer, id).getStatusCode().value()).isEqualTo(200);
    long strangerId =
        projects.user(owner, "stranger" + sequence, "Stranger", "DEVELOPER", "password-123456");
    Actor stranger = new Actor(strangerId, "stranger" + sequence, "DEVELOPER", null, null, null);
    assertThatThrownBy(() -> attachments.download(stranger, id)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> attachments.download(owner, "../../tracker.db"))
        .isInstanceOf(Problem.class);
    assertThatThrownBy(
            () ->
                attachments.upload(
                    developer,
                    task.identifier(),
                    new org.springframework.mock.web.MockMultipartFile(
                        "file", "x.svg", "image/png", "<svg onload='alert(1)'/>".getBytes())))
        .isInstanceOf(Problem.class);
    assertThat(Files.isRegularFile(DATA.resolve("attachments").resolve(id))).isTrue();
    assertThat(db.one(String.class, "SELECT filename FROM attachments WHERE id=?", id))
        .doesNotContain("/");
    assertThatThrownBy(
            () ->
                attachments.upload(
                    developer,
                    task.identifier(),
                    new org.springframework.mock.web.MockMultipartFile(
                        "file", "broken.png", "image/png", Arrays.copyOf(png, 40))))
        .isInstanceOf(Problem.class);
  }

  record McpResponse(int status, JsonNode body, String session) {}

  McpResponse rpc(String credential, String session, String method, Object params, int id)
      throws Exception {
    var builder =
        HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/mcp"))
            .timeout(Duration.ofSeconds(15))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json, text/event-stream")
            .header("Authorization", "Bearer " + credential);
    if (session != null)
      builder.header("Mcp-Session-Id", session).header("MCP-Protocol-Version", "2025-06-18");
    var response =
        HttpClient.newHttpClient()
            .send(
                builder
                    .POST(
                        HttpRequest.BodyPublishers.ofString(
                            json.writeValueAsString(
                                Map.of(
                                    "jsonrpc", "2.0", "id", id, "method", method, "params",
                                    params))))
                    .build(),
                HttpResponse.BodyHandlers.ofString());
    String body = response.body();
    if (body.startsWith("event:") || body.startsWith("id:") || body.startsWith("data:"))
      body =
          body.lines()
              .filter(l -> l.startsWith("data:"))
              .map(l -> l.substring(5).strip())
              .reduce((a, b) -> a + "\n" + b)
              .orElse("{}");
    return new McpResponse(
        response.statusCode(),
        json.readTree(body.isBlank() ? "{}" : body),
        response.headers().firstValue("Mcp-Session-Id").orElse(session));
  }

  String mcpSession(String credential) throws Exception {
    var init =
        rpc(
            credential,
            null,
            "initialize",
            Map.of(
                "protocolVersion",
                "2025-06-18",
                "capabilities",
                Map.of(),
                "clientInfo",
                Map.of("name", "integration-test", "version", "1")),
            1);
    assertThat(init.status()).isEqualTo(200);
    assertThat(init.session()).isNotBlank();
    assertThat(init.body().path("result").path("serverInfo").path("version").asText())
        .isEqualTo(build.getVersion());
    return init.session();
  }

  JsonNode call(String session, String name, Map<String, Object> args) throws Exception {
    var response = rpc(token, session, "tools/call", Map.of("name", name, "arguments", args), 4);
    assertThat(response.status()).isEqualTo(200);
    return response.body().path("result");
  }

  @Test
  void mcpAuthenticatesValidatesAndSharesApprovalRulesWithRestServices() throws Exception {
    assertThat(rpc("invalid", null, "tools/list", Map.of(), 1).status()).isEqualTo(401);
    String session = mcpSession(token);
    var toolsList =
        rpc(token, session, "tools/list", Map.of(), 2).body().path("result").path("tools");
    assertThat(toolsList.size()).isEqualTo(15);
    assertThat(call(session, "create_task", Map.of("project", project)).path("isError").asBoolean())
        .isTrue();
    assertThat(
            call(session, "create_task", Map.of("project", isolated, "title", "Escape"))
                .path("isError")
                .asBoolean())
        .isTrue();
    JsonNode created =
        call(session, "create_task", Map.of("project", project, "title", "MCP proposal"))
            .path("structuredContent")
            .path("data");
    String id = created.path("identifier").asText();
    assertThat(id).isNotBlank();
    assertThat(
            call(session, "get_task", Map.of("identifier", id))
                .path("structuredContent")
                .path("data")
                .path("task")
                .path("approval")
                .asText())
        .isEqualTo("PENDING");
    assertThat(
            call(session, "list_tasks", Map.of("project", project, "size", 1))
                .path("structuredContent")
                .path("data")
                .path("total")
                .asLong())
        .isEqualTo(1);
    assertThat(
            call(
                    session,
                    "update_task_status",
                    Map.of("identifier", id, "version", 1, "status", "READY"))
                .path("isError")
                .asBoolean())
        .isTrue();
    assertThat(
            call(
                    session,
                    "update_task",
                    Map.of(
                        "identifier",
                        id,
                        "version",
                        1,
                        "title",
                        "Revised MCP proposal",
                        "description",
                        "Clarified scope"))
                .path("isError")
                .asBoolean())
        .isFalse();
    Task task = tasks.get(owner, id);
    assertThat(task.revision()).isEqualTo(2);
    task = tasks.approve(owner, id, task.version(), "APPROVED", "Approved through shared service");
    assertThat(
            call(session, "assign_task", Map.of("identifier", id, "version", task.version()))
                .path("isError")
                .asBoolean())
        .isFalse();
    task = tasks.get(owner, id);
    assertThat(
            call(
                    session,
                    "update_task_status",
                    Map.of("identifier", id, "version", task.version(), "status", "READY"))
                .path("isError")
                .asBoolean())
        .isFalse();
    task = tasks.get(owner, id);
    assertThat(
            call(session, "start_task", Map.of("identifier", id, "version", task.version()))
                .path("isError")
                .asBoolean())
        .isFalse();
    assertThat(
            call(session, "add_comment", Map.of("identifier", id, "body", "Implemented the change"))
                .path("isError")
                .asBoolean())
        .isFalse();
    task = tasks.get(owner, id);
    assertThat(
            call(session, "complete_task", Map.of("identifier", id, "version", task.version()))
                .path("isError")
                .asBoolean())
        .isFalse();
    task = tasks.get(owner, id);
    assertThat(task.status()).isEqualTo("IN_REVIEW");
    assertThat(
            call(
                    session,
                    "update_task_status",
                    Map.of("identifier", id, "version", task.version(), "status", "DONE"))
                .path("isError")
                .asBoolean())
        .isTrue();
    assertThat(
            call(session, "get_task_comments", Map.of("identifier", id))
                .path("structuredContent")
                .path("data")
                .path("total")
                .asLong())
        .isEqualTo(1);
    assertThat(
            db.one(
                Long.class,
                "SELECT count(*) FROM audit WHERE actor_id=? AND action='MCP_INVOCATION'",
                agent.id()))
        .isGreaterThan(5);
    tokens.revoke(owner, agent.tokenId());
    assertThat(rpc(token, session, "tools/list", Map.of(), 9).status()).isEqualTo(401);
  }

  @Test
  void browserPageUrlsServeTheAppBeforeSignIn() throws Exception {
    var client = HttpClient.newHttpClient();
    String base = "http://localhost:" + port;
    for (String path : List.of(
        "/", "/inbox", "/my-issues", "/approvals", "/issues?project=123",
        "/board", "/projects", "/settings", "/settings/account", "/settings/people",
        "/settings/mcp-connections", "/settings/audit-log", "/projects/123/settings",
        "/inbox/", "/settings/people/", "/future-page")) {
      var response = client.send(
          HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(path).isEqualTo(200);
      assertThat(response.headers().firstValue("Content-Type").orElse("")).contains("text/html");
      assertThat(response.body()).as(path).contains("<div id=\"app\">");
      String pagePath = path.split("\\?", 2)[0].replaceAll("/+$", "");
      String resourcePath = pagePath.isEmpty() ? "index" : pagePath.substring(1);
      var html = new org.springframework.core.io.ClassPathResource("static/" + resourcePath + ".html");
      boolean prerendered = !List.of("/projects/123/settings", "/future-page").contains(pagePath);
      if (prerendered) {
        assertThat(html.exists()).as("prerendered HTML for %s", path).isTrue();
        assertThat(response.body()).contains("Opening Forge…", "<title>");
      } else {
        html = new org.springframework.core.io.ClassPathResource("static/200.html");
      }
      assertThat(response.body()).as("served HTML for %s", path)
          .isEqualTo(html.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
    }
    for (String path : List.of("/api/tasks", "/api/projects", "/api/not-a-page", "/actuator/env", "/mcp")) {
      var response = client.send(
          HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      assertThat(response.statusCode()).as(path).isEqualTo(401);
      assertThat(response.body()).doesNotContain("<div id=\"app\">");
    }
  }

  @Test
  void sveltekitBootstrapAndAssetsAreAllowedBeforeSignIn() throws Exception {
    var client = HttpClient.newHttpClient();
    String base = "http://localhost:" + port;
    var response = client.send(
        HttpRequest.newBuilder(URI.create(base + "/inbox")).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    String policy = response.headers().firstValue("Content-Security-Policy").orElseThrow();
    assertThat(policy).contains("script-src 'self' 'sha256-");
    assertThat(policy.substring(policy.indexOf("script-src"), policy.indexOf(";", policy.indexOf("script-src"))))
        .doesNotContain("unsafe-inline");
    for (String path : List.of("/", "/inbox", "/my-issues", "/approvals", "/issues", "/board",
        "/projects", "/settings", "/settings/account", "/settings/people",
        "/settings/mcp-connections", "/settings/audit-log", "/projects/123/settings")) {
      var page = client.send(
          HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      var scripts = java.util.regex.Pattern.compile("<script\\b[^>]*>(.*?)</script>", java.util.regex.Pattern.DOTALL)
          .matcher(page.body());
      int count = 0;
      while (scripts.find()) {
        if (scripts.group(1).isBlank()) continue;
        byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
            .digest(scripts.group(1).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(policy).as("bootstrap policy for %s", path)
            .contains("'sha256-" + Base64.getEncoder().encodeToString(digest) + "'");
        count++;
      }
      assertThat(count).as("bootstrap for %s", path).isPositive();
    }
    var assets = java.util.regex.Pattern.compile("[\"'](/_app/[^\"']+)[\"']").matcher(response.body());
    int assetCount = 0;
    while (assets.find()) {
      String path = assets.group(1);
      var asset = client.send(
          HttpRequest.newBuilder(URI.create(base + path)).GET().build(),
          HttpResponse.BodyHandlers.ofString());
      assertThat(asset.statusCode()).as(path).isEqualTo(200);
      assertThat(asset.headers().firstValue("Content-Type").orElse("")).doesNotContain("text/html");
      assertThat(asset.body()).isNotBlank();
      assetCount++;
    }
    assertThat(assetCount).isPositive();
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.CsvSource({
    "forge-codex, http://127.0.0.1:3219/callback",
    "https://chatgpt.com/oauth/codex/client.json, http://127.0.0.1:49317/callback"
  })
  void mcpOAuthSignsInScopesTheAgentAndRotatesCredentials(String clientId, String callback)
      throws Exception {
    var client = HttpClient.newBuilder()
        .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
    String base = "http://localhost:" + port;
    var challengeResponse = client.send(
        HttpRequest.newBuilder(URI.create(base + "/mcp")).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(challengeResponse.statusCode()).isEqualTo(401);
    assertThat(challengeResponse.headers().firstValue("WWW-Authenticate").orElseThrow())
        .contains("/.well-known/oauth-protected-resource/mcp");
    var resource = client.send(
        HttpRequest.newBuilder(URI.create(base + "/.well-known/oauth-protected-resource/mcp")).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(resource.statusCode()).isEqualTo(200);
    assertThat(json.readTree(resource.body()).path("resource").asText()).isEqualTo("https://localhost/mcp");
    var metadata = client.send(
        HttpRequest.newBuilder(URI.create(base + "/.well-known/oauth-authorization-server")).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(metadata.statusCode()).isEqualTo(200);
    assertThat(json.readTree(metadata.body()).path("code_challenge_methods_supported").get(0).asText())
        .isEqualTo("S256");
    assertThat(json.readTree(metadata.body()).path("client_id_metadata_document_supported").asBoolean())
        .isTrue();

    String verifier = "a".repeat(43);
    String challenge = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(HexFormat.of().parseHex(AgentTokens.hash(verifier)));
    String parameters = "client_id=" + clientId + "&response_type=code&scope=mcp"
        + "&redirect_uri=" + callback + "&state=client-state&code_challenge_method=S256"
        + "&code_challenge=" + challenge;
    URI consentUrl = URI.create(base + "/oauth/authorize?" + parameters);
    var signInRedirect = client.send(HttpRequest.newBuilder(consentUrl).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(signInRedirect.statusCode()).isEqualTo(302);
    URI loginUrl = URI.create(signInRedirect.headers().firstValue("Location").orElseThrow());
    var loginPage = client.send(HttpRequest.newBuilder(loginUrl).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    var login = postForm(client, loginUrl, "username=" + developer.username()
        + "&password=password-123456&_csrf=" + formCsrf(loginPage.body()));
    assertThat(login.statusCode()).isEqualTo(302);
    var consent = client.send(HttpRequest.newBuilder(
        URI.create(login.headers().firstValue("Location").orElseThrow())).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(consent.statusCode()).isEqualTo(200);
    assertThat(consent.body()).contains("invitation-card", "Projects Codex can access",
            developer.username(), "value=\"" + project + "\"")
        .doesNotContain("value=\"" + isolated + "\"", "forge-oauth-");
    var invalidRedirect = client.send(HttpRequest.newBuilder(URI.create(
        consentUrl.toString().replace(callback, "https://invalid.example/callback"))).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(invalidRedirect.statusCode()).isEqualTo(400);
    assertThat(invalidRedirect.headers().firstValue("Location")).isEmpty();
    URI authorize = URI.create(base + "/oauth/authorize");
    assertThat(postForm(client, authorize, parameters + "&decision=allow&project=" + project).statusCode())
        .isEqualTo(403);
    String approval = parameters + "&decision=allow&_csrf=" + formCsrf(consent.body());
    assertThat(postForm(client, authorize, approval + "&project=" + isolated).statusCode()).isEqualTo(403);
    var denied = postForm(client, authorize, parameters + "&decision=deny&_csrf=" + formCsrf(consent.body()));
    assertThat(denied.statusCode()).isEqualTo(303);
    assertThat(denied.headers().firstValue("Location").orElseThrow())
        .startsWith(callback + "?").contains("error=access_denied");
    assertThat(denied.headers().firstValue("Refresh")).isEmpty();
    var approved = postForm(client, authorize, approval + "&project=" + project);
    assertThat(approved.statusCode()).isEqualTo(200);
    assertThat(approved.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(approved.headers().firstValue("Location")).isEmpty();
    assertThat(approved.body()).contains("Access approved", "Returning to Codex", "invitation-card")
        .doesNotContain("<button", "<form", "code_challenge");
    String refreshHeader = approved.headers().firstValue("Refresh").orElseThrow();
    assertThat(refreshHeader).startsWith("2; url=");
    String location = refreshHeader.substring("2; url=".length());
    assertThat(location).startsWith(callback + "?").contains("state=client-state", "iss=");
    String code = URI.create(location).getQuery().split("code=", 2)[1];

    URI tokenUrl = URI.create(base + "/oauth/token");
    String exchange = "grant_type=authorization_code&client_id=" + clientId + "&redirect_uri=" + callback + "&code=" + code;
    assertThat(postForm(client, tokenUrl, exchange + "&code_verifier=" + "b".repeat(43)).statusCode())
        .isEqualTo(400);
    assertThat(postForm(client, tokenUrl,
        exchange + "&code_verifier=" + verifier + "&resource=https://invalid.example/mcp").statusCode())
        .isEqualTo(400);
    assertThat(postForm(client, tokenUrl,
        exchange.replace(callback, "http://127.0.0.1:49528/callback") + "&code_verifier=" + verifier).statusCode())
        .isEqualTo(400);
    var issued = postForm(client, tokenUrl,
        exchange + "&code_verifier=" + verifier + "&resource=https://localhost/mcp");
    assertThat(issued.statusCode()).isEqualTo(200);
    assertThat(issued.headers().firstValue("Cache-Control")).contains("no-store");
    assertThat(postForm(client, tokenUrl, exchange + "&code_verifier=" + verifier).statusCode())
        .isEqualTo(400);
    JsonNode credentials = json.readTree(issued.body());
    String oauthAccess = credentials.path("access_token").asText();
    Actor connected = tokens.authenticate(oauthAccess);
    assertThat(connected.agent()).isTrue();
    access.require(connected, project, Access.Permission.WRITE);
    assertThatThrownBy(() -> access.require(connected, isolated, Access.Permission.READ)).isInstanceOf(Problem.class);
    assertThatThrownBy(() -> access.require(connected, project, Access.Permission.APPROVE)).isInstanceOf(Problem.class);
    assertThat(mcpSession(oauthAccess)).isNotBlank();

    String refresh = "grant_type=refresh_token&client_id=" + clientId + "&refresh_token=";
    String initialRefresh = credentials.path("refresh_token").asText();
    String otherClient = clientId.equals("forge-codex")
        ? "https://chatgpt.com/oauth/codex/client.json" : "forge-codex";
    assertThat(postForm(client, tokenUrl,
        refresh.replace(clientId, otherClient) + initialRefresh).statusCode()).isEqualTo(400);
    var refreshed = postForm(client, tokenUrl, refresh + initialRefresh);
    assertThat(refreshed.statusCode()).isEqualTo(200);
    String nextAccess = json.readTree(refreshed.body()).path("access_token").asText();
    assertThat(tokens.authenticate(nextAccess).tokenId()).isEqualTo(connected.tokenId());
    assertThatThrownBy(() -> tokens.authenticate(oauthAccess)).isInstanceOf(Problem.class);
    assertThat(postForm(client, tokenUrl, refresh + initialRefresh).statusCode()).isEqualTo(400);
    assertThatThrownBy(() -> tokens.authenticate(nextAccess)).isInstanceOf(Problem.class);
  }

  private static String formCsrf(String body) {
    var input = java.util.regex.Pattern.compile("name=\"_csrf\"[^>]*value=\"([^\"]+)\"").matcher(body);
    assertThat(input.find()).isTrue();
    return input.group(1);
  }

  private static HttpResponse<String> postForm(HttpClient client, URI url, String body) throws Exception {
    return client.send(HttpRequest.newBuilder(url).header("Content-Type", "application/x-www-form-urlencoded")
        .POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
  }

  @Test
  void browserSessionRequiresCsrfAndServesRealApi() throws Exception {
    var cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
    var client = HttpClient.newBuilder().cookieHandler(cookies).build();
    String base = "http://localhost:" + port;
    var csrf =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/csrf")).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    JsonNode c = json.readTree(csrf.body());
    var noCsrf =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "username=owner&password=test-password-12345"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(noCsrf.statusCode()).isEqualTo(403);
    var login =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/login"))
                .header(c.path("header").asText(), c.path("token").asText())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        "username=owner&password=test-password-12345"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(login.statusCode()).isEqualTo(200);
    HttpCookie browserSession = cookies.getCookieStore().getCookies().stream()
        .filter(cookie -> cookie.getName().equals("JSESSIONID"))
        .findFirst().orElseThrow();
    assertThat(browserSession.getMaxAge()).isEqualTo(Duration.ofDays(400).toSeconds());
    assertThat(browserSession.isHttpOnly()).isTrue();
    var response =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/projects")).GET().build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(response.statusCode()).isEqualTo(200);
    assertThat(json.readTree(response.body()).isArray()).isTrue();
    assertThat(response.headers().allValues("Set-Cookie"))
        .anySatisfy(cookie -> assertThat(cookie)
            .startsWith("JSESSIONID=")
            .contains("Max-Age=" + Duration.ofDays(400).toSeconds(), "HttpOnly", "SameSite=Strict"));
    var me = client.send(
        HttpRequest.newBuilder(URI.create(base + "/api/me")).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(me.statusCode()).isEqualTo(200);
    assertThat(me.headers().allValues("Set-Cookie")).isEmpty();
    assertThat(
            client
                .send(
                    HttpRequest.newBuilder(URI.create(base + "/api/projects"))
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString("{}"))
                        .build(),
                    HttpResponse.BodyHandlers.ofString())
                .statusCode())
        .isEqualTo(403);
    c =
        json.readTree(
            client
                .send(
                    HttpRequest.newBuilder(URI.create(base + "/api/csrf")).GET().build(),
                    HttpResponse.BodyHandlers.ofString())
                .body());
    var creation =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/tasks"))
                .header(c.path("header").asText(), c.path("token").asText())
                .header("Content-Type", "application/json")
                .POST(
                    HttpRequest.BodyPublishers.ofString(
                        json.writeValueAsString(
                            Map.of("project", project, "task", input("REST proposal")))))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(creation.statusCode()).isEqualTo(200);
    JsonNode created = json.readTree(creation.body());
    String id = created.path("identifier").asText();
    assertThat(created.path("approval").asText()).isEqualTo("PENDING");
    var transition =
        client.send(
            HttpRequest.newBuilder(URI.create(base + "/api/tasks/" + id + "/status"))
                .header(c.path("header").asText(), c.path("token").asText())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"version\":1,\"status\":\"READY\"}"))
                .build(),
            HttpResponse.BodyHandlers.ofString());
    assertThat(transition.statusCode()).isEqualTo(409);
    assertThat(json.readTree(transition.body()).path("code").asText()).isEqualTo("CONFLICT");
    String session = mcpSession(token);
    assertThat(
            call(session, "get_task", Map.of("identifier", id))
                .path("structuredContent")
                .path("data")
                .path("task")
                .path("title")
                .asText())
        .isEqualTo("REST proposal");

    var logout = client.send(HttpRequest.newBuilder(URI.create(base + "/api/logout"))
        .header(c.path("header").asText(), c.path("token").asText())
        .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
    assertThat(logout.statusCode()).isEqualTo(200);
    assertThat(logout.headers().allValues("Set-Cookie").stream().flatMap(value -> HttpCookie.parse(value).stream())
        .anyMatch(cookie -> cookie.getName().equals("JSESSIONID") && cookie.getMaxAge() == 0)).isTrue();
    var expiredSession = HttpClient.newHttpClient().send(
        HttpRequest.newBuilder(URI.create(base + "/api/projects"))
            .header("Cookie", browserSession.getName() + "=" + browserSession.getValue()).GET().build(),
        HttpResponse.BodyHandlers.ofString());
    assertThat(expiredSession.statusCode()).isEqualTo(401);
  }
}
