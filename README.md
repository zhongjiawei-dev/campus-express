# 校园快递代取系统

这是我做的一个校园快递代取 Web 项目。学生发布代取需求，代取员在接单大厅抢单，管理员处理实名审核、提现和投诉。后端用 Spring Boot 3 + MyBatis-Plus，前端用 Vue 2 + Element UI，默认使用 H2，也可以切到 MySQL。

- 后端：Spring Boot 3.2.5 / Java 17 / MyBatis-Plus 3.5.7 / JWT / H2（演示）或 MySQL 8（生产）
- Web 端：Vue 2.6 + Element UI 2.15（响应式 H5，手机和电脑浏览器都能用，无需 Node 构建）
- 管理后台：单页 HTML，Vue 3 + Element Plus（CDN）
- 测试：JUnit 5，共 16 个用例（7 个计价 + 6 个状态机 + 3 个并发回归）

前后改造了两轮：先补资金与并发上的漏洞、清掉接单大厅的 N+1，再把学生端和管理后台的界面重做一遍，最后统一了两端的设计语言。明细见文末「十三、优化记录」。

## 页面截图

截图都是本地启动后真实渲染的页面，不是设计稿。

| 学生端首页 | 我的订单 |
|---|---|
| <img src="docs/images/student-home.png" width="300" alt="学生端首页"> | <img src="docs/images/student-orders.png" width="300" alt="我的订单"> |

| 订单详情 | 接单大厅（代取员端） |
|---|---|
| <img src="docs/images/order-detail.png" width="300" alt="订单详情"> | <img src="docs/images/courier-hall.png" width="300" alt="接单大厅"> |

<img src="docs/images/admin-login.jpg" width="820" alt="管理后台登录页">

<img src="docs/images/admin-dashboard.jpg" width="820" alt="管理后台数据看板">

<img src="docs/images/admin-orders.jpg" width="820" alt="管理后台订单管理">

## 一、目录结构

```
campus-express/
├─ pom.xml
├─ start.ps1 / stop.ps1              # Windows 一键启停
├─ admin/
│  └─ index.html                     # 管理后台（直接用浏览器打开）
├─ web/                              # 学生 / 代取员 Web 端（Vue 2 + Element UI）
│  ├─ index.html                     # 单页入口，直接双击打开
│  ├─ css/app.css
│  └─ js/api.js / js/app.js
├─ sql/
│  └─ schema-mysql.sql                # MySQL 20 张表建库脚本
├─ scripts/                           # 复现 / 压测脚本（Node 18+，无需装依赖）
│  ├─ quote-tamper.js                 # 折扣参数篡改验证
│  ├─ pay-race.js                     # 并发支付重复扣款验证
│  └─ hall-probe.js                   # 接单大厅 N+1 探针
├─ docs/
│  ├─ API.md                          # 接口清单与错误码
│  ├─ images/                         # README 展示用截图
│  └─ shots/                          # 改造前后对比截图
├─ src/main/resources/
│  ├─ application.yml                 # dev：H2；mysql profile：MySQL
│  └─ schema.sql                      # H2 演示库 14 张表
└─ src/main/java/com/campus/express/  # 后端源码
```

## 二、环境要求

| 组件 | 要求 | 本机现状 |
|---|---|---|
| JDK | 17+ | `C:\Program Files\Java\jdk-17`（17.0.12） |
| Maven | 3.9+ | 本机已内置 `tools/apache-maven-3.9.9`；从 GitHub 克隆后需自备 Maven（`start.ps1` 会自动查找 PATH 中的 `mvn`） |
| Node | 仅管理后台开发可选 | 已安装 |
| MySQL | 生产可选 | 已安装但 root 口令未知，默认走 H2 |
| 浏览器 | 运行 Web 端 | Chrome / Edge 均可 |

