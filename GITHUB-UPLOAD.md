# 项目上传 GitHub 操作说明

## 一、结论先行

推荐 **HTTPS + 个人访问令牌（PAT）** 方式,仓库先建为 **Private（私有）**。理由:

- 项目含硬编码数据库密码、用户数据备份、部署文档里的公网 IP,直接公开有信息泄露风险。
- 排除构建产物后源码约 400 KB,体积很小,HTTPS 推送不会有传输中断问题。
- 你的网络访问 GitHub 受限,HTTPS（443 端口）比 SSH（22 端口）更容易走通代理。

整体流程四步:**清理敏感项 → 完善 .gitignore → 本地 init/commit → 推送**。

---

## 二、上传前必做:敏感信息清理

以下文件**绝对不能进入仓库**,尤其不要建公开仓库后再补救——Git 历史里的敏感数据即使后续删除也会留存。

| 风险项 | 处理方式 | 说明见下方 |
|---|---|---|
| 备份 SQL | 必须排除并移出目录 | 含 20 处 INSERT,有用户、会话令牌、密码哈希 |
| 硬编码密码 | 已改为环境变量占位 | `docker-compose.yml`、`application.yml`、部署文档均不再含明文密码 |
| Word 文档 | 视情况排除 | 二进制大文件,含本地路径痕迹 |
| 日志与临时文件 | 忽略 | `backend-run.log`、`~$` 开头的 Office 锁文件 |

### 2.1 备份 SQL(最高优先级)

`scripts/backups/xiangqi-before-username-dedup-20261217.sql` 含真实用户表、session 令牌、PBKDF2 密码哈希。处理方式二选一:

```bash
# 方式 A：移到项目外(推荐,本地仍可保留)
mkdir -p /d/code_new/backups
mv /d/code_new/xiangqi-v2/scripts/backups/xiangqi-before-username-dedup-20261217.sql /d/code_new/backups/
rmdir /d/code_new/xiangqi-v2/scripts/backups

# 方式 B：加入 .gitignore 忽略整个目录(见 2.3)
```

### 2.2 硬编码密码

`docker-compose.yml` 的密码已改为环境变量占位(本项目已执行)。本地启动前需先设置环境变量,否则 compose 会拒绝启动:

```yaml
MYSQL_ROOT_PASSWORD: "${MYSQL_ROOT_PASSWORD:?请设置环境变量}"
MYSQL_PASSWORD: "${MYSQL_PASSWORD:?请设置环境变量}"
```

改后本地启动需先 `export` 这两个变量。若不想改,至少保证仓库为 **Private**,并在 README 注明该密码仅用于本地演示。

> 权衡:改成环境变量会让"开箱即用"的本地部署多一步配置。作品集展示通常建议改掉硬编码密码——面试官会认为这是基本安全意识。

### 2.3 完善 .gitignore

现有 `.gitignore` 已排除 `target/`、`node_modules/`、`dist/`、`_deprecated-node-server/`、`*.log`。补充以下条目:

```gitignore
# 数据库备份(含真实数据与密码哈希)
scripts/backups/

# Office 文档与临时锁文件
*.docx
~$*

# 本地运行痕迹
*.pid
```

---

## 三、认证方式选择

| 方式 | 适用场景 | 关键动作 |
|---|---|---|
| HTTPS + PAT | 推荐,网络受限环境友好 | 生成 Token,推送时作为密码 |
| SSH Key | 频繁推送、不想每次输 Token | 配置公钥,走 22 端口 |

**HTTPS + PAT 操作步骤:**

1. GitHub → Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate new token。
2. 勾选 `repo` 权限(私有仓库读写),设置过期时间,生成后**立即复制保存**(只显示一次)。
3. 推送时 Username 填 GitHub 用户名,Password 粘贴该 Token。

**SSH Key 操作步骤:**

```bash
ssh-keygen -t ed25519 -C "你的邮箱"
# 生成后把 ~/.ssh/id_ed25519.pub 全文添加到 GitHub → Settings → SSH and GPG keys
```

---

## 四、完整推送命令

在项目根目录 `D:\code_new\xiangqi-v2` 执行(先用 `git status` 确认无敏感文件被跟踪):

```bash
cd /d/code_new/xiangqi-v2

# 1. 初始化仓库
git init

# 2. 确认忽略生效——重点看输出里没有 backups、.log、.docx、node_modules、target
git status --short

# 3. 暂存全部文件
git add .

# 4. 提交
git commit -m "init: 楚汉棋局在线对战项目（Vue3 + Spring Boot + MySQL + Redis + RocketMQ）"

# 5. 关联远程仓库(在 GitHub 建好空仓库后,复制其 HTTPS 地址)
git remote add origin https://github.com/<你的用户名>/<仓库名>.git

# 6. 推送(首次用 -u 建立上游分支)
git branch -M main
git push -u origin main
```

推送时若提示认证,Username 填 GitHub 用户名,Password 填第三阶段的 PAT(不是登录密码)。

---

## 五、网络受限环境的处理

你的网络访问 GitHub 存在传输中断(github.com 大仓库 clone 会被 reset)。本项目源码很小,通常一次推送即可成功。若仍失败:

```bash
# 查看当前是否已配置代理
git config --global --get http.proxy

# 如有代理软件(假设端口 7890),配置 git 走代理
git config --global http.proxy http://127.0.0.1:7890
git config --global https.proxy http://127.0.0.1:7890

# 推送成功后如不再需要,可取消
git config --global --unset http.proxy
git config --global --unset https.proxy
```

若推送因大文件失败(理论上不会发生,因为构建产物已忽略),检查 `git status` 是否误加了 `target/` 或 `node_modules/`。

---

## 六、后续更新推送

日常改动后只需三步:

```bash
git add .
git commit -m "描述本次改动"
git push
```

查看状态与历史:

```bash
git status          # 工作区状态
git log --oneline   # 提交历史
```

---

## 七、验收清单

推送完成后逐项确认:

- [ ] GitHub 仓库为 Private(若含硬编码密码)或已改为环境变量占位
- [ ] 仓库文件列表无 `scripts/backups/`、无 `*.log`、无 `target/`、无 `node_modules/`
- [ ] 仓库内搜不到任何明文密码(用 GitHub 搜索框搜 `Xq@` 应无结果)
- [ ] README 可正常渲染,启动步骤完整
- [ ] 本地 `git status` 显示 `working tree clean`
