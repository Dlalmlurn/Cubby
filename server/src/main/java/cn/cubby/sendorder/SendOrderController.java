package cn.cubby.sendorder;

import cn.cubby.api.DApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.time.LocalDate;
import java.util.List;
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

import static cn.cubby.common.AllowedRoles.Role.OPERATOR;
import static cn.cubby.common.AllowedRoles.Role.USER;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class SendOrderController implements DApi {
    private final SendOrderService orders;

    SendOrderController(SendOrderService orders) {
        this.orders = orders;
    }

    private static final String SEND_DENIED = "当前账户无权办理寄件业务！";

    @Override
    @AllowedRoles(value = {USER, OPERATOR}, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendQuote> sendOrdersQuotePost(SendQuoteRequest sendQuoteRequest) {
        return ResponseEntity.ok(orders.quote(sendQuoteRequest));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendOrder> sendOrdersPost(SendRequest sendRequest) {
        return ResponseEntity.status(201).body(orders.create(sendRequest, currentUser()));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendPage> sendOrdersGet(Integer status, Integer page, Integer pageSize) {
        return ResponseEntity.ok(orders.list(status, page, pageSize, currentUser()));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<SendOrder> sendOrdersOrderIdGet(String orderId) {
        return ResponseEntity.ok(orders.detail(orderId, currentUser()));
    }

    @Override
    @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = SEND_DENIED)
    public ResponseEntity<List<SendAddress>> sendOrdersAddressesGet(String keyword) {
        return ResponseEntity.ok(orders.addresses(keyword, currentUser()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = SEND_STATS_FORBIDDEN, deniedMessage = "当前账户无权查看本站寄件统计！")
    public ResponseEntity<SendStats> sendOrdersStatisticsGet(LocalDate orderDate) {
        return ResponseEntity.ok(orders.statistics(orderDate));
    }

    private static String currentUser() {
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class})
    ResponseEntity<Body> failed(Exception ex, HttpServletRequest request) {
        LoggerFactory.getLogger(getClass()).error("寄件业务提交失败", ex);
        if (request.getRequestURI().endsWith("/quote")) {
            return ResponseEntity.status(500).body(new Body(ORDER_CREATE_FAILED, "下单失败，请重试！"));
        }
        return ResponseEntity.status(500).body(new Body(ORDER_CREATE_FAILED, "下单失败，请重试！"));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        if (ex instanceof BindException binding && binding.getFieldError() != null
                && "estimatedWeight".equals(binding.getFieldError().getField())) {
            return ResponseEntity.badRequest().body(new Body(INVALID_WEIGHT, "请填写大于零且最多三位小数的重量！"));
        }
        String path = request.getRequestURI();
        if (path.endsWith("/statistics") || (path.endsWith("/addresses"))
                || (path.endsWith("/send-orders") && "GET".equals(request.getMethod()))) {
            return ResponseEntity.badRequest().body(new Body(INVALID_QUERY, "请核对筛选条件和分页参数！"));
        }
        return ResponseEntity.badRequest().body(new Body(INCOMPLETE_RECEIVER, "请完整填写收件人信息及物品类型！"));
    }
}
