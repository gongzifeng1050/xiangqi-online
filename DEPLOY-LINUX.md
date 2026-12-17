# 楚汉棋局 v5 · Linux 生产部署手册

适用系统：Ubuntu 22.04/24.04、Debian 12、CentOS 7+/Rocky 8、腾讯云/阿里云 CentOS 镜像。
目标：单机部署，Nginx 同源反代，systemd 托管后端，MySQL 8 持久化，Redis 承载共享状态，RocketMQ 承载积分事件异步消费，公网可访问。

本文示例环境：无域名，直接使用公网 IP `124.223.189.189`；服务器 80 端口已被占用，Nginx 改用 **8080** 对外提供服务。最终访问地址为 **<http://124.223.189.189:8080/>**。若你的端口或 IP 不同，全文替换这两个值即可。

## 一、架构与端口

浏览器只访问 Nginx 的 8080；Nginx 把 `/api` 反代到后端 8082，并托管前端静态文件。数据库、Redis、RocketMQ 均仅本机访问，不暴露公网。

| 组件 | 端口 | 说明 |
|---|---|---|
| Nginx | 8080 | 对外入口，静态资源 + `/api` 反向代理；80 已被其他服务占用 |
| Spring Boot | 8082 | 仅监听 127.0.0.1，由 systemd 托管 |
| MySQL 8 | 3307 | Docker 容器映射，持久化对局/积分数据 |
| Redis 7.2 | 6380 | Docker 容器映射，会话/限流/积分缓存共享状态 |
| RocketMQ namesrv | 9876 | Docker 容器映射，服务发现 |
| RocketMQ broker | 10911/10909/10912 | Docker 容器映射，积分事件持久化队列 |
| 前端静态 | 无 | `client/dist` 由 Nginx 直接托管 |

技术栈：Vue 3 + Vite 6（前端）、Spring Boot 3.3.5 + JDK 21（后端）、MySQL 8.0（数据库）、Redis 7.2（共享状态）、RocketMQ 5.3.0（消息队列）。

**新增的中间件职责**：
- **Redis**：会话 token 缓存（多节点共享登录态）、认证限流计数（多节点共享令牌桶）、积分快照缓存。所有访问均带降级，Redis 故障时回源 MySQL 或本地内存，不影响核心玩法。
- **RocketMQ**：积分事件持久化。积分规则为默认 0 分、每日签到 +1、对局胜 +3 / 和 +2 / 负 +1（人机局 AI 不参与）。签到或对局结束时发送事件消息立即返回，消费者异步落库 MySQL（确定性主键幂等去重），保证高峰不丢积分、可回溯流水。

## 二、前置条件

一台 Linux 服务器（建议 2 核 4G 起），已配置 SSH 与安全组。本文命令按 `ubuntu` 这类普通用户书写：**凡涉及系统目录写入、服务管理、防火墙的命令都必须加 `sudo`**（`nginx -t` 也要加，否则会尝试以普通用户写 `/run/nginx.pid` 而报 Permission denied；`user` 指令的 warning 也会随 sudo 消失）。以 root 登录时可去掉 `sudo`。

需要准备的产物：

- 后端 JAR：`server-java/target/xiangqi-server-3.0.0.jar`
- 前端静态目录：`client/dist/`
- 初始化脚本：`schema.sql`、`docker-compose.yml`、`rocketmq-broker.conf`（三者放同一目录）

在有 Maven 的机器上执行构建，再把产物上传到服务器（推荐做法：构建与运行分离，服务器无需安装 Maven）：

```bash
# 构建后端（JDK 21 + Maven 3.9）
export JAVA_HOME=/path/to/jdk-21
mvn -f server-java/pom.xml -DskipTests package

# 构建前端（Node 20+）
cd client && npm install && npm run build
```

## 三、方案 A（推荐）：Docker 托管 MySQL + systemd 运行后端

该方案数据库用容器隔离，应用进程用 systemd 托管，运维最简单，故障恢复清晰。

### 3.1 安装 Docker

Ubuntu/Debian：

```bash
sudo apt-get update
sudo apt-get install -y ca-certificates curl
sudo install -m 0755 -d /etc/apt/keyrings
sudo curl -fsSL https://download.docker.com/linux/ubuntu/gpg -o /etc/apt/keyrings/docker.asc
sudo chmod a+r /etc/apt/keyrings/docker.asc
echo "deb [arch=$(dpkg --print-architecture) signed-by=/etc/apt/keyrings/docker.asc] \
  https://download.docker.com/linux/ubuntu $(. /etc/os-release && echo $VERSION_CODENAME) stable" \
  | sudo tee /etc/apt/sources.list.d/docker.list >/dev/null
sudo apt-get update && sudo apt-get install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
sudo systemctl enable --now docker
```

