package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin")
public class SuperDataController {
    private final AuthService auth;private final SuperDataService service;
    public SuperDataController(AuthService auth,SuperDataService service){this.auth=auth;this.service=service;}
    @GetMapping("/data")public PersonnelService.Page<Map<String,Object>> list(@RequestParam String kind,@RequestParam(required=false)String q,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.list(auth.resolve(r,true),kind,q,page,pageSize);}
    @GetMapping("/data/{kind}/{id}")public Map<String,Object> get(@PathVariable String kind,@PathVariable String id,HttpServletRequest r){return service.get(auth.resolve(r,true),kind,id);}
    @GetMapping("/data/{kind}/{id}/revisions")public PersonnelService.Page<Map<String,Object>> revisions(@PathVariable String kind,@PathVariable String id,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.revisions(auth.resolve(r,true),kind,id,page,pageSize);}
    @PatchMapping("/data/rectification/{id}")public Map<String,Object> rectification(@PathVariable String id,@RequestBody SuperDataService.RectificationEdit input,HttpServletRequest r){auth.requireCsrf(r);return service.editRectification(auth.resolve(r,true),id,input,AuthService.requestId(r));}
    @PatchMapping("/data/aftersale/{id}")public Map<String,Object> aftersale(@PathVariable String id,@RequestBody SuperDataService.AftersaleEdit input,HttpServletRequest r){auth.requireCsrf(r);return service.editAftersale(auth.resolve(r,true),id,input,AuthService.requestId(r));}
    @PatchMapping("/data/hidden/{id}")public Map<String,Object> hidden(@PathVariable String id,@RequestBody SuperDataService.HiddenEdit input,HttpServletRequest r){auth.requireCsrf(r);return service.editHidden(auth.resolve(r,true),id,input,AuthService.requestId(r));}
    @DeleteMapping("/data/{kind}/{id}")public Map<String,Object> delete(@PathVariable String kind,@PathVariable String id,@RequestBody SuperDataService.DeleteInput input,HttpServletRequest r){auth.requireCsrf(r);return service.delete(auth.resolve(r,true),kind,id,input,AuthService.requestId(r));}
    @GetMapping("/deleted-records")public PersonnelService.Page<Map<String,Object>> deleted(@RequestParam(required=false)String kind,@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,HttpServletRequest r){return service.deleted(auth.resolve(r,true),kind,page,pageSize);}
    @GetMapping("/deleted-records/{id}")public Map<String,Object> deletedRecord(@PathVariable String id,HttpServletRequest r){return service.deletedRecord(auth.resolve(r,true),id);}
}
