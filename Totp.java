package com.hapi.auth;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Objects;

/**
 * RFC 6238 TOTP 생성/검증.
 * Clock을 주입받아 테스트에서 시간을 고정할 수 있게 한다.
 */
public class Totp {

    private final byte[] secret;
    private final String algorithm;   // HmacSHA1, HmacSHA256, HmacSHA512
    private final int digits;         // 6 ~ 8
    private final long stepSeconds;   // 보통 30
    private final int allowedDrift;   // 앞뒤로 허용할 step 수 (보통 1)
    private final Clock clock;

    public Totp(byte[] secret, String algorithm, int digits, long stepSeconds, int allowedDrift, Clock clock) {
        if (secret == null || secret.length == 0) throw new IllegalArgumentException("secret is empty");
        if (digits < 6 || digits > 8) throw new IllegalArgumentException("digits must be 6~8");
        if (stepSeconds <= 0) throw new IllegalArgumentException("stepSeconds must be > 0");
        if (allowedDrift < 0) throw new IllegalArgumentException("allowedDrift must be >= 0");
        this.secret = secret.clone();
        this.algorithm = Objects.requireNonNull(algorithm);
        this.digits = digits;
        this.stepSeconds = stepSeconds;
        this.allowedDrift = allowedDrift;
        this.clock = Objects.requireNonNull(clock);
    }

    /** 현재 시각 기준 코드 */
    public String generate() {
        return generateAt(clock.instant().getEpochSecond());
    }

    /** 특정 epoch 초 기준 코드 */
    public String generateAt(long epochSeconds) {
        return generateForCounter(Math.floorDiv(epochSeconds, stepSeconds));
    }

    /** 현재 시각 ± allowedDrift step 안에서 일치하면 true */
    public boolean verify(String code) {
        if (code == null || code.length() != digits || !code.chars().allMatch(Character::isDigit)) {
            return false;
        }
        long counter = Math.floorDiv(clock.instant().getEpochSecond(), stepSeconds);
        byte[] given = code.getBytes();
        boolean matched = false;
        for (long i = -allowedDrift; i <= allowedDrift; i++) {
            byte[] expected = generateForCounter(counter + i).getBytes();
            // 상수 시간 비교 + 루프를 끝까지 돌려 타이밍 차이 최소화
            matched |= MessageDigest.isEqual(expected, given);
        }
        return matched;
    }

    /** 이 코드가 몇 초 뒤 만료되는지 (현재 step 기준) */
    public long secondsUntilNextStep() {
        long now = clock.instant().getEpochSecond();
        return stepSeconds - Math.floorMod(now, stepSeconds);
    }

    String generateForCounter(long counter) {
        try {
            Mac mac = Mac.getInstance(algorithm);
            mac.init(new SecretKeySpec(secret, algorithm));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array());

            // RFC 4226 dynamic truncation
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24)
                    | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8)
                    | (hash[offset + 3] & 0xff);

            int otp = binary % (int) Math.pow(10, digits);
            return String.format("%0" + digits + "d", otp);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("TOTP generation failed", e);
        }
    }
}