CentOS/Rocky：

```bash
sudo yum install -y yum-utils
sudo yum-config-manager --add-repo https://download.docker.com/linux/centos/docker-ce.repo
sudo yum install -y docker-ce docker-ce-cli containerd.io docker-compose-plugin
sudo systemctl enable --now docker
```

安装后建议把当前用户加入 `docker` 组，避免每条命令都要 `sudo`；加入后需重新登录 shell 才生效：

```bash
sudo usermod -aG docker $USER
newgrp docker
docker version          # 客户端与服务端均能连接
docker compose version  # 确认 Compose 插件可用
```

若服务器无法访问 Docker 官方源，任选其一：

- **系统源快速安装**（最省事，Ubuntu 打包版版本略旧但满足本项目）：`sudo apt update && sudo apt install -y docker.io docker-compose-v2`
- **国内镜像源**：用阿里云/腾讯云的 Docker CE 镜像地址替换命令中的 `download.docker.com`
- **不使用容器**：跳过本节，直接采用第六节的原生 MySQL 方案（需自行安装 MySQL 8）

#### 配置镜像加速（国内服务器必做）

国内服务器直连 Docker Hub 会被解析到海外 IP 并超时，典型报错：
`Head "https://registry-1.docker.io/v2/library/mysql/manifests/8.0": i/o timeout`。
拉取镜像前先配置加速器。腾讯云 CVM / 轻量应用服务器优先用官方内网源，另附通用源兜底：

```bash
sudo mkdir -p /etc/docker
sudo tee /etc/docker/daemon.json >/dev/null <<'EOF'
{
  "registry-mirrors": [
    "https://mirror.ccs.tencentyun.com",
    "https://docker.xuanyuan.me",
    "https://docker.1ms.run",
    "https://docker.m.daocloud.io"
  ]
}
EOF
python3 -m json.tool /etc/docker/daemon.json   # 校验 JSON 合法
sudo systemctl daemon-reload
sudo systemctl restart docker
docker info | grep -A 6 "Registry Mirrors"      # 确认加速地址已加载
```

> 注意：腾讯云内网源 `mirror.ccs.tencentyun.com` **仅在腾讯云 CVM / 轻量服务器内网可用**；非腾讯云机器请删除该条，保留后面的通用源。若 `daemon.json` 已有其他配置（如 `log-driver`），需合并进同一个 JSON 对象，切勿用 `>>` 追加出第二段 `{...}`。

先单拉一次镜像验证加速生效：

```bash
docker pull mysql:8.0
```

能正常下载后，再执行 3.2。

### 3.2 启动 MySQL 容器

把 `docker-compose.yml` 与 `schema.sql` 放到同一目录。如需修改密码，须在两处文件同步三个值（保持默认则可跳过）：

- `docker-compose.yml`：`MYSQL_ROOT_PASSWORD`、`MYSQL_PASSWORD`
- `server-java/src/main/resources/application.yml`：`DB_PASSWORD` 默认值（或部署时用 `/etc/xiangqi.env` 覆盖），必须与 `MYSQL_PASSWORD` 相同

```yaml
MYSQL_ROOT_PASSWORD: "请替换为强密码"
MYSQL_PASSWORD: "请替换为强密码"
```

> 注意：数据卷 `xiangqi-mysql-data` 初始化后，改 compose 密码不会生效，需 `docker compose down -v` 清卷重建（清空数据），或进容器用 `ALTER USER` 修改。

随后启动：

```bash
docker compose up -d
docker ps --filter name=xiangqi-mysql-v2
```

容器首次启动会自动执行 `schema.sql` 建库建表并播种三个演示账号。健康检查可用：

```bash
docker exec xiangqi-mysql-v2 sh -c 'mysqladmin ping -uroot -p"$MYSQL_ROOT_PASSWORD"'
```

正常输出 `mysqld is alive`。

> 注意 `-p` 的写法：`-p 密码`（有空格）或只写 `-p` 后交互回车，都等于**空密码**，会报 `Access denied ... (using password: NO)`。密码必须紧跟 `-p`，形如 `-p'你的密码'`。上面的写法直接读取容器内环境变量，既不会写错，也不会把密码留在 shell 历史里。

数据存放在 Docker 命名卷 `xiangqi-mysql-data`，容器重建不会丢失数据。

#### 3.2.1 Redis 与 RocketMQ

`docker-compose.yml` 已包含 Redis、RocketMQ namesrv 与 broker 三个服务，复用本地镜像 `redis:7.2-alpine` 与 `apache/rocketmq:5.3.0`（无需重新拉取，若服务器首次部署需从镜像源拉取一次）。执行 `docker compose up -d` 时四者一并启动：

