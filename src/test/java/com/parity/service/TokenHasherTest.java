package com.parity.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenHasherTest {

    @Test
    void sha256KnownVector() {
        // SHA-256("abc") по официальному вектору FIPS
        assertThat(TokenHasher.sha256("abc"))
                .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }

    @Test
    void deterministicAndDistinct() {
        assertThat(TokenHasher.sha256("token")).isEqualTo(TokenHasher.sha256("token"));
        assertThat(TokenHasher.sha256("token")).isNotEqualTo(TokenHasher.sha256("tokem"));
    }
}
