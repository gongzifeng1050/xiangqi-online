# 楚汉棋局 v3 · 生产级前后端分离中国象棋对战

**Vue 3 + Vite 前端 · Spring Boot 3 后端 · MySQL 8 关系库 · Redis 共享状态 · RocketMQ 积分事件**。
核心能力：用户身份与数据隔离、两类对局提示、三种对战模式独立入口、双人对局公开大厅与邀请码加入、演示账号一键登录、积分体系（每日签到 +1、对局胜 +3 / 和 +2 / 负 +1，MQ 异步落库 + 幂等去重）。

## 一、架构与端口

```
浏览器 ──(HTTP/SSE)──> Vue 3 + Vite（开发 8083 / 生产静态托管）
                              │  /api 反向代理
                              ▼
                       Spring Boot 3（8082）
                       Controller → Service → JdbcTemplate
                        ┌─────────┼──────────┐
                        ▼         ▼          ▼
                  MySQL 8(3307) Redis(6380) RocketMQ(9876/10911)
                  对局/积分真值  会话/限流/缓存  积分事件持久化消费
```

| 组件 | 技术 | 说明 |
| --- | --- | --- |
| 前端 | Vue 3 + Vite + Pinia | 单页应用，棋盘 SVG 渲染，SSE 接收权威局面，顶栏签到与积分展示 |
| 后端 | Spring Boot 3.3.5 + JDK 21 | JdbcTemplate + 声明式事务，无 ORM 隐式行为 |
| 数据库 | MySQL 8.0（本地 Docker） | 9 张规范化表，外键级联，SQL 层数据隔离 |
| 共享状态 | Redis 7.2（Docker 6380） | 会话 token / 限流计数 / 积分快照，均带降级回源 |
| 消息队列 | RocketMQ 5.3.0（Docker） | 签到与对局结算发事件、消费者按确定性业务键幂等落库，至少一次投递 |
| 实时 | SSE（SseEmitter） | 断线自动重连，重连补发完整局面 |

> Node.js 仅作为前端构建工具链；**服务端全部由 Java 实现**，不含任何 Node 后端代码。早期 Node 参考实现已移至 `_deprecated-node-server/` 并从 Git 中排除。

## 二、环境要求与启动

前置条件：JDK 21、Maven 3.9+、Node.js 22+、Docker（含 Compose 插件）。

### 1. 启动中间件（MySQL + Redis + RocketMQ）

```bash
cd xiangqi-v2
docker compose up -d
docker compose ps          # 四个容器状态均为 healthy
```

一次启动四个容器：`xiangqi-mysql-v2` 映射 **3307**（不干扰已有 3306）、`xiangqi-redis-v2` 映射 **6380**（避开已有 6379）、`xiangqi-rocketmq-namesrv` 映射 **9876**、`xiangqi-rocketmq-broker` 映射 **10911/10909/10912**。首次启动自动执行 `schema.sql` 建库建表并播种演示账号。broker 的 `brokerIP1` 默认 `127.0.0.1`（单机可用），跨机部署用 `ROCKETMQ_BROKER_IP=<内网IP>` 覆盖。

### 2. 启动后端

```bash
cd server-java
mvn spring-boot:run
# 或打包运行：mvn -DskipTests package && java -jar target/xiangqi-server-3.0.0.jar
```

健康接口：<http://127.0.0.1:8082/api/health>
库表统计：<http://127.0.0.1:8082/api/db/stats>

### 3. 启动前端

```bash
cd client
npm install
npm run dev
```

访问：**<http://127.0.0.1:8083>**。Vite 将 `/api` 代理到 8082，生产构建用 `npm run build` 输出 `client/dist/`。

## 三、用户体系与权限