```bash
docker compose ps                                  # 四个容器均为 Up/healthy
docker exec xiangqi-redis-v2 redis-cli ping        # PONG
docker logs xiangqi-rocketmq-broker | grep 'boot success'   # broker 启动成功
```

**关键配置 `brokerIP1`**：这是 broker 注册到 namesrv 后返回给客户端的连接地址，客户端会直接连它。单机部署（客户端与 broker 同机、端口已映射）默认 `127.0.0.1` 即可。若后端应用跑在**另一台机器**，必须通过环境变量覆盖为服务器的内网 IP，否则客户端拿到 `127.0.0.1` 会连到自己而失败：

```bash
ROCKETMQ_BROKER_IP=10.0.0.5 docker compose up -d broker
```

`brokerIP1` 的覆盖由 compose 的 `sed` 命令在启动时写入临时配置，不修改挂载的 `rocketmq-broker.conf`。该配置文件还开启了自动建 topic（`autoCreateTopicEnable=true`），因此首次发送积分事件无需手工建 topic。

> 说明：演示环境未给 broker 挂载持久化卷（RocketMQ 5.3.0 自定义存储路径与卷挂载组合会触发 `ScheduleMessageService` 空指针），消息存于容器内。积分的最终一致性由 MySQL `point_events` 表保证，容器重建最多丢失尚未消费的少量事件。生产环境如需 broker 消息持久化，应单独调优存储路径与卷挂载后再启用。

### 3.3 安装 JDK 21

Ubuntu 24.04 可直接：

```bash
sudo apt update && sudo apt install -y openjdk-21-jre-headless
```

**关键：apt 安装的 JDK 21 路径是 `/usr/lib/jvm/java-21-openjdk-amd64/bin/java`，不会自动覆盖系统默认的 `java`。** 若服务器已有旧版本（如 JDK 17），直接敲 `java -jar` 会因版本过低报 `UnsupportedClassVersionError: class file version 65.0`（65=Java 21，61=Java 17）。用以下任一方式解决：

```bash
# 方式 A（推荐）：不改系统默认，启动时显式用 21 的绝对路径
/usr/lib/jvm/java-21-openjdk-amd64/bin/java -version    # 确认输出 21.x

# 方式 B：把系统默认 java 切到 21，之后可直接敲 java
sudo update-alternatives --config java                   # 选择 java-21-openjdk 对应序号
java -version                                            # 确认输出 21.x
```

Ubuntu 22.04 / CentOS 若仓库无 21 版本，使用解压方式（下载源按网络可达性选择 Adoptium 或清华镜像）：

```bash
mkdir -p /usr/lib/jvm
tar -xzf OpenJDK21U-jre_x64_linux_hotspot_21.tar.gz -C /usr/lib/jvm
mv /usr/lib/jvm/jdk-21* /usr/lib/jvm/jdk-21
```

最终确认对应路径的 `java -version` 输出 21.x。JAR 由 JDK 21 编译，低于 21 的运行时一律无法启动。

### 3.4 部署应用产物（仅上传文件，不启动）

本节只把构建好的文件传到服务器。**启动动作在 3.5**：那里用 systemd 托管，其 `ExecStart` 本质就是 `java -jar`，只是额外提供了开机自启、崩溃自动重启和日志重定向——生产环境不建议用裸 `java -jar` 前台进程。

先在服务器建目录并授权给当前登录用户（你的环境是 `ubuntu`，默认无 `/opt` 写权限）：

```bash
sudo mkdir -p /opt/xiangqi/server-java /opt/xiangqi/web /var/log/xiangqi
sudo chown -R ubuntu:ubuntu /opt/xiangqi /var/log/xiangqi
```

在本机执行上传（`ubuntu` 换成你的实际 SSH 用户名）：

```bash
scp target/xiangqi-server-3.0.0.jar ubuntu@服务器IP:/opt/xiangqi/server-java/
scp -r client/dist/* ubuntu@服务器IP:/opt/xiangqi/web/
```

目录约定：JAR 在 `/opt/xiangqi/server-java/`，前端静态文件在 `/opt/xiangqi/web/`，日志在 `/var/log/xiangqi/`。

