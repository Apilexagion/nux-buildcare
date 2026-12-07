package cn.meijia.buildcare;

public enum Provider {
    WECOM("wecom"), WECHAT("wechat");
    private final String id;
    Provider(String id) { this.id = id; }
    public String id() { return id; }
    public static Provider parse(String value) {
        for (Provider provider : values()) if (provider.id.equals(value)) return provider;
        throw new ApiException(404, "PROVIDER_NOT_FOUND", "不支持的身份来源");
    }
}