- **注册与登录分离**：注册时用户自填用户名（1–16 字符，**全局唯一、可修改，仅作展示**）＋6 位数字密码；服务端分配唯一 ID（如 `UQWEVMH5G8`）并返回。登录时使用 **用户ID + 6 位密码**，与用户名无关；用户名由 `uk_users_username` 唯一索引 + 注册/改名双重校验保证不重复（返回 409），账号定位仍由主键 ID 保证。
- **密码存储**：`salt` 随机 16 字节，`password_hash = PBKDF2-HMAC-SHA256(password, salt, 120000, 256bit)`，数据库不存明文；校验用恒定时间比较。`password_key` 为兼容列，不参与账号定位。
- **会话**：登录签发 32 字节随机 token，存入 `sessions` 表，有效期 7 天；前端保存于 localStorage，请求带 `Authorization: Bearer <token>`。SSE 因 `EventSource` 无法设置请求头，允许 `?token=` 传参。
- **刷新恢复（无需邀请码）**：页面刷新后自动回到未完成的对局，不需要重新输入邀请码。恢复分两级：① 先用 localStorage 中的 `gameId` 请求 `/api/games/{id}/state` 校验并恢复；② 若本地记录缺失或失效（如换设备、清缓存），调用 `GET /api/games/active` 由服务端按当前登录用户查询其仍在进行中的对局，查到后直接进入。服务端查询带数据隔离条件（创建者或红黑任一方），无关用户查不到。对局已结束则进入历史，不再自动恢复。
- **邀请码重入**：已开始的 PVP 对局，其参与者仍可凭原邀请码回到该局（返回 `resumed=true` 与其执棋方），不改动局面；无关用户加入已开始的对局仍返回 409。
- **用户名修改**：`PATCH /api/users/me/nickname`，2–16 字符，同步更新 `username` 与 `nickname` 两列。
- **演示账号（用于体验）**：`schema.sql` 幂等写入三个固定账号，登录页也可点击卡片直接登录：

  | 昵称 | 账号 ID | 密码 |
  | --- | --- | --- |
  | 弈秋 | `UDEMO00001` | `123456` |
  | 梅西 | `UDEMO00002` | `123456` |
  | C罗 | `UDEMO00003` | `123456` |

  演示账号为普通用户，遵守同一套权限隔离；生产部署可在 `schema.sql` 中删除对应 `INSERT` 并清理数据。
- **暴力破解防护**：单 IP 60 秒内最多 12 次认证尝试，计数存于 Redis 供多节点共享；Redis 故障时降级为本地内存计数。经 Nginx 反代时按 `X-Forwarded-For` 取真实 IP，避免所有用户共用一个限流桶。

**数据隔离**在 SQL 层强制，而非仅靠应用层判断：

```sql
SELECT ... FROM games g WHERE g.status = 'finished'
  AND (g.creator_id = ? OR g.red_user_id = ? OR g.black_user_id = ?)
```

历史列表与回放详情都带三条件；未参与的对局返回 403（进行中）或 404（历史），无关用户即使知道 gameId 也无法访问。

> 6 位数字密码空间仅 100 万种，适合 Demo；生产环境应接入手机号/邮箱验证与集中限流。

## 四、对局提示能力

1. **智能走棋建议**：`GET /api/games/{id}/hint`。服务端调用 Java 版 Alpha-Beta 搜索（简单/普通/困难对应 1/2/3 层，节点上限保护）返回推荐走法、中文记谱与搜索节点数。仅当前轮走方可调用，**不落子**；前端以橙色圆圈高亮起点与终点。
2. **规则落点提示**：`GET /api/games/{id}/explain?x=&y=`。服务端基于规则引擎返回该棋子的全部候选落点，逐点标注是否合法与中文说明，例如「马走日字，马腿未被蹩」「炮隔一子打，可吃将」「走后己方将/帅会被将军，禁止落子」。前端绿色圆点显示合法落点，右侧面板列出全部说明。

规则引擎位于 `server-java/src/main/java/com/xiangqi/service/XiangqiRules.java`，覆盖蹩马腿、塞象眼、炮架、过河兵、九宫、白脸将、将军/将死/困毙（中国象棋判负）与中文记谱；服务端为唯一权威校验方。

## 五、对战模式与加入方式

首页三个独立入口，功能互不混用：

1. **人机对战**：自选执棋方与 AI 难度（简单/普通/困难），创建即开局。
2. **双人对战**：创建时可选「需要邀请码」，**默认关闭**。
   - 关闭时创建**公开对局**：出现在「公开对局大厅」，其他已登录玩家可点「加入」直接进入，无需邀请码。大厅排除本人已参与的对局，每 10 秒自动刷新。
   - 开启时创建**私密对局**：不出现在大厅，仅能凭 6 位邀请码加入。
   - 人数上限由服务端强制：第二人加入后状态变为 `playing`，第三人无论用 `gameId` 还是邀请码都返回 **409「对局已开始，不能加入第三人」**；私密局拒绝无码直连（403），错误邀请码返回 404。
