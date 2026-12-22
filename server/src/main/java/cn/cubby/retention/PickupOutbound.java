package cn.cubby.retention;

import cn.cubby.api.model.PickupReceipt;
import java.util.concurrent.atomic.AtomicReference;

/**
 * B02 出库登记与库位释放服务。由 B 模块提供实现，C02 在当前事务内调用。
 */
public interface PickupOutbound {
    /**
     * 按包裹编号登记方式 3 补登出库、释放原占用并写入出库通知，返回出库回执。
     * C02 持有包裹锁并已查重。库位计数不符时抛出 COUNT_MISMATCH，短信结果在提交后写入 smsResult。
     */
    PickupReceipt supplement(String parcelId, String operator, String pickerId, Integer relation,
                             AtomicReference<PickupReceipt.SmsResultEnum> smsResult);
}
