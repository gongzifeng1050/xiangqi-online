/** 携带 HTTP 状态码的业务异常 */
package com.xiangqi.service;

public class ApiException extends RuntimeException {
    private final int status;

    public ApiException(String message, int status) {
        super(message);
        this.status = status;
    }

    public int status() { return status; }

    public static ApiException bad(String msg) { return new ApiException(msg, 400); }
    public static ApiException unauthorized(String msg) { return new ApiException(msg, 401); }
    public static ApiException forbidden(String msg) { return new ApiException(msg, 403); }
    public static ApiException notFound(String msg) { return new ApiException(msg, 404); }
    public static ApiException conflict(String msg) { return new ApiException(msg, 409); }
}
