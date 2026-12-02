package com.platform.langchain4j.util;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.ConnectException;
import java.nio.channels.ClosedChannelException;

import static org.assertj.core.api.Assertions.assertThat;

/** A bare "ClosedChannelException" must never reach the wizard. */
class NetworkErrorsTest {

    @Test
    void wrappedClosedChannelGetsFriendlyText() {
        Throwable wrapped = new RuntimeException(new IOException("java.nio.channels.ClosedChannelException",
                new ClosedChannelException()));
        assertThat(NetworkErrors.describe(wrapped)).hasValueSatisfying(t -> assertThat(t)
                .startsWith("The connection was closed").doesNotContain("Exception"));
    }

    @Test
    void connectRefusedIsDescribed() {
        assertThat(NetworkErrors.describe(new ConnectException())).hasValueSatisfying(t -> assertThat(t).contains("Couldn't connect"));
    }

    @Test
    void unknownMessagelessErrorsNeverShowAClassName() {
        assertThat(NetworkErrors.describe(new IllegalStateException())).isEmpty();
        assertThat(NetworkErrors.describeOrMessage(new IllegalStateException())).isEqualTo(NetworkErrors.UNKNOWN);
        assertThat(NetworkErrors.describeOrMessage(new IllegalStateException("java.lang.IllegalStateException")))
                .isEqualTo(NetworkErrors.UNKNOWN);
        assertThat(NetworkErrors.describeOrMessage(new IllegalStateException("bad index name"))).isEqualTo("bad index name");
        assertThat(NetworkErrors.looksLikeClassName("ClosedChannelException")).isTrue();
        assertThat(NetworkErrors.looksLikeClassName("401 Unauthorized")).isFalse();
    }
}
