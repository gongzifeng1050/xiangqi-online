# 楚汉棋局 v5 · 腾讯云全量部署命令清单

适用场景：表结构变更（用户名唯一索引）+ 新增 Redis / RocketMQ，需要从零重建整套环境。
目标地址示例 `http://124.223.189.189:8080/`（下文 `<服务器IP>`、SSH 用户名 `ubuntu` 按实际替换）。

> **不可逆警告（务必先读）**
> 第 3 阶段执行 `docker compose down -v` 会删除数据卷 `xiangqi-mysql-data`，
> 服务器上的**全部用户、对局、积分数据将被清空**，三个演示账号恢复初始 0 分。
> 如需保留数据，请改用 `scripts/upgrade-unique-username.sql` 做增量迁移，不要执行本清单。
> 确认可接受后，再从第 0 阶段开始执行。

---

## 阶段 0 · 本机构建最新产物

```bash
# 后端（JAVA_HOME 用本机 JDK 21；Maven 用实际路径）
export JAVA_HOME=/c/Users/hanhan/.jdks/jdk-21
MVN="/c/Program Files/JetBrains/IntelliJ IDEA Community Edition 2024.3.2.1/plugins/maven/lib/maven3/bin/mvn"
cd /d/code_new/xiangqi-v2/server-java && "$MVN" -q -o package -DskipTests

# 前端
cd /d/code_new/xiangqi-v2/client && npm run build
```

确认产物存在：`server-java/target/xiangqi-server-3.0.0.jar`、`client/dist/index.html`。

---

## 阶段 1 · 服务器建目录（服务器端执行）

```bash
sudo mkdir -p /opt/xiangqi/server-java /opt/xiangqi/web /opt/xiangqi/container /var/log/xiangqi
sudo chown -R ubuntu:ubuntu /opt/xiangqi /var/log/xiangqi
```

目录约定：JAR 放 `server-java/`，前端静态文件放 `web/`，三个编排文件放 `container/`。

---

## 阶段 2 · 上传产物（本机执行）

```bash
scp /d/code_new/xiangqi-v2/server-java/target/xiangqi-server-3.0.0.jar \
  ubuntu@<服务器IP>:/opt/xiangqi/server-java/
scp -r /d/code_new/xiangqi-v2/client/dist/. \
  ubuntu@<服务器IP>:/opt/xiangqi/web/
scp /d/code_new/xiangqi-v2/docker-compose.yml \
    /d/code_new/xiangqi-v2/schema.sql \
    /d/code_new/xiangqi-v2/rocketmq-broker.conf \
  ubuntu@<服务器IP>:/opt/xiangqi/container/
```

注意 `scp -r dist/.` 末尾的 `/.` 表示复制目录内容而非目录本身，Nginx 根目录才能直接指向 `web/`。

---

## 阶段 3 · 清卷全量重建容器（服务器端执行）

先停后端服务，避免它占用数据库连接。以下三条同时覆盖 `java -jar` 与旧 systemd 两种启动方式，没有对应进程时静默跳过：

```bash
if [ -f /var/log/xiangqi/server.pid ]; then kill $(cat /var/log/xiangqi/server.pid) 2>/dev/null || true; fi
sudo pkill -f 'xiangqi-server-3.0.0.jar' 2>/dev/null || true
sudo systemctl stop xiangqi 2>/dev/null || true
```

清卷重建四个容器（MySQL / Redis / namesrv / broker）：

```bash
cd /opt/xiangqi/container
docker compose down -v
docker compose up -d
docker compose ps
```

四个容器均应 `Up (healthy)`。首次启动 MySQL 会自动执行最新版 `schema.sql`：建全部 9 张表、`uk_users_username` 唯一索引、积分表、并以 `UNHEX` 正确写入三个演示账号（规避中文乱码）。

验证表结构与种子数据：

```bash
docker exec xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 xiangqi -e "SHOW INDEX FROM users WHERE Key_name=\"uk_users_username\"; SELECT id, username, HEX(username) FROM users ORDER BY id;"'
docker exec xiangqi-redis-v2 redis-cli ping
docker logs xiangqi-rocketmq-broker | grep 'boot success'
```

预期：唯一索引 `Non_unique=0`；三个演示账号 `UDEMO00001/2/3`，`HEX(username)` 为 `E5BC88E7A78B`（弈秋）、`E6A285E8A5BF`（梅西）、`43E7BD97`（C罗）；Redis 返回 `PONG`；broker 日志出现 `boot success`。

**排错：容器名冲突（Conflict）**

