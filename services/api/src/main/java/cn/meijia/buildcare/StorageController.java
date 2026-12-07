package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.util.*;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/admin/storage")
public final class StorageController {
    private final AuthService auth;private final StorageService storage;
    public StorageController(AuthService auth,StorageService storage){this.auth=auth;this.storage=storage;}
    @GetMapping public Map<String,Object> overview(HttpServletRequest request){return storage.overview(auth.resolve(request,true));}
    @GetMapping("/files") public PersonnelService.Page<StorageService.FileItem> files(@RequestParam(defaultValue="1")int page,@RequestParam(defaultValue="20")int pageSize,@RequestParam(required=false)String state,HttpServletRequest request){return storage.files(auth.resolve(request,true),page,pageSize,state);}
    @GetMapping("/files/{id}/objects") public List<StorageService.ObjectItem> objects(@PathVariable String id,HttpServletRequest request){return storage.objects(auth.resolve(request,true),id);}
    @PostMapping("/files/{id}/retry") public Map<String,Object> retry(@PathVariable String id,@RequestBody StorageService.Retry input,HttpServletRequest request){auth.requireCsrf(request);return storage.retry(auth.resolve(request,true),id,input,AuthService.requestId(request));}
    @PostMapping("/cleanup-simulation") public CleanupPlanner.Plan simulate(@RequestBody(required=false)StorageService.Simulation input,HttpServletRequest request){auth.requireCsrf(request);return storage.simulate(auth.resolve(request,true),input);}
}
