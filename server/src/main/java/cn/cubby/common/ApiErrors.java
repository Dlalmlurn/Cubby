package cn.cubby.common;

import com.fasterxml.jackson.annotation.JsonAnyGetter;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import java.io.IOException;
import java.util.Map;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.BindException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MultipartException;

import static cn.cubby.common.ErrorCode.*;

@RestControllerAdvice
public class ApiErrors {
    public record Body(ErrorCode code, String message, @JsonAnyGetter Map<String, ?> details) {
        public Body(ErrorCode code, String message) { this(code, message, Map.of()); }
    }

    private final ObjectMapper json;

    public ApiErrors(ObjectMapper json) { this.json = json; }

    void write(HttpServletResponse response, int status, ErrorCode code, String message) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        json.writeValue(response.getOutputStream(), new Body(code, message));
    }

    @ExceptionHandler
    ResponseEntity<Body> business(BusinessException ex) {
        return ResponseEntity.status(ex.status()).body(new Body(ex.code(), ex.getMessage(), ex.details()));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, ServletRequestBindingException.class,
            HttpMessageNotReadableException.class, HandlerMethodValidationException.class, TypeMismatchException.class,
            MultipartException.class})
    ResponseEntity<Body> invalid() {
        return ResponseEntity.badRequest().body(new Body(INVALID_INPUT, "请核对操作和输入条件！"));
    }

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<Body> unauthorized() {
        return ResponseEntity.status(401).body(new Body(UNAUTHORIZED, "请重新登录！"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    ResponseEntity<Body> forbidden() {
        return ResponseEntity.status(403).body(new Body(FORBIDDEN, "无操作权限"));
    }

    @ExceptionHandler
    ResponseEntity<Body> unexpected(Exception ex) {
        if (ex instanceof ErrorResponse error && error.getStatusCode().is4xxClientError()) {
            return ResponseEntity.status(error.getStatusCode()).body(new Body(INVALID_INPUT, "请核对操作和输入条件！"));
        }
        LoggerFactory.getLogger(ApiErrors.class).error("请求失败", ex);
        return ResponseEntity.internalServerError().body(new Body(SAVE_FAILED, "提交失败，请重试！"));
    }
}
