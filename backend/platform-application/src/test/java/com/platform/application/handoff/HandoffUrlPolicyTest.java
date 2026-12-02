package com.platform.application.handoff;

import com.platform.application.validation.InvalidFieldException;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class HandoffUrlPolicyTest {

    static InetAddress[] resolve(String host) throws java.net.UnknownHostException {
        return switch (host) {
            case "handoff.example.com" -> new InetAddress[]{InetAddress.getByName("93.184.216.34")};
            case "host.docker.internal" -> new InetAddress[]{InetAddress.getByName("192.168.65.254")};
            case "metadata.internal" -> new InetAddress[]{InetAddress.getByName("169.254.169.254")};
            default -> InetAddress.getAllByName(host);
        };
    }

    @Test
    void publicTargetsAreAccepted_privateNeedTheFlag_metadataNever() {
        HandoffUrlPolicy strict = new HandoffUrlPolicy(false, HandoffUrlPolicyTest::resolve);
        HandoffUrlPolicy lax = new HandoffUrlPolicy(true, HandoffUrlPolicyTest::resolve);

        assertThat(strict.validateForSave(" https://handoff.example.com/api ")).isEqualTo("https://handoff.example.com/api");
        assertThatThrownBy(() -> strict.validateForSave("http://host.docker.internal:28995"))
                .isInstanceOf(InvalidFieldException.class)
                .satisfies(e -> assertThat(((InvalidFieldException) e).field()).isEqualTo("baseUrl"))
                .hasMessageContaining("unless private targets are enabled");
        assertThat(lax.validateForSave("http://host.docker.internal:28995")).isEqualTo("http://host.docker.internal:28995");
        assertThatThrownBy(() -> lax.validateForSave("http://metadata.internal/")).isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> lax.validateForSave("http://169.254.169.254/latest/meta-data")).isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> lax.validateForSave("ftp://handoff.example.com")).isInstanceOf(InvalidFieldException.class);
        assertThatThrownBy(() -> lax.validateForSave("https://user:pw@handoff.example.com")).isInstanceOf(InvalidFieldException.class);
    }
}
