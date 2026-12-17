package cn.cubby.exception;

import cn.cubby.api.model.Investigation;
import cn.cubby.common.BusinessException;
import java.time.*;
import java.util.*;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import static cn.cubby.common.ErrorCode.FLOW_FAILED;

@Service
public class ParcelFlow {
    /** B02 在当前事务内完成方式 3 登记、释放库位和出库通知。 */
    public interface Pickup {
        void supplement(String parcelId, String operator, String picker, Integer relation, boolean lost, String basis);
        ResponseEntity<Resource> photo(String parcelId, String ref);
    }

    /** I02 复核退件资格并在当前事务内完成交接登记。 */
    public interface Returns {
        void handover(String parcelId, String operator, int reason, String carrier, LocalDateTime time);
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final Optional<Pickup> pickup;
    private final Optional<Returns> returns;

    ParcelFlow(JdbcTemplate db, Clock clock, Optional<Pickup> pickup, Optional<Returns> returns) {
        this.db = db;
        this.clock = clock;
        this.pickup = pickup;
        this.returns = returns;
    }

    static BusinessException failed() {
        return new BusinessException(409,FLOW_FAILED,"未能登记处理结果，请复核流转方式和凭据！");
    }

    void apply(String id, String operator, Investigation input) {
        if ("ONLY".equals(input.getHandling())) return;
        var p = db.queryForMap("SELECT * FROM parcel WHERE parcel_id=?",id);
        if (((Number)p.get("parcel_status")).intValue()!=0 ||
                !db.queryForList("SELECT 1 FROM pickup_record WHERE parcel_id=?",id).isEmpty()) throw failed();
        try {
            switch (Objects.toString(input.getHandling(),"")) {
                case "SUPPLEMENT", "LOST" -> {
                    boolean lost = "LOST".equals(input.getHandling());
                    String mobile = Objects.toString(input.getPickerMobile(),"").strip().replaceFirst("^[+]86","");
                    Integer relation = input.getPickerRelation();
                    String picker = null;
                    if (lost) {
                        if (input.getExceptionStatus()!=3 || !mobile.isEmpty() || relation!=null) throw failed();
                    } else {
                        if (!Boolean.TRUE.equals(input.getPickupConfirmed()) || p.get("shelved_time")==null) throw failed();
                        if (!mobile.isEmpty()) {
                            picker = db.queryForList("SELECT user_id FROM user_account WHERE mobile=?",String.class,mobile)
                                    .stream().findFirst().orElseThrow(ParcelFlow::failed);
                            int expected = picker.equals(p.get("recipient_id")) ? 0 : 1;
                            if (relation!=null && relation!=expected) throw failed();
                            relation = expected;
                        } else if (relation!=null) throw failed();
                    }
                    pickup.orElseThrow(ParcelFlow::failed).supplement(id,operator,picker,relation,lost,input.getText().strip());
                    if (db.queryForList("""
                            SELECT 1 FROM pickup_record JOIN parcel USING(parcel_id) WHERE parcel_id=? AND pickup_method=3
                            AND oper_id=? AND picker_id IS NOT DISTINCT FROM ? AND picker_relation IS NOT DISTINCT FROM ?
                            AND parcel_status=2 AND NOT is_occupying
                            """,id,operator,picker,relation).isEmpty()) throw failed();
                }
                case "RETURN" -> {
                    if (!Boolean.TRUE.equals(input.getHandedOver()) || input.getReturnTime()==null ||
                            !p.get("carrier_name").equals(input.getCarrierName()) || input.getReturnReason()==null) throw failed();
                    String raw = input.getReturnTime();
                    LocalDateTime time;
                    try { time = OffsetDateTime.parse(raw).atZoneSameInstant(clock.getZone()).toLocalDateTime(); }
                    catch (DateTimeException ex) { time = LocalDateTime.parse(raw); }
                    time = time.withNano(0);
                    int reason = input.getReturnReason();
                    if (reason<0 || reason>1 || time.isAfter(LocalDateTime.now(clock)) ||
                            time.isBefore(((java.sql.Timestamp)p.get("inbound_time")).toLocalDateTime())) throw failed();
                    returns.orElseThrow(ParcelFlow::failed).handover(id,operator,reason,input.getCarrierName(),time);
                    if (db.queryForList("""
                            SELECT 1 FROM parcel WHERE parcel_id=? AND parcel_status=3 AND return_reason=?
                            AND return_time=? AND NOT is_occupying
                            """,id,reason,time).isEmpty()) throw failed();
                }
                default -> throw failed();
            }
        } catch (BusinessException | DateTimeException e) { throw failed(); }
    }
}
