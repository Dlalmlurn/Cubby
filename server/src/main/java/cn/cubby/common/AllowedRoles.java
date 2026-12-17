package cn.cubby.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 控制器方法允许的会话角色及角色不符时的业务提示。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface AllowedRoles {
    enum Role { USER, OPERATOR, DEVICE }

    Role[] value();
    ErrorCode deniedCode() default ErrorCode.FORBIDDEN;
    String deniedMessage() default "无操作权限";
}
