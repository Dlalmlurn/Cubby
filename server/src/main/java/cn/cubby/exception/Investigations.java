package cn.cubby.exception;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static cn.cubby.common.ErrorCode.*;

@Service
@Transactional
public class Investigations {
    private final JdbcTemplate db;
    private final Clock clock;
    private final CaseLedger ledger;
    private final Evidence photos;
    private final ParcelFlow flow;

    Investigations(JdbcTemplate db, Clock clock, CaseLedger ledger, Evidence photos, ParcelFlow flow) {
        this.db = db;
        this.clock = clock;
        this.ledger = ledger;
        this.photos = photos;
        this.flow = flow;
    }

    private record State(Integer type, Integer status, Long last, String pending) {}

    // 先锁包裹再读最新日志。等锁期间提交的新材料必须在第二条语句里可见。
    private State lock(String id, String student) {
        var rows = db.queryForList("SELECT recipient_id,exception_type,exception_status FROM parcel WHERE parcel_id=? FOR UPDATE",id);
        if (rows.isEmpty() || student!=null && !student.equals(rows.getFirst().get("recipient_id")))
            throw Evidence.missing(student!=null);
        var row = rows.getFirst();
        var events = db.queryForList("SELECT event_id,pending FROM exception_event WHERE parcel_id=? ORDER BY event_id DESC LIMIT 1",id);
        return new State(number(row.get("exception_type")),number(row.get("exception_status")),
                events.isEmpty() ? null : (Long)events.getFirst().get("event_id"),
                events.isEmpty() ? "NONE" : (String)events.getFirst().get("pending"));
    }

    private static Integer number(Object v) { return v==null ? null : ((Number)v).intValue(); }

    @Transactional(propagation=Propagation.MANDATORY)
    public ParcelsParcelIdExceptionsPost201Response refer(String id, String operator, String text) {
        return report(id,operator,"CHECK",new Feedback().exceptionType(3).description(text));
    }

    public ParcelsParcelIdExceptionsPost201Response report(String id, String actor, String source, Feedback input) {
        boolean student = "USER".equals(source);
        State old = lock(id,student ? actor : null);
        String text = Objects.toString(input.getDescription(),"").strip();
        if (text.isEmpty() || text.codePointCount(0,text.length())>200)
            throw new BusinessException(400,DESCRIPTION_INVALID,"请填写 1 至 200 字的问题描述！");
        Integer type = input.getExceptionType();
        if (type==null || type<0 || type>4 || student && type==3)
            throw new BusinessException(400,TYPE_INVALID,"请核对问题类型！");
        var refs = input.getEvidenceRefs()==null ? List.<String>of() : input.getEvidenceRefs();
        for (var ref : refs) photos.verify(id,actor,student,ref);
        String pending = old.pending;
        if (old.status!=null && old.status>=2) pending = "REVIEW";
        else if (type==4) pending = "CLASSIFY";
        boolean first = old.status==null && pending.equals("NONE");
        Integer status = first ? Integer.valueOf(0) : old.status;
        var now = OffsetDateTime.now(clock).withNano(0);
        long event = db.queryForObject("""
                INSERT INTO exception_event(parcel_id,event_time,source,action,user_id,oper_id,last_event_id,
                  previous_type,exception_type,text,evidence_refs,pending)
                VALUES (?,?,?,'REPORT',?,?,?,?,?,?,?,?) RETURNING event_id
                """,Long.class,id,now.toLocalDateTime(),source,student ? actor : null,student ? null : actor,
                old.last,old.type,type,text,refs.toArray(String[]::new),pending);
        if (status!=null) update(id,first ? type : old.type,status,false,null);
        String result = pending.equals("NONE") ? (first ? "ACCEPTED":"APPENDED") : "PENDING_"+pending;
        var response = new ParcelsParcelIdExceptionsPost201Response(event,now,
                ParcelsParcelIdExceptionsPost201Response.ResultEnum.fromValue(result))
                .pending(ParcelsParcelIdExceptionsPost201Response.PendingEnum.fromValue(pending));
        if (status!=null) response.exceptionStatus(ParcelsParcelIdExceptionsPost201Response.ExceptionStatusEnum.fromValue(status));
        return response;
    }

    private BusinessException invalid() {
        return new BusinessException(400,INVESTIGATION_INVALID,"请核对处理进度并补充调查记录！");
    }