> 若只是临时验证、不用 systemd，也可手动后台启动。注意三点：**必须先完成上面的 `chown` 授权**（否则 `>` 重定向报 `Permission denied`）；**必须用 JDK 21 的 java**（否则报 `UnsupportedClassVersionError: class file version 65.0`）；**必须设置 `CORS_ORIGIN` 为实际访问地址**（否则登录/注册等 POST 请求返回 403）：
> ```bash
> export CORS_ORIGIN=http://124.223.189.189:8080
> export REDIS_HOST=127.0.0.1 REDIS_PORT=6380          # Redis 单机默认值，可省略
> export ROCKETMQ_NAMESRV=127.0.0.1:9876               # namesrv 地址，可省略
> nohup /usr/lib/jvm/java-21-openjdk-amd64/bin/java -jar \
>   /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar > /var/log/xiangqi/server.log 2>&1 &
> tail -f /var/log/xiangqi/server.log   # 观察启动日志，出现 Started XiangqiApplication 即成功
> ```
> 若已按 3.3 节用 `update-alternatives` 把默认 java 切到 21，也可直接写 `java -jar`。这种方式重启服务器后不会自动拉起，仅适合调试。

### 3.5 配置环境变量与 systemd（按需）

**systemd 部分可跳过，但环境变量部分必须处理。** 采用 3.4 的手动 `java -jar` 方式时：

- `DB_PASSWORD` 可跳过——compose 中的 `MYSQL_PASSWORD` 与 `application.yml` 默认值一致；
- **`CORS_ORIGIN` 必须显式设置为 `http://124.223.189.189:8080`**。浏览器对 POST 请求会携带 `Origin` 头，Spring 会校验它；默认值 `http://127.0.0.1:8083` 不匹配会直接返回 403，表现为登录、注册、演示账号点击全部失败。同源反代不等于可以省略此项。

若需要**开机自启、崩溃自动拉起**，再执行本节的 systemd 部分。从手动方式切换到 systemd 前，先停掉手动启动的进程，避免 8082 端口被占用。

创建环境变量文件（权限设为仅 root 可读，普通用户须用 `sudo tee`）：

```bash
sudo tee /etc/xiangqi.env >/dev/null <<'EOF'
DB_PASSWORD=与 compose 中 MYSQL_PASSWORD 一致
CORS_ORIGIN=http://124.223.189.189:8080
REDIS_HOST=127.0.0.1
REDIS_PORT=6380
ROCKETMQ_NAMESRV=127.0.0.1:9876
# 如需改 topic/消费组名称，可加 ROCKETMQ_TOPIC_POINTS、ROCKETMQ_CONSUMER_GROUP、ROCKETMQ_PRODUCER_GROUP
EOF
sudo chmod 600 /etc/xiangqi.env
```

创建服务单元 `/etc/systemd/system/xiangqi.service`：

```ini
[Unit]
Description=Xiangqi Spring Boot Server
After=network-online.target docker.service
Wants=network-online.target

[Service]
Type=simple
User=root
WorkingDirectory=/opt/xiangqi/server-java
EnvironmentFile=/etc/xiangqi.env
ExecStart=/usr/lib/jvm/java-21-openjdk-amd64/bin/java -jar /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar
Restart=on-failure
RestartSec=10
StandardOutput=append:/var/log/xiangqi/server.log
StandardError=append:/var/log/xiangqi/server.log

[Install]
WantedBy=multi-user.target
```

上面的 `ExecStart` 按 3.3 节 apt 安装 JDK 21 的默认路径填写。若用解压方式安装，把 java 路径改为实际路径（可用 `readlink -f $(which java)` 解析确认）。

启动并设为开机自启：

```bash
sudo systemctl daemon-reload
sudo systemctl enable --now xiangqi
sudo systemctl status xiangqi
curl http://127.0.0.1:8082/api/health
```

健康接口返回 `{"ok":true,...}` 且 `database.driver` 为 `mysql` 即表示后端与数据库连通。

## 四、Nginx 配置

安装 Nginx（`sudo apt-get install -y nginx` 或 `sudo yum install -y nginx`）。由于 80 端口已被占用，先确认 8080 空闲：

```bash
ss -lntp | grep -E ':(80|8080)\b'   # 80 会看到占用者；8080 应无输出
```

**关键：Ubuntu 安装后默认站点 `/etc/nginx/sites-enabled/default` 仍监听 80。既然 80 已被占用，必须禁用它，否则 `systemctl start nginx` 会因 `bind() to 0.0.0.0:80 failed (98: Address already in use)` 直接失败**：

```bash
sudo grep -rn 'listen.*80' /etc/nginx/ 2>/dev/null   # 列出仍在监听 80 的配置文件
sudo unlink /etc/nginx/sites-enabled/default         # 若文件不存在可跳过
```

`/etc/nginx/conf.d/` 属于 root，普通用户直接 `vi` 保存会报 `E212: Can't open file for writing`，必须用 `sudo`：

```bash
sudo mkdir -p /etc/nginx/conf.d
sudo vi /etc/nginx/conf.d/xiangqi.conf
```

无域名时 `server_name` 直接写公网 IP，配置内容如下：