3. **残局挑战**：选择预置残局后进入人机对局，难度可调。

数据表 `games.require_code`（`TINYINT(1)`，默认 0）标记是否需要邀请码；已有库需执行一次：

```sql
ALTER TABLE games ADD COLUMN require_code TINYINT(1) NOT NULL DEFAULT 0 AFTER mode;
-- 悔棋功能：走子流水增加走子前状态快照列
ALTER TABLE moves ADD COLUMN state_before JSON NULL AFTER board_after;
```

全新部署直接执行 `schema.sql` 已包含上述两列，无需手动 ALTER。

## 六、核心接口

| 方法 | 路径 | 用途 |
| --- | --- | --- |
| POST | `/api/auth/register`、`/api/auth/login` | 注册（用户名+密码）与登录（ID+密码） |
| GET/PATCH | `/api/users/me`、`/me/nickname` | 资料与改昵称 |
| POST | `/api/games` | 创建对局；`mode=pvp|pve`，PVP 可传 `requireCode`（默认 false），残局传 `endgame` |
| GET | `/api/games/lobby` | 公开双人对局大厅（无需邀请码、等待中、未满员） |
| POST | `/api/games/join` | 加入对局：`{gameId}` 公开局直入 / `{code}` 邀请码加入（私密局必须） |
| GET | `/api/games/{id}/state`、`/events` | 局面与 SSE |
| POST | `/api/games/{id}/move` | 走子（服务端权威校验） |
| POST | `/api/games/{id}/undo` | 悔棋：PVE 撤回己方上一步与电脑应手；PVP 仅可撤回自己刚走的一步 |
| GET | `/api/games/{id}/hint`、`/explain` | 智能提示与规则说明 |
| POST | `/api/games/{id}/draw`、`/resign`、`/chat` | 和棋、认输、消息 |
| GET | `/api/games/active` | 当前用户进行中的对局（刷新恢复兜底） |
| GET | `/api/history`、`/history/{id}` | 本人历史与回放详情 |
| GET | `/api/health`、`/api/db/stats` | 健康检查与库表统计 |

完整可导入的 Postman 集合见 `postman/xiangqi-v3.postman_collection.json`，变量自动回填 token、gameId 与邀请码。

## 七、腾讯云部署

完整、可执行的 Linux 部署手册（Docker/原生 MySQL、systemd、Nginx、备份升级与故障排查）见 **`DEPLOY-LINUX.md`**。以下为要点摘录。

1. **数据库**：推荐腾讯云 CDB MySQL 8，或自建 MySQL。修改 `server-java/src/main/resources/application.yml` 的 `spring.datasource.url/username/password`，把 `schema.sql` 在目标库执行一次。若从「密码即身份」的旧版升级（旧表无 `username` 列且 `password_key` 唯一），先执行 `scripts/migrate-user-login.sql`——旧账号无法平滑映射到新体系，脚本会清空旧账号与对局后重建 `users` 表；全新部署无需执行此迁移。
2. **后端**：打包 `mvn -DskipTests package`，用 systemd 或 nohup 常驻 `java -jar target/xiangqi-server-3.0.0.jar`，监听 8082。
3. **前端**：`npm run build` 后将 `client/dist/` 交给 Nginx 静态托管。
4. **Nginx**：前端静态 + `/api` 反代后端，SSE 必须关闭缓冲。本环境无域名、80 端口已被占用，改用 8080 对外，访问地址为 `http://124.223.189.189:8080/`：

```nginx
server {
    listen 8080;
    server_name 124.223.189.189;
    root /opt/xiangqi/web;
    location / { try_files $uri $uri/ /index.html; }
    location /api {
        proxy_pass http://127.0.0.1:8082;
        proxy_http_version 1.1;
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header Connection '';
        proxy_buffering off;
        proxy_read_timeout 3600s;
    }
}
```

5. **CORS**：**必须**将 `CORS_ORIGIN` 设为浏览器实际访问地址 `http://124.223.189.189:8080`（手动 `java -jar` 用 `export`，systemd 写入 `/etc/xiangqi.env`）。浏览器 POST 会携带 `Origin` 头，用默认值 `http://127.0.0.1:8083` 时登录/注册会返回 403；同源反代并不免除这项配置。安全组放行 22/8080；8082、3307、6380、9876、10911 等均仅本机使用，不得对公网开放。
6. **中间件**：`docker compose up -d` 一并启动 MySQL/Redis/RocketMQ；上传 `docker-compose.yml`、`schema.sql`、`rocketmq-broker.conf` 三者到同一目录。跨机部署需设置 `ROCKETMQ_BROKER_IP` 为客户端可达的内网 IP，并把 `REDIS_HOST`/`ROCKETMQ_NAMESRV` 指向实际地址。积分链路验收见 `DEPLOY-LINUX.md` 第九章。

