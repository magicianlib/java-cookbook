package io.ituknown.crypto.rsa;

import io.ituknown.crypto.Base64;
import io.ituknown.crypto.ByteArraySupplier;
import io.ituknown.crypto.HashWithRsaPss;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Arrays;

public class HashWithRsaPssTest {

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 全部算法：字节形态可往返。 */
    @Test
    public void testAllAlgorithmsRoundTripBytes() throws Exception {
        KeyPair kp = newKeyPair();
        for (HashWithRsaPss alg : HashWithRsaPss.values()) {
            byte[] sig = alg.signature(kp.getPrivate(), bytes("hello,world"));
            Assertions.assertTrue(alg.verify(kp.getPublic(), bytes("hello,world"), sig), alg.name());
        }
    }

    /** PSS 每次签名引入随机盐：同一私钥对同一消息两次签名结果不同，但均能验签通过。 */
    @Test
    public void testSignatureIsRandomized() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] data = bytes("hello,world");
        byte[] sig1 = HashWithRsaPss.Sha256.signature(kp.getPrivate(), data);
        byte[] sig2 = HashWithRsaPss.Sha256.signature(kp.getPrivate(), data);
        Assertions.assertFalse(Arrays.equals(sig1, sig2));
        Assertions.assertTrue(HashWithRsaPss.Sha256.verify(kp.getPublic(), data, sig1));
        Assertions.assertTrue(HashWithRsaPss.Sha256.verify(kp.getPublic(), data, sig2));
    }

    /** 字符串形态按 UTF-8 取原文，与字节形态互相验签。 */
    @Test
    public void testStringPlaintextRoundTrip() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] sig = HashWithRsaPss.Sha256.signature(kp.getPrivate(), "hello,world");
        Assertions.assertTrue(HashWithRsaPss.Sha256.verify(kp.getPublic(), bytes("hello,world"), sig));
    }

    /** 编码器形态：签名结果经编码函数（Base64）返回字符串，验签侧延迟取原文与签名再解码。 */
    @Test
    public void testBase64RoundTripWithEncoderAndSuppliers() throws Exception {
        KeyPair kp = newKeyPair();
        String sig = HashWithRsaPss.Sha256.signature(kp.getPrivate(), () -> bytes("hello,world"), Base64::toString);
        Assertions.assertTrue(HashWithRsaPss.Sha256.verify(kp.getPublic(), () -> bytes("hello,world"), () -> Base64.toByte(sig)));
    }

    /** 与 JDK 原生验签互操作：摘要、掩码与盐长参数符合标准 RSASSA-PSS 编码。 */
    @Test
    public void testJdkInteropVerify() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] data = bytes("hello,world");
        byte[] sig = HashWithRsaPss.Sha256.signature(kp.getPrivate(), data);

        Signature jdkVerify = Signature.getInstance("RSASSA-PSS");
        jdkVerify.setParameter(new PSSParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1));
        jdkVerify.initVerify(kp.getPublic());
        jdkVerify.update(data);
        Assertions.assertTrue(jdkVerify.verify(sig));
    }

    @Test
    public void testVerifyRejectsWrongKey() throws Exception {
        KeyPair signKp = newKeyPair();
        KeyPair otherKp = newKeyPair();
        byte[] sig = HashWithRsaPss.Sha256.signature(signKp.getPrivate(), bytes("hello,world"));
        Assertions.assertFalse(HashWithRsaPss.Sha256.verify(otherKp.getPublic(), bytes("hello,world"), sig));
    }

    @Test
    public void testVerifyRejectsTamperedPlaintext() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] sig = HashWithRsaPss.Sha256.signature(kp.getPrivate(), bytes("hello,world"));
        Assertions.assertFalse(HashWithRsaPss.Sha256.verify(kp.getPublic(), bytes("tampered"), sig));
    }

    @Test
    public void testNullArgsRejected() throws Exception {
        KeyPair kp = newKeyPair();

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.signature(null, (byte[]) null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.signature(null, (String) null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.verify(null, (byte[]) null, null));

        // 编码器形态：原文延迟来源或编码函数为 null
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.signature(kp.getPrivate(), null, Base64::toString));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.signature(kp.getPrivate(), () -> bytes("hello,world"), null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsaPss.Sha256.verify(kp.getPublic(), (ByteArraySupplier) null, null));
    }

    /** of() 按算法名（如 sha256withrsa/pss）解析（忽略大小写）；未匹配或入参为 null 时返回 null，不抛异常。 */
    @Test
    public void testOf() {
        Assertions.assertEquals(HashWithRsaPss.Sha256, HashWithRsaPss.of("SHA256withRSA/PSS"));
        Assertions.assertEquals(HashWithRsaPss.Sha256, HashWithRsaPss.of("sha256withrsa/pss"));
        Assertions.assertEquals(HashWithRsaPss.Sha384, HashWithRsaPss.of("sha384withrsa/pss"));
        Assertions.assertEquals(HashWithRsaPss.Sha512, HashWithRsaPss.of("SHA512withRSA/PSS"));
        // 不存在：枚举名与旧枚举名均不是有效键
        Assertions.assertNull(HashWithRsaPss.of("sha256"));
        Assertions.assertNull(HashWithRsaPss.of("sha256withrsapss"));
        Assertions.assertNull(HashWithRsaPss.of("unknown"));
        // null 入参不抛异常
        Assertions.assertNull(HashWithRsaPss.of(null));
    }

    /** 盐长等参数来自枚举自身的参数规范，可直接交给外部验签方使用。 */
    @Test
    public void testToPssParameterSpec() {
        PSSParameterSpec spec = HashWithRsaPss.Sha256.toPssParameterSpec();
        Assertions.assertEquals("SHA-256", spec.getDigestAlgorithm());
        Assertions.assertEquals("MGF1", spec.getMGFAlgorithm());
        Assertions.assertEquals(MGF1ParameterSpec.SHA256, spec.getMGFParameters());
        Assertions.assertEquals(32, spec.getSaltLength());
        Assertions.assertEquals(1, spec.getTrailerField());
    }
}
