package io.github.xiaoyi0424.hyperflow.plugins.manager;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class Stage8PluginDistributionTest {

    @Test
    void signatureVerificationAndKeyRotation() {
        PluginSignatureVerifier verifier = new PluginSignatureVerifier();
        verifier.putKey("k1", "secret-v1");
        verifier.putKey("k2", "secret-v2");

        byte[] artifact = "plugin-ai-mcp-2.0.0.jar".getBytes(StandardCharsets.UTF_8);
        String sig = verifier.sign(artifact, "k1");
        PluginDescriptor descriptor = new PluginDescriptor("plugin-ai-mcp", "2.0.0", "Apache-2.0",
                Set.of(), Set.of("spi.plugin:1"), sig);

        assertTrue(verifier.verify(artifact, descriptor));
        assertFalse(verifier.verify("tampered".getBytes(StandardCharsets.UTF_8), descriptor));
        assertFalse(verifier.verify(artifact, PluginDescriptor.of("plugin-ai-mcp", "2.0.0",
                "Apache-2.0", Set.of(), Set.of("spi.plugin:1"))), "无摘要 fail-closed");

        // 轮换后新签名通过，旧签名在并行期内仍通过
        verifier.rotateTo("k2");
        assertEquals("k2", verifier.activeKeyId());
        assertTrue(verifier.verify(artifact, descriptor));
        PluginDescriptor newSig = new PluginDescriptor("plugin-ai-mcp", "2.0.0", "Apache-2.0",
                Set.of(), Set.of("spi.plugin:1"), verifier.sign(artifact, "k2"));
        assertTrue(verifier.verify(artifact, newSig));
    }

    @Test
    void enablementPolicyIsFailClosedPerTenant() {
        PluginEnablementPolicy policy = new PluginEnablementPolicy();
        assertFalse(policy.isEnabled("plugin-ai-mcp", "t1"), "默认 fail-closed");
        policy.enableForTenant("t1", "plugin-ai-mcp");
        assertTrue(policy.isEnabled("plugin-ai-mcp", "t1"));
        assertFalse(policy.isEnabled("plugin-ai-mcp", "t2"));
        policy.enableGlobally("plugin-codegen");
        assertTrue(policy.isEnabled("plugin-codegen", "t2"));
        policy.revoke("plugin-ai-mcp");
        assertFalse(policy.isEnabled("plugin-ai-mcp", "t1"));
    }
}
