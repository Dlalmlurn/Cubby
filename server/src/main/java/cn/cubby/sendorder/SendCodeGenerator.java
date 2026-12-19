package cn.cubby.sendorder;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/** 生成 JS 加 8 位随机数字的寄件码。 */
@Component
class SendCodeGenerator {
    private static final SecureRandom RANDOM = new SecureRandom();

    String next() {
        return "JS" + String.format("%08d", RANDOM.nextInt(100_000_000));
    }
}