> 注意：本机系统环境变量 `JAVA_HOME` 指向了不存在的 JDK 1.8，直接执行 `mvn` 会报错。启动脚本已内置 `JAVA_HOME` 覆盖，手工执行命令时也必须先覆盖。

## 三、启动项目

在项目根目录执行：

```powershell
# 启动（默认 H2 内存库，重启后数据重置）
.\start.ps1

# 停止
.\stop.ps1
```

脚本会先设置 `JAVA_HOME`，再打包并启动服务。

启动成功后访问：

- 健康检查：`http://localhost:8080/api/v1/stations`（应返回 4 个站点）
- H2 控制台：`http://localhost:8080/h2-console`（JDBC URL `jdbc:h2:mem:campus`，用户名 `sa`，密码留空）

### 手工启动（等价命令）

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
Set-Location .\campus-express
mvn -DskipTests package
& "$env:JAVA_HOME\bin\java.exe" -jar "target\campus-express-1.0.0.jar"
```

首次 `mvn` 会下载依赖，约 1-2 分钟；之后打包约 15 秒。

## 四、演示账号

登录接口统一为 `POST /api/v1/auth/login`，演示环境用固定 code 模拟第三方登录凭证：

| 角色 | 登录参数 | 说明 |
|---|---|---|
| 学生 | `{"code":"student"}` | 林同学，钱包初始 100 元，1 条待接单、1 条已完成订单 |
| 代取员 | `{"code":"courier"}` | 周学长，已通过实名认证，可进接单大厅 |
| 管理员 | `POST /admin/login`，`admin` / `admin123` | 后台账号，密码 BCrypt 存储 |

Web 端打开后先在登录页选择身份；进入后可在"我的"页随时切换学生 / 代取员演示账号。切换逻辑在 `web/js/app.js` 的 `loginAs(code)`，接入真实登录时把 code 换成后端下发的登录凭证即可。

## 五、主要流程

1. 学生端首页：选快递类型 → 填站点、取件码、重量、预约时间、地址、备注/保价 → 查看报价 → 确认支付。
2. 支付走钱包余额（演示支付），订单进入"待接单"，可在"接单大厅"看到。
3. 切换代取员账号 → 接单大厅抢单 → 订单详情输入取件码 + 填写取件照片地址 → 确认取件。
4. 送达时填写送达照片地址 → 学生确认收货 → 平台按 90% 结算给代取员，10% 平台抽成。
5. 全程关键节点写入 `t_order_status_log`，并在"我的-消息"里生成站内通知。
6. 管理后台：看板、订单查询/平台取消、代取员实名审核、计价规则编辑、提现审核、投诉仲裁、公告群发。

演示待接单订单：`CE202611190000001`，取件码 `8821`。

## 六、Web 端运行

1. 先启动后端（`.\start.ps1`）。
2. 直接双击 `web/index.html`，或拖入 Chrome / Edge。
3. 登录页选择"学生"或"代取员"即可进入；同一浏览器可随时在"我的"页切换身份。
4. 若后端不在本机，把 `web/js/api.js` 第一行 `API_BASE` 改成电脑局域网 IP，例如 `http://192.168.1.10:8080/api/v1`，手机与电脑连同一 Wi-Fi 后用手机浏览器访问该页面。

如果浏览器因本地文件安全策略拦截请求，可在项目根目录起一个静态服务器：

```powershell
cd web
python -m http.server 5173
```

然后打开 `http://localhost:5173`。后端已配置 CORS，允许跨源调用。

页面依赖 unpkg 上的 Vue 2 与 Element UI，首次打开需要联网；离线答辩时可把两个 CDN 文件下载到 `web/vendor/`，再把 `web/index.html` 底部的引用改成本地路径。

## 七、管理后台运行

直接用浏览器打开 `admin/index.html`（双击即可），默认登录 `admin / admin123`。

