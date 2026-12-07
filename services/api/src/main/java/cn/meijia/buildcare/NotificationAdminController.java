package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/notifications")
final class NotificationAdminController {
    private final AuthService auth;private final NotificationAdminService service;
    NotificationAdminController(AuthService auth,NotificationAdminService service){this.auth=auth;this.service=service;}
    @GetMapping public NotificationAdminService.Page<NotificationAdminService.Summary> list(@RequestParam(required=false)String status,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.list(auth.resolve(r,true),status,page,pageSize);}
    @GetMapping("/{id}/attempts") public Map<String,Object> attempts(@PathVariable String id,HttpServletRequest r){return Map.of("outboxId",id,"items",service.attempts(auth.resolve(r,true),id));}
    @PostMapping("/{id}/retry") public ResponseEntity<Map<String,Object>> retry(@PathVariable String id,@RequestBody RetryInput input,HttpServletRequest r){auth.requireCsrf(r);if(input.expectedAttempts()==null)throw RectificationAccess.invalid("请提供当前通知尝试次数");return ResponseEntity.status(HttpStatus.ACCEPTED).body(service.retry(auth.resolve(r,true),id,input.expectedAttempts(),input.confirm(),input.reason(),input.idempotencyKey()));}
    record RetryInput(Integer expectedAttempts,Boolean confirm,String reason,String idempotencyKey){}
}
