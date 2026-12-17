-- 楚汉棋局 v2 · MySQL 8 数据库结构
-- 由 docker-compose 在首次启动时自动执行；也可手动：mysql -u root -p < schema.sql

CREATE DATABASE IF NOT EXISTS xiangqi
  CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE xiangqi;

-- 关键：显式指定导入连接字符集。docker-entrypoint-initdb.d 调用 mysql 客户端时，
-- 若系统 locale 为 C/POSIX，客户端可能以 latin1 连接，导致本文件中的中文被双重编码。
SET NAMES utf8mb4;

-- 用户：登录凭据为「系统分配的用户ID + 6 位数字密码」。
-- username 由用户自填、可修改、全局唯一（唯一索引 uk_users_username），仅作展示；账号定位依赖主键 id。
-- password_hash = PBKDF2-HMAC-SHA256(password, salt)，不保存明文。
CREATE TABLE IF NOT EXISTS users (
  id            CHAR(10)     NOT NULL COMMENT '系统分配的唯一用户ID，登录账号，如 U7K3M9Q2A',
  username      VARCHAR(32)  NOT NULL COMMENT '用户自填用户名，全局唯一、可修改，仅作展示',
  nickname      VARCHAR(32)  NOT NULL COMMENT '昵称，可修改',
  password_key  CHAR(64)     NOT NULL DEFAULT '' COMMENT '兼容列：sha256(password)，不参与定位账号',
  password_hash CHAR(128)    NOT NULL COMMENT 'PBKDF2-HMAC-SHA256(password, salt) 十六进制',
  salt          CHAR(32)     NOT NULL COMMENT '随机盐，十六进制',
  created_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  updated_at    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  last_login_at DATETIME(3)  NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_users_username (username)
) ENGINE=InnoDB COMMENT='用户账号';

