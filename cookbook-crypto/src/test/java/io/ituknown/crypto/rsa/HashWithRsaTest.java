package io.ituknown.crypto.rsa;

import io.ituknown.crypto.Base64;

import io.ituknown.crypto.HashWithRsa;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.function.Function;
import java.util.function.Supplier;

public class HashWithRsaTest {

    private static KeyPair newKeyPair() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        return g.generateKeyPair();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    @Test
    public void testSignatureAndVerifyRoundTripBytes() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] data = bytes("hello,world");
        byte[] sig = HashWithRsa.SHA256.signature(kp.getPrivate(), data);
        Assertions.assertTrue(HashWithRsa.SHA256.verify(kp.getPublic(), data, sig));
    }

    /** 编码器形态：签名结果经编码函数（Base64）返回字符串，验签侧延迟取原文与签名再解码。 */
    @Test
    public void testBase64RoundTripWithEncoderAndSuppliers() throws Exception {
        KeyPair kp = newKeyPair();
        String sig = HashWithRsa.SHA256.signature(kp.getPrivate(), () -> bytes("hello,world"), Base64::toString);
        Assertions.assertTrue(HashWithRsa.SHA256.verify(kp.getPublic(), () -> bytes("hello,world"), () -> Base64.toByte(sig)));
    }

    /** 编码器传恒等函数时直接取回签名字节，与字节形态等价。 */
    @Test
    public void testIdentityEncoderReturnsRawBytes() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] sig = HashWithRsa.SHA256.signature(kp.getPrivate(), () -> bytes("hello,world"), Function.identity());
        Assertions.assertTrue(HashWithRsa.SHA256.verify(kp.getPublic(), bytes("hello,world"), sig));
    }

    @Test
    public void testVerifyRejectsWrongKey() throws Exception {
        KeyPair signKp = newKeyPair();
        KeyPair otherKp = newKeyPair();
        byte[] sig = HashWithRsa.SHA256.signature(signKp.getPrivate(), bytes("hello,world"));
        Assertions.assertFalse(HashWithRsa.SHA256.verify(otherKp.getPublic(), bytes("hello,world"), sig));
    }

    @Test
    public void testVerifyRejectsTamperedPlaintext() throws Exception {
        KeyPair kp = newKeyPair();
        byte[] sig = HashWithRsa.SHA256.signature(kp.getPrivate(), bytes("hello,world"));
        Assertions.assertFalse(HashWithRsa.SHA256.verify(kp.getPublic(), bytes("tampered"), sig));
    }

    @Test
    public void testNullArgsRejected() throws Exception {
        KeyPair kp = newKeyPair();

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsa.SHA256.signature(null, (byte[]) null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsa.SHA256.verify(null, (byte[]) null, null));

        // 编码器形态：原文延迟来源或编码函数为 null
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsa.SHA256.signature(kp.getPrivate(), null, Base64::toString));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsa.SHA256.signature(kp.getPrivate(), () -> bytes("hello,world"), null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> HashWithRsa.SHA256.verify(kp.getPublic(), (Supplier<byte[]>) null, null));
    }

    /** Base64 签名允许含换行（解码前会去除空白，与 RsaKeys 解析 PEM 的行为一致）。 */
    @Test
    public void testVerifyBase64AcceptsNewlines() throws Exception {
        KeyPair kp = newKeyPair();
        String sig = HashWithRsa.SHA256.signature(kp.getPrivate(), () -> bytes("hello,world"), Base64::toString);
        Assertions.assertTrue(HashWithRsa.SHA256.verify(kp.getPublic(), () -> bytes("hello,world"), () -> Base64.toByte(wrap(sig))));
    }

    /** 已作废算法仍可工作（兼容旧数据）。 */
    @SuppressWarnings("deprecation")
    @Test
    public void testDeprecatedAlgorithmsStillWork() throws Exception {
        KeyPair kp = newKeyPair();
        for (HashWithRsa alg : new HashWithRsa[]{HashWithRsa.MD5, HashWithRsa.SHA1}) {
            byte[] sig = alg.signature(kp.getPrivate(), bytes("hello,world"));
            Assertions.assertTrue(alg.verify(kp.getPublic(), bytes("hello,world"), sig), alg.name());
        }
    }

    /** of() 按算法名解析（忽略大小写）；未匹配或入参为 null 时返回 null，不抛异常。 */
    @SuppressWarnings("deprecation")
    @Test
    public void testOf() {
        Assertions.assertEquals(HashWithRsa.SHA256, HashWithRsa.of("SHA256withRSA"));
        Assertions.assertEquals(HashWithRsa.SHA256, HashWithRsa.of("sha256withrsa"));
        Assertions.assertEquals(HashWithRsa.SHA512, HashWithRsa.of("SHA512withRSA"));
        Assertions.assertEquals(HashWithRsa.MD5, HashWithRsa.of("MD5withRSA"));
        Assertions.assertEquals(HashWithRsa.SHA1, HashWithRsa.of("SHA1withRSA"));
        // 不存在
        Assertions.assertNull(HashWithRsa.of("unknown"));
        // null 入参不抛异常
        Assertions.assertNull(HashWithRsa.of(null));
    }

    private static String wrap(String singleLine) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < singleLine.length(); i += 64) {
            sb.append(singleLine, i, Math.min(i + 64, singleLine.length())).append('\n');
        }
        return sb.toString();
    }
}
