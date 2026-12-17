package cn.cubby.exception;

import cn.cubby.AcceptanceTest;
import com.fasterxml.jackson.databind.JsonNode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class InvestigationTest extends AcceptanceTest {
    @TempDir static java.nio.file.Path dir;
    @DynamicPropertySource static void storage(DynamicPropertyRegistry registry) {
        registry.add("cubby.exception.photo-directory",dir::toString);
    }

    @MockitoBean ParcelFlow.Pickup pickup;
    @MockitoBean ParcelFlow.Returns returns;
    @Autowired Investigations service;
    @Autowired TransactionTemplate tx;
    String student,staff,user;
    static final String PATH = "parcels/P1/exceptions";

    @BeforeEach void seed() throws Exception {
        student = register("13800000001");
        staff = operator();
        user = db.queryForObject("SELECT user_id FROM user_account",String.class);
        db.update("INSERT INTO shelf_location VALUES ('01',2,1)");
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('U2','13800000002')");
        db.update("""
                INSERT INTO parcel(parcel_id,carrier_name,waybill_no,recipient_mobile,recipient_id,shelf_no,layer_no,
                    packaging_status,pickup_suffix,inbound_time,keep_hours,expire_time,remind_time,inbound_oper_id,
                    shelved_time,is_occupying)
                SELECT 'P'||i,'EMS','TEST-'||i,'13800000001',CASE WHEN i=2 THEN 'U2' ELSE ? END,'01',2,0,
                    lpad((i-1)::text,4,'0'),'2026-05-27',72,'2026-05-30','2026-05-28','OP01','2026-05-27',i=1
                FROM generate_series(1,3) i
                """,user);
    }

    int count(String table) { return db.queryForObject("SELECT count(*) FROM "+table,Integer.class); }
    int stock() { return db.queryForObject("SELECT stored_count FROM shelf_location",Integer.class); }
    JsonNode report(int type) throws Exception {
        return submit(PATH,Map.of("exceptionType",type,"description"," 原始材料 "),student,201);
    }
    JsonNode process(JsonNode last,String action,String text,int status,Map<String,Object> extra) throws Exception {
        var data = new HashMap<>(extra);
        data.put("lastEventId",last.path("eventId").asInt());
        data.put("action",action);
        data.put("text",text);
        return submit(PATH+"/investigations",data,staff,status);
    }
    JsonNode close(JsonNode last,String handling) throws Exception {
        return process(last,"CLOSE","公开结论",200,Map.of("handling",handling,"exceptionStatus",3));
    }
    JsonNode photo(String id,String token,boolean good) throws Exception {
        var out = new ByteArrayOutputStream();
        if (good) ImageIO.write(new BufferedImage(2,2,BufferedImage.TYPE_INT_RGB),"png",out);
        var image = new MockMultipartFile("file","pic.png","image/png",good ? out.toByteArray() : new byte[]{1});
        return request(multipart("/api/parcels/"+id+"/exceptions/photos").file(image),token,good ? 200:400);
    }

    @Test @DisplayName("TC-F01-01 归属、描述长度、照片解码和上传人校验")
    void ownership() throws Exception {
        for (String id : List.of("P2","P9")) assertThat(submit("parcels/"+id+"/exceptions",Map.of(),student,404)
                .path("code").asText()).isEqualTo("FEEDBACK_NOT_OWNED");
        for (String desc : List.of("  ","字".repeat(201)))
            assertThat(submit(PATH,Map.of("description",desc,"exceptionType",0),student,400).path("code").asText())
                    .isEqualTo("DESCRIPTION_INVALID");
        assertThat(photo("P1",student,false).path("code").asText()).isEqualTo("EVIDENCE_INVALID");
        var ref = photo("P1",staff,true).path("evidenceRef").asText();
        submit(PATH,Map.of("description","照片","exceptionType",2,"evidenceRefs",List.of(ref)),student,400);
        submit(PATH,Map.of("description","描述","exceptionType",3),student,400);
        submit("staff/"+PATH,Map.of(),student,403);
        assertThat(count("exception_event")).isZero();
        assertThat(stock()).isOne();
    }

    @Test @DisplayName("TC-F01-02 首次反馈、证据回查与处理中追加材料")
    void evidence() throws Exception {
        var ref = photo("P1",student,true).path("evidenceRef").asText();
        var first = submit(PATH,Map.of("description"," "+"字".repeat(200)+" ","exceptionType",2,
                "evidenceRefs",List.of(ref)),student,201);
        assertThat(first.path("result").asText()).isEqualTo("ACCEPTED");
        var detail = process(first,"INVESTIGATE","核实",200,Map.of());
        assertThat(detail.at("/events/0/text").asText()).hasSize(200);
        assertThat(detail.at("/events/0/evidenceRefs/0").asText()).isEqualTo(ref);
        String url = "/api/"+PATH+"/photos/"+ref;
        assertThat(mvc.perform(get(url).header("Authorization","Bearer "+staff)).andReturn().getResponse().getContentType())
                .isEqualTo("image/png");
        request(get(url),student,403);
        request(get(url.replace("P1","P2")),staff,404);
        var next = report(1);
        assertThat(next.path("result").asText()).isEqualTo("APPENDED");
        assertThat(next.path("exceptionStatus").asInt()).isOne();
        assertThat(count("inbound_photo")+count("pickup_record")).isZero();
        assertThat(stock()).isOne();
    }

    @Test @DisplayName("TC-F01-03 其他待分类与 C02 内部转入")
    void classify() throws Exception {
        var first = report(4);
        assertThat(first.path("result").asText()).isEqualTo("PENDING_CLASSIFY");
        assertThat(count("parcel WHERE exception_status IS NOT NULL")).isZero();
        process(first,"CLOSE","提前办结",409,Map.of("handling","ONLY","exceptionStatus",3));
        var result = process(first,"CLASSIFY","面单不符",200,Map.of("exceptionType",1));
        assertThat(result.path("exceptionType").asInt()).isOne();
        assertThat(db.queryForObject("SELECT exception_record FROM parcel WHERE parcel_id='P1'",String.class))
                .contains("原始材料","面单不符");
        tx.executeWithoutResult(s -> service.refer("P2","OP01","无交付凭证"));
        assertThat(count("exception_event WHERE source='CHECK' AND exception_type=3")).isOne();
        assertThat(count("pickup_record")).isZero();
    }

    @Test @DisplayName("TC-F02-01 同单多次到件、仅结案权限与公开通知")
    void only() throws Exception {
        db.update("UPDATE parcel SET parcel_status=3,return_reason=0,return_time='2026-05-31',waybill_no='TEST-1' WHERE parcel_id='P2'");
        db.update("INSERT INTO inbound_photo(parcel_id,photo_ref) VALUES ('P1','one'),('P2','two')");
        submit("staff/parcels/P2/exceptions",Map.of("exceptionType",2,"description","旧件"),staff,201);
        var first = report(2);
        assertThat(request(get("/api/exceptions?waybillNo=TEST-1"),staff,200).path("total").asInt()).isEqualTo(2);
        var detail = request(get("/api/"+PATH),staff,200);
        assertThat(detail.path("inboundPhotoRefs").toString()).contains("one").doesNotContain("two");
        assertThat(detail.path("photoState").asText()).isEqualTo("NO_PICKUP");
        assertThat(process(first,"CLOSE"," ",400,Map.of()).path("code").asText()).isEqualTo("CONCLUSION_REQUIRED");
        assertThat(close(first,"ONLY").path("result").asText()).isEqualTo("NOTIFIED");
        submit(PATH+"/investigations",Map.of(),student,403);
        assertThat(db.queryForObject("SELECT content FROM notice_message",String.class)).contains("P1","公开结论","在库");
        assertThat(stock()).isOne();
    }

    @Test @DisplayName("TC-F02-02 已找回后复核维持及更正类型重开")
    void review() throws Exception {
        process(report(0),"CLOSE","库内找回",200,Map.of("handling","ONLY","exceptionStatus",2));
        var next = report(1);
        assertThat(next.path("result").asText()).isEqualTo("PENDING_REVIEW");
        process(next,"UPHOLD","内部复核",200,Map.of());
        assertThat(count("notice_message WHERE content LIKE '%库内找回%'")).isEqualTo(2);
        var result = process(report(1),"REOPEN","核对面单",200,Map.of("exceptionType",1));
        assertThat(result.path("exceptionStatus").asInt()).isOne();
        assertThat(result.at("/events/5/previousType").asInt(-1)).isZero();
        assertThat(count("notice_message")).isEqualTo(2);
    }

    // 仅在测试内模拟 B02 已完成的数据库写入，验证 F02 的事务边界和回执校验。
    void pickupResult(boolean lost,String text) {
        doAnswer(inv -> {
            db.update("INSERT INTO pickup_record(parcel_id,pickup_method,oper_id) VALUES ('P1',3,'OP01')");
            db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='P1'");
            db.update("UPDATE shelf_location SET stored_count=stored_count-1");
            db.update("INSERT INTO notice_message(event_key,recipient_id,parcel_id,title,content) VALUES ('PICKED_UP:P1',?,'P1','出库',?)",
                    user,lost ? "确认丢失":"补登");
            return null;
        }).when(pickup).supplement("P1","OP01",null,null,lost,text);
    }

    @Test @DisplayName("TC-F02-03 补登结案失败回滚与重复提交")
    void supplement() throws Exception {
        var first = report(0);
        pickupResult(false,"漏扫");
        Map<String,Object> data = Map.of("handling","SUPPLEMENT","pickupConfirmed",true,"exceptionStatus",3,
                "responsibleParty","柜台漏扫与交班遗漏");
        db.execute("ALTER TABLE exception_event ADD CONSTRAINT reject_close CHECK(action<>'CLOSE') NOT VALID");
        try {
            process(first,"CLOSE","漏扫",500,data);
            assertThat(stock()).isOne();
            assertThat(count("notice_message")+count("pickup_record")).isZero();
        } finally { db.execute("ALTER TABLE exception_event DROP CONSTRAINT reject_close"); }
        var saved = process(first,"CLOSE","漏扫",200,data);
        assertThat(process(first,"CLOSE","漏扫",200,data)).isEqualTo(saved);
        assertThat(saved.path("photoState").asText()).isEqualTo("NO_PHOTO");
        assertThat(saved.path("responsibleParty").asText()).contains("柜台","交班");
        assertThat(count("notice_message")).isEqualTo(2);
        assertThat(count("pickup_record")).isOne();
        assertThat(stock()).isZero();
    }

    @Test @DisplayName("TC-F02-04 退件交接校验及工作人员登记不发反馈通知")
    void handover() throws Exception {
        var first = submit("staff/"+PATH,Map.of("exceptionType",3,"description","待核实"),staff,201);
        var data = new HashMap<String,Object>(Map.of("handling","RETURN","exceptionStatus",3,"returnReason",0,
                "carrierName","EMS","returnTime","2026-06-01T09:00:00+08:00","handedOver",false));
        process(first,"CLOSE","交接",409,data);
        verifyNoInteractions(returns);
        data.put("handedOver",true);
        doAnswer(inv -> {
            db.update("UPDATE parcel SET parcel_status=3,return_reason=0,return_time='2026-06-01 09:00',is_occupying=false WHERE parcel_id='P1'");
            db.update("UPDATE shelf_location SET stored_count=stored_count-1");
            return null;
        }).when(returns).handover("P1","OP01",0,"EMS",LocalDateTime.parse("2026-06-01T09:00"));
        for (int i=0;i<2;i++) assertThat(process(first,"CLOSE","交接",200,data).path("result").asText()).isEqualTo("CLOSED");
        assertThat(count("notice_message")+stock()).isZero();
    }

    @Test @DisplayName("TC-F02-05 上海时间、跨页统计与全量导出")
    void stats() throws Exception {
        advance(0);
        report(0);
        var extra = report(0);
        advance(7200);
        close(extra,"ONLY");
        submit("staff/parcels/P2/exceptions",Map.of("exceptionType",2,"description","破损"),staff,201);
        advance(50400);
        staff = operator();
        student = submit("sessions",Map.of("mobile","13800000001","code",code("13800000001","LOGIN")),null,200).path("accessToken").asText();
        submit("staff/parcels/P3/exceptions",Map.of("exceptionType",2,"description","次日"),staff,201);
        String filter = "?fromDate=2026-06-01&toDate=2026-06-01&todoOnly=false";
        String url = "/api/exceptions"+filter+"&pageSize=1";
        var page = request(get(url),staff,200);
        assertThat(page.path("total").asInt()).isEqualTo(2);
        assertThat(page.at("/items/0/parcelId").asText()).isEqualTo("P2");
        assertThat(page.path("successRate").asDouble()).isEqualTo(.5);
        assertThat(page.path("avgHours").asDouble()).isEqualTo(2);
        assertThat(request(get(url+"&page=2"),staff,200).at("/items/0/parcelId").asText()).isEqualTo("P1");
        var file = mvc.perform(get("/api/exceptions/export"+filter).header("Authorization","Bearer "+staff))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(file).contains("P1","P2").doesNotContain("P3");
        report(1);
        var revised = request(get(url),staff,200);
        assertThat(revised.path("avgHours").isNull()).isTrue();
        assertThat(revised.path("successRate").asDouble()).isZero();
        request(get("/api/exceptions?page=0"),staff,400);
    }

    @Test @DisplayName("TC-F02-06 确认丢失仅登记一次并保留 LOST 统计依据")
    void lost() throws Exception {
        var first = report(0);
        pickupResult(true,"公开结论");
        close(first,"LOST");
        close(first,"LOST");
        verify(pickup).supplement("P1","OP01",null,null,true,"公开结论");
        assertThat(count("exception_event WHERE handling='LOST'")).isOne();
        assertThat(count("parcel WHERE parcel_status=2 AND NOT is_occupying")).isOne();
        assertThat(stock()).isZero();
        assertThat(count("pickup_record WHERE picker_id IS NULL AND picker_relation IS NULL")).isOne();
        assertThat(count("notice_message WHERE content LIKE '%确认丢失%'")).isOne();
    }

    @Test @DisplayName("TC-F02-07 新材料阻止过期办结、分类更正保留原文")
    void stale() throws Exception {
        var first = report(1);
        var latest = report(4);
        assertThat(process(first,"CLOSE","旧结论",409,Map.of("handling","ONLY","exceptionStatus",3))
                .path("code").asText()).isEqualTo("STALE_EVENT");
        var result = process(latest,"CLASSIFY","照片核实",200,Map.of("exceptionType",2));
        assertThat(result.at("/events/2/previousType").asInt()).isOne();
        assertThat(result.path("exceptionType").asInt()).isEqualTo(2);
        assertThat(result.path("pending").asText()).isEqualTo("NONE");
        assertThat(count("notice_message")).isZero();
    }
}
