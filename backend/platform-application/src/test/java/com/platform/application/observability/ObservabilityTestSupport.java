package com.platform.application.observability;

import com.platform.application.crypto.AesGcmCipher;

import java.net.InetAddress;
import java.net.UnknownHostException;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

final class ObservabilityTestSupport {

    private ObservabilityTestSupport() {
    }

    static InetAddress[] resolve(String host) throws UnknownHostException {
        return switch (host) {
            case "collector.example.com", "api.braintrust.dev", "cloud.langfuse.com", "us.cloud.langfuse.com", "otlp.arize.com",
                 "api.honeycomb.io", "api.eu1.honeycomb.io", "otlp.datadoghq.eu" ->
                    new InetAddress[]{InetAddress.getByName("93.184.216.34")};
            case "localhost" -> new InetAddress[]{InetAddress.getByName("127.0.0.1")};
            case "metadata.internal" -> new InetAddress[]{InetAddress.getByName("169.254.169.254")};
            default -> InetAddress.getAllByName(host);
        };
    }

    static ObservabilityEndpointUrlPolicy policy(boolean allowPrivate) {
        return new ObservabilityEndpointUrlPolicy(allowPrivate, ObservabilityTestSupport::resolve);
    }

    /** Reversible fake: "enc:" + value. */
    static AesGcmCipher fakeCipher() {
        AesGcmCipher cipher = mock(AesGcmCipher.class);
        when(cipher.encryptToBase64(anyString())).thenAnswer(inv -> "enc:" + inv.getArgument(0));
        when(cipher.decryptFromBase64(anyString())).thenAnswer(inv -> {
            String s = inv.getArgument(0);
            if (!s.startsWith("enc:")) {
                throw new IllegalStateException("bad ciphertext");
            }
            return s.substring(4);
        });
        return cipher;
    }
}
