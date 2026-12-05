/**
 * 接单大厅 N+1 探针
 *
 * 用途：造一批待接单，测一次大厅请求的耗时；配合 SQL 日志统计站点查询次数。
 * 用法：
 *   1) 启动时打开 SQL 日志：
 *      java -jar target/campus-express-1.0.0.jar --logging.level.com.campus.express=debug > run.log
 *   2) node scripts/hall-probe.js [造单数，默认 10]
 *   3) 统计 run.log 里 "FROM t_station WHERE id=?" 的次数
 *
 * 改造前：返回 N 条订单 → N 次站点单查
 * 改造后：返回 N 条订单 → 0 次站点单查（已合并为一条 IN 查询）
 */
const BASE = 'http://localhost:8080/api/v1';
const N = Number(process.argv[2] || 10);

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
  const student = (await api('/auth/login', 'POST', { code: 'student', nickname: '林同学' })).data.token;
  const courier = (await api('/auth/login', 'POST', { code: 'courier', nickname: '周学长' })).data.token;
  const address = (await api('/addresses', 'GET', null, student)).data[0];
  const stations = (await api('/stations')).data;

  let made = 0;
  for (let i = 0; i < N; i++) {
    const created = await api('/orders', 'POST', {
      stationId: stations[i % stations.length].id,
      orderType: (i % 3) + 1,
      weightGram: 2000,
      pickupCode: String(1000 + i),
      addressId: address.id,
      remark: '大厅探针 ' + i,
      insured: false,
      declaredValue: null,
      discount: 0,
      payType: 1,
      urgent: false
    }, student);

    if (created.code !== 0) {
      console.log('下单中断：' + created.message + '（钱包余额不足时属正常，继续测已造的单）');
      break;
    }
    const paid = await api('/orders/' + created.data.orderNo + '/pay', 'POST', null, student);
    if (paid.code !== 0) {
      console.log('支付中断：' + paid.message);
      break;
    }
    made++;
  }

  const t0 = Date.now();
  const hall = await api('/orders/hall?sort=default&page=1&size=20', 'GET', null, courier);
  const cost = Date.now() - t0;

  console.log(JSON.stringify({
    造单数: made,
    大厅返回条数: hall.data.records.length,
    hall耗时ms: cost
  }, null, 2));
})().catch((e) => {
  console.error('执行失败：' + e.message);
  process.exit(1);
});
