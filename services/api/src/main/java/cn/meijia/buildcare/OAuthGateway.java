package cn.meijia.buildcare;

public interface OAuthGateway {
    record ExternalIdentity(Provider provider, String tenant, String externalId) {
        @Override public String toString() { return "ExternalIdentity[redacted]"; }
    }
    ExternalIdentity exchange(Provider provider, String code, String requestId);
}
