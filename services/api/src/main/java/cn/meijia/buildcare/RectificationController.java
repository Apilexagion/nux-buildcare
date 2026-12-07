package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class RectificationController {
    private final AuthService auth; private final RectificationService service;
    public RectificationController(AuthService auth,RectificationService service){this.auth=auth;this.service=service;}
    @GetMapping("/projects/{projectId}/rectifications") public PersonnelService.Page<Map<String,Object>> list(@PathVariable String projectId,@RequestParam(required=false) String q,@RequestParam(defaultValue="all") String filter,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize,HttpServletRequest r){return service.list(auth.resolve(r,true),projectId,q,filter,page,pageSize);}
    @PostMapping("/projects/{projectId}/rectifications") public ResponseEntity<Map<String,Object>> create(@PathVariable String projectId,@RequestBody RectificationService.CreateInput body,HttpServletRequest r){auth.requireCsrf(r);return ResponseEntity.status(201).body(service.create(auth.resolve(r,true),projectId,body,AuthService.requestId(r)));}
    @GetMapping("/rectifications/{id}") public Map<String,Object> get(@PathVariable String id,HttpServletRequest r){return service.get(auth.resolve(r,true),id);}
    @PostMapping("/rectifications/{id}/submissions") public Map<String,Object> submit(@PathVariable String id,@RequestBody RectificationService.SubmissionInput body,HttpServletRequest r){auth.requireCsrf(r);return service.submit(auth.resolve(r,true),id,body,AuthService.requestId(r));}
    @PostMapping("/rectifications/{id}/reviews") public Map<String,Object> review(@PathVariable String id,@RequestBody RectificationService.ReviewInput body,HttpServletRequest r){auth.requireCsrf(r);return service.review(auth.resolve(r,true),id,body,AuthService.requestId(r));}
    @GetMapping("/projects/{projectId}/business-audit-events") public PersonnelService.Page<Map<String,Object>> audit(@PathVariable String projectId,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize,HttpServletRequest r){return service.auditEvents(auth.resolve(r,true),projectId,page,pageSize);}
    @GetMapping("/rectification-review-center") public PersonnelService.Page<Map<String,Object>> center(@RequestParam(required=false) String q,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize,HttpServletRequest r){return service.reviewCenter(auth.resolve(r,true),q,page,pageSize);}
}
