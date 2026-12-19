package cn.cubby.retention;

import cn.cubby.api.model.PickupReceipt;

/**
 * B02 出库登记与库位释放服务。由 B 模块提供实现，C02 在当前事务内调用。
 */
public interface PickupOutbound {
    /**
     * 按包裹编号登记方式 3 补登出库、释放原占用并写入出库通知，返回出库回执。
     * 已有出库记录时返回原回执；库位计数不符时抛出 COUNT_MISMATCH。
     */
    PickupReceipt supplement(String parcelId, String operator, String pickerId, Integer relation);
}
