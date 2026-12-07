package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/** 地区属于低敏基础目录，但仍要求真实身份已绑定且会话权限版本有效。 */
@RestController
public final class RegionController {
    private final AuthService auth;
    private final RegionCatalog regions;
    public RegionController(AuthService auth, RegionCatalog regions) { this.auth = auth; this.regions = regions; }

    @GetMapping("/api/v1/regions")
    public RegionCatalog.Catalog regions(HttpServletRequest request) {
        AuthService.AuthContext context = auth.resolve(request, true);
        if (context.user() == null || context.identity().boundUserId() == null
                || !context.identity().boundUserId().equals(context.user().id()))
            throw new ApiException(403, "IDENTITY_BINDING_REQUIRED", "请先完成真实身份绑定");
        return regions.tree();
    }
}
