package cn.cubby.cancel;

import cn.cubby.api.HApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import cn.cubby.sendhandle.SendCancellation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.LocalDate;
import java.util.regex.Pattern;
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

import static cn.cubby.common.AllowedRoles.Role.*;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class CancelController implements HApi {
    private static final String SEND_DENIED = "当前账户无权办理寄件业务！";
    private static final String LEDGER_DENIED = "当前账户无权查看本站取消记录！";
    private static final Pattern CANCELLATION_PATH = Pattern.compile("/api/send-orders/[^/]+/cancellation");

    private final SendCancellation cancellation;
    private final CancellationLedger ledger;

    CancelController(SendCancellation cancellation, CancellationLedger ledger) {
        this.cancellation = cancellation;
        this.ledger = ledger;
    }

    private static boolean isUser() {
        return SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(role -> "ROLE_USER".equals(role.getAuthority()));
    }

    private static String actor() {
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    @Override
    @AllowedRoles(value = {USER, OPERATOR}, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendCancel> sendOrdersOrderIdCancellationPost(String orderId) {
        return ResponseEntity.ok(isUser() ? cancellation.bySender(orderId, actor()) : cancellation.onsite(orderId));
    }

    @Override
    @AllowedRoles(value = {USER, OPERATOR}, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendPage> sendOrdersCancellationsGet(LocalDate orderDate, Integer cancelReason,
                                                                Integer page, Integer pageSize) {
        return ResponseEntity.ok(ledger.records(orderDate, cancelReason, page, pageSize, isUser() ? actor() : null));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = CANCEL_LEDGER_FORBIDDEN, deniedMessage = LEDGER_DENIED)
    public ResponseEntity<SendPage> sendOrdersOverdueGet(Integer page, Integer pageSize) {
        return ResponseEntity.ok(ledger.overdue(page, pageSize));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = CANCEL_LEDGER_FORBIDDEN, deniedMessage = LEDGER_DENIED)
    public ResponseEntity<SendCancelStats> sendOrdersCancellationStatsGet(LocalDate orderDate) {
        return ResponseEntity.ok(ledger.stats(orderDate));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Body> failed(Exception ex, HttpServletRequest request) {
        LoggerFactory.getLogger(getClass()).error("取消业务提交失败，异常类型 {}", ex.getClass().getSimpleName());
        if (CANCELLATION_PATH.matcher(request.getRequestURI()).matches()) {
            return ResponseEntity.internalServerError().body(new Body(CANCEL_FAILED, "取消失败，请重试！"));
        }
        return ResponseEntity.internalServerError().body(new Body(SAVE_FAILED, "提交失败，请重试！"));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<Body> invalid(Exception ex) {
        return ResponseEntity.badRequest().body(new Body(INVALID_QUERY, "请核对筛选条件和分页参数！"));
    }
}