```nginx
server {
    listen 8080;
    server_name 124.223.189.189;

    root /opt/xiangqi/web;
    index index.html;

    # 单页应用刷新回退：前端路由/刷新恢复依赖此规则
    location / {
        try_files $uri $uri/ /index.html;
    }

    # 反向代理到后端；SSE 必须关闭缓冲，否则实时推送会被延迟或卡住
    location /api/ {
        proxy_pass http://127.0.0.1:8082;
        proxy_http_version 1.1;
        proxy_set_header Connection "";
        proxy_set_header Host $host;
        proxy_set_header X-Real-IP $remote_addr;
        proxy_set_header X-Forwarded-For $proxy_add_x_forwarded_for;
        proxy_buffering off;
        proxy_cache off;
        proxy_read_timeout 3600s;
        chunked_transfer_encoding on;
    }

    # 静态资源缓存
    location /assets/ {
        expires 7d;
        add_header Cache-Control "public, immutable";
    }
}
```

检查并生效：

```bash
sudo nginx -t && sudo systemctl enable --now nginx && sudo systemctl reload nginx
```

两个关键点：`try_files ... /index.html` 保证浏览器刷新后仍能进入前端应用（刷新恢复对局依赖此行为）；`proxy_buffering off` 保证 SSE 实时事件流不被 Nginx 缓冲。

配置生效后，浏览器访问 **<http://124.223.189.189:8080/>**。若打不开，按顺序检查：云安全组是否放行 8080、系统防火墙是否放行 8080、`systemctl status nginx`、`tail -f /var/log/nginx/error.log`。

当前为纯 HTTP + IP 访问，无域名、无 HTTPS。若将来申请了域名并配置 HTTPS，在 443 块中复用同样的 `/api` 反代与 SSE 配置，并把 `CORS_ORIGIN` 改为 `https://你的域名`；此时若仍用 8080 提供 HTTP，`server_name` 也需改为域名。

## 五、防火墙与安全组

服务器内部端口不应对公网开放，只放行 SSH 与 Nginx 的 8080：

```bash
# 使用 ufw（Ubuntu）
sudo ufw allow 22/tcp
sudo ufw allow 8080/tcp
sudo ufw enable

# 使用 firewalld（CentOS）
sudo firewall-cmd --permanent --add-port=8080/tcp
sudo firewall-cmd --reload
```

云厂商安全组（腾讯云"防火墙"）同样只放行 **22 与 8080**，来源填 `0.0.0.0/0`；原先为 80 放行的规则可以保留给占用 80 的其他服务，但本应用不使用它。8082 与 3307 严禁对公网开放。

> 检查顺序：先在云控制台确认 8080 已放行，再检查系统防火墙。若 80 的安全组规则开着但 8080 没开，浏览器访问 `http://124.223.189.189:8080/` 会直接超时，与 Nginx 配置无关。

## 六、方案 B：原生安装 MySQL（不使用 Docker）

若服务器不便运行容器，可直接安装 MySQL 8，此时默认端口为 3306，需同步修改后端配置。

Ubuntu：

```bash
sudo apt-get install -y mysql-server
```

CentOS/Rocky：

```bash
sudo yum install -y mysql-server
sudo systemctl enable --now mysqld
```

初始化账号与库：

```bash
mysql -uroot <<'SQL'
CREATE DATABASE IF NOT EXISTS xiangqi CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
CREATE USER IF NOT EXISTS 'xiangqi'@'127.0.0.1' IDENTIFIED BY '请替换为强密码';
GRANT ALL PRIVILEGES ON xiangqi.* TO 'xiangqi'@'127.0.0.1';
FLUSH PRIVILEGES;
SQL
mysql -uxiangqi -p xiangqi < schema.sql
```

然后修改 systemd 的 `EnvironmentFile`，追加数据源地址覆盖（Spring Boot 支持环境变量覆盖配置）：

```bash
sudo tee -a /etc/xiangqi.env >/dev/null <<'EOF'
SPRING_DATASOURCE_URL=jdbc:mysql://127.0.0.1:3306/xiangqi?useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&allowPublicKeyRetrieval=true&useSSL=false
EOF
sudo systemctl daemon-reload && sudo systemctl restart xiangqi
```

其余 JDK、systemd、Nginx 步骤与方案 A 一致。权衡：原生方案少一层容器、资源占用略低，但升级 MySQL 与备份恢复需自行处理；容器方案隔离性更好、重建一致性强。

## 七、配置参考

后端 `application.yml` 的关键项均可用环境变量覆盖：