现象：`up -d` 报 `Conflict. The container name "/xiangqi-mysql-v2" is already in use`，且 `docker compose ps` 为空。
根因：旧容器是在另一个目录下创建的，compose 项目名不同。`down -v` 按 `com.docker.compose.project` 标签识别资源，项目名不匹配就清不到旧容器；而编排文件用了固定 `container_name`，同名导致创建失败。从输出里出现 `container_xiangqi-mysql-data Created` 即可确认当前项目名是 `container`，与旧项目不同。

处理：手动删除残留的旧容器后重建。

```bash
docker ps -a --filter "name=xiangqi-" --format '{{.Names}}\t{{.Status}}'
docker rm -f xiangqi-mysql-v2 xiangqi-redis-v2 xiangqi-rocketmq-namesrv xiangqi-rocketmq-broker
cd /opt/xiangqi/container && docker compose up -d && docker compose ps
```

当前项目的新卷 `container_xiangqi-mysql-data` 是空卷，MySQL 首次启动会正常执行 `schema.sql`，无需额外处理。旧项目遗留的卷可用 `docker volume ls | grep xiangqi` 查看，确认无用后再删（不影响本次部署）。

> 若用户名显示为 `å¼ç§` 这类乱码，说明旧卷未清干净或客户端字符集不对，按 `DEPLOY-LINUX.md` 8.5 节用 `UNHEX` 修复。

---

## 阶段 4 · 环境变量与 java -jar 启动（服务器端执行）

本清单采用 `java -jar` 直接启动，不依赖 systemd。与 systemd 的 `EnvironmentFile` 不同，**直接启动时环境变量不会自动加载**，必须先 `source` 再启动，否则 `CORS_ORIGIN`、数据库密码、Redis/MQ 地址都会回退到默认值（最常见症状是登录/注册 403）。

### 4.1 写环境变量文件

```bash
sudo tee /etc/xiangqi.env >/dev/null <<'EOF'
DB_PASSWORD=请填写你在 compose 中设置的 MYSQL_PASSWORD
CORS_ORIGIN=http://124.223.189.189:8080
REDIS_HOST=127.0.0.1
REDIS_PORT=6380
ROCKETMQ_NAMESRV=127.0.0.1:9876
EOF
# 用 ubuntu 启动 java，需能读取该文件（仅 systemd 场景才需要 root 独占）
sudo chown ubuntu:ubuntu /etc/xiangqi.env
sudo chmod 600 /etc/xiangqi.env
```

`CORS_ORIGIN` 必须为实际浏览器访问地址，否则登录/注册/演示账号点击会返回 403。生产环境请把 `DB_PASSWORD` 换成强密码，并同步修改 `docker-compose.yml` 的 `MYSQL_PASSWORD` 与 `MYSQL_ROOT_PASSWORD`。RocketMQ 的 topic / consumer-group / producer-group 均有默认值，无需写入。

### 4.2 建日志目录并授权

此步不可跳过：此前直接 `nohup` 启动报过 `Permission denied`，原因是 `/var/log/xiangqi` 属主为 root，而 java 进程以 ubuntu 身份运行。

```bash
sudo mkdir -p /var/log/xiangqi
sudo chown -R ubuntu:ubuntu /var/log/xiangqi
```

### 4.3 后台启动

```bash
cd /opt/xiangqi/server-java

# 关键：set -a 让 source 进来的变量自动导出为环境变量，供 java 子进程继承
set -a
source /etc/xiangqi.env
set +a

# 校验：必须打印出公网地址，否则变量没加载，下面别启动
echo "CORS_ORIGIN=$CORS_ORIGIN"

nohup /usr/lib/jvm/java-21-openjdk-amd64/bin/java \
  -jar /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar \
  > /var/log/xiangqi/server.log 2>&1 &

echo $! > /var/log/xiangqi/server.pid
echo "PID=$(cat /var/log/xiangqi/server.pid)"
```

> **`source` 报 `Permission denied` 怎么办？** 该文件仍是 root 独占（systemd 时代 `chmod 600` 遗留），让 ubuntu 能读即可：
> ```bash
> sudo chown ubuntu:ubuntu /etc/xiangqi.env
> # 然后重新执行上面的 source 与 echo 校验
> ```
> **切勿用 `sudo source /etc/xiangqi.env`** —— 变量会导入 root 的 shell，命令结束即丢失，当前 ubuntu shell 的 java 进程仍拿不到，等于没做。

必须用 JDK 21 的完整路径 `/usr/lib/jvm/java-21-openjdk-amd64/bin/java`。系统默认 `java` 常为 17，会报 `UnsupportedClassVersionError`；若该路径不存在，用 `readlink -f $(which java)` 或 `ls /usr/lib/jvm/` 找到 21 的实际路径。

### 4.4 验证

```bash
sleep 3
curl http://127.0.0.1:8082/api/health
tail -20 /var/log/xiangqi/server.log
```

