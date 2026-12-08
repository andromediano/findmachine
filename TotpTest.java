package com.hapi.auth;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.*;

class TotpTest {

    private static final byte[] SEED_SHA1 = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SEED_SHA256 = "12345678901234567890123456789012".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] SEED_SHA512 =
            "1234567890123456789012345678901234567890123456789012345678901234".getBytes(StandardCharsets.US_ASCII);

    /** 테스트에서 시간을 마음대로 옮기기 위한 Clock */
    static class MutableClock extends Clock {
        private Instant now;
        MutableClock(long epochSeconds) { this.now = Instant.ofEpochSecond(epochSeconds); }
        void set(long epochSeconds) { this.now = Instant.ofEpochSecond(epochSeconds); }
        void plusSeconds(long s) { this.now = now.plusSeconds(s); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    // ------------------------------------------------------------------
    @Nested
    @DisplayName("생성: RFC 6238 Appendix B 테스트 벡터")
    class RfcVectors {

        @ParameterizedTest(name = "T={0} → SHA1 {1}, SHA256 {2}, SHA512 {3}")
        @CsvSource({
                "59,          94287082, 46119246, 90693936",
                "1111111109,  07081804, 68084774, 25091201",
                "1111111111,  14050471, 67062674, 99943326",
                "1234567890,  89005924, 91819424, 93441116",
                "2000000000,  69279037, 90698825, 38618901",
                "20000000000, 65353130, 77737706, 47863826"
        })
        void matchesRfcVectors(long time, String sha1, String sha256, String sha512) {
            Clock clock = Clock.fixed(Instant.ofEpochSecond(time), ZoneOffset.UTC);

            assertEquals(sha1, new Totp(SEED_SHA1, "HmacSHA1", 8, 30, 1, clock).generate());
            assertEquals(sha256, new Totp(SEED_SHA256, "HmacSHA256", 8, 30, 1, clock).generate());
            assertEquals(sha512, new Totp(SEED_SHA512, "HmacSHA512", 8, 30, 1, clock).generate());
        }

        @Test
        @DisplayName("앞자리 0이 잘리지 않는다")
        void keepsLeadingZeros() {
            Clock clock = Clock.fixed(Instant.ofEpochSecond(1111111109), ZoneOffset.UTC);
            String code = new Totp(SEED_SHA1, "HmacSHA1", 8, 30, 1, clock).generate();
            assertEquals("07081804", code);
            assertEquals(8, code.length());
        }
    }

    // ------------------------------------------------------------------
    @Nested
    @DisplayName("생성: time step 동작")
    class Generation {

        private MutableClock clock;
        private Totp totp;

        @BeforeEach
        void setUp() {
            clock = new MutableClock(1_700_000_010L - (1_700_000_010L % 30)); // step 시작 시각으로 정렬
            totp = new Totp(SEED_SHA1, "HmacSHA1", 6, 30, 1, clock);
        }

        @Test
        @DisplayName("같은 step 안에서는 같은 코드")
        void sameCodeWithinStep() {
            String first = totp.generate();
            clock.plusSeconds(29);
            assertEquals(first, totp.generate());
        }

        @Test
        @DisplayName("step이 바뀌면 코드가 바뀐다")
        void codeChangesOnNextStep() {
            String first = totp.generate();
            clock.plusSeconds(30);
            assertNotEquals(first, totp.generate());
        }

        @Test
        @DisplayName("자릿수 설정대로 숫자만 생성")
        void hasConfiguredDigits() {
            assertTrue(totp.generate().matches("\\d{6}"));
        }

        @Test
        @DisplayName("남은 유효 시간 계산")
        void secondsUntilNextStep() {
            assertEquals(30, totp.secondsUntilNextStep());
            clock.plusSeconds(25);
            assertEquals(5, totp.secondsUntilNextStep());
        }
    }

    // ------------------------------------------------------------------
    @Nested
    @DisplayName("검증")
    class Verification {

        private static final long STEP_START = 1_700_000_010L - (1_700_000_010L % 30);
        private MutableClock clock;
        private Totp totp;

        @BeforeEach
        void setUp() {
            clock = new MutableClock(STEP_START);
            totp = new Totp(SEED_SHA1, "HmacSHA1", 6, 30, 1, clock);
        }

        @Test
        @DisplayName("현재 코드는 통과")
        void acceptsCurrentCode() {
            assertTrue(totp.verify(totp.generate()));
        }

        @Test
        @DisplayName("직전 step 코드는 drift=1 이면 통과 (전송 지연 허용)")
        void acceptsPreviousStepWithinDrift() {
            String code = totp.generate();
            clock.plusSeconds(30);
            assertTrue(totp.verify(code));
        }

        @Test
        @DisplayName("다음 step 코드도 drift=1 이면 통과 (발급 서버 시계가 빠른 경우)")
        void acceptsNextStepWithinDrift() {
            String futureCode = totp.generateAt(STEP_START + 30);
            assertTrue(totp.verify(futureCode));
        }

        @Test
        @DisplayName("2 step 지난 코드는 만료로 거절")
        void rejectsExpiredCode() {
            String code = totp.generate();
            clock.plusSeconds(60);
            assertFalse(totp.verify(code));
        }

        @Test
        @DisplayName("2 step 앞선 코드도 거절")
        void rejectsTooFarFutureCode() {
            assertFalse(totp.verify(totp.generateAt(STEP_START + 60)));
        }

        @Test
        @DisplayName("drift=0 이면 직전 step 코드도 거절")
        void strictModeRejectsPreviousStep() {
            Totp strict = new Totp(SEED_SHA1, "HmacSHA1", 6, 30, 0, clock);
            String code = strict.generate();
            clock.plusSeconds(30);
            assertFalse(strict.verify(code));
        }

        @Test
        @DisplayName("다른 secret으로 만든 코드는 거절")
        void rejectsCodeFromDifferentSecret() {
            Totp other = new Totp("another-secret-value!".getBytes(StandardCharsets.US_ASCII),
                    "HmacSHA1", 6, 30, 1, clock);
            assertFalse(totp.verify(other.generate()));
        }

        @Test
        @DisplayName("틀린 코드는 거절")
        void rejectsWrongCode() {
            String code = totp.generate();
            String wrong = String.format("%06d", (Integer.parseInt(code) + 1) % 1_000_000);
            assertFalse(totp.verify(wrong));
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"12345", "1234567", "12a456", " 123456", "123456 ", "-12345"})
        @DisplayName("형식이 잘못된 입력은 예외 없이 거절")
        void rejectsMalformedInput(String input) {
            assertFalse(totp.verify(input));
        }
    }

    // ------------------------------------------------------------------
    @Nested
    @DisplayName("생성자 검증")
    class Construction {

        private final Clock clock = Clock.systemUTC();

        @Test
        void rejectsEmptySecret() {
            assertThrows(IllegalArgumentException.class,
                    () -> new Totp(new byte[0], "HmacSHA1", 6, 30, 1, clock));
        }

        @ParameterizedTest
        @ValueSource(ints = {5, 9})
        void rejectsInvalidDigits(int digits) {
            assertThrows(IllegalArgumentException.class,
                    () -> new Totp(SEED_SHA1, "HmacSHA1", digits, 30, 1, clock));
        }

        @Test
        void rejectsNonPositiveStep() {
            assertThrows(IllegalArgumentException.class,
                    () -> new Totp(SEED_SHA1, "HmacSHA1", 6, 0, 1, clock));
        }

        @Test
        void unknownAlgorithmFailsOnGenerate() {
            Totp bad = new Totp(SEED_SHA1, "HmacMD0", 6, 30, 1, clock);
            assertThrows(IllegalStateException.class, bad::generate);
        }

        @Test
        @DisplayName("생성 후 원본 secret 배열을 바꿔도 영향 없음")
        void secretIsDefensivelyCopied() {
            byte[] secret = SEED_SHA1.clone();
            Clock fixed = Clock.fixed(Instant.ofEpochSecond(59), ZoneOffset.UTC);
            Totp t = new Totp(secret, "HmacSHA1", 8, 30, 1, fixed);
            secret[0] = 0;
            assertEquals("94287082", t.generate());
        }
    }
}