    public ExceptionCase process(String id, String actor, Investigation input) {
        State old = lock(id,null);
        if (old.last==null) throw Evidence.missing(false);
        String action = Objects.toString(input.getAction(),"");
        if (input.getLastEventId()==null) throw invalid();
        boolean close = action.equals("CLOSE");
        String text = Objects.toString(input.getText(),"").strip();
        String party = Objects.toString(input.getResponsibleParty(),"").strip();
        if (party.isEmpty()) party = null;
        if (old.last.longValue()!=input.getLastEventId().longValue()) {
            if (close && Objects.equals(input.getExceptionStatus(),old.status) && !db.queryForList("""
                    SELECT 1 FROM exception_event WHERE event_id=? AND action='CLOSE' AND last_event_id=?
                    AND oper_id=? AND text=? AND handling=? AND responsible_party IS NOT DISTINCT FROM ?
                    """,old.last,input.getLastEventId(),actor,text,input.getHandling(),party).isEmpty())
                return receipt(id,old.last);
            throw new BusinessException(409,STALE_EVENT,"调查记录已更新，请刷新后核对！");
        }
        if (!Set.of("CLASSIFY","REOPEN","UPHOLD","INVESTIGATE","CLOSE").contains(action)) throw invalid();
        boolean allowed = switch (old.pending) {
            case "CLASSIFY" -> action.equals("CLASSIFY");
            case "REVIEW" -> action.equals("REOPEN") || action.equals("UPHOLD");
            default -> old.status!=null && old.status<2 && (close || action.equals("INVESTIGATE"));
        };
        if (!allowed) throw new BusinessException(409,NO_PENDING,"当前进度不允许此操作，请刷新后核对！");
        if (text.isEmpty() && close) throw new BusinessException(400,CONCLUSION_REQUIRED,"请填写处理结论后再提交");
        if (text.isEmpty()) throw invalid();
        Integer type = input.getExceptionType();
        if (type==null && !action.equals("CLASSIFY")) type = old.type;
        if (type==null || type<0 || type>3 || old.pending.equals("NONE") && !type.equals(old.type)) throw invalid();
        int status = switch (action) {
            case "CLASSIFY" -> old.status==null ? 0 : old.status;
            case "REOPEN","INVESTIGATE" -> 1;
            case "UPHOLD" -> old.status;
            default -> {
                if (!Objects.equals(2,input.getExceptionStatus()) && !Objects.equals(3,input.getExceptionStatus())) throw invalid();
                flow.apply(id,actor,input);
                yield input.getExceptionStatus();
            }
        };
        long event = db.queryForObject("""
                INSERT INTO exception_event(parcel_id,event_time,source,action,oper_id,last_event_id,previous_type,
                    exception_type,text,pending,handling,responsible_party)
                VALUES (?,?,'STAFF',?,?,?,?,?,?,'NONE',?,?) RETURNING event_id
                """,Long.class,id,LocalDateTime.now(clock).withNano(0),action,actor,old.last,old.type,type,text,
                close ? input.getHandling() : null,close ? party : null);
        update(id,type,status,close,party);
        if (!close && !action.equals("UPHOLD")) return ledger.detail(id).result(ExceptionCase.ResultEnum.SAVED);
        // 复核理由只供后台查阅。给反馈人的消息始终引用最近一次办结的公开文字。
        db.update("""
                INSERT INTO notice_message(event_key,recipient_id,parcel_id,title,content,created_time)
                SELECT ?,p.recipient_id,p.parcel_id,'异常处理结果',
                       '包裹 '||p.parcel_id||'，'||(SELECT text FROM exception_event WHERE parcel_id=p.parcel_id
                        AND action='CLOSE' ORDER BY event_id DESC LIMIT 1)||'，'||
                       CASE p.parcel_status WHEN 0 THEN '在库' WHEN 2 THEN '已出库' ELSE '已退回' END,?
                FROM parcel p WHERE p.parcel_id=? AND EXISTS(SELECT 1 FROM exception_event e
                       WHERE e.parcel_id=p.parcel_id AND e.user_id=p.recipient_id)
                """,key(id,event),LocalDateTime.now(clock).withNano(0),id);
        return receipt(id,event);
    }

    private String key(String id, long event) { return "EXCEPTION_RESULT:"+id+":"+event; }

    private ExceptionCase receipt(String id, long event) {
        var ids = db.queryForList("SELECT message_id FROM notice_message WHERE event_key=? AND parcel_id=?",Long.class,key(id,event),id);
        var result = ledger.detail(id);
        return ids.isEmpty() ? result.result(ExceptionCase.ResultEnum.CLOSED)
                : result.result(ExceptionCase.ResultEnum.NOTIFIED).noticeId(ids.getFirst());
    }

    private void update(String id, int type, int status, boolean close, String party) {
        db.update("""
                UPDATE parcel SET exception_type=?,exception_status=?,
                    responsible_party=CASE WHEN ? THEN ? ELSE responsible_party END,
                    exception_record=(SELECT string_agg(
                        to_char(event_time,'[YYYY-MM-DD HH24:MI:SS] ') ||
                        CASE source WHEN 'USER' THEN '学生 ' WHEN 'CHECK' THEN '补登转入 ' ELSE '工作人员 ' END ||
                        coalesce(user_id,oper_id)||' '||
                        CASE action WHEN 'REPORT' THEN (ARRAY['丢失','错拿','破损','去向无法确认','其他'])[exception_type+1]
                          WHEN 'CLASSIFY' THEN '分类' WHEN 'INVESTIGATE' THEN '调查' WHEN 'REOPEN' THEN '继续调查'
                          WHEN 'UPHOLD' THEN '维持结论' ELSE '办结' END ||' '||
                        translate(text,chr(13)||chr(10),'  '),chr(10) ORDER BY event_id)
                        FROM exception_event WHERE parcel_id=?) WHERE parcel_id=?
                """,type,status,close,party,id,id);
    }
}
