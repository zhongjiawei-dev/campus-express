package com.campus.express.order;

import com.campus.express.common.BizException;
import com.campus.express.common.ErrorCode;
import com.campus.express.courier.Courier;
import com.campus.express.courier.mapper.CourierMapper;
import com.campus.express.order.grab.OrderGrabService;
import com.campus.express.pricing.PriceResult;
import com.campus.express.pricing.PricingService;
import com.campus.express.pricing.QuoteCommand;
import com.campus.express.user.Address;
import com.campus.express.user.User;
import com.campus.express.user.mapper.AddressMapper;
import com.campus.express.user.mapper.UserMapper;
import com.campus.express.wallet.WalletService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 订单核心链路的并发回归。
 *
 * <p>这几个用例对应三类线上会直接出事故的场景：
 * 重复支付（用户被扣两次钱）、一单多接（两个代取员抢到同一单）、
 * 客户端篡改折扣（一分钱下单）。改造后作为回归基线，改代码前先跑一遍。</p>
 */
@SpringBootTest
class OrderConcurrencyTest {

    private static final int THREADS = 8;

    @Autowired
    private OrderService orderService;
    @Autowired
    private OrderGrabService grabService;
    @Autowired
    private PricingService pricingService;
    @Autowired
    private WalletService walletService;
    @Autowired
    private UserMapper userMapper;
    @Autowired
    private AddressMapper addressMapper;
    @Autowired
    private CourierMapper courierMapper;

    @Test
    @DisplayName("客户端传 discount=100 也不能把订单价格打下来")
    void discountFromClientIsIgnored() {
        Long userId = anyStudent().getId();
        Address address = defaultAddress(userId);

        PriceResult normal = pricingService.quote(userId, quote(address.getId(), BigDecimal.ZERO));
        PriceResult tampered = pricingService.quote(userId, quote(address.getId(), new BigDecimal("100")));

        assertEquals(0, tampered.discountAmount().signum(), "折扣金额必须由服务端决定");
        assertEquals(0, normal.totalFee().compareTo(tampered.totalFee()), "客户端传折扣不应影响成交价");
        assertTrue(tampered.totalFee().signum() > 0, "成交价不能为 0 或负数");
    }

    @Test
    @DisplayName("同一订单并发支付，只允许成功一次、只扣一次钱")
    void concurrentPayChargesOnce() throws Exception {
        Long userId = anyStudent().getId();
        Address address = defaultAddress(userId);
        String orderNo = createOrder(userId, address.getId());

        BigDecimal before = walletService.overview(userId).getBalance();

        List<Throwable> errors = new ArrayList<>();
        AtomicInteger success = runConcurrently(() -> orderService.pay(orderNo, userId), errors);

        BigDecimal after = walletService.overview(userId).getBalance();
        BigDecimal charged = before.subtract(after);

        assertEquals(1, success.get(), "并发支付只能成功一次");

        Order paid = orderMapperFind(orderNo);
        assertNotNull(paid);
        assertEquals(OrderStatus.WAIT_ACCEPT.getCode(), paid.getStatus(), "支付后订单应进入待接单");
        assertNotNull(paid.getPayNo(), "支付流水号必须落库");
        assertTrue(charged.compareTo(paid.getTotalFee()) == 0,
                "钱包扣款应等于订单金额，实际扣了 " + charged + "，订单金额 " + paid.getTotalFee());

        // 失败的那些请求必须是「重复支付」，而不是别的异常
        assertTrue(errors.stream().allMatch(e -> e instanceof BizException biz
                        && biz.getCode() == ErrorCode.PAY_DUPLICATED.getCode()),
                "并发支付失败的请求应统一返回重复支付，实际：" + errors);
    }

