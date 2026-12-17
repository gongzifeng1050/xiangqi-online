-- 从「密码即身份」旧版升级到「系统ID + 密码 / 用户名可重复」新版
-- 用法：mysql -u root -p < scripts/migrate-user-login.sql
-- 注意：旧账号以 password_key 定位、无系统用户名，无法平滑映射，故清空账号与对局后重建结构。

USE xiangqi;

SET FOREIGN_KEY_CHECKS = 0;
DELETE FROM game_events;
DELETE FROM messages;
DELETE FROM moves;
DELETE FROM game_players;
DELETE FROM games;
DELETE FROM sessions;
DROP TABLE IF EXISTS users;
SET FOREIGN_KEY_CHECKS = 1;

CREATE TABLE users (
  id            CHAR(10)     NOT NULL COMMENT '系统分配的唯一用户ID，登录账号',
  username      VARCHAR(32)  NOT NULL COMMENT '用户自填用户名，可重复、可修改，仅作展示',
  nickname      VARCHAR(32)  NOT NULL COMMENT '昵称，可修改',
  password_key  CHAR(64)     NOT NULL DEFAULT '' COMMENT '兼容列：sha256(password)，不参与定位账号',
  password_hash CHAR(128)    NOT NULL COMMENT 'PBKDF2-HMAC-SHA256(password, salt) 十六进制',
  salt          CHAR(32)     NOT NULL COMMENT '随机盐，十六进制',
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  last_login_at DATETIME(3)  NULL,
  PRIMARY KEY (id),
  KEY idx_users_username (username)
) ENGINE=InnoDB COMMENT='用户账号';
