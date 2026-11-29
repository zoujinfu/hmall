package com.hmall.common.itemsync;

import java.lang.annotation.*;

// 商品变更注解,返回商品id
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ItemChange {

    /** 变更类型 */
    Kind value();

    // 商品id
    String id();

    enum Kind {
        /** 新增 / 修改 / 上下架 / 库存变化 */
        SAVE,
        /** 删除 */
        DELETE
    }
}
