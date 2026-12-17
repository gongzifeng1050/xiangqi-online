-- 楚汉棋局 v5 · 增量升级脚本：用户名全局唯一
-- 适用：已部署且数据卷已有数据的服务器（存量库），不要重建容器/清卷。
-- 背景：从「用户名可重复」升级为「全局唯一」，需先清理存量重名，再加唯一索引。
-- 用法：docker exec -i xiangqi-mysql-v2 sh -c 'mysql -uroot -p"$MYSQL_ROOT_PASSWORD" --default-character-set=utf8mb4 xiangqi' < scripts/upgrade-unique-username.sql
-- 前置：务必先备份（见 DEPLOY-LINUX.md 8.1），本脚本删除重名账号及其对局，不可逆。

SET NAMES utf8mb4;
USE xiangqi;

-- ---------------------------------------------------------------------------
-- 第 1 步：盘点重名（只读）。执行后人工确认要保留哪条，默认保留三个演示号。
-- ---------------------------------------------------------------------------
SELECT '=== 重名用户（需人工确认保留项）===' AS step;
SELECT username, COUNT(*) AS cnt, GROUP_CONCAT(id ORDER BY created_at) AS ids
FROM users GROUP BY username HAVING cnt > 1;

-- ---------------------------------------------------------------------------
-- 第 2 步：清理重名账号及其对局（按需手动调整下面的 ID 清单）。
-- 原则：保留 UDEMO00001/2/3 等要留的账号，删除其余同名账号。
-- 注意：games 表三个外键为 NO ACTION，必须先删对局，再删用户；
--       删对局会级联清理 moves / messages / game_events / game_players。
-- 下面示例删除本地已确认的 5 个重复测试号；服务器如无这些 ID，本步执行无副作用。
-- ---------------------------------------------------------------------------
START TRANSACTION;

DELETE FROM games WHERE creator_id IN (
  'UR94EPM8GP','UJQX6K9798','U74T4YBHKK','UVJ69TXS98','UFLMCP3Z4R'
);

DELETE FROM users WHERE id IN (
  'UR94EPM8GP','UJQX6K9798','U74T4YBHKK','UVJ69TXS98','UFLMCP3Z4R'
);

COMMIT;

-- ---------------------------------------------------------------------------
-- 第 3 步：加唯一索引（若已存在则跳过）。MySQL 用 information_schema 条件建索引。
-- ---------------------------------------------------------------------------
SELECT '=== 加唯一索引 ===' AS step;
SET @has_idx = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'xiangqi' AND TABLE_NAME = 'users' AND INDEX_NAME = 'uk_users_username'
);
SET @has_old = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = 'xiangqi' AND TABLE_NAME = 'users' AND INDEX_NAME = 'idx_users_username'
);
SET @sql_drop = IF(@has_old > 0,
  'ALTER TABLE users DROP INDEX idx_users_username', 'SELECT 1');
PREPARE stmt_drop FROM @sql_drop; EXECUTE stmt_drop; DEALLOCATE PREPARE stmt_drop;
SET @sql_add = IF(@has_idx = 0,
  'ALTER TABLE users ADD UNIQUE KEY uk_users_username (username)', 'SELECT 1');
PREPARE stmt_add FROM @sql_add; EXECUTE stmt_add; DEALLOCATE PREPARE stmt_add;

-- ---------------------------------------------------------------------------
-- 第 4 步：验收（重名应为 0 行；唯一索引应存在）
-- ---------------------------------------------------------------------------
SELECT '=== 验收：重名应为空 ===' AS step;
SELECT username, COUNT(*) AS cnt FROM users GROUP BY username HAVING cnt > 1;

SELECT '=== 验收：唯一索引 ===' AS step;
SHOW INDEX FROM users WHERE Key_name = 'uk_users_username';
