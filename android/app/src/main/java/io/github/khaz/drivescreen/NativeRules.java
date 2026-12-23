package io.github.khaz.drivescreen;

import java.util.Base64;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.nio.charset.StandardCharsets;

final class NativeRules {
    static boolean fileId(String value) { return value != null && value.matches("[\\w-]{1,128}"); }
    static String random() { byte[] bytes = new byte[32]; new SecureRandom().nextBytes(bytes); return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes); }
    static String challenge(String verifier) throws Exception { return Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.UTF_8))); }
    static String mediaUrl(String id) {
        if (!fileId(id)) throw new IllegalArgumentException("올바르지 않은 파일입니다.");
        return "https://www.googleapis.com/drive/v3/files/" + id + "?alt=media";
    }
}
