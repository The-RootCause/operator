package com.platform.application.runtime;

import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class RuntimeSessionKeysTest {

    @Test
    void keysAreVfSessPlus43Base62Chars_unique_andWellFormed() {
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < 2000; i++) {
            String key = RuntimeSessionKeys.newKey();
            assertThat(key).startsWith("vf_sess_").hasSize(8 + 43).matches("vf_sess_[0-9A-Za-z]{43}");
            assertThat(RuntimeSessionKeys.isWellFormed(key)).isTrue();
            assertThat(seen.add(key)).isTrue();
        }
    }

    @Test
    void malformedKeysAreRejected() {
        assertThat(RuntimeSessionKeys.isWellFormed(null)).isFalse();
        assertThat(RuntimeSessionKeys.isWellFormed("")).isFalse();
        assertThat(RuntimeSessionKeys.isWellFormed("rtk_live_abc")).isFalse();
        assertThat(RuntimeSessionKeys.isWellFormed("vf_sess_short")).isFalse();
        assertThat(RuntimeSessionKeys.isWellFormed("vf_sess_" + "-".repeat(43))).isFalse();
    }

    @Test
    void base62_isLeftPadded_andHashIsStableHex() {
        assertThat(RuntimeSessionKeys.base62(new byte[]{0}, 5)).isEqualTo("00000");
        assertThat(RuntimeSessionKeys.base62(new byte[]{61}, 1)).isEqualTo("z");
        assertThat(RuntimeSessionKeys.base62(new byte[]{62}, 2)).isEqualTo("10");
        assertThat(RuntimeSessionKeys.sha256Hex("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        assertThat(RuntimeSessionKeys.prefixOf("vf_sess_ABCDEFG")).isEqualTo("vf_sess_ABCD");
    }

    @Test
    void fileTokensAreAtLeast128BitsAndDistinct() {
        Set<String> tokens = new HashSet<>();
        for (int i = 0; i < 1000; i++) {
            String token = RuntimeSessionKeys.randomBase62(32, 43);
            assertThat(token).hasSize(43);
            tokens.add(token);
        }
        assertThat(tokens).hasSize(1000);
        // 43 base62 chars = 43 * log2(62) ≈ 256 bits ≥ 128.
        assertThat(43 * Math.log(62) / Math.log(2)).isGreaterThan(128);
    }
}
