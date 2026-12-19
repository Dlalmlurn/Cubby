package cn.cubby.retention;

import cn.cubby.api.model.OutboundConfirm;
import cn.cubby.api.model.OverdueMove;
import cn.cubby.common.BusinessException;
import java.time.Clock;
import java.time.LocalDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** C01 超期移架：确认实物已搬离后释放原层占用，重复确认不再扣数。 */
@Service
class OverdueMoves {
    private static final Logger log = LoggerFactory.getLogger(OverdueMoves.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;

    OverdueMoves(JdbcTemplate db, TransactionTemplate tx, Clock clock) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
    }

    private record ParcelState(int status, LocalDateTime shelvedTime, boolean occupying, String shelfNo, int layerNo,
                               LocalDateTime expireTime, Integer exceptionStatus, boolean refused) {
        boolean blocked() {
            return refused || exceptionStatus != null && exceptionStatus <= 1;
        }
    }

    private static BusinessException notReady() {
        return new BusinessException(404, PARCEL_NOT_READY, "请核对包裹编号和在库状态！");
    }

    private static BusinessException blocked() {
        return new BusinessException(409, RETENTION_BLOCKED, "请先核查拒收申请或调查记录！");
    }

    private static BusinessException invalidMove() {
        return new BusinessException(409, INVALID_MOVE, "请核对超期时间并确认实物已移架！");
    }

    private static BusinessException mismatch() {
        return new BusinessException(409, COUNT_MISMATCH, "库位件数不符，请在盘点页按占用记录重算本层存量！");
    }

    OverdueMove move(String parcelId, OutboundConfirm input) {
        if (input == null || !Boolean.TRUE.equals(input.getConfirmed())) {
            throw new BusinessException(400, INVALID_MOVE, "请核对超期时间并确认实物已移架！");
        }
        try {
            return tx.execute(status -> {
                LocalDateTime now = RetentionSupport.now(clock);
                var rows = db.query("""
                        SELECT p.parcel_status,p.shelved_time,p.is_occupying,p.shelf_no,p.layer_no,p.expire_time,
                               p.exception_status,
                               EXISTS(SELECT 1 FROM refusal_request r
                                 WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS refused
                        FROM parcel p WHERE p.parcel_id=? FOR UPDATE OF p
                        """, (rs, n) -> new ParcelState(rs.getInt("parcel_status"),
                        rs.getObject("shelved_time", LocalDateTime.class), rs.getBoolean("is_occupying"),
                        rs.getString("shelf_no"), rs.getInt("layer_no"),
                        rs.getObject("expire_time", LocalDateTime.class),
                        rs.getObject("exception_status", Integer.class), rs.getBoolean("refused")), parcelId)
                        .stream().findFirst().orElse(null);
                if (rows == null || rows.status() != 0 || rows.shelvedTime() == null) throw notReady();
                if (rows.blocked()) throw blocked();
                if (!rows.occupying()) {
                    int stored = db.queryForObject("""
                            SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=?
                            """, Integer.class, rows.shelfNo(), rows.layerNo());
                    return new OverdueMove(parcelId, "超期区", false, stored, true);
                }
                if (!now.isAfter(rows.expireTime())) throw invalidMove();
                Integer stored = db.query("""
                        SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE
                        """, (rs, n) -> rs.getInt(1), rows.shelfNo(), rows.layerNo()).stream().findFirst().orElse(null);
                if (stored == null) throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
                int occupying = db.queryForObject("""
                        SELECT count(*) FROM parcel WHERE shelf_no=? AND layer_no=? AND is_occupying
                        """, Integer.class, rows.shelfNo(), rows.layerNo());
                if (stored <= 0 || stored != occupying) throw mismatch();
                int moved = db.update("""
                        UPDATE parcel SET is_occupying=false
                        WHERE parcel_id=? AND parcel_status=0 AND is_occupying=true
                        """, parcelId);
                if (moved != 1) throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
                int released = db.update("""
                        UPDATE shelf_location SET stored_count=stored_count-1
                        WHERE shelf_no=? AND layer_no=? AND stored_count=?
                        """, rows.shelfNo(), rows.layerNo(), stored);
                if (released != 1) throw mismatch();
                return new OverdueMove(parcelId, "超期区", false, stored - 1, false);
            });
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            log.error("超期移架失败 parcelId={}", parcelId, ex);
            throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
        }
    }
}