    @Test
    @DisplayName("多个代取员并发抢同一单，只有一个人能抢到")
    void concurrentGrabAcceptsOnce() throws Exception {
        Long userId = anyStudent().getId();
        Address address = defaultAddress(userId);
        String orderNo = createOrder(userId, address.getId());
        orderService.pay(orderNo, userId);

        List<Long> courierUsers = createCouriers(THREADS);
        List<Throwable> errors = new ArrayList<>();
        AtomicInteger success = new AtomicInteger();
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>();
        for (Long courierUserId : courierUsers) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    grabService.grab(orderNo, courierUserId);
                    success.incrementAndGet();
                } catch (Throwable t) {
                    synchronized (errors) {
                        errors.add(t);
                    }
                }
                return null;
            }));
        }
        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        for (Future<?> future : futures) {
            future.get(15, TimeUnit.SECONDS);
        }
        pool.shutdown();

        assertEquals(1, success.get(), "同一订单只能被一个代取员接走");

        Order order = orderMapperFind(orderNo);
        assertEquals(OrderStatus.ACCEPTED.getCode(), order.getStatus());
        assertNotNull(order.getCourierId(), "接单后必须落 courier_id");
    }

    // ---------------------------------------------------------------- helpers

    private AtomicInteger runConcurrently(Callable<?> task, List<Throwable> errors) throws Exception {
        CountDownLatch ready = new CountDownLatch(THREADS);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger success = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    task.call();
                    success.incrementAndGet();
                } catch (Throwable t) {
                    synchronized (errors) {
                        errors.add(t);
                    }
                }
                return null;
            }));
        }
        ready.await(5, TimeUnit.SECONDS);
        start.countDown();
        for (Future<?> future : futures) {
            future.get(20, TimeUnit.SECONDS);
        }
        pool.shutdown();
        return success;
    }

    @Autowired
    private com.campus.express.order.mapper.OrderMapper orderMapper;

    private Order orderMapperFind(String orderNo) {
        return orderMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Order>()
                .eq(Order::getOrderNo, orderNo));
    }

    private User anyStudent() {
        User user = userMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<User>()
                .eq(User::getOpenId, "wx_student"));
        assertNotNull(user, "演示学生账号应存在（由 DataInitializer 写入）");
        return user;
    }

    private Address defaultAddress(Long userId) {
        Address address = addressMapper.selectOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<Address>()
                .eq(Address::getUserId, userId).last("LIMIT 1"));
        assertNotNull(address);
        return address;
    }

    private QuoteCommand quote(Long addressId, BigDecimal discount) {
        return new QuoteCommand(1L, 1, 2000, addressId, null, null,
                LocalDateTime.now().plusHours(1), false, null, discount);
    }

    private String createOrder(Long userId, Long addressId) {
        return orderService.create(userId, new OrderService.CreateRequest(
                1L, 1, 2000, "8821", addressId,
                LocalDateTime.now().plusHours(1), LocalDateTime.now().plusHours(2),
                "并发回归用例", false, null, BigDecimal.ZERO, 1, false)).get("orderNo").toString();
    }

    private List<Long> createCouriers(int count) {
        List<Long> userIds = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            User user = new User();
            user.setOpenId("wx_test_courier_" + System.nanoTime() + "_" + i);
            user.setNickname("并发代取员" + i);
            user.setStatus(0);
            user.setCreditScore(100);
            user.setInviteCode("TEST" + i);
            userMapper.insert(user);

            Courier courier = new Courier();
            courier.setUserId(user.getId());
            courier.setRealName("测试员" + i);
            courier.setStudentNo("T" + i);
            courier.setIdCardMask("3302**********" + (1000 + i));
            courier.setStudentCardUrl("https://example.com/card.png");
            courier.setAuditStatus(Courier.AUDIT_APPROVED);
            courier.setWorkStatus(1);
            courier.setServiceStart("00:00");
            courier.setServiceEnd("23:59");
            courier.setMaxWeightGram(30000);
            courier.setStationIds("1,2,3,4");
            courier.setLevel(3);
            courier.setScore(new BigDecimal("5.00"));
            courier.setFinishedCnt(0);
            courier.setViolationCnt(0);
            courierMapper.insert(courier);
            userIds.add(user.getId());
        }
        return userIds;
    }
}
