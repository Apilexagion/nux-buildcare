package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class ProjectController {
    private final AuthService auth;
    private final ProjectService projects;
    public ProjectController(AuthService auth, ProjectService projects) { this.auth = auth; this.projects = projects; }
    @GetMapping("/projects")
    public PersonnelService.Page<Map<String, Object>> list(@RequestParam(required=false) String q, @RequestParam(required=false) String status,
            @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) { return projects.list(auth.resolve(request, true), q, status, page, pageSize); }
    @GetMapping("/projects/{id}")
    public Map<String, Object> get(@PathVariable String id, HttpServletRequest request) { return projects.get(auth.resolve(request, true), id); }
    @GetMapping("/projects/{id}/statistics")
    public Map<String, Object> statistics(@PathVariable String id, HttpServletRequest request) { return projects.statistics(auth.resolve(request, true), id); }
    @PostMapping("/projects")
    public ResponseEntity<Map<String, Object>> create(@RequestBody ProjectService.ProjectInput body, HttpServletRequest request) { auth.requireCsrf(request); return ResponseEntity.status(HttpStatus.CREATED).body(projects.create(auth.resolve(request, true), body, AuthService.requestId(request))); }
    @PatchMapping("/projects/{id}")
    public Map<String, Object> edit(@PathVariable String id, @RequestBody ProjectService.ProjectInput body, HttpServletRequest request) { auth.requireCsrf(request); return projects.edit(auth.resolve(request, true), id, body, AuthService.requestId(request)); }
    @PatchMapping("/projects/{id}/status")
    public Map<String, Object> status(@PathVariable String id, @RequestBody ProjectService.StatusInput body, HttpServletRequest request) { auth.requireCsrf(request); return projects.status(auth.resolve(request, true), id, body, AuthService.requestId(request)); }
    @PostMapping("/projects/{id}/transfer")
    public Map<String, Object> transfer(@PathVariable String id, @RequestBody ProjectService.TransferInput body, HttpServletRequest request) { auth.requireCsrf(request); return projects.transfer(auth.resolve(request, true), id, body, AuthService.requestId(request)); }
    @GetMapping("/projects/{id}/members")
    public ProjectService.Members members(@PathVariable String id, HttpServletRequest request) { return projects.members(auth.resolve(request, true), id); }
    @PostMapping("/projects/{id}/members")
    public ProjectService.Members add(@PathVariable String id, @RequestBody ProjectService.MembersInput body, HttpServletRequest request) { auth.requireCsrf(request); return projects.addMembers(auth.resolve(request, true), id, body, AuthService.requestId(request)); }
    @DeleteMapping("/projects/{id}/members/{userId}")
    public ProjectService.Members remove(@PathVariable String id, @PathVariable String userId, @RequestParam long expectedVersion, @RequestParam(defaultValue="false") boolean confirm, HttpServletRequest request) { auth.requireCsrf(request); return projects.removeMember(auth.resolve(request, true), id, userId, expectedVersion, confirm, AuthService.requestId(request)); }
    @GetMapping("/projects/{id}/member-candidates")
    public PersonnelService.Page<ProjectService.Candidate> candidates(@PathVariable String id, @RequestParam(required=false) String q, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) { return projects.memberCandidates(auth.resolve(request, true), id, q, page, pageSize); }
    @GetMapping("/project-manager-candidates")
    public PersonnelService.Page<ProjectService.Candidate> managers(@RequestParam(required=false) String q, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) { return projects.managerCandidates(auth.resolve(request, true), q, page, pageSize); }
    @PostMapping("/projects/{id}/external-members")
    public ResponseEntity<ProjectService.ExternalMember> external(@PathVariable String id, @RequestBody ProjectService.ExternalInput body, HttpServletRequest request) { auth.requireCsrf(request); return ResponseEntity.status(HttpStatus.CREATED).body(projects.externalMember(auth.resolve(request, true), id, body, AuthService.requestId(request))); }
    @GetMapping("/projects/{id}/members/{userId}/invites")
    public Map<String, ?> invites(@PathVariable String id, @PathVariable String userId, HttpServletRequest request) { return Map.of("items", projects.invites(auth.resolve(request, true), id, userId)); }
    @PostMapping("/projects/{id}/members/{userId}/invites")
    public ResponseEntity<PersonnelService.IssuedInvite> issue(@PathVariable String id, @PathVariable String userId, @RequestBody ProjectService.InviteInput body, HttpServletRequest request) { auth.requireCsrf(request); return ResponseEntity.status(HttpStatus.CREATED).body(projects.issue(auth.resolve(request, true), id, userId, body, AuthService.requestId(request))); }
    @PostMapping("/projects/{id}/invites/{inviteId}/revoke")
    public ResponseEntity<Void> revoke(@PathVariable String id, @PathVariable String inviteId, @RequestBody ProjectService.RevokeInput body, HttpServletRequest request) { auth.requireCsrf(request); projects.revoke(auth.resolve(request, true), id, inviteId, body, AuthService.requestId(request)); return ResponseEntity.noContent().build(); }
    @GetMapping("/projects/{id}/audit-events")
    public PersonnelService.Page<ProjectService.AuditEvent> projectAudit(@PathVariable String id, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) { return projects.auditEvents(auth.resolve(request, true), id, page, pageSize); }
    @GetMapping("/project-audit-events")
    public PersonnelService.Page<ProjectService.AuditEvent> audit(@RequestParam(required=false) String projectId, @RequestParam(defaultValue="1") int page, @RequestParam(defaultValue="20") int pageSize, HttpServletRequest request) { return projects.auditEvents(auth.resolve(request, true), projectId, page, pageSize); }
}
