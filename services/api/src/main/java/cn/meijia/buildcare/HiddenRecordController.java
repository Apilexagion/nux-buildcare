package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class HiddenRecordController {
    private final AuthService auth;private final HiddenRecordService service;
    public HiddenRecordController(AuthService auth,HiddenRecordService service){this.auth=auth;this.service=service;}
    @GetMapping("/projects/{projectId}/hidden-records") public PersonnelService.Page<Map<String,Object>> list(@PathVariable String projectId,@RequestParam(required=false) String q,@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="20") int pageSize,HttpServletRequest r){return service.list(auth.resolve(r,true),projectId,q,page,pageSize);}
    @PostMapping("/projects/{projectId}/hidden-records") public ResponseEntity<Map<String,Object>> create(@PathVariable String projectId,@RequestBody HiddenRecordService.CreateInput input,HttpServletRequest r){auth.requireCsrf(r);return ResponseEntity.status(201).body(service.create(auth.resolve(r,true),projectId,input,AuthService.requestId(r)));}
    @GetMapping("/hidden-records/{id}") public Map<String,Object> get(@PathVariable String id,HttpServletRequest r){return service.get(auth.resolve(r,true),id);}
    @PatchMapping("/hidden-records/{id}") public Map<String,Object> edit(@PathVariable String id,@RequestBody HiddenRecordService.EditInput input,HttpServletRequest r){auth.requireCsrf(r);return service.edit(auth.resolve(r,true),id,input,AuthService.requestId(r));}
}
