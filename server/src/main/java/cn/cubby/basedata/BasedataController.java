package cn.cubby.basedata;

import cn.cubby.api.GApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.multipart.MultipartException;

import static cn.cubby.common.AllowedRoles.Role.OPERATOR;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class BasedataController implements GApi {
    private final ShelfService shelves;

    BasedataController(ShelfService shelves) {
        this.shelves = shelves;
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfLocationsGet200Response> shelfLocationsGet(String shelfNo, Integer layerNo,
                                                                            String fromShelf, String toShelf) {
        return ResponseEntity.ok(shelves.list(shelfNo, layerNo, fromShelf, toShelf));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfLocation> shelfLocationsPost(ShelfKey shelfKey) {
        return ResponseEntity.status(201).body(shelves.create(shelfKey));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfLocationsInventoryPost200Response> shelfLocationsInventoryPost(
            ShelfLocationsInventoryPostRequest input) {
        return ResponseEntity.ok(shelves.inventory(input));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfRecountResult> shelfLocationsRecountPost(ShelfRecountInput input) {
        String operator = SecurityContextHolder.getContext().getAuthentication().getName();
        return ResponseEntity.ok(shelves.recount(input, operator));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfLocation> shelfLocationsRenumberPost(ShelfLocationsRenumberPostRequest input) {
        return ResponseEntity.ok(shelves.renumber(input));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "无操作权限")
    public ResponseEntity<ShelfKey> shelfLocationsRemovePost(ShelfKey shelfKey) {
        return ResponseEntity.ok(shelves.remove(shelfKey));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Body> commitFailure(Exception ex, HttpServletRequest request) {
        LoggerFactory.getLogger(getClass()).error("基础数据提交失败", ex);
        if (request.getRequestURI().endsWith("/recount")) {
            return ResponseEntity.internalServerError().body(new Body(RECOUNT_FAILED, "存量重算失败，请重试！"));
        }
        return ResponseEntity.internalServerError().body(new Body(SAVE_FAILED, "提交失败，请重试！"));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class, MultipartException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        if (request.getRequestURI().endsWith("/recount")) {
            return ResponseEntity.badRequest().body(new Body(INVALID_LOCATION, "请核对货架号和层号！"));
        }
        if (request.getRequestURI().endsWith("/imports")) {
            return ResponseEntity.badRequest().body(new Body(INVALID_FILE, "请上传表头为“货架号,层号”的 UTF-8 CSV 文件！"));
        }
        return ResponseEntity.badRequest().body(new Body(INVALID_CONFIG, "配置校验未通过：请核对货架号和层号！"));
    }
}
