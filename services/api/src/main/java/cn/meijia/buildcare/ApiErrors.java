package cn.meijia.buildcare;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class ApiErrors {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ApiErrors.class);
    public record ErrorBody(String code, String message, String requestId) {}
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ErrorBody> api(ApiException ex, HttpServletRequest request) {
        return ResponseEntity.status(ex.status()).body(new ErrorBody(ex.code(), ex.getMessage(), id(request)));
    }
    @ExceptionHandler({HttpMessageNotReadableException.class, MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ErrorBody> malformed(Exception ignored, HttpServletRequest request) {
        return ResponseEntity.badRequest().body(new ErrorBody("INVALID_REQUEST", "请求参数不完整或格式错误", id(request)));
    }
    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ErrorBody> database(DataAccessException ex, HttpServletRequest request) {
        String requestId = id(request);
        String cause = String.valueOf(ex.getMostSpecificCause().getMessage()).replaceAll("[\\r\\n]+", " ");
        log.warn("database unavailable requestId={} method={} path={} type={} cause={}",
            requestId, request.getMethod(), request.getRequestURI(), ex.getClass().getSimpleName(),
            cause.length() > 400 ? cause.substring(0, 400) : cause);
        return ResponseEntity.status(503).body(new ErrorBody("DATABASE_UNAVAILABLE", "数据库暂时不可用，请稍后重试", requestId));
    }
    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ErrorBody> notFound(NoResourceFoundException ignored, HttpServletRequest request) {
        return ResponseEntity.status(404).body(new ErrorBody("NOT_FOUND", "请求的接口不存在", id(request)));
    }
    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ErrorBody> method(HttpRequestMethodNotSupportedException ignored, HttpServletRequest request) {
        return ResponseEntity.status(405).body(new ErrorBody("METHOD_NOT_ALLOWED", "该接口不支持此请求方法", id(request)));
    }
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorBody> unexpected(Exception ignored, HttpServletRequest request) {
        return ResponseEntity.internalServerError().body(new ErrorBody("INTERNAL_ERROR", "服务暂时无法处理请求", id(request)));
    }
    private String id(HttpServletRequest request) { return (String) request.getAttribute("p0.requestId"); }
}
