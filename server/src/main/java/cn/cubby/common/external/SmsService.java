package cn.cubby.common.external;

public interface SmsService {
    boolean send(String mobile, String message);
}
