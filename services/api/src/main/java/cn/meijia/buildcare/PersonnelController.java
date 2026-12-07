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
@RequestMapping("/api/v1/admin")
public class PersonnelController {
    private final AuthService auth;
    private final PersonnelService people;
    public PersonnelController(AuthService auth, PersonnelService people) { this.auth = auth; this.people = people; }

    @GetMapping("/users")
    public PersonnelService.Page<PersonnelService.Person> list(@RequestParam(required = false) String q,
            @RequestParam(required = false) String role, @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "1") int page, @RequestParam(defaultValue = "20") int pageSize, HttpServletRequest request) {
        return people.list(auth.requireManagement(request), q, role, status, page, pageSize);
    }
    @GetMapping("/users/{id}")
    public PersonnelService.Person get(@PathVariable String id, HttpServletRequest request) { return people.get(auth.requireManagement(request), id); }
    @PostMapping("/users")
    public ResponseEntity<PersonnelService.Person> create(@RequestBody PersonnelService.PersonInput body, HttpServletRequest request) {
        auth.requireCsrf(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(people.create(auth.requireManagement(request), body, AuthService.requestId(request)));
    }
    @PatchMapping("/users/{id}")
    public PersonnelService.Person edit(@PathVariable String id, @RequestBody PersonnelService.PersonInput body, HttpServletRequest request) {
        auth.requireCsrf(request); return people.edit(auth.requireManagement(request), id, body, AuthService.requestId(request));
    }
    @PatchMapping("/users/{id}/status")
    public PersonnelService.Person status(@PathVariable String id, @RequestBody PersonnelService.StatusInput body, HttpServletRequest request) {
        auth.requireCsrf(request); return people.changeStatus(auth.requireManagement(request), id, body, AuthService.requestId(request));
    }
    @DeleteMapping("/users/{id}")
    public ResponseEntity<Void> delete(@PathVariable String id, @RequestParam long expectedVersion,
            @RequestParam(defaultValue = "false") boolean confirm, HttpServletRequest request) {
        auth.requireCsrf(request); people.delete(auth.requireManagement(request), id, expectedVersion, confirm, AuthService.requestId(request));
        return ResponseEntity.noContent().build();
    }
    @GetMapping("/users/{id}/invites")
    public Map<String, ?> invites(@PathVariable String id, HttpServletRequest request) { return Map.of("items", people.invites(auth.requireManagement(request), id)); }
    @PostMapping("/users/{id}/invites")
    public ResponseEntity<PersonnelService.IssuedInvite> issue(@PathVariable String id, @RequestBody PersonnelService.InviteInput body, HttpServletRequest request) {
        auth.requireCsrf(request); return ResponseEntity.status(HttpStatus.CREATED).body(people.issue(auth.requireManagement(request), id, body, AuthService.requestId(request)));
    }
    @PostMapping("/invites/{id}/revoke")
    public ResponseEntity<Void> revoke(@PathVariable String id, HttpServletRequest request) {
        auth.requireCsrf(request); people.revoke(auth.requireManagement(request), id, AuthService.requestId(request)); return ResponseEntity.noContent().build();
    }
    @GetMapping("/audit-events")
    public PersonnelService.Page<PersonnelService.AuditEvent> audit(@RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int pageSize, HttpServletRequest request) {
        return people.auditEvents(auth.requireManagement(request), page, pageSize);
    }
}