| 环境变量 | 作用 |
|---|---|
| `DB_PASSWORD` | 应用账号 `xiangqi` 的密码，**必须与 compose 中的 `MYSQL_PASSWORD` 一致**；若 compose 改过密码，须在 `/etc/xiangqi.env` 中显式覆盖，否则后端启动报 Access denied |
| `SPRING_DATASOURCE_URL` | JDBC 地址，原生 MySQL 改为 3306 |
| `CORS_ORIGIN` | 允许的来源，**必须设为实际访问地址 `http://124.223.189.189:8080`**；浏览器 POST 会带 `Origin` 头，不匹配则登录/注册返回 403 |
| `SERVER_PORT` | 后端端口，默认 8082 |
| `REDIS_HOST` / `REDIS_PORT` | Redis 地址，默认 `127.0.0.1` / `6380`；跨机部署改为 Redis 所在主机与端口 |
| `ROCKETMQ_NAMESRV` | namesrv 地址，默认 `127.0.0.1:9876`；跨机部署改为实际地址 |
| `ROCKETMQ_TOPIC_POINTS` | 积分事件 topic，默认 `xq-point-events` |
| `ROCKETMQ_CONSUMER_GROUP` / `ROCKETMQ_PRODUCER_GROUP` | 消费组/生产组，默认 `xq-points-consumer` / `xq-points-producer` |
| `ROCKETMQ_BROKER_IP`（compose） | broker 注册给客户端的地址，默认 `127.0.0.1`；客户端跨机时改为服务器内网 IP，见 3.2.1 |

注意：`app.cors-origin` 默认 `http://127.0.0.1:8083`，仅用于本地 Vite 开发。生产环境**必须**通过环境变量把它改为浏览器实际访问的地址（本文为 `http://124.223.189.189:8080`）。虽然前端经 Nginx 同源反代到 `/api`，但浏览器对 POST 请求仍会携带 `Origin` 头，Spring 的 CORS 校验不通过会直接返回 403——这与是否同源无关。手动 `java -jar` 方式用 `export CORS_ORIGIN=...`，systemd 方式写入 `/etc/xiangqi.env`。

## 八、运维任务

### 8.1 备份

容器方案（逻辑备份）：

```bash
docker exec xiangqi-mysql-v2 sh -c 'mysqldump -uroot -p"$MYSQL_ROOT_PASSWORD" --single-transaction xiangqi' \
  > /backup/xiangqi_$(date +%F).sql
```

原生方案把 `docker exec ...` 换成直接 `mysqldump`。建议加入 crontab 每日执行并保留最近 7 份。

### 8.2 升级应用

```bash
sudo systemctl stop xiangqi
cp /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar /opt/xiangqi/server-java/xiangqi-server-3.0.0.jar.bak
# 上传新 JAR 覆盖
sudo systemctl start xiangqi
curl http://127.0.0.1:8082/api/health
```

若数据库结构有变更（例如从旧版本升级需新增列），先按变更说明执行 `ALTER TABLE` 或重新执行对应迁移脚本，再启动应用。

#### 全量重建 vs 增量升级（重要）

升级已有数据的服务器时，**不要全量重建**：`docker compose down -v` 会清空数据卷 `xiangqi-mysql-data`，丢失全部对局与积分。正确做法是分层处理：

| 层 | 做法 | 说明 |
|---|---|---|
| 前端 `client/dist` | 全量覆盖 | 纯静态文件，直接 `rm -rf` 后上传新目录 |
| 后端 JAR | 全量覆盖 | 先 `systemctl stop` 再覆盖，避免文件被占用 |
| Nginx / compose / systemd | 无需改动 | 本次端口与代理配置未变 |
| MySQL 数据库 | 只做增量迁移 | 执行 `ALTER` 或迁移脚本，不清卷 |

若确实要从零全量重建（如换新服务器、数据可丢弃），才用 `docker compose down -v && docker compose up -d`，容器首次启动会自动执行最新版 `schema.sql` 建库并建好唯一索引，此时无需再跑增量脚本。

**本次「排行榜 + 用户名唯一」升级的数据库增量迁移**：执行 `scripts/upgrade-unique-username.sql`（先备份），它完成三件事——盘点重名、清理重名账号及其对局、加 `uk_users_username` 唯一索引。前端上传新 `dist`、后端上传新 JAR 并重启即可，无需动 Nginx 与中间件。

### 8.3 日志与悔棋数据

后端日志：`tail -f /var/log/xiangqi/server.log`。走子流水保存在 `moves` 表，其 `state_before` 列记录每步走子前的完整状态快照，用于悔棋精确回滚；服务重启后会从数据库重新装载活动对局，快照随记录一同持久化，因此重启前后悔棋行为一致。`game_events` 表记录 `undo` 事件，可审计悔棋操作。

