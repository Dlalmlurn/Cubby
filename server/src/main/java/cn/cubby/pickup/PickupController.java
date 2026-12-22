package cn.cubby.pickup;

import cn.cubby.api.BApi;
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
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.AllowedRoles.Role.DEVICE;
import static cn.cubby.common.AllowedRoles.Role.OPERATOR;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class PickupController implements BApi {
    private static final String FORBIDDEN_MESSAGE = "当前账户或终端无权办理此项业务！";

    private final PickupService pickup;
    private final PickupLedgerService ledger;

    PickupController(PickupService pickup, PickupLedgerService ledger) {
        this.pickup = pickup;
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

    /** 自助机用设备编号，柜台用本次上岗会话标识。 */
    private PickupService.Actor actor() {
        var auth = (JwtAuthenticationToken) SecurityContextHolder.getContext().getAuthentication();
        boolean device = auth.getAuthorities().stream()
                .anyMatch(a -> ("ROLE_" + DEVICE.name()).equals(a.getAuthority()));
        return new PickupService.Actor(device, auth.getName(),
                device ? auth.getName() : auth.getToken().getClaimAsString("sid"));
    }

    @Override
    @AllowedRoles(value = {DEVICE, OPERATOR}, deniedCode = PICKUP_FORBIDDEN, deniedMessage = FORBIDDEN_MESSAGE)
    public ResponseEntity<PickupTarget> pickupLookupPost(PickupLookup pickupLookup) {
        return ResponseEntity.ok(pickup.lookup(pickupLookup, actor()));
    }

    @Override
    @AllowedRoles(value = {DEVICE, OPERATOR}, deniedCode = PICKUP_FORBIDDEN, deniedMessage = FORBIDDEN_MESSAGE)
    public ResponseEntity<String> parcelsParcelIdPickupPhotoPost(String parcelId, MultipartFile photo) {
        // 引用仅含 URL 安全字符，直接作为 JSON 字符串返回，供三端反序列化。
        String ref = pickup.storePhoto(parcelId, actor(), photo);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).body("\"" + ref + "\"");
    }

    @Override
    @AllowedRoles(value = {DEVICE, OPERATOR}, deniedCode = PICKUP_FORBIDDEN, deniedMessage = FORBIDDEN_MESSAGE)
    public ResponseEntity<PickupReceipt> pickupsPost(Pickup pickupInput) {
        var result = pickup.submit(pickupInput, actor());
        return ResponseEntity.status(result.first() ? 201 : 200).body(result.receipt());
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = PICKUP_FORBIDDEN, deniedMessage = FORBIDDEN_MESSAGE)
    public ResponseEntity<PickupLedger> pickupsGet(LocalDate date, String waybillNo, String pickupCode,
            InboundCarrier carrierName, Integer method, Integer relation, Integer page, Integer pageSize) {
        return ResponseEntity.ok(ledger.list(date, waybillNo, pickupCode, carrierName, method, relation,
                page == null ? 1 : page, pageSize == null ? 20 : pageSize));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = PICKUP_FORBIDDEN, deniedMessage = FORBIDDEN_MESSAGE)
    public ResponseEntity<PickupRow> parcelsParcelIdPickupGet(String parcelId) {
        return ResponseEntity.ok(ledger.detail(parcelId));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class, MultipartException.class,
            HandlerMethodValidationException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        String uri = request.getRequestURI();
        Body body;
        if (uri.endsWith("/pickup-lookup")) body = new Body(INVALID_LOOKUP, "请重扫取件码或到柜台核对运单！");
        else if (uri.contains("/pickup-photo")) body = new Body(INVALID_PHOTO, "出库照片未保存，请重新拍摄并上传！");
        else if (uri.endsWith("/pickups") && "POST".equals(request.getMethod()))
            body = new Body(INVALID_PICKUP, "出库资料不完整，请重新核验！");
        else if (uri.endsWith("/pickups")) body = new Body(INVALID_QUERY, "请核对筛选条件和分页参数！");
        else body = new Body(INVALID_INPUT, "请核对操作和输入条件！");
        return ResponseEntity.badRequest().body(body);
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Body> commitFailure(Exception error) {
        LoggerFactory.getLogger(getClass()).error("出库提交失败", error);
        return ResponseEntity.internalServerError().body(new Body(PICKUP_FAILED, "出库登记失败，请重试！"));
    }
}
