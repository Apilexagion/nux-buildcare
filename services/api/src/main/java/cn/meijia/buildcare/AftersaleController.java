package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class AftersaleController {
    private final AuthService auth;private final AftersaleService service;
    public AftersaleController(AuthService auth,AftersaleService service){this.auth=auth;this.service=service;}
    @GetMapping("/projects/{projectId}/aftersales")public PersonnelService.Page<Map<String,Object>> list(@PathVariable String projectId,@RequestParam(required=false)String q,@RequestParam(defaultValue="all")String filter,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.list(auth.resolve(r,true),projectId,q,filter,page,pageSize);}
    @PostMapping("/projects/{projectId}/aftersales")public ResponseEntity<Map<String,Object>> create(@PathVariable String projectId,@RequestBody AftersaleService.CreateInput input,HttpServletRequest r){auth.requireCsrf(r);return ResponseEntity.status(201).body(service.create(auth.resolve(r,true),projectId,input,AuthService.requestId(r)));}
    @GetMapping("/aftersales/{id}")public Map<String,Object> get(@PathVariable String id,HttpServletRequest r){return service.get(auth.resolve(r,true),id);}
    @PostMapping("/aftersales/{id}/submissions")public Map<String,Object> submit(@PathVariable String id,@RequestBody AftersaleService.SubmissionInput input,HttpServletRequest r){auth.requireCsrf(r);return service.submit(auth.resolve(r,true),id,input,AuthService.requestId(r));}
    @PostMapping("/aftersales/{id}/reviews")public Map<String,Object> review(@PathVariable String id,@RequestBody AftersaleService.ReviewInput input,HttpServletRequest r){auth.requireCsrf(r);return service.review(auth.resolve(r,true),id,input,AuthService.requestId(r));}
    @GetMapping("/aftersale-review-center")public PersonnelService.Page<Map<String,Object>> center(@RequestParam(required=false)String q,@RequestParam(defaultValue="all")String filter,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.reviewCenter(auth.resolve(r,true),q,filter,page,pageSize);}
    @GetMapping("/aftersale-review-center/{id}")public Map<String,Object> centerDetail(@PathVariable String id,HttpServletRequest r){return service.reviewDetail(auth.resolve(r,true),id);}
}
