package cn.cubby.pickup;

import cn.cubby.exception.ParcelFlow;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;

/**
 * C02、F02 通过 {@link ParcelFlow.Pickup} 调用 B02 补登和出库照片读取。
 * 与扫码登记分开成独立 Bean，测试可单独替换本接口而不影响 {@link PickupService}。
 */
@Service
class PickupFlow implements ParcelFlow.Pickup {
    private final PickupService pickup;

    PickupFlow(PickupService pickup) {
        this.pickup = pickup;
    }

    @Override
    public void supplement(String parcelId, String operator, String picker, Integer relation, boolean lost, String basis) {
        pickup.supplement(parcelId, operator, picker, relation, lost, basis);
    }

    @Override
    public ResponseEntity<Resource> photo(String parcelId, String ref) {
        return pickup.photo(parcelId, ref);
    }
}
