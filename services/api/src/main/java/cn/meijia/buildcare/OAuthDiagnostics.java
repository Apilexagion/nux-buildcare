package cn.meijia.buildcare;

import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class OAuthDiagnostics {
    private final JdbcTemplate jdbc;
    public OAuthDiagnostics(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public void record(String requestId, Provider provider, String stage, String outcome, Integer httpStatus, Integer errorCode) {
        try {
            jdbc.update("INSERT INTO p0_oauth_diagnostics(request_id,provider,stage,outcome,http_status,upstream_error_code) VALUES (?,?,?,?,?,?)",
                    requestId, provider.id(), stage, outcome, httpStatus, errorCode);
        } catch (DataAccessException ignored) {
            // 不传播数据库异常中的参数，也不让诊断故障把平台失败改成成功。
        }
    }
}
