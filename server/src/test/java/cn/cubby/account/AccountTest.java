package cn.cubby.account;

import cn.cubby.AcceptanceTest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.account.BusinessNotices.OrderEvent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class AccountTest extends AcceptanceTest {
    @Autowired TransactionTemplate transactions;
    @Autowired BusinessNotices notices;
    static final String MOBILE = "13800000001";

    @BeforeEach void shelf() {
        db.update("INSERT INTO shelf_location(shelf_no,layer_no) VALUES ('01',2)");
    }

    private void parcels(int count) {
        db.update("""
                INSERT INTO parcel(parcel_id,carrier_name,waybill_no,recipient_mobile,shelf_no,layer_no,packaging_status,
                    pickup_suffix,inbound_time,keep_hours,expire_time,remind_time,inbound_oper_id,shelved_time,is_occupying)
                SELECT 'P'||i,'EMS','seed-'||i,?,'01',2,0,lpad(i::text,4,'0'),'2026-06-01',72,'2026-06-04',
                    '2026-06-02','OP01','2026-06-01',true FROM generate_series(1,?) i
                """,MOBILE,count);
    }

    private void orders(int count) {
        db.update("""
                INSERT INTO send_order(order_id,sender_id,carrier_name,item_type,sender_name,sender_mobile,
                    receiver_name,receiver_mobile,receiver_address,send_code,order_time,arrival_limit_hours,arrival_deadline)
                SELECT 'O'||i,user_id,'EMS','文件','李明',mobile,'林','13800000003','上海','S'||i,
                    '2026-05-31',24,'2026-06-01' FROM user_account CROSS JOIN generate_series(1,?) i WHERE mobile=?
                """,count,MOBILE);
    }

    private int count(String from) { return db.queryForObject("SELECT count(*) FROM " + from,Integer.class); }
    private String user() { return db.queryForObject("SELECT user_id FROM user_account WHERE mobile=?",String.class,MOBILE); }

    @Test @DisplayName("TC-J01-02 换绑验证原账户，历史包裹、订单和消息保留原归属")
    void rebind() throws Exception {
        String token = register(MOBILE);
        String other = register("13800000002");
        orders(1);
        parcels(1);
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false,recipient_id=?",user());
        db.update("INSERT INTO notice_message(event_key,recipient_id,title,content) VALUES ('M',?,'消息','正文')",user());
        var first = user();
        advance(60);
        submit("verification-codes",Map.of("mobile","13800000003","purpose","REBIND"),null,401);
        for (var number : List.of("13800000002","13800000003")) {
            submit("verification-codes",Map.of("mobile",number,"purpose","REBIND"),token,200);
            var body = json.writeValueAsBytes(Map.of("mobile",number,"code",lastSms.get()));
            request(put("/api/me/mobile").contentType("application/json").content(body),other,400);
            request(put("/api/me/mobile").contentType("application/json").content(body),token,number.endsWith("2") ? 409 : 200);
        }
        var me = request(get("/api/me"),token,200);
        assertThat(me.path("userId").asText()).isEqualTo(first);
        assertThat(me.path("mobile").asText()).isEqualTo("13800000003");
        request(get("/api/me/parcels/P1"),token,200);
        assertThat(request(get("/api/me/notices"),token,200).path("total").asInt()).isOne();
        assertThat(db.queryForObject("SELECT sender_mobile FROM send_order WHERE sender_id=?",String.class,first)).isEqualTo(MOBILE);
    }

    @Test @DisplayName("TC-J01-03 在库关联、定向认领与上架消息去重")
    void claim() throws Exception {
        parcels(4);
        db.update("UPDATE parcel SET shelved_time=null,is_occupying=false WHERE parcel_id='P2'");
        db.update("UPDATE parcel SET parcel_status=3,is_occupying=false,return_time='2026-06-05',return_reason=0 WHERE parcel_id='P3'");
        db.update("INSERT INTO user_account(user_id,mobile) VALUES ('U2','13800000002')");
        db.update("UPDATE parcel SET recipient_id='U2' WHERE parcel_id='P4'");
        var token = register(MOBILE);
        assertThat(db.queryForList("SELECT parcel_id FROM parcel WHERE recipient_id=? ORDER BY parcel_id",String.class,user()))
                .containsExactly("P1","P2");
        assertThat(db.queryForObject("SELECT content FROM notice_message",String.class)).contains("01-2-0001","货架");
        db.update("UPDATE parcel SET parcel_id='P5',waybill_no='P5',pickup_suffix='0005',recipient_id=null WHERE parcel_id='P2'");
        db.update("UPDATE parcel SET shelved_time=inbound_time,is_occupying=true WHERE parcel_id='P5'");
        assertThat(request(post("/api/me/parcels/P5/claim"),token,200).path("noticeCount").asInt()).isOne();
        for (int n=3;n<=5;n++) request(post("/api/me/parcels/P"+n+"/claim"),token,409);
        assertThat(count("notice_message")).isEqualTo(2);
        verify(sms).send(anyString(),anyString());
    }

    @Test @DisplayName("TC-J01-04 补写失败回滚，验码已消费后两个注册请求竞争同一号码")
    void conflict() throws Exception {
        parcels(1);
        db.execute("ALTER TABLE notice_message ADD CONSTRAINT fail_notice CHECK(false) NOT VALID");
        try {
            submit("accounts",Map.of("mobile",MOBILE,"code",code(MOBILE,"REGISTER")),null,500);
            assertThat(count("user_account")+count("notice_message")+count("parcel WHERE recipient_id IS NOT NULL")).isZero();
        } finally { db.execute("ALTER TABLE notice_message DROP CONSTRAINT fail_notice"); }
        advance(60);
        var body = Map.of("mobile",MOBILE,"code",code(MOBILE,"REGISTER"));
        try (var pool = Executors.newFixedThreadPool(2)) {
            // 独占账户表，等第一笔独立验码提交，再启动第二笔。释放锁后只能写入一个账户。
            var calls = new ArrayList<Future<Integer>>();
            try (var lock = db.getDataSource().getConnection()) {
                lock.setAutoCommit(false);
                lock.createStatement().execute("LOCK TABLE user_account IN SHARE MODE");
                for (int i=0;i<2;i++) {
                    if (i==1) { advance(120); body = Map.of("mobile",MOBILE,"code",code(MOBILE,"REGISTER")); }
                    var payload = json.writeValueAsBytes(body);
                    calls.add(pool.submit(() -> mvc.perform(post("/api/accounts").contentType("application/json")
                            .content(payload)).andReturn().getResponse().getStatus()));
                    for (int j=0;j<150 && count("verification_code WHERE consumed_time IS NOT NULL")==0;j++) Thread.sleep(20);
                    assertThat(count("verification_code WHERE consumed_time IS NOT NULL")).isOne();
                }
                lock.commit();
            }
            assertThat(List.of(calls.getFirst().get(),calls.getLast().get())).containsExactlyInAnyOrder(201,409);
        }
        assertThat(count("user_account")).isOne();
        assertThat(db.queryForObject("SELECT recipient_id FROM notice_message",String.class)).isEqualTo(user());
        assertThat(db.queryForObject("SELECT recipient_id FROM parcel",String.class)).isEqualTo(user());
    }

    @Test @DisplayName("TC-J01-06 再登录补关联并跳过调查与拒收件")
    void backfill() throws Exception {
        db.update("INSERT INTO user_account(mobile) VALUES (?)",MOBILE);
        parcels(5);
        db.update("INSERT INTO refusal_request(parcel_id,requested_time,request_source) VALUES ('P2','2026-06-01',0)");
        db.update("UPDATE parcel SET exception_type=0,exception_status=CASE WHEN parcel_id='P3' THEN 0 ELSE 1 END,exception_record='调查' WHERE parcel_id IN ('P3','P4')");
        db.update("UPDATE parcel SET is_occupying=false WHERE parcel_id='P5'");
        var result = submit("sessions",Map.of("mobile",MOBILE,"code",code(MOBILE,"LOGIN")),null,200);
        assertThat(result.path("linkedCount").asInt()).isEqualTo(5);
        assertThat(result.path("noticeCount").asInt()).isEqualTo(2);
        assertThat(db.queryForObject("SELECT content FROM notice_message WHERE parcel_id='P5'",String.class)).contains("超期区","0005");
        db.update("UPDATE refusal_request SET withdrawn_time=requested_time");
        db.update("UPDATE parcel SET exception_status=2 WHERE parcel_id='P3'");
        advance(60);
        submit("sessions",Map.of("mobile",MOBILE,"code",code(MOBILE,"LOGIN")),null,200);
        assertThat(count("notice_message")).isEqualTo(4);
        assertThat(count("notice_message WHERE parcel_id='P4'")).isZero();
        verify(sms,times(2)).send(anyString(),anyString());
    }

    @Test @DisplayName("TC-J03-01 账户统计、脱敏与代取人隔离")
    void privacy() throws Exception {
        var token = register(MOBILE);
        var proxy = register("13800000002");
        parcels(3);
        orders(3);
        db.update("UPDATE parcel SET recipient_id=?",user());
        db.update("UPDATE parcel SET shelved_time=null,is_occupying=false WHERE parcel_id='P2'");
        db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id='P3'");
        db.update("""
                INSERT INTO pickup_record(parcel_id,pickup_method,picker_id,picker_relation,oper_id,register_time)
                SELECT 'P3',3,user_id,1,'OP01','2026-06-01' FROM user_account WHERE mobile='13800000002'
                """);
        String staff = operator();
        var row = request(get("/api/accounts?mobile="+MOBILE),staff,200).at("/items/0");
        assertThat(row.path("maskedMobile").asText()).isEqualTo("138****0001");
        assertThat(row.path("inStock").asInt()).isEqualTo(2);
        assertThat(row.path("orders").asInt()).isEqualTo(3);
        assertThat(request(get("/api/me/parcels"),token,200).path("total").asInt()).isOne();
        var pickup = request(get("/api/me/pickups"),proxy,200).at("/items/0");
        assertThat(pickup.hasNonNull("parcel")).isFalse();
        assertThat(pickup.path("pickerRelation").asInt()).isOne();
        request(get("/api/me/parcels/P3"),proxy,404);
        request(get("/api/send-orders/O1/tracking"),proxy,404);
        request(get("/api/accounts"),proxy,403);
        var csv = mvc.perform(get("/api/accounts/export").header("Authorization","Bearer "+staff)).andReturn().getResponse();
        assertThat(csv.getContentAsString(java.nio.charset.StandardCharsets.UTF_8)).contains("138****0001").doesNotContain(MOBILE);
    }

    @Test @DisplayName("TC-J03-02 到件分页、全量导出数据及全站统计")
    void pages() throws Exception {
        parcels(129);
        db.update("UPDATE parcel SET carrier_name='顺丰速运' WHERE parcel_id='P128'");
        db.update("UPDATE parcel SET inbound_time='2026-05-31',expire_time='2026-06-03' WHERE parcel_id='P129'");
        String staff = operator();
        String path = "/api/parcels?inboundDate=2026-06-01&carrierName=EMS&page=";
        Set<String> all = new HashSet<>();
        for (int i=1;i<=7;i++) {
            var result = request(get(path+i),staff,200);
            assertThat(result.path("total").asInt()).isEqualTo(127);
            assertThat(result.at("/statistics/inboundToday").asInt()).isEqualTo(128);
            assertThat(result.at("/statistics/inStock").asInt()).isEqualTo(129);
            assertThat(result.path("items").size()).isEqualTo(i==7 ? 7 : 20);
            result.path("items").forEach(item -> all.add(item.path("parcelId").asText()));
        }
        assertThat(all).hasSize(127);
        request(get(path+0),staff,400);
    }

    @Test @DisplayName("TC-J04-01 Bug #37 未读列表缩减后原页为空，总数能直接定位新末页")
    void shrinkingPage() throws Exception {
        var token = register(MOBILE);
        db.update("""
                INSERT INTO notice_message(recipient_id,event_key,title,content,created_time)
                SELECT ?,'demo-'||i,'通知','内容','2026-06-01' FROM generate_series(1,41) i
                """,user());
        String path = "/api/me/notices?unreadOnly=true&pageSize=10&page=";
        assertThat(request(get(path+5),token,200).path("items").size()).isOne();
        db.update("UPDATE notice_message SET read_time=created_time WHERE split_part(event_key,'-',2)::int>12");
        var old = request(get(path+5),token,200);
        assertThat(old.path("items").size()).isZero();
        assertThat(old.path("total").asInt()).isEqualTo(12);
        assertThat(request(get(path+2),token,200).path("items").size()).isEqualTo(2);
    }

    @Test @DisplayName("TC-J04-01 消息隔离、同秒倒序与首次已读")
    void messages() throws Exception {
        var a = register(MOBILE);
        var b = register("13800000002");
        var c = register("13800000003");
        for (int i=11;i<=13;i++) db.update("""
                INSERT INTO notice_message(message_id,recipient_id,event_key,title,content,created_time) OVERRIDING SYSTEM VALUE
                SELECT ?,user_id,?,'取件','01-2-0001 货架','2026-06-01' FROM user_account WHERE mobile=?
                """,i,"M"+i,i==13 ? "13800000002":MOBILE);
        String url = "/api/me/notices?unreadOnly=true";
        assertThat(request(get(url),a,200).at("/items/0/messageId").asInt()).isEqualTo(12);
        advance(60);
        var read = request(post("/api/me/notices/12/read"),a,200);
        advance(120);
        assertThat(request(post("/api/me/notices/12/read"),a,200)).isEqualTo(read);
        assertThat(request(get(url),a,200).path("total").asInt()).isOne();
        request(post("/api/me/notices/13/read"),a,404);
        assertThat(request(get(url),b,200).path("total").asInt()).isOne();
        assertThat(request(get(url),c,200).path("total").asInt()).isZero();
    }

    @Test @DisplayName("TC-J04-02 上架失败短信、揽收超时及取消异常均不重发")
    void delivery() throws Exception {
        var staff = operator();
        register(MOBILE);
        orders(2);
        parcels(1);
        db.update("UPDATE parcel SET recipient_id=?,shelved_time=null,is_occupying=false",user());
        db.update("""
                UPDATE send_order SET order_status=1,arrival_time=order_time,identity_result=1,inspection_result=1,
                actual_weight=1,actual_fee=10,pay_time=order_time,waybill_no='EMS1' WHERE order_id='O1'
                """);
        db.update("UPDATE send_order SET order_status=3,cancel_reason=1 WHERE order_id='O2'");
        reset(sms);
        when(sms.send(anyString(),anyString())).thenReturn(false).thenAnswer(call -> {
            Thread.sleep(2000); return true;
        }).thenThrow(new IllegalStateException());
        for (int i=0;i<2;i++) submit("parcels/P1/shelving",Map.of("actualShelfNo","01","actualLayerNo",2),staff,200);
        for (int i=0;i<2;i++) {
            var receipt = submit("send-orders/O1/collection",Map.of("carrierName","EMS","waybillNo","EMS1",
                    "received",true),staff,200);
            assertThat(receipt.path("repeated").asBoolean()).isEqualTo(i==1);
        }
        assertThat(count("send_order WHERE order_id='O1' AND order_status=2")).isOne();
        for (int i=0;i<2;i++) transactions.executeWithoutResult(tx -> notices.order("O2",SEND_TIMEOUT_CANCELLED));
        assertThat(count("notice_message")).isEqualTo(3);
        verify(sms,times(3)).send(eq(MOBILE),anyString());
    }

    @Test @DisplayName("TC-J05-01 同名建档、错误口令与成功交班")
    void change() throws Exception {
        var staff = operator();
        parcels(1);
        submit("operators",Map.of("operName"," "),staff,400);
        var created = submit("operators",Map.of("operName"," 值班员 "),staff,201);
        String id = created.path("operId").asText();
        String password = created.path("initialCredential").asText();
        assertThat(request(get("/api/operators"),staff,200).toString()).doesNotContain(password);
        assertThat(db.queryForObject("SELECT password_hash FROM operator_credential WHERE oper_id=?",String.class,id))
                .startsWith("$2").isNotEqualTo(password);
        submit("operator-sessions/switch",Map.of("operId",id,"credential","wrong"),staff,401);
        var next = submit("operator-sessions/switch",Map.of("operId",id,"credential",password),staff,200);
        request(get("/api/operators"),staff,401);
        request(get("/api/operators"),next.path("accessToken").asText(),200);
        assertThat(count("auth_session WHERE workstation_id='W1' AND revoked_time IS NULL")).isOne();
        assertThat(db.queryForObject("SELECT inbound_oper_id FROM parcel",String.class)).isEqualTo("OP01");
        assertThat(next.at("/operator/operId").asText()).isEqualTo(id);
        var receipt = submit("parcels",Map.of("waybillNo","TEST-J05-2","carrierName","EMS","recipientMobile",MOBILE,
                "shelfNo","01","layerNo",2,"packagingStatus",0),next.path("accessToken").asText(),201);
        assertThat(receipt.at("/parcel/inboundOperId").asText()).isEqualTo(id);
        assertThat(db.queryForObject("SELECT inbound_oper_id FROM parcel WHERE parcel_id='P1'",String.class)).isEqualTo("OP01");
    }

    @Test @DisplayName("TC-J03-01 本人反馈仅显示自己的材料和公开结论")
    void feedback() throws Exception {
        var token = register(MOBILE);
        var other = register("13800000002");
        parcels(1);
        db.update("UPDATE parcel SET recipient_id=?,exception_type=0,exception_status=3,exception_record='内部',responsible_party='值班员'",user());
        db.update("""
                INSERT INTO exception_event(parcel_id,event_time,source,action,user_id,oper_id,exception_type,text,pending,handling)
                VALUES ('P1','2026-06-01','USER','REPORT',?,null,0,'本人材料','NONE',null),
                       ('P1','2026-06-01','STAFF','INVESTIGATE',null,'OP01',0,'内部经过','NONE',null),
                       ('P1','2026-06-01','STAFF','CLOSE',null,'OP01',0,'公开结论','NONE','ONLY')
                """,user());
        var result = request(get("/api/me/feedbacks"),token,200);
        assertThat(result.path("total").asInt()).isOne();
        assertThat(result.toString()).contains("本人材料","公开结论").doesNotContain("内部","值班员","responsibleParty");
        assertThat(request(get("/api/me/feedbacks"),other,200).path("total").asInt()).isZero();
    }
}
