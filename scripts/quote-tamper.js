/**
 * 报价篡改复现脚本
 *
 * 用途：验证服务端是否采信客户端传入的 discount。
 * 期望结果（已修复）：两次报价总价一致，discountAmount 恒为 0。
 *
 * 用法：node scripts/quote-tamper.js
 * 前置：后端已启动在 http://localhost:8080
 */
const BASE = 'http://localhost:8080/api/v1';

async function api(path, method, body, token) {
  const res = await fetch(BASE + path, {
    method: method || 'GET',
    headers: Object.assign(
      { 'Content-Type': 'application/json' },
      token ? { Authorization: 'Bearer ' + token } : {}
    ),
    body: body ? JSON.stringify(body) : undefined
  });
  return res.json();
}

(async () => {
  const token = (await api('/auth/login', 'POST', { code: 'student' })).data.token;
  const address = (await api('/addresses', 'GET', null, token)).data[0];

  const build = (discount) => JSON.stringify({
    stationId: 1,
    orderType: 1,
    weightGram: 2000,
    addressId: address.id,
    insured: false,
    declaredValue: null,
    discount
  });

  const normal = await api('/price/quote', 'POST', JSON.parse(build(0)), token);
  const tampered = await api('/price/quote', 'POST', JSON.parse(build(100)), token);

  console.log('正常报价：totalFee=' + normal.data.totalFee + '，discountAmount=' + normal.data.discountAmount);
  console.log('篡改 discount=100：totalFee=' + tampered.data.totalFee + '，discountAmount=' + tampered.data.discountAmount);

  const passed = Number(normal.data.totalFee) === Number(tampered.data.totalFee)
    && Number(tampered.data.discountAmount) === 0;

  console.log(passed ? '结论：折扣参数已被服务端忽略，通过' : '结论：客户端折扣仍然生效，未通过');
  process.exit(passed ? 0 : 1);
})().catch((e) => {
  console.error('执行失败：' + e.message);
  process.exit(1);
});
