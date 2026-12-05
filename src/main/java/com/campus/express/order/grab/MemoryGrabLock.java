package com.campus.express.order.grab;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 单机版抢单锁：ConcurrentHashMap + 惰性过期，适合本地演示与单实例部署。
 * 集群部署请切换 app.grab.mode=redis。
 */
@Component
@ConditionalOnProperty(prefix = "app.grab", name = "mode", havingValue = "memory", matchIfMissing = true)
public class MemoryGrabLock implements GrabLock {

    private record Holder(Long courierId, long expireAt) {
    }

    private final ConcurrentHashMap<String, Holder> locks = new ConcurrentHashMap<>();

    @Value("${app.grab.ttl-seconds:300}")
    private long ttlSeconds;

    @Override
    public int tryLock(String orderNo, Long courierId) {
        AtomicInteger result = new AtomicInteger(HELD_BY_OTHER);
        long expireAt = System.currentTimeMillis() + ttlSeconds * 1000;
        locks.compute(orderNo, (key, holder) -> {
            if (holder == null || holder.expireAt() < System.currentTimeMillis()) {
                result.set(GRANTED);
                return new Holder(courierId, expireAt);
            }
            if (holder.courierId().equals(courierId)) {
                result.set(HELD_BY_SELF);
            } else {
                result.set(HELD_BY_OTHER);
            }
            return holder;
        });
        return result.get();
    }

    @Override
    public void unlock(String orderNo, Long courierId) {
        locks.computeIfPresent(orderNo, (key, holder) ->
                holder.courierId().equals(courierId) ? null : holder);
    }

    /**
     * 抢单成功后锁会保留到 TTL 结束，惰性过期只在同一个 key 被再次访问时才生效，
     * 订单号是唯一的，等于每个订单都会在 map 里留一条永不回收的记录。
     * 这里按分钟扫一遍，把过期条目清掉，避免长时间运行后内存持续增长。
     */
    @Scheduled(fixedDelayString = "${app.grab.purge-interval-ms:60000}")
    public void purgeExpired() {
        long now = System.currentTimeMillis();
        int before = locks.size();
        locks.entrySet().removeIf(entry -> entry.getValue().expireAt() < now);
        int removed = before - locks.size();
        if (removed > 0) {
            org.slf4j.LoggerFactory.getLogger(MemoryGrabLock.class)
                    .debug("grab lock purge removed={} remaining={}", removed, locks.size());
        }
    }
}
