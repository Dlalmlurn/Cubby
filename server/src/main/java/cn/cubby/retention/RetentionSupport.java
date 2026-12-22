package cn.cubby.retention;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

/** C 模块共用的时间、当前位置和短信文案规则。 */
final class RetentionSupport {
    static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private RetentionSupport() {
    }

    static LocalDateTime now(Clock clock) {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    static OffsetDateTime offset(LocalDateTime value, Clock clock) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }

    /** 在库件的当前位置：未上架、原货架层或超期区。 */
    static String location(String shelfNo, int layerNo, LocalDateTime shelvedTime, boolean occupying) {
        if (shelvedTime == null) return "待上架";
        return occupying ? shelfNo + " 号货架第 " + layerNo + " 层" : "超期区";
    }

    /** 滞留提醒短信，包含取件码、存放位置和保管截止时间。 */
    static String smsMessage(String pickupCode, String location, LocalDateTime expireTime) {
        return "【Cubby 驿站】您的包裹已到站，取件码 " + pickupCode + "，存放位置：" + location
                + "，保管截止时间：" + TIME.format(expireTime) + "，请及时取件。";
    }

    static String csvTime(OffsetDateTime value) {
        return value == null ? "" : TIME.format(value.toLocalDateTime());
    }
}