健康接口返回 `{"ok":true,"database":{"driver":"mysql",...}}` 即表示后端已连通 MySQL。若日志出现连接异常，依次确认容器状态（`docker compose ps`）、`DB_PASSWORD` 与 compose 密码一致。

#### 排错：页面报「请求失败 403」/ `Invalid CORS request`

这是 `java -jar` 启动最常见的坑：**漏了 `source` 环境变量**，`CORS_ORIGIN` 回退到 application.yml 默认的 `http://127.0.0.1:8083`，公网 Origin 被 Spring 拒绝。特征是任意接口返回 403 且响应体为 `Invalid CORS request`。

先在服务器确认当前进程实际生效的 Origin（返回 200 的那个即为生效值）：

```bash
for O in "http://124.223.189.189:8080" "http://127.0.0.1:8083"; do
  printf "%-34s " "$O"
  curl -s -o /dev/null -w "%{http_code}\n" -X OPTIONS http://127.0.0.1:8082/api/auth/login \
    -H "Origin: $O" -H "Access-Control-Request-Method: POST" -H "Access-Control-Request-Headers: content-type"
done
```

若 `124.223.189.189:8080` 返回 403 而 `127.0.0.1:8083` 返回 200，即确认环境变量未加载。修复：停掉旧进程后**严格按 4.3 重启**（`set -a; source /etc/xiangqi.env; set +a` 三步不能省，并用 `echo $CORS_ORIGIN` 校验），再复测应为 200。

若 `source` 时报 `Permission denied`，先 `sudo chown ubuntu:ubuntu /etc/xiangqi.env` 再 source；不要用 `sudo source`（变量进 root shell，当前 shell 拿不到）。另外，启动时若终端出现 `[1]+ Exit 143`，说明上一个 java 进程被 `kill`（SIGTERM）终止，属正常清理，只要新打印的 PID 对应的进程存活即可。

同时核对 `/etc/xiangqi.env` 里的 `CORS_ORIGIN` 必须与浏览器地址栏完全一致（含协议、IP、端口，无尾斜杠）。若用户换过访问地址，此处也要跟着改。

### 4.5 停止与重启

```bash
# 停止
kill $(cat /var/log/xiangqi/server.pid)

# 重启（重复 4.3，注意重新 source 环境变量）
cd /opt/xiangqi/server-java
set -a; source /etc/xiangqi.env; set +a
nohup /usr/lib/jvm/java-21-openjdk-amd64/bin/java \
  -jar /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar \
  > /var/log/xiangqi/server.log 2>&1 &
echo $! > /var/log/xiangqi/server.pid
```

**权衡说明**：`java -jar` 方式启动简单、无需 systemd 单元，但进程崩溃不会自动拉起，服务器重启后也不会自动运行。如需开机自启，可在 `crontab -e` 增加一行（Docker 容器需已设开机自启，故延时启动）：

```bash
@reboot sleep 30; cd /opt/xiangqi/server-java && set -a && . /etc/xiangqi.env && set +a && nohup /usr/lib/jvm/java-21-openjdk-amd64/bin/java -jar /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar > /var/log/xiangqi/server.log 2>&1 &
```

若后续需要崩溃自动重启与日志轮转，再切回 systemd 方案（service 单元模板见 `DEPLOY-LINUX.md` 3.5 节）。

---

## 阶段 5 · 确认 Nginx（服务器端执行）

若上次部署已配置且 IP / 端口未变，Root 与反代不用改，仅验证并重载：

```bash
sudo nginx -t && sudo systemctl reload nginx
curl -I http://127.0.0.1:8080/
```

若尚未配置，按 `DEPLOY-LINUX.md` 第四章建立站点：Root 指向 `/opt/xiangqi/web`，`location /api/` 反代到 `http://127.0.0.1:8082`，并确认 8080 已被安全组放行、80 端口冲突已处理。

---

## 阶段 6 · 端到端验收

| 验收项 | 预期结果 |
|---|---|
| 浏览器访问 `http://124.223.189.189:8080/` | 登录页正常显示，无乱码 |
| 三个演示账号一键登录 | 均能进入大厅 |
| 大厅右侧积分排行榜 | 显示 Top5，当前均为 0 分 |
| 注册重名「弈秋」 | 返回 409「用户名已被占用」 |
| 签到 +1 | 积分从 0 变 1，同日再点提示已签到 |
| `curl http://127.0.0.1:8082/api/health` | `ok:true` 且 `driver:mysql` |

日志排错：`tail -f /var/log/xiangqi/server.log`。若登录/注册报 403，优先核对 `CORS_ORIGIN`；若 MySQL 连接失败，核对 `/etc/xiangqi.env` 中 `DB_PASSWORD` 与 compose 密码一致。
