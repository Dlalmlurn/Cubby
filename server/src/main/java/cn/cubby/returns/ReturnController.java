package cn.cubby.returns;

import cn.cubby.api.IApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import cn.cubby.common.BusinessException;
import cn.cubby.common.ErrorCode;
import com.fasterxml.jackson.databind.JsonMappingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.beans.PropertyEditorSupport;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.HandlerMethodValidationException;

import static cn.cubby.common.AllowedRoles.Role.OPERATOR;
import static cn.cubby.common.AllowedRoles.Role.USER;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class ReturnController implements IApi {
    private static final String STAFF_MESSAGE = "仅工作人员可办理退件交接！";

    private final ReturnService service;
    private final ReturnLedgerService ledger;

    ReturnController(ReturnService service, ReturnLedgerService ledger) {
        this.service = service;
        this.ledger = ledger;
    }

    @InitBinder
    void carrier(WebDataBinder binder) {
        binder.registerCustomEditor(InboundCarrier.class, new PropertyEditorSupport() {
            @Override public void setAsText(String text) {
                InboundCarrier value = InboundCarrier.fromValue(text);
                if (value == null) throw new IllegalArgumentException("未知快递公司：" + text);
                setValue(value);
            }
        });
    }

    /** 普通账户用收件账户编号，工作人员用经办人编号。 */
    private ReturnService.Actor actor() {
        var auth = (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
        boolean staff = auth.getAuthorities().stream()
                .anyMatch(a -> ("ROLE_" + OPERATOR.name()).equals(a.getAuthority()));
        return new ReturnService.Actor(staff, auth.getName());
    }

    @Override
    @AllowedRoles(value = {USER, OPERATOR}, deniedCode = STAFF_ONLY, deniedMessage = STAFF_MESSAGE)
    public ResponseEntity<RefusalReceipt> parcelsParcelIdRefusalPost(String parcelId, RefusalInput refusalInput) {
        var outcome = service.refuse(parcelId, refusalInput, actor());
        return ResponseEntity.status(outcome.first() ? 201 : 200).body(outcome.receipt());
    }

    @Override
    @AllowedRoles(value = {USER, OPERATOR}, deniedCode = STAFF_ONLY, deniedMessage = STAFF_MESSAGE)
    public ResponseEntity<WithdrawalReceipt> parcelsParcelIdRefusalWithdrawalPost(String parcelId,
            WithdrawalInput withdrawalInput) {
        return ResponseEntity.ok(service.withdraw(parcelId, withdrawalInput, actor()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = STAFF_MESSAGE)
    public ResponseEntity<ReturnReceipt> parcelsParcelIdReturnPost(String parcelId, ReturnInput returnInput) {
        return ResponseEntity.ok(service.register(parcelId, returnInput, actor().id()));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = STAFF_MESSAGE)
    public ResponseEntity<ReturnRow> parcelsParcelIdReturnGet(String parcelId) {
        return ResponseEntity.ok(ledger.detail(parcelId));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = STAFF_MESSAGE)
    public ResponseEntity<ReturnLedger> returnsGet(String status, InboundCarrier carrierName, String waybillNo,
            Integer reason, LocalDate returnDate, Boolean exportCsv, Integer page, Integer pageSize) {
        try {
            if (Boolean.TRUE.equals(exportCsv)) {
                // 契约把清单和导出放在同一路径，导出时按运行期正文类型写 CSV。
                ByteArrayResource body = new ByteArrayResource(
                        ledger.export(status, carrierName, waybillNo, reason, returnDate));
                ResponseEntity<?> response = ResponseEntity.ok()
                        .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=returns.csv")
                        .body(body);
                @SuppressWarnings("unchecked")
                ResponseEntity<ReturnLedger> csv = (ResponseEntity<ReturnLedger>) response;
                return csv;
            }
            return ResponseEntity.ok(ledger.list(status, carrierName, waybillNo, reason, returnDate,
                    page == null ? 1 : page, pageSize == null ? 20 : pageSize));
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            LoggerFactory.getLogger(getClass()).error("退件台账查询失败", ex);
            throw new BusinessException(500, EXPORT_FAILED, "交接单生成或打印失败，请重试！");
        }
    }

    private static String field(Exception ex) {
        if (ex instanceof BindException binding && binding.getFieldError() != null)
            return binding.getFieldError().getField();
        Throwable cause = ex.getCause();
        if (cause instanceof JsonMappingException mapping && !mapping.getPath().isEmpty())
            return mapping.getPath().getFirst().getFieldName();
        return "";
    }

    @ExceptionHandler({BindException.class, HandlerMethodValidationException.class, ConstraintViolationException.class,
            TypeMismatchException.class, HttpMessageNotReadableException.class, ServletRequestBindingException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri.endsWith("/refusal-withdrawal")) {
            if ("requestId".equals(field(ex))) return error(400, INVALID_WITHDRAWAL, "无法撤回，请刷新包裹详情核对！");
            return error(400, INVALID_CONSENT, "请先核实收件人身份和本次办理意愿！");
        }
        if (uri.endsWith("/refusal")) return error(400, INVALID_CONSENT, "请先核实收件人身份和本次办理意愿！");
        if (uri.endsWith("/return") && "POST".equals(request.getMethod())) {
            return switch (field(ex)) {
                case "carrierName" -> error(400, CARRIER_MISMATCH, "承运商不符，请核对面单和交接单！");
                case "reason" -> error(400, INVALID_REASON, "请选择超期或拒收！");
                case "returnTime" -> error(400, INVALID_RETURN_TIME, "请核对签收单上的实际交接时间！");
                default -> error(400, HANDOVER_REQUIRED, "尚未完成实物交接，请保留待办！");
            };
        }
        return error(400, INVALID_QUERY, "请核对筛选条件和分页参数！");
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Body> failure(Exception ex, HttpServletRequest request) {
        LoggerFactory.getLogger(getClass()).error("退件业务处理失败", ex);
        if (request.getRequestURI().endsWith("/returns"))
            return error(500, EXPORT_FAILED, "交接单生成或打印失败，请重试！");
        return error(500, RETURN_FAILED, "提交失败，请重试！");
    }

    private static ResponseEntity<Body> error(int status, ErrorCode code, String message) {
        return ResponseEntity.status(status).body(new Body(code, message));
    }
}
