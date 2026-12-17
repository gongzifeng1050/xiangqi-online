/** 认证工具：6 位数字密码、PBKDF2 加盐哈希、随机 ID/昵称、会话令牌与限流。 */
package com.xiangqi.service;

import org.springframework.stereotype.Service;

import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AuthService {

    private static final String ID_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
    private static final String[] ADJECTIVES = {"从容", "睿智", "锐利", "沉稳", "敏捷", "深沉", "灵动", "果断", "稳健", "缜密", "果敢", "专注"};
    private static final String[] NOUNS = {"棋手", "车手", "马术师", "炮手", "军师", "国手", "弈者", "将星", "谋士", "思想家"};
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Map<String, List<Long>> ATTEMPTS = new ConcurrentHashMap<>();

    public boolean isPasswordValid(String value) {
        return value != null && value.matches("\\d{6}");
    }

    /** 用户名：1-16 字符、全局唯一、可修改，仅作展示。 */
    public boolean isUsernameValid(String value) {
        if (value == null) return false;
        String s = value.trim();
        int len = s.codePointCount(0, s.length());
        return len >= 1 && len <= 16;
    }

    public String passwordKey(String password) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(password.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return hex(digest);
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public String newSalt() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return hex(bytes);
    }

    public String hashPassword(String password, String salt) {
        try {
            char[] chars = password.toCharArray();
            byte[] saltBytes = salt.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            PBEKeySpec spec = new PBEKeySpec(chars, saltBytes, 120_000, 256);
            byte[] hash = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            return hex(hash);
        } catch (Exception e) { throw new IllegalStateException("密码哈希失败", e); }
    }

    public boolean verifyPassword(String password, String salt, String expectedHex) {
        try {
            byte[] actual = hexBytes(hashPassword(password, salt));
            byte[] expected = hexBytes(expectedHex);
            return MessageDigest.isEqual(actual, expected);
        } catch (Exception e) { return false; }
    }

    public String newUserId() {
        StringBuilder sb = new StringBuilder("U");
        for (int i = 0; i < 9; i++) sb.append(ID_ALPHABET.charAt(RANDOM.nextInt(ID_ALPHABET.length())));
        return sb.toString();
    }

    public String randomNickname() {
        String nick = ADJECTIVES[RANDOM.nextInt(ADJECTIVES.length)] + "的"
                + NOUNS[RANDOM.nextInt(NOUNS.length)] + (10 + RANDOM.nextInt(90));
        return nick.substring(0, Math.min(nick.length(), 32));
    }

    public boolean isNicknameValid(String value) {
        if (value == null) return false;
        String s = value.trim();
        int len = s.codePointCount(0, s.length());
        return len >= 2 && len <= 16;
    }

    public String newSessionToken() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return hex(bytes);
    }

    /** 60 秒内最多 12 次认证尝试；生产环境应改用 Redis 集中限流 */
    public boolean rateLimited(String ip) {
        long now = Instant.now().toEpochMilli();
        List<Long> list = ATTEMPTS.computeIfAbsent(ip, k -> new ArrayList<>());
        list.removeIf(t -> now - t >= 60_000);
        if (list.size() >= 12) return true;
        list.add(now);
        if (ATTEMPTS.size() > 5000) {
            ATTEMPTS.entrySet().removeIf(e -> e.getValue().isEmpty()
                    || now - e.getValue().get(e.getValue().size() - 1) > 60_000);
        }
        return false;
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static byte[] hexBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return out;
    }
}