后台通过 `fetch` 调用 `http://localhost:8080/api/v1`，因此需要后端先启动；页面依赖 unpkg 上的 Vue 3 与 Element Plus，首次打开需要联网。若在离线环境演示，可把两个 CDN 文件下载到 `admin/vendor/` 并改 `index.html` 的引用路径。

## 八、切换 MySQL（生产 / 答辩演示均可）

1. 用 root 执行建库脚本（会创建 `campus_express` 库与 20 张表）：

```powershell
& "<MySQL 安装目录>\bin\mysql.exe" -uroot -p -e "source sql/schema-mysql.sql"
```

2. 创建业务账号（脚本未创建账号，避免把口令写死）：

```sql
CREATE USER 'campus'@'localhost' IDENTIFIED BY 'campus123';
GRANT ALL PRIVILEGES ON campus_express.* TO 'campus'@'localhost';
FLUSH PRIVILEGES;
```

3. 以 mysql profile 启动：

```powershell
.\start.ps1 -Profile mysql
```

连接串、账号在 `application.yml` 的 `mysql` 文档块中，可用环境变量覆盖：

```powershell
$env:SPRING_DATASOURCE_USERNAME = "campus"
$env:SPRING_DATASOURCE_PASSWORD = "campus123"
.\start.ps1 -Profile mysql
```

首次连接空库时，`DataInitializer` 会自动写入管理员、计价规则与演示数据；正式上线前请清空演示订单，或移除该初始化器。

## 九、抢单并发锁切换 Redis

默认 `app.grab.mode=memory`，用 `ConcurrentHashMap` + 惰性过期实现单机原子占位，够单实例部署使用。

多实例部署时改为 Redis：

```powershell
$env:APP_GRAB_MODE = "redis"
$env:SPRING_DATA_REDIS_HOST = "127.0.0.1"
$env:SPRING_DATA_REDIS_PORT = "6379"
.\start.ps1
```

`RedisGrabLock` 用 Lua 脚本把 `SETNX + EXPIRE` 合成一个原子操作；抢单成功后写订单状态仍以数据库 CAS（`status=20 AND courier_id IS NULL`）为最终防线，缓存只做前置削峰。

