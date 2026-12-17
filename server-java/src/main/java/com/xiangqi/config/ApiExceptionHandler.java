package com.xiangqi.config;

import com.xiangqi.service.ApiException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice
public class ApiExceptionHandler {

    /** SSE 端点响应已锁定为 text/event-stream，无法再写入 Map，避免二次异常。 */
    private boolean isSse(HttpServletRequest req) {
        return req != null && req.getRequestURI().endsWith("/events");
    }

    private ResponseEntity<Object> error(HttpServletRequest req, HttpStatus status, String message) {
        if (isSse(req)) {
            return ResponseEntity.status(status).contentType(MediaType.TEXT_EVENT_STREAM).body(null);
        }
        return ResponseEntity.status(status).body(Map.of("error", message));
    }

    @ExceptionHandler(ApiException.class)
    public ResponseEntity<Object> handle(ApiException e, HttpServletRequest req) {
        return error(req, HttpStatus.valueOf(e.status()), e.getMessage());
    }

    @ExceptionHandler(org.springframework.web.HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Object> handleMethod(Exception e, HttpServletRequest req) {
        return error(req, HttpStatus.METHOD_NOT_ALLOWED, "请求方法不支持");
    }

    /** 唯一约束冲突（如注册/改名并发撞名）：由数据库唯一索引兜底，返回 409。 */
    @ExceptionHandler(org.springframework.dao.DuplicateKeyException.class)
    public ResponseEntity<Object> handleDuplicate(Exception e, HttpServletRequest req) {
        return error(req, HttpStatus.CONFLICT, "用户名已被占用，请换一个");
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<Object> handleData(Exception e, HttpServletRequest req) {
        e.printStackTrace();
        return error(req, HttpStatus.INTERNAL_SERVER_ERROR, "数据库操作失败，请稍后重试");
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Object> handle(Exception e, HttpServletRequest req) {
        e.printStackTrace();
        return error(req, HttpStatus.INTERNAL_SERVER_ERROR, "服务端内部错误，请稍后重试");
    }
}
