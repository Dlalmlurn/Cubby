package cn.cubby.sendhandle;

import cn.cubby.api.EApi;
import cn.cubby.api.HApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.beans.PropertyEditorSupport;
import java.time.LocalDate;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;

import static cn.cubby.common.AllowedRoles.Role.*;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class SendHandleController implements EApi {
    private final SendHandling handling;
    private final SendLedger ledger;
    private final SendCollection collection;
    private final SendCancellation cancellation;

    SendHandleController(SendHandling handling, SendLedger ledger, SendCollection collection, SendCancellation cancellation) {
        this.handling = handling;
        this.ledger = ledger;
        this.collection = collection;
        this.cancellation = cancellation;
    }

    @InitBinder
    void carrier(WebDataBinder binder) {
        binder.registerCustomEditor(InboundCarrier.class, new PropertyEditorSupport() {
            @Override public void setAsText(String text) { setValue(InboundCarrier.fromValue(text)); }
        });
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendOrder> sendOrdersArrivalsPost(SendArrival input) {
        return ResponseEntity.ok(handling.arrive(input.getSendCode()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendOrder> sendOrdersOrderIdInspectionPost(String id, SendInspection input) {
        return ResponseEntity.ok(handling.inspect(id, input));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendPayment> sendOrdersOrderIdPaymentPost(String id) {
        return ResponseEntity.ok(handling.pay(id, SecurityContextHolder.getContext().getAuthentication().getName()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendLabel> sendOrdersOrderIdLabelPost(String id) {
        return ResponseEntity.ok(handling.label(id));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendHandover> sendOrdersOrderIdCollectionPost(String id, SendCollect input) {
        return ResponseEntity.ok(collection.collect(id, input));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendTracking> sendOrdersOrderIdTrackingGet(String id) {
        return ResponseEntity.ok(collection.track(id, SecurityContextHolder.getContext().getAuthentication().getName()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendPage> sendOrdersLedgerGet(Integer status, InboundCarrier carrier, String keyword,
                                                         LocalDate day, Integer page, Integer size) {
        return ResponseEntity.ok(ledger.list(status, carrier, keyword, day, page, size));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendDaily> sendOrdersDailyGet(LocalDate date) {
        return ResponseEntity.ok(ledger.daily(date));
    }

    // 仅映射 H01 柜台入口。H 接入时由其控制器接管此映射，复用 SendCancellation。
    @PostMapping(HApi.PATH_SEND_ORDERS_ORDER_ID_CANCELLATION_POST)
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
    public ResponseEntity<SendCancel> cancel(@PathVariable String orderId) {
        return ResponseEntity.ok(cancellation.onsite(orderId));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Body> failed(Exception ex, HttpServletRequest request) {
        LoggerFactory.getLogger(getClass()).error("寄件提交失败，异常类型 {}", ex.getClass().getSimpleName());
        var error = request.getRequestURI().endsWith("/cancellation")
                ? new Body(CANCEL_FAILED, "取消失败，请重试！") : new Body(SUBMIT_FAILED, "提交失败，请重试！");
        return ResponseEntity.internalServerError().body(error);
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        String path = request.getRequestURI();
        if (path.endsWith("/arrivals"))
            return ResponseEntity.status(404).body(new Body(SEND_CODE_NOT_FOUND, "未找到订单，请核对寄件码！"));
        if (path.endsWith("/collection"))
            return ResponseEntity.status(409).body(new Body(HANDOVER_INCOMPLETE, "请核对支付结果、运单和实物接收情况！"));
        if (path.endsWith("/inspection"))
            return ResponseEntity.badRequest().body(ex instanceof BindException
                    ? new Body(INVALID_CHARGE, "请核对实际重量和运费！")
                    : new Body(INVALID_INSPECTION, "请依次完成实名核验和物品验视！"));
        return ResponseEntity.badRequest().body(new Body(INVALID_QUERY, "请核对筛选条件和分页参数！"));
    }
}