### 8.4 演示账号

`schema.sql` 末尾幂等播种三个演示账号（弈秋 `UDEMO00001`、梅西 `UDEMO00002`、C罗 `UDEMO00003`），登录密码为六位数字，可在登录页的演示账号卡片一键登录（无需手输）。生产部署建议删除 `schema.sql` 中的演示账号 INSERT 段，并在库中执行清理：

```bash
mysql -uxiangqi -p xiangqi -e "DELETE FROM users WHERE id LIKE 'UDEMO%';"
```

删除前请确认无演示对局仍在进行，否则外键约束会阻止删除。

### 8.5 中文乱码修复

**现象**：大厅、历史对局的用户名显示为 `å¼ç§‹`、`Cç½—` 这类乱码，而登录页演示账号卡片名称正常（前端写死）。

**根因**：`docker compose up -d` 首次执行 `schema.sql` 时，mysql 客户端连接字符集不是 UTF-8，"弈秋"的 UTF-8 字节 `E5 BC 88 E7 A7 8B` 被当作 Latin-1 字符重新编码存库，形成双重编码。后端 JDBC 已配置 `characterEncoding=utf8`，不影响运行时注册写入。

**诊断**：查看库中实际字节。正常应为 `E5BC88E7A78B`；若显示 `C3A5C2BCC288...` 之类的长串即为双重编码：

```bash
docker exec xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N xiangqi -e "SELECT id, HEX(username) FROM users WHERE id LIKE '\''UDEMO%'\'';"'
```

**修复**：用 `UNHEX` 直接写入正确的 UTF-8 字节，不依赖客户端字符集，执行后刷新前端页面即可生效（无需重启后端）：

```bash
docker exec -i xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" xiangqi' <<'SQL'
SET NAMES utf8mb4;
UPDATE users SET username = CONVERT(UNHEX('e5bc88e7a78b') USING utf8mb4), nickname = CONVERT(UNHEX('e5bc88e7a78b') USING utf8mb4) WHERE id = 'UDEMO00001';
UPDATE users SET username = CONVERT(UNHEX('e6a285e8a5bf') USING utf8mb4), nickname = CONVERT(UNHEX('e6a285e8a5bf') USING utf8mb4) WHERE id = 'UDEMO00002';
UPDATE users SET username = CONVERT(UNHEX('43e7bd97') USING utf8mb4), nickname = CONVERT(UNHEX('43e7bd97') USING utf8mb4) WHERE id = 'UDEMO00003';
SELECT id, username, HEX(username) FROM users WHERE id LIKE 'UDEMO%';
SQL
```

三条 UPDATE 的字节分别对应：弈秋 `e5bc88e7a78b`、梅西 `e6a285e8a5bf`、C罗 `43e7bd97`。

**根治**：本地 `schema.sql` 已在 `USE xiangqi` 后加入 `SET NAMES utf8mb4;`，并把三个演示账号的用户名改为 `CONVERT(UNHEX(...) USING utf8mb4)` 写法。重新上传该文件并清卷重建（`docker compose down -v && docker compose up -d`，会清空数据）后即可从源头避免。已有数据卷不重建时，按上面的 UPDATE 修复即可。

## 九、部署后验收

按顺序验证，全部通过即完成部署：

```bash
curl -I http://124.223.189.189:8080/                       # 200，返回前端页面
curl http://124.223.189.189:8080/api/health                # {"ok":true,...}
curl http://124.223.189.189:8080/api/endgames              # 含残局列表
sudo systemctl is-active xiangqi                           # active
docker ps --filter name=xiangqi                            # mysql/redis/namesrv/broker 四个容器均 healthy
docker exec xiangqi-redis-v2 redis-cli ping                # PONG
docker logs xiangqi-rocketmq-broker | grep 'boot success'  # broker 启动成功
```

浏览器验收：打开首页确认三种模式入口；用演示账号或注册账号登录；创建人机局走一步后点击「悔棋」，确认回到己方回合且棋子复位；刷新页面确认自动回到未完成对局。

积分链路验收（登录后）：点击顶栏「签到 +1」按钮，约 1 秒后积分加 1，按钮变为「已签到 ✓」，同日再次点击无效；完成一局对战（胜 +3 / 和 +2 / 负 +1）后再核对。三层一致性检查：

```bash
curl -H "Authorization: Bearer <你的token>" http://127.0.0.1:8080/api/points/me   # points、signedToday、wins/draws/losses，source=cache
docker exec xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N xiangqi -e "SELECT points,total_signin,wins,draws,losses FROM user_points WHERE user_id=\"UDEMO00001\";"'
docker exec xiangqi-redis-v2 redis-cli get xq:points:UDEMO00001                    # 与 MySQL 一致
docker exec xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" -N xiangqi -e "SELECT event_id,event_type,delta,status FROM point_events WHERE user_id=\"UDEMO00001\";"'  # signin:用户:日期 / game:对局:用户
```

