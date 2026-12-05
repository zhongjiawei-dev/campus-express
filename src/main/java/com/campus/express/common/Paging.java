package com.campus.express.common;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

/**
 * 分页参数收敛。
 *
 * <p>MyBatis-Plus 的 {@code size < 0} 会被解释成「不分页」，直接把整张表查出来，
 * 而 {@code PaginationInnerInterceptor.maxLimit} 只限制上限、管不到负数。
 * 所以凡是接受前端 page/size 的接口，都必须先经过这里再构造 Page。</p>
 */
public final class Paging {

    /** 单页最大条数，与 MybatisPlusConfig 中的 maxLimit 保持一致 */
    public static final int MAX_SIZE = 100;

    private Paging() {
    }

    public static <T> Page<T> of(Integer page, Integer size) {
        int safePage = page == null || page < 1 ? 1 : page;
        int safeSize = size == null || size < 1 ? 10 : Math.min(size, MAX_SIZE);
        return new Page<>(safePage, safeSize);
    }
}
