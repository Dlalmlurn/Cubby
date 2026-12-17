package cn.cubby.common.external;

import java.util.List;

public interface TrackingService {
    List<String> query(String carrier, String waybillNo);
}
