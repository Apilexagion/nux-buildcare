package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
public class FileController {
    private final AuthService auth;private final FileService files;
    public FileController(AuthService auth,FileService files){this.auth=auth;this.files=files;}
    @PostMapping("/projects/{projectId}/file-uploads")
    public ResponseEntity<FileService.UploadView> create(@PathVariable String projectId,@RequestBody FileService.CreateUpload input,HttpServletRequest request){auth.requireCsrf(request);return ResponseEntity.status(HttpStatus.CREATED).body(files.create(auth.resolve(request,true),projectId,input));}
    @GetMapping("/file-uploads/{id}") public FileService.UploadView get(@PathVariable String id,HttpServletRequest request){return files.get(auth.resolve(request,true),id);}
    @PutMapping(value="/file-uploads/{id}/parts/{index}",consumes=MediaType.APPLICATION_OCTET_STREAM_VALUE)
    public FileService.UploadView part(@PathVariable String id,@PathVariable int index,@RequestHeader("X-Part-SHA256") String sha,HttpServletRequest request)throws IOException{auth.requireCsrf(request);return files.put(auth.resolve(request,true),id,index,sha,request.getInputStream());}
    @PostMapping("/file-uploads/{id}/complete") public ResponseEntity<FileService.UploadView> complete(@PathVariable String id,HttpServletRequest request){auth.requireCsrf(request);return ResponseEntity.accepted().body(files.complete(auth.resolve(request,true),id));}
    @PostMapping("/file-uploads/{id}/retry") public ResponseEntity<FileService.UploadView> retry(@PathVariable String id,HttpServletRequest request){auth.requireCsrf(request);return ResponseEntity.accepted().body(files.retry(auth.resolve(request,true),id));}
    @PostMapping("/file-uploads/{id}/cancel") public FileService.UploadView cancel(@PathVariable String id,HttpServletRequest request){auth.requireCsrf(request);return files.cancel(auth.resolve(request,true),id);}
    @GetMapping("/files/{id}/content") public ResponseEntity<InputStreamResource> content(@PathVariable String id,@RequestParam(defaultValue="original") String variant,HttpServletRequest request){
        FileService.Content content=files.content(auth.resolve(request,true),id,variant);
        try{return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.media())).contentLength(content.bytes()).header("Content-Disposition","inline; filename*=UTF-8''"+TencentOAuthGateway.encode(content.name()).replace("+","%20")).body(new InputStreamResource(Files.newInputStream(content.path(),LinkOption.NOFOLLOW_LINKS)));}
        catch(IOException ex){throw new ApiException(503,"FILE_STORAGE_UNAVAILABLE","图片暂时无法读取，请稍后重试");}
    }
}
