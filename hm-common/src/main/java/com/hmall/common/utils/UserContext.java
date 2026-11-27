package com.hmall.common.utils;

import cn.hutool.core.util.StrUtil;

public class UserContext {
    private static final ThreadLocal<Long> tl = new ThreadLocal<>();

    /**
     * 保存当前登录用户信息到ThreadLocal
     *
     * @param userId 用户id
     */
    public static void setUser(Long userId) {
        tl.set(userId);
    }

    /**
     * 获取当前登录用户信息
     *
     * @return 用户id
     */
    public static Long getUser() {
        return tl.get();
    }

    /**
     * 移除当前登录用户信息
     */
    public static void removeUser() {
        tl.remove();
    }

    public static void setUserIfPresent(String userIdHeader) {
        if (StrUtil.isNotBlank(userIdHeader)) {
            tl.set(Long.valueOf(userIdHeader));
        }
    }
}
