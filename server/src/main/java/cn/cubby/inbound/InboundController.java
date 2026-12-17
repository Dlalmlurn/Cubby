package cn.cubby.inbound;

import cn.cubby.api.AApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.ApiErrors.Body;
import com.fasterxml.jackson.databind.JsonMappingException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.beans.PropertyEditorSupport;
import java.time.LocalDate;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.core.io.Resource;
import org.springframework.dao.DataAccessException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.TransactionException;
import org.springframework.validation.BindException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.WebDataBinder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.AllowedRoles.Role.OPERATOR;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class InboundController implements AApi {
    private final ParcelLedger ledger;
    private final InboundService inbound;
    private final InboundPhotos photos;

    InboundController(ParcelLedger ledger, InboundService inbound, InboundPhotos photos) {
        this.ledger = ledger;
        this.inbound = inbound;
        this.photos = photos;
    }

    @InitBinder
    void carrier(WebDataBinder binder) {
        binder.registerCustomEditor(InboundCarrier.class, new PropertyEditorSupport() {
            @Override public void setAsText(String text) { setValue(InboundCarrier.fromValue(text)); }
        });
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<InboundPhotosPost201Response> inboundPhotosPost(MultipartFile photo) {
        return ResponseEntity.status(201).body(new InboundPhotosPost201Response(photos.store(photo)));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<Resource> parcelsParcelIdInboundPhotosPhotoRefGet(String parcelId, String photoRef) {
        return photos.read(parcelId, photoRef);
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<ParcelsPost201Response> parcelsPost(InboundRequest input) {
        String operator = SecurityContextHolder.getContext().getAuthentication().getName();
        return ResponseEntity.status(201).body(inbound.register(input,operator));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<ParcelsPickupSuffixGet200Response> parcelsPickupSuffixGet(String shelfNo, Integer layerNo) {
        return ResponseEntity.ok(new ParcelsPickupSuffixGet200Response(inbound.suffix(shelfNo,layerNo,false)));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<PickupLabel> parcelsParcelIdLabelGet(String id) {
        return ResponseEntity.ok(inbound.label(ledger.find(id,false)));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<ShelvingResult> parcelsParcelIdShelvingPost(String id, ParcelsParcelIdShelvingPostRequest actual) {
        return ResponseEntity.ok(inbound.shelve(id,actual));
    }

    @Override
    @AllowedRoles(value = OPERATOR, deniedCode = STAFF_ONLY, deniedMessage = "当前账户无权办理到件业务！")
    public ResponseEntity<InboundLedger> parcelsGet(String keyword, LocalDate date, InboundCarrier carrier, Integer page,
            Integer size, Boolean pending, String pickupCode) {
        return ResponseEntity.ok(ledger.list(keyword,date,carrier,page,size,pending,pickupCode));
    }

    @ExceptionHandler({DataAccessException.class, TransactionException.class, IllegalStateException.class})
    ResponseEntity<Body> commitFailure(Exception error) {
        LoggerFactory.getLogger(getClass()).error("入库提交失败",error);
        return ResponseEntity.internalServerError().body(new Body(COMMIT_FAILED,"提交失败，请重试！"));
    }

    @ExceptionHandler({BindException.class, ConstraintViolationException.class, TypeMismatchException.class,
            HttpMessageNotReadableException.class, ServletRequestBindingException.class, MultipartException.class})
    ResponseEntity<Body> invalid(Exception ex, HttpServletRequest request) {
        String field = "";
        if (ex instanceof BindException binding && binding.getFieldError() != null)
            field = binding.getFieldError().getField();
        if (ex.getCause() instanceof JsonMappingException mapping && !mapping.getPath().isEmpty())
            field = mapping.getPath().getFirst().getFieldName();
        if (request.getRequestURI().endsWith("/inbound-photos")) field = "photoRefs";
        if (request.getRequestURI().endsWith("/shelving")) field = "shelfNo";
        Body error = switch (field == null ? "" : field.split("\\[")[0]) {
            case "carrierName" -> new Body(INVALID_CARRIER,"请从列表中选择快递公司！");
            case "waybillNo" -> new Body(INVALID_WAYBILL,"请重新扫描快递单号！");
            case "recipientMobile" -> new Body(INVALID_MOBILE,"请输入 11 位数字的收件人手机号！");
            case "packagingStatus" -> new Body(INVALID_PACKAGING,"请选择外包装状况！");
            case "photoRefs" -> new Body(INVALID_PHOTO,"照片不可用，请重新上传！");
            case "shelfNo", "layerNo" -> new Body(LOCATION_REQUIRED,"请先选择货架号和层号！");
            default -> new Body(INVALID_QUERY,"请核对筛选条件和分页参数！");
        };
        return ResponseEntity.badRequest().body(error);
    }
}
