/**
 * 并发支付复现脚本
 *
 * 用途：同一订单同时发起 N 次支付，检查是否只扣一次钱、失败请求是否统一返回重复支付。
 * 期望结果（已修复）：成功 1 次，其余全部 code=40004，钱包扣款等于订单金额。
 *
 * 用法：node scripts/pay-race.js [并发数，默认 12]
 * 前置：后端已启动；学生账号钱包余额足够支付一单
 */
const BASE = 'http://localhost:8080/api/v1';
const N = Number(process.argv[2] || 12);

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
  const token = (await api('/auth/login', 'POST', { code: 'student', nickname: '林同学' })).data.token;
  const before = (await api('/wallet', 'GET', null, token)).data.balance;
  const address = (await api('/addresses', 'GET', null, token)).data[0];

  const created = await api('/orders', 'POST', {
    stationId: 1,
    orderType: 1,
    weightGram: 2000,
    pickupCode: '1234',
    addressId: address.id,
    remark: '并发支付验证单',
    insured: false,
    declaredValue: null,
    discount: 0,
    payType: 1,
    urgent: false
  }, token);

  if (created.code !== 0) {
    console.log('下单失败：' + created.message);
    process.exit(1);
  }

  const orderNo = created.data.orderNo;
  const fee = Number(created.data.totalFee);

  const results = await Promise.all(
    Array.from({ length: N }, () => api('/orders/' + orderNo + '/pay', 'POST', null, token))
  );

  const codes = {};
  results.forEach((r) => { codes[r.code] = (codes[r.code] || 0) + 1; });

  const after = (await api('/wallet', 'GET', null, token)).data.balance;
  const charged = Number((Number(before) - Number(after)).toFixed(2));

  console.log(JSON.stringify({
    orderNo,
    并发数: N,
    成功次数: codes[0] || 0,
    返回码分布: codes,
    订单金额: fee,
    实际扣款: charged,
    结论: (codes[0] === 1 && charged === fee) ? '通过：只成功一次且只扣一次' : '未通过'
  }, null, 2));

  process.exit(codes[0] === 1 && charged === fee ? 0 : 1);
})().catch((e) => {
  console.error('执行失败：' + e.message);
  process.exit(1);
});