## 十、测试

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-17"
.\tools\apache-maven-3.9.9\bin\mvn.cmd test
```

- `FreightCalculatorTest`：3.80 / 15.20 / 10.80 三个算例，覆盖普通件、大件高峰、生鲜品类附加。
- `OrderStateMachineTest`：合法流转、非法跳转、取消限制。
- `OrderConcurrencyTest`：客户端折扣不生效、并发支付只扣一次钱、多人并发抢同一单只成功一次。

合计 16 个用例，全部通过：

```
Tests run: 16, Failures: 0, Errors: 0, Skipped: 0
BUILD SUCCESS
```

接口层的问题可以用 `scripts/` 下的脚本复查（需要 Node 18+，后端先启动）：

```powershell
node scripts/quote-tamper.js      # 折扣参数不应影响成交价
node scripts/pay-race.js 12       # 12 并发支付，只成功一次、只扣一次
node scripts/hall-probe.js 10     # 造 10 条待接单，观察大厅耗时与 SQL 次数
```

## 十一、还没做的部分

| 能力 | 现状 | 上线前要补 |
|---|---|---|
| 支付 | 钱包余额扣款（Mock 支付流水） | 微信支付 / 支付宝 H5 下单、回调验签、金额比对 |
| 图片 | 前端填图片 URL | 对象存储直传 + 压缩 + 鉴黄 |
| 短信/订阅消息 | 站内消息表 | 短信通道、公众号模板消息 |
| 实名认证 | 掩码 + 人工审核 | 公安实名接口、证件 OCR |
| 敏感词 | 本地词库 | 接入第三方内容安全 |
| 提现 | 风控规则 + 人工审核 | 支付宝 / 微信商家转账、打款回调 |

## 十二、常见问题

| 现象 | 原因 | 处理 |
|---|---|---|
| 脚本无法运行，提示禁止执行 | PowerShell 执行策略 | `powershell -ExecutionPolicy Bypass -File .\start.ps1` |
| `mvn` 报 `JAVA_HOME` 不存在 | 系统变量指向 jdk1.8 | 先执行 `$env:JAVA_HOME="C:\Program Files\Java\jdk-17"` |
| 8080 被占用 | 旧进程未退出 | `.\stop.ps1` 后再启动 |
| Web 端请求失败 | 后端未启动、`API_BASE` 地址不对，或本地文件被浏览器拦截 | 先启动后端；改 `web/js/api.js`；或用 `python -m http.server` |
| 后台空白 | CDN 未加载 | 检查网络，或本地化 Element Plus 资源 |
| 控制台中文乱码 | Windows 终端编码 | 不影响功能，可 `chcp 65001` |
| MySQL 连接 1045 | root 口令未知 / 账号未建 | 按第八节建账号，或用 H2 演示 |

## 十三、优化记录（2026-12-05）

改之前先把问题复现了一遍，改完用同一套脚本再跑一次对比。所有数据都能在本机重跑出来。

### 1. 客户端可以自己改价钱（安全）

`/orders` 和 `/price/quote` 会把请求体里的 `discount` 直接减进运费，学生传 `discount=100` 就能把 3.00 元的订单压到最低收费 2.00 元。

- 复现：`{"discount":100}` → `totalFee=2.00`，`discountAmount=100`
- 修复：`PricingService` 不再采信客户端折扣，优惠金额只能由服务端核销优惠券后写入；`FreightCalculator` 另外把优惠上限压到应付金额本身，避免负数运费。
- 复现脚本：`node scripts/quote-tamper.js`

### 2. 并发支付返回的语义不对（资金链路）

同一订单并发发起 12 次支付，钱确实只扣了一次（整段扣款在事务里，状态机兜底回滚），但 11 个失败请求里有 2 个返回「订单状态不允许该操作」，前端没法区分「重复提交」和「状态异常」。

- 修复：`OrderService.pay` 改成**先抢占、再扣款**——`claimPay` 用 `WHERE status=10 AND pay_no IS NULL` 把 `pay_no` 从 NULL 单向写成流水号，抢到才扣钱；抢不到的请求统一返回 `40004 重复支付`。
- 复测：12 并发 → 成功 1 次，11 次全部 `40004`，钱包扣款 3.00 元（等于订单金额）。

### 3. 接单大厅 N+1 查询（性能）

`hall()` 拿到一页订单后，在 `convert` 里对每条订单单独 `stationMapper.selectById`。

- 复现：16 条待接单 → 一次请求打了 **16 次** 站点查询（H2 上 47.9 ms）
- 修复：`selectBatchIds` 一次批量取回站点名，再用 Map 回填
- 复测：同样是 16 条 → **0 次** 单条站点查询，耗时 23.9 ms

### 4. 分页参数传负数会绕过上限（健壮性）

`PaginationInnerInterceptor.maxLimit` 只挡上限，`size=-1` 在 MyBatis-Plus 里表示「不分页」，一次把整张订单表捞出来。

- 修复：新增 `common/Paging`，`page` 至少 1、`size` 收敛到 1–100，订单、钱包流水、消息、后台各列表统一走它
- 复测：`/orders/hall?size=-1` → 只返回 10 条

### 5. 后台按非法状态筛选会报「系统异常」（健壮性）

`/admin/orders?status=abc` 触发 `Integer.parseInt` 的 `NumberFormatException`，被兜底成 90001。

- 修复：`AdminService.parseStatus` 只接受合法状态码，其余抛 `10001 参数错误`
- 复测：`status=abc` → `code=10001，message=订单状态参数不合法：abc`

### 6. 抢单锁会随订单量一直涨（内存）

`MemoryGrabLock` 只在抢单失败时 `unlock`，抢成功的订单会在 `ConcurrentHashMap` 里留一条记录，而惰性过期要等同一个 key 被再次访问，订单号唯一等于永不回收。

- 修复：加 `@Scheduled` 每分钟清理过期条目（`app.grab.purge-interval-ms` 可调）

### 7. 界面重做（学生端 / 代取员端 / 管理后台）

- 学生端与代取员端：统一设计令牌（品牌绿、状态色板、圆角与阴影分级），首页换成「钱包余额 + 可用站点」概览卡，站点改成横向卡片选择，快递类型加了图标；订单卡按状态上色，详情页顶部补了 6 节点进度条（已下单 → 已支付 → 已接单 → 已取件 → 已送达 → 已完成）；列表加载改成骨架屏，空列表给插画；底部导航换成线性图标
- 管理后台按「深色侧栏 + 彩色指标卡」重做：侧栏改深绿渐变、菜单配线性图标并在待办菜单上挂数字角标；顶部四张指标卡（今日订单 / 今日交易额 / 7 日交易额 / 7 日活跃）带图标色块和口径小标签；中间一条待办快捷入口（待接单、待审核代取员、待提现、待投诉，点一下跳到对应页）
- 看板图表：订单状态换成环形图（纯 `conic-gradient`，不引图表库）+ 双列图例，代取员 Top 5 换成「名次徽章 + 首字头像 + 进度条」；底部补「最近订单」表格，可直接跳去订单管理
- 订单状态胶囊按状态分色（待接单蓝、已接单紫、已取件青、已送达绿、已完成深绿、已取消灰、售后红），跟环形图同一套色板
- 登录页改成左右分栏：左边品牌主张与技术栈标签，右边登录卡；窄屏自动收成单栏
- 后台表格列错位的根因：`admin/index.html` 是单页 HTML + in-DOM 模板，原来 47 处组件写成了自闭合的 `<el-table-column ... />`。浏览器解析 HTML 时不吃自闭合，后面的列会被当成前面列的子节点，于是「订单号」变成 `colspan=4` 的合并表头，列宽整体错开、姓名列看不到——这也是最初「Top5 表格渲染塌陷」的真实原因。改成成对标签后，订单管理、定价规则、代取员审核、提现、投诉五张表列宽全部对齐
- 金额统一保留两位小数（原来会出现 `¥3`、`¥8`、`¥6.6`）

### 8. 学生端视觉二次升级（v3）

第一版做完偏「干净」，颜色层次不够，这轮按后台的配色逻辑再提一级：

- 顶栏压深、右上角加一层青色光斑，跟下面的内容卡拉开层次
- 首页余额卡从白底改成深绿渐变卡，余额用 30px 大字，右侧「可用站点 / 收货地址」做成半透明小卡
- 快递类型卡：图标各自带色块（普通件绿、大件橙、生鲜青），选中时描边 + 右上角打勾 + 渐变底
- 站点横向卡片加了滚动吸附和右侧渐隐，卡片被窗口切掉时不会再出现半个字
- 订单卡左侧加 3px 状态色条，颜色跟状态胶囊同一套；订单分段控件选中态改成实心渐变胶囊
- 个人中心四个快捷入口换成圆角色块图标；按钮统一成渐变主色 + 柔和投影
- 底部导航选中项加浅绿底；详情页和「我的」头图同样换成统一渐变卡

> 更新后的截图已同步到 `docs/images/` 和 `docs/shots/after-*`。

### 9. 回归用例

新增 `OrderConcurrencyTest`，把上面几件事钉成测试：折扣不生效、并发支付只扣一次且失败统一 `40004`、8 个代取员并发抢同一单只成功 1 次。跑 `mvn test` 即可复现。

> 对照图：`docs/shots/` 下 `before-*.png` 是改造前、`after-*.png` 是改造后，同一套 Playwright 脚本、同一份演示数据拍的（首页、接单大厅、后台看板三个页面）。

