package cn.cubby.account;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PickupNotices {
    private final JdbcTemplate db;
    private final Clock clock;

    public PickupNotices(JdbcTemplate db, Clock clock) {
        this.db = db;
        this.clock = clock;
    }

    public static String text(String code, String shelf, int layer, boolean occupying) {
        return "取件码：" + code + "，当前位置：" + (occupying ? shelf + " 号货架第 " + layer + " 层" : "超期区");
    }

    /** 调用者已锁定包裹。首次上架和事后绑定共用相同事件键。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean record(String parcelId, String userId, String content) {
        String key = "PICKUP_READY:" + parcelId;
        int count = db.update("""
                INSERT INTO notice_message(event_key, recipient_id, parcel_id, title, content, created_time)
                VALUES (?,?,?,'取件通知',?,?) ON CONFLICT (event_key) DO NOTHING
                """, key, userId, parcelId, content, LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS));
        if (count == 0 && db.queryForList("""
                SELECT message_id FROM notice_message WHERE event_key=? AND recipient_id=? AND parcel_id=?
                """, key, userId, parcelId).isEmpty()) throw new IllegalStateException("取件消息归属冲突");
        return count == 1;
    }

    int link(String mobile, String userId) {
        return db.update("""
                UPDATE parcel SET recipient_id=? WHERE parcel_id IN (
                  SELECT parcel_id FROM parcel WHERE recipient_mobile=? AND parcel_status=0 AND recipient_id IS NULL
                  ORDER BY parcel_id FOR UPDATE
                )
                """, userId, mobile);
    }

    int backfill(String userId) {
        var ids = db.queryForList("""
                SELECT parcel_id FROM parcel WHERE recipient_id=? AND parcel_status=0 AND shelved_time IS NOT NULL
                ORDER BY parcel_id FOR UPDATE
                """, String.class, userId);
        int count = 0;
        for (var id : ids) {
            var messages = db.query("""
                    SELECT pickup_code,shelf_no,layer_no,is_occupying FROM parcel p
                    WHERE parcel_id=? AND coalesce(exception_status,2) NOT IN (0,1)
                    AND NOT EXISTS (SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND withdrawn_time IS NULL)
                    """, (rs, n) -> text(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getBoolean(4)), id);
            if (!messages.isEmpty() && record(id, userId, messages.getFirst())) count++;
        }
        return count;
    }
}