## 十、故障排查

| 现象 | 根因 | 处理 |
|---|---|---|
| `nginx -t` 通过但 `systemctl enable --now nginx` 失败 | 默认站点占用 80，或配置有 `listen 80` 冲突 | `sudo journalctl -u nginx.service -n 50 --no-pager` 查具体错误；`sudo unlink /etc/nginx/sites-enabled/default` 后 `sudo systemctl restart nginx` |
| 登录/注册/演示账号点击返回 403 | `CORS_ORIGIN` 仍是默认值 `http://127.0.0.1:8083`，浏览器 POST 携带的 `Origin` 不被接受 | 设置 `CORS_ORIGIN=http://124.223.189.189:8080` 并重启后端；手动启动用 `export`，systemd 用 `/etc/xiangqi.env` |
| 浏览器 `ERR_CONNECTION_REFUSED` | Nginx 未运行，或云安全组未放行 8080 | 先在服务器 `curl -I http://127.0.0.1:8080/` 验证本机；本机 200 则去腾讯云安全组放行 8080；本机拒绝则查上一条 |
| 用户名/大厅/历史对局中文显示为 `å¼ç§‹` 这类乱码 | 首次导入 `schema.sql` 时 mysql 客户端连接字符集非 UTF-8，中文被双重编码存库 | 按下方「8.5 中文乱码修复」用 `UNHEX` 覆写三个演示账号；`schema.sql` 已加 `SET NAMES utf8mb4` 与 UNHEX 种子，重建容器可根治 |
| 地址栏写成 `124.223.189.8080` | IP 少一段、端口写成点号 | 正确地址为 `http://124.223.189.189:8080/`，协议头、四段 IP、英文冒号缺一不可 |
| 前端 200 但接口 404 | Nginx 未正确反代 `/api` | 检查 `proxy_pass` 与 `location /api/` 配置并 reload |
| 页面刷新后 404 | 缺少 SPA 回退规则 | 确认 `try_files $uri $uri/ /index.html` |
| SSE 实时推送无反应 | Nginx 缓冲了事件流 | 设置 `proxy_buffering off`，检查超时配置 |
| 后端起不来，日志含 Access denied | 数据库密码不一致 | 核对 `DB_PASSWORD` 与 MySQL 实际密码 |
| 后端启动失败，日志含 Kafka/RocketMQ 连接超时或 consumer group 报错 | namesrv 地址错误或 broker 未注册 | `docker logs xiangqi-rocketmq-broker \| grep 'boot success'` 确认 broker 就绪；核对 `ROCKETMQ_NAMESRV`；跨机部署核对 `ROCKETMQ_BROKER_IP` |
| 签到或对局结束后积分长时间不变 | MQ 消费有初次负载均衡延迟，或 broker 未启动 | 查后端日志 `积分事件消费成功`；`docker logs xiangqi-rocketmq-broker`；确认消费组进度 `./mqadmin consumerProgress -n namesrv:9876 -g xq-points-consumer` |
| 同日无法再次签到 / 对局积分未到账 | 签到已由 Redis 标记与 MySQL 确定性事件拦截，属预期；对局结算的 AI 方不计分 | 核对 `point_events` 的 `event_id`：`signin:用户:日期` 表示已签到，`game:对局:用户` 表示该局已结算；如需重置演示数据，清空 `point_events` 并把 `user_points` 统计列归零，同时删除 Redis 的 `xq:points:*`、`xq:signin:*` 键 |
| 积分与数据库不一致 | Redis 缓存陈旧 | 消费者每次消费后按 MySQL 真值刷新缓存；异常时删缓存 `docker exec xiangqi-redis-v2 redis-cli del xq:points:<用户ID>` 后重新查询回填 |
| Redis 服务不可用但登录仍正常 | 设计如此：会话/限流/积分均带降级回源 MySQL 或本地内存 | 恢复 Redis 后缓存自动回填；无需重启后端 |
| 健康接口连不上数据库 | JDBC 地址/端口错误 | 容器方案 3307，原生方案 3306，确认 `SPRING_DATASOURCE_URL` |
| 悔棋提示缺少快照 | 对局由旧版本创建 | 旧数据无 `state_before`，新走子后即可正常悔棋 |
| 中文显示乱码 | 数据库/连接字符集不一致 | 库与表用 utf8mb4，JDBC URL 含 `characterEncoding=utf8` |

更多背景与接口说明见 `README.md`，逐项验收见 `验收清单.md`。