## 八、GitHub 上传（手动）

`.gitignore` 已排除 `server-java/target/`、`client/node_modules/`、`client/dist/` 与废弃 Node 参考实现。在项目根目录执行：

```bash
git init
git add .
git commit -m "feat: Vue3 + Spring Boot 3 + MySQL 象棋对战、用户隔离与对局提示"
git branch -M main
git remote add origin https://github.com/<你的用户名>/<仓库名>.git
git push -u origin main
```

## 九、验证结果

- Spring Boot 端到端 **15/15 通过**：开户/老用户识别/401/改昵称/创建/加入/走棋/提示权限/智能提示/规则说明/历史隔离/回放权限/MySQL 落库计数。
- 前端 `npm run build` 成功（34 个模块），开发服务器与 `/api` 代理连通。
- 数据库实测：`users=3, games=1, moves=3, messages=6, game_events=6`，TINYINT 与 DATETIME 类型兼容已处理。
- 专项回归 **8/8 通过**：用自己的邀请码加入返回 409 友好提示（不再泄露 SQL）、失败后内存镜像回滚、SSE 双方视角隔离、走棋后广播仍保持各自视角、智能提示与 MySQL 落库计数正常。
- 认证与刷新恢复 **10/10 通过**：注册（用户名全局唯一，重名 409）、ID+密码登录、错误密码 401、非法输入 400、重新登录后读取同一对局、走子后刷新仍保留记录、MySQL 落库。
- 无需邀请码的刷新恢复 **验证通过**：清空本地记录后仅凭登录态调用 `/api/games/active` 返回进行中对局，恢复后执棋方正确、走子记录完整（2 手）；参与者凭邀请码重入已开始对局返回 200 + `resumed=true`，无关用户仍 409；`/games/active` 按用户隔离。SSE 无权订阅保持 403 且不再产生二次异常。
- 三项新需求端到端 **12/12 通过**：三个演示账号均可登录；公开局创建后他人大厅可见、创建者不可见；按 `gameId` 免码加入成功、第三人 409 拒绝；私密局不出现在大厅、无码直连 403、错误邀请码 404、正确邀请码加入成功、第三人 409 拒绝；人机与残局模式均可创建。
- 前端 `npm run build` 重新构建成功（34 个模块），三种模式入口与演示账号卡片已生效。
- 悔棋功能端到端通过：PVP 非走子方 403、走子方悔棋后棋盘/回合/走子记录完全恢复且可续弈；PVE 撤回 AI 应手与己方本步共 2 步、回到人类回合；快照落库后重启服务再悔棋仍精确回滚（DB 水合路径验证）。
- Linux 部署手册 `DEPLOY-LINUX.md` 已生成，覆盖 Docker/原生 MySQL、systemd、Nginx 反代与 SSE 配置、备份升级与故障排查。

逐项验收见 `验收清单.md`。

## 十、已知边界

- 用户名全局唯一、仅作展示；账号找回依赖唯一 ID 与密码，生产需增加手机号/邮箱验证与验证码。6 位密码空间仅 100 万种，适合演示。
- 会话、限流计数、积分缓存已迁移到 Redis 供多节点共享；但 **SSE 订阅表（`SseEmitter`）与 AI 定时器（`ScheduledFuture`）含不可序列化的 JVM 对象，仍是单节点实现**，多实例部署需引入 Redis Pub/Sub 广播走子事件。
- 积分消费至少一次投递，靠 `point_events` 主键幂等去重；`event_id` 为确定性业务键（签到 `signin:用户:日期`、结算 `game:对局:用户`），保证每日签到一次、每局每人结算一次。broker 未挂载持久化卷，容器重建最多丢失少量未消费事件，积分真值以 MySQL 为准。
- 走子流水按业务主键幂等重写，单局数百手内开销可忽略；更大规模可改为增量写入。
- AI 为 3 层轻量搜索，非专业象棋引擎；未实现账号找回、观战与计时规则。
