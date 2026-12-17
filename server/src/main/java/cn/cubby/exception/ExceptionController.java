package cn.cubby.exception;

import cn.cubby.api.FApi;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.AllowedRoles.Role.*;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class ExceptionController implements FApi {
    private final Investigations service;
    private final CaseLedger ledger;
    private final Evidence photos;

    ExceptionController(Investigations service, CaseLedger ledger, Evidence photos) {
        this.service = service;
        this.ledger = ledger;
        this.photos = photos;
    }

    private String actor() { return SecurityContextHolder.getContext().getAuthentication().getName(); }

    @Override
    @AllowedRoles(value=USER, deniedCode=FEEDBACK_FORBIDDEN, deniedMessage="当前账户无权提交反馈！")
    public ResponseEntity<ParcelsParcelIdExceptionsPost201Response> parcelsParcelIdExceptionsPost(String id, Feedback input) {
        return ResponseEntity.status(201).body(service.report(id,actor(),"USER",input));
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<ParcelsParcelIdExceptionsPost201Response> staffParcelsParcelIdExceptionsPost(String id, Feedback input) {
        return ResponseEntity.status(201).body(service.report(id,actor(),"STAFF",input));
    }

    @Override
    @AllowedRoles(value={USER,OPERATOR}, deniedCode=FEEDBACK_FORBIDDEN, deniedMessage="当前账户无权提交反馈！")
    public ResponseEntity<ParcelsParcelIdExceptionsPhotosPost200Response> parcelsParcelIdExceptionsPhotosPost(
            String id, MultipartFile file) {
        boolean student = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .anyMatch(role -> "ROLE_USER".equals(role.getAuthority()));
        String ref = photos.upload(id,actor(),student,file);
        return ResponseEntity.ok(new ParcelsParcelIdExceptionsPhotosPost200Response(ref));
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<Resource> parcelsParcelIdExceptionsPhotosPhotoRefGet(String id, String ref) {
        return photos.read(id,ref);
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<ExceptionCase> parcelsParcelIdExceptionsInvestigationsPost(String id, Investigation input) {
        return ResponseEntity.ok(service.process(id,actor(),input));
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<ExceptionCase> parcelsParcelIdExceptionsGet(String id) {
        return ResponseEntity.ok(ledger.detail(id));
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<ExceptionsGet200Response> exceptionsGet(Integer page, Integer size, String from, String to,
            String id, String waybill, Integer type, Integer status, String pending, Boolean todo) {
        return ResponseEntity.ok(ledger.list(page,size,new CaseLedger.Filter(from,to,id,waybill,type,status,pending,todo)));
    }

    @Override
    @AllowedRoles(value=OPERATOR, deniedCode=STAFF_ONLY, deniedMessage="仅工作人员可办理异常调查！")
    public ResponseEntity<Resource> exceptionsExportGet(String from, String to, String id, String waybill,
            Integer type, Integer status, String pending, Boolean todo) {
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=exceptions.csv")
                .body(ledger.export(new CaseLedger.Filter(from,to,id,waybill,type,status,pending,todo)));
    }
}