-- 会话：Bearer token，7 天有效
CREATE TABLE IF NOT EXISTS sessions (
  token      CHAR(64)    NOT NULL,
  user_id    CHAR(10)    NOT NULL,
  created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  expires_at DATETIME(3) NOT NULL,
  PRIMARY KEY (token),
  KEY idx_sessions_user (user_id),
  KEY idx_sessions_expire (expires_at),
  CONSTRAINT fk_sessions_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='登录会话';

-- 对局主表：creator/red/black 三个用户外键用于数据隔离
CREATE TABLE IF NOT EXISTS games (
  id              CHAR(16) NOT NULL,
  invite_code     CHAR(6)  NOT NULL,
  -- 双人对战是否需要邀请码：0=公开对局（大厅可见、按 gameId 加入），1=仅凭邀请码加入
  require_code    TINYINT(1) NOT NULL DEFAULT 0,
  mode            ENUM('pvp','pve') NOT NULL,
  status          ENUM('waiting','playing','finished') NOT NULL,
  board           JSON NOT NULL,
  initial_board   JSON NOT NULL,
  turn            ENUM('red','black') NOT NULL,
  halfmove_clock  INT NOT NULL DEFAULT 0,
  position_counts JSON NOT NULL,
  current_key     VARCHAR(512) NOT NULL DEFAULT '',
  in_check        TINYINT(1) NOT NULL DEFAULT 0,
  last_move       JSON NULL,
  draw_offer      ENUM('red','black') NULL,
  result          JSON NULL,
  source          VARCHAR(64) NOT NULL DEFAULT 'normal',
  goal            VARCHAR(128) NULL,
  difficulty      ENUM('easy','normal','hard') NOT NULL DEFAULT 'normal',
  ai_side         ENUM('red','black') NULL,
  creator_id      CHAR(10) NOT NULL,
  red_user_id     CHAR(10) NULL,
  black_user_id   CHAR(10) NULL,
  created_at      DATETIME(3) NOT NULL,
  updated_at      DATETIME(3) NOT NULL,
  finished_at     DATETIME(3) NULL,
  PRIMARY KEY (id),
  UNIQUE KEY uk_games_invite (invite_code),
  KEY idx_games_creator (creator_id, updated_at DESC),
  KEY idx_games_red (red_user_id),
  KEY idx_games_black (black_user_id),
  KEY idx_games_status (status, updated_at DESC),
  CONSTRAINT fk_games_creator FOREIGN KEY (creator_id) REFERENCES users(id),
  CONSTRAINT fk_games_red FOREIGN KEY (red_user_id) REFERENCES users(id),
  CONSTRAINT fk_games_black FOREIGN KEY (black_user_id) REFERENCES users(id)
) ENGINE=InnoDB COMMENT='对局主表';

-- 席位：人机对局的电脑席位 user_id 为 NULL 且 is_ai=1
CREATE TABLE IF NOT EXISTS game_players (
  game_id   CHAR(16) NOT NULL,
  side      ENUM('red','black') NOT NULL,
  user_id   CHAR(10) NULL,
  is_ai     TINYINT(1) NOT NULL DEFAULT 0,
  client_id VARCHAR(64) NOT NULL DEFAULT '',
  joined_at DATETIME(3) NOT NULL,
  PRIMARY KEY (game_id, side),
  UNIQUE KEY uk_players_user (game_id, user_id),
  KEY idx_players_user (user_id),
  CONSTRAINT fk_players_game FOREIGN KEY (game_id) REFERENCES games(id) ON DELETE CASCADE,
  CONSTRAINT fk_players_user FOREIGN KEY (user_id) REFERENCES users(id)
) ENGINE=InnoDB COMMENT='对局席位';

-- 走子流水：board_after 为该步走完后的完整局面，回放直接取用
CREATE TABLE IF NOT EXISTS moves (
  game_id     CHAR(16) NOT NULL,
  move_no     INT NOT NULL,
  side        ENUM('red','black') NOT NULL,
  piece       VARCHAR(16) NOT NULL,
  from_x      TINYINT NOT NULL,
  from_y      TINYINT NOT NULL,
  to_x        TINYINT NOT NULL,
  to_y        TINYINT NOT NULL,
  notation    VARCHAR(32) NOT NULL,
  captured    VARCHAR(16) NULL,
  board_after JSON NOT NULL,
  -- 走子前的完整状态快照（棋盘/回合/重复局面计数/将军与胜负状态），供悔棋精确回滚
  state_before JSON NULL,
  created_at  DATETIME(3) NOT NULL,
  PRIMARY KEY (game_id, move_no),
  CONSTRAINT fk_moves_game FOREIGN KEY (game_id) REFERENCES games(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='走子流水';

-- 用户积分余额：与用户一一对应，由 MQ 消费者异步维护，Redis 缓存其快照。
-- 积分规则：默认 0 分；每日签到 +1（每天一次）；对局胜 +3 / 和 +2 / 负 +1。
CREATE TABLE IF NOT EXISTS user_points (
  user_id      CHAR(10)    NOT NULL,
  points       INT         NOT NULL DEFAULT 0 COMMENT '当前积分余额',
  total_signin INT         NOT NULL DEFAULT 0 COMMENT '累计签到次数',
  wins         INT         NOT NULL DEFAULT 0 COMMENT '胜局数',
  draws        INT         NOT NULL DEFAULT 0 COMMENT '和局数',
  losses       INT         NOT NULL DEFAULT 0 COMMENT '负局数',
  version      INT         NOT NULL DEFAULT 0 COMMENT '乐观锁版本号',
  updated_at   DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (user_id),
  CONSTRAINT fk_points_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='用户积分余额';

-- 积分事件流水：一次签到或一局结算 = 一条事件。
-- event_id 为确定性业务键（signin:用户:日期 / game:对局:用户），
-- 主键唯一约束同时实现「MQ 重复投递去重」与「每日签到一次、每局结算一次」的业务幂等。
CREATE TABLE IF NOT EXISTS point_events (
  event_id    VARCHAR(64)  NOT NULL COMMENT '确定性幂等键：signin:<用户>:<日期> 或 game:<对局>:<用户>',
  user_id     CHAR(10)    NOT NULL,
  event_type  VARCHAR(16) NOT NULL DEFAULT 'signin' COMMENT '事件类型：signin/game_win/game_draw/game_loss',
  delta       INT         NOT NULL COMMENT '积分增量：签到+1，胜+3，和+2，负+1',
  status      ENUM('pending','applied','skipped') NOT NULL DEFAULT 'pending',
  created_at  DATETIME(3) NOT NULL,
  applied_at  DATETIME(3) NULL,
  PRIMARY KEY (event_id),
  KEY idx_point_events_user (user_id, created_at DESC),
  CONSTRAINT fk_point_events_user FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='积分事件流水（MQ消费幂等 + 业务幂等）';

CREATE TABLE IF NOT EXISTS messages (
  game_id    CHAR(16) NOT NULL,
  seq        INT NOT NULL,
  author     VARCHAR(32) NOT NULL,
  text       VARCHAR(200) NOT NULL,
  is_system  TINYINT(1) NOT NULL DEFAULT 0,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (game_id, seq),
  CONSTRAINT fk_messages_game FOREIGN KEY (game_id) REFERENCES games(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='对局消息';

CREATE TABLE IF NOT EXISTS game_events (
  id         BIGINT NOT NULL AUTO_INCREMENT,
  game_id    CHAR(16) NOT NULL,
  event      VARCHAR(32) NOT NULL,
  detail     VARCHAR(200) NULL,
  created_at DATETIME(3) NOT NULL,
  PRIMARY KEY (id),
  KEY idx_events_game (game_id, id),
  CONSTRAINT fk_events_game FOREIGN KEY (game_id) REFERENCES games(id) ON DELETE CASCADE
) ENGINE=InnoDB COMMENT='对局生命周期审计';

-- 演示账号：登录页三个一键登录入口，密码均为 123456（生产部署可删除）。
-- 用户名用 UNHEX 写入 UTF-8 字节，彻底规避导入客户端字符集不确定导致的中文乱码。
INSERT INTO users (id, username, nickname, password_key, password_hash, salt, created_at, updated_at)
VALUES
  ('UDEMO00001', CONVERT(UNHEX('e5bc88e7a78b') USING utf8mb4), CONVERT(UNHEX('e5bc88e7a78b') USING utf8mb4), '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92',
   '12b099ceb4df4089f3d3d65513557573236d611721e3c5fc1b1a5d66a20ebc4f', 'a1b2c3d4e5f60718293a4b5c6d7e8f90', NOW(3), NOW(3)),
  ('UDEMO00002', CONVERT(UNHEX('e6a285e8a5bf') USING utf8mb4), CONVERT(UNHEX('e6a285e8a5bf') USING utf8mb4), '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92',
   '2ed25dd582d18a97ec272f8dba72ea259f1ac14dd440cd9edbe080b0ce245f31', 'b2c3d4e5f60718293a4b5c6d7e8f90a1', NOW(3), NOW(3)),
  ('UDEMO00003', CONVERT(UNHEX('43e7bd97') USING utf8mb4), CONVERT(UNHEX('43e7bd97') USING utf8mb4), '8d969eef6ecad3c29a3a629280e686cf0c3f5d5a86aff3ca12020c923adc6c92',
   '413df0e5ea5e602399b96442690703ae4901ada208619483040b549c2e35ac01', 'c3d4e5f60718293a4b5c6d7e8f90a1b2', NOW(3), NOW(3))
ON DUPLICATE KEY UPDATE username = VALUES(username), nickname = VALUES(nickname),
  password_key = VALUES(password_key), password_hash = VALUES(password_hash), salt = VALUES(salt);

-- 演示账号积分余额初始化（幂等；用户表无积分行时补 0 分记录）
INSERT INTO user_points (user_id, points, total_signin, wins, draws, losses)
SELECT id, 0, 0, 0, 0, 0 FROM users WHERE id LIKE 'UDEMO%'
ON DUPLICATE KEY UPDATE user_id = user_id;
