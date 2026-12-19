package io.ituknown.crypto.rsa;

import io.ituknown.crypto.Base64;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchProviderException;
import java.util.function.Function;

public class RsaTest {

    private static KeyPair newKeyPair(int keySize) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(keySize);
        return g.generateKeyPair();
    }

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 主摘要与掩码摘要一致的常规算法：公钥加密后私钥可还原。 */
    @Test
    public void testEncryptDecryptRoundTrip() throws Exception {
        KeyPair kp = newKeyPair(2048);
        byte[] data = bytes("hello,rsa");
        Assertions.assertArrayEquals(data, Rsa.SHA256.decrypt(kp.getPrivate(), Rsa.SHA256.encrypt(kp.getPublic(), data)));
        Assertions.assertArrayEquals(data, Rsa.SHA512.decrypt(kp.getPrivate(), Rsa.SHA512.encrypt(kp.getPublic(), data)));
    }

    /** 已作废的兼容算法（掩码摘要沿用历史默认值）仍可加解密。 */
    @SuppressWarnings("deprecation")
    @Test
    public void testDeprecatedCompatRoundTrip() throws Exception {
        KeyPair kp = newKeyPair(2048);
        byte[] data = bytes("hello,rsa");
        Assertions.assertArrayEquals(data, Rsa.SHA256_MGF1_SHA1.decrypt(kp.getPrivate(), Rsa.SHA256_MGF1_SHA1.encrypt(kp.getPublic(), data)));
        Assertions.assertArrayEquals(data, Rsa.SHA512_MGF1_SHA1.decrypt(kp.getPrivate(), Rsa.SHA512_MGF1_SHA1.encrypt(kp.getPublic(), data)));
    }

    /** 兼容算法与不显式指定填充参数的 JDK 历史默认行为互通：任一方加密、另一方均可解密。 */
    @SuppressWarnings("deprecation")
    @Test
    public void testCompatEnumInteropsWithJceHistoricalDefault() throws Exception {
        KeyPair kp = newKeyPair(2048);
        byte[] data = bytes("hello,rsa");

        // JDK 默认参数加密，兼容算法可解密
        Cipher jceEncrypt = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        jceEncrypt.init(Cipher.ENCRYPT_MODE, kp.getPublic());
        Assertions.assertArrayEquals(data, Rsa.SHA256_MGF1_SHA1.decrypt(kp.getPrivate(), jceEncrypt.doFinal(data)));

        // 兼容算法加密，JDK 默认参数可解密
        Cipher jceDecrypt = Cipher.getInstance("RSA/ECB/OAEPWithSHA-256AndMGF1Padding");
        jceDecrypt.init(Cipher.DECRYPT_MODE, kp.getPrivate());
        Assertions.assertArrayEquals(data, jceDecrypt.doFinal(Rsa.SHA256_MGF1_SHA1.encrypt(kp.getPublic(), data)));
    }

    /** 掩码摘要错配（一方为 SHA-256、另一方为历史默认值）时解密必须失败。 */
    @SuppressWarnings("deprecation")
    @Test
    public void testPaddingParamMismatchRejected() throws Exception {
        KeyPair kp = newKeyPair(2048);
        byte[] ciphertext = Rsa.SHA256.encrypt(kp.getPublic(), bytes("hello,rsa"));
        Assertions.assertThrows(BadPaddingException.class,
                () -> Rsa.SHA256_MGF1_SHA1.decrypt(kp.getPrivate(), ciphertext));
    }

    /** 2048 位密钥、主摘要与掩码均为 SHA-256 时填充占用 66 字节：正好 190 字节可加解密，191 字节被拒绝。 */
    @Test
    public void testPlaintextSizeBoundary() throws Exception {
        KeyPair kp = newKeyPair(2048);

        byte[] atLimit = new byte[190];
        Assertions.assertArrayEquals(atLimit, Rsa.SHA256.decrypt(kp.getPrivate(), Rsa.SHA256.encrypt(kp.getPublic(), atLimit)));

        byte[] overLimit = new byte[191];
        Assertions.assertThrows(IllegalBlockSizeException.class,
                () -> Rsa.SHA256.encrypt(kp.getPublic(), overLimit));
    }

    /** 密钥不匹配（加密与解密使用不同密钥对）时解密必须失败。 */
    @Test
    public void testDecryptWithWrongKeyThrowsBadPadding() throws Exception {
        KeyPair encryptKp = newKeyPair(2048);
        KeyPair decryptKp = newKeyPair(2048);
        byte[] ciphertext = Rsa.SHA256.encrypt(encryptKp.getPublic(), bytes("hello,rsa"));
        Assertions.assertThrows(BadPaddingException.class,
                () -> Rsa.SHA256.decrypt(decryptKp.getPrivate(), ciphertext));
    }

    @Test
    public void testNullArgsRejected() throws Exception {
        KeyPair kp = newKeyPair(2048);

        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.encrypt(null, bytes("hello,rsa")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.encrypt(kp.getPublic(), (byte[]) null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.decrypt(null, bytes("hello,rsa")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.decrypt(kp.getPrivate(), (byte[]) null));

        // 编码器形态：明文延迟来源、编码函数、密文延迟来源、解码函数为 null 均被拒绝
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.encrypt(kp.getPublic(), null, Base64::toString));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.encrypt(kp.getPublic(), () -> bytes("hello,rsa"), null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.decrypt(kp.getPrivate(), null, Function.identity()));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Rsa.SHA256.decrypt(kp.getPrivate(), () -> bytes("hello,rsa"), null));
    }

    /** 按名称指定安全提供者：JDK 内置提供者可创建加密器并完成加解密，未注册的提供者名称被拒绝。 */
    @Test
    public void testNewCipherWithProvider() throws Exception {
        KeyPair kp = newKeyPair(2048);
        byte[] data = bytes("hello,rsa");

        Cipher cipher = Rsa.SHA256.newCipher("SunJCE");
        cipher.init(Cipher.ENCRYPT_MODE, kp.getPublic(), Rsa.SHA256.getOaepSpec());
        Assertions.assertArrayEquals(data, Rsa.SHA256.decrypt(kp.getPrivate(), cipher.doFinal(data)));

        Assertions.assertThrows(NoSuchProviderException.class, () -> Rsa.SHA256.newCipher("No-Such-Provider"));
    }

    /** 编码器形态：密文经编码函数（Base64）返回字符串，解密侧延迟取密文再解码。 */
    @Test
    public void testBase64RoundTripWithEncoderAndSuppliers() throws Exception {
        KeyPair kp = newKeyPair(2048);
        String ciphertext = Rsa.SHA256.encrypt(kp.getPublic(), () -> bytes("hello,rsa"), Base64::toString);
        byte[] plain = Rsa.SHA256.decrypt(kp.getPrivate(), () -> Base64.toByte(ciphertext), Function.identity());
        Assertions.assertArrayEquals(bytes("hello,rsa"), plain);
    }
}
