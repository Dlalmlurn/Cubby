package cn.cubby.retention;

import cn.cubby.api.CApi;
import cn.cubby.api.model.OutboundConfirm;
import cn.cubby.api.model.OverdueMove;
import cn.cubby.api.model.PickupReview;
import cn.cubby.api.model.RetentionLedger;
import cn.cubby.api.model.RetentionSmsResult;
import cn.cubby.api.model.ReviewResult;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import cn.cubby.common.BusinessException;
import cn.cubby.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonMappingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class RetentionController implements CApi {
    private static final Logger log = LoggerFactory.getLogger(RetentionController.class);

    private final RetentionReminder reminder;
    private final OverdueMoves moves;
    private final SupplementalPickup pickup;
    private final RetentionLedgerService ledger;

    RetentionController(RetentionReminder reminder, OverdueMoves moves, SupplementalPickup pickup,
                        RetentionLedgerService ledger) {
        this.reminder = reminder;
        this.moves = moves;
        this.pickup = pickup;
        this.ledger = ledger;
    }

    private static String actor() {
        return SecurityContextHolder.getContext().getAuthentication().getName();
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = RETENTION_FORBIDDEN,
            deniedMessage = "当前账户无权办理滞留或补登业务！")
    public ResponseEntity<RetentionLedger> retentionParcelsGet(String category, String shelfNo, LocalDate inboundDate,
                                                               Boolean exportCsv, Integer page, Integer pageSize) {
        try {
            if (Boolean.TRUE.equals(exportCsv)) {
                ByteArrayResource body = ledger.export(category, shelfNo, inboundDate);
                ResponseEntity<?> response = ResponseEntity.ok()
                        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=retention.csv")
                        .body(body);
                @SuppressWarnings("unchecked")
                ResponseEntity<RetentionLedger> csv = (ResponseEntity<RetentionLedger>) response;
                return csv;
            }
            return ResponseEntity.ok(ledger.list(category, shelfNo, inboundDate, page, pageSize));
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            log.error("滞留清单查询失败", ex);
            throw new BusinessException(500, EXPORT_FAILED, "清单导出失败，请重试！");
        }
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = RETENTION_FORBIDDEN,
            deniedMessage = "当前账户无权办理滞留或补登业务！")
    public ResponseEntity<RetentionSmsResult> parcelsParcelIdRetentionReminderPost(String parcelId) {
        return ResponseEntity.ok(reminder.remind(parcelId));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = RETENTION_FORBIDDEN,
            deniedMessage = "当前账户无权办理滞留或补登业务！")
    public ResponseEntity<OverdueMove> parcelsParcelIdOverdueMovePost(String parcelId, OutboundConfirm outboundConfirm) {
        return ResponseEntity.ok(moves.move(parcelId, outboundConfirm));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = RETENTION_FORBIDDEN,
            deniedMessage = "当前账户无权办理滞留或补登业务！")
    public ResponseEntity<ReviewResult> parcelsParcelIdSupplementalPickupPost(String parcelId,
                                                                               PickupReview pickupReview) {
        ReviewResult result = pickup.review(parcelId, pickupReview, actor());
        return ResponseEntity.status(result.getResult() == ReviewResult.ResultEnum.SUPPLEMENTED ? 201 : 200)
                .body(result);
    }

    private static ResponseEntity<Body> error(int status, ErrorCode code, String message) {
        return ResponseEntity.status(status).body(new Body(code, message));
    }

    private static String field(Exception ex) {
        if (ex instanceof BindException binding && binding.getFieldError() != null) {
            return binding.getFieldError().getField();
        }
        Throwable cause = ex.getCause();
        if (cause instanceof JsonMappingException mapping && !mapping.getPath().isEmpty()) {
            return mapping.getPath().getFirst().getFieldName();
        }
        return "";
    }

    @ExceptionHandler({BindException.class, HandlerMethodValidationException.class, ConstraintViolationException.class,
            TypeMismatchException.class, HttpMessageNotReadableException.class, ServletRequestBindingException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri.endsWith("/supplemental-pickup")) {
            String field = field(ex);
            if ("relation".equals(field)) return error(400, INVALID_RELATION, "请核对取件人和取件关系！");
            if ("pickerMobile".equals(field)) return error(400, INVALID_PICKER_MOBILE, "请核对取件手机号，未知时留空！");
            return error(400, INVALID_REVIEW, "请选择核实结果！");
        }
        if (uri.endsWith("/overdue-move")) {
            return error(400, INVALID_MOVE, "请核对超期时间并确认实物已移架！");
        }
        return error(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Body> failure(Exception ex, HttpServletRequest request) {
        log.error("滞留业务提交失败", ex);
        if (request.getRequestURI().endsWith("/retention/parcels")) {
            return error(500, EXPORT_FAILED, "清单导出失败，请重试！");
        }
        return error(500, RETENTION_FAILED, "提交失败，请重试！");
    }
}
