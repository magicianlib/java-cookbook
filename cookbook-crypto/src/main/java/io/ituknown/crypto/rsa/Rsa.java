package io.ituknown.crypto.rsa;

import io.ituknown.crypto.ByteArraySupplier;
import io.ituknown.crypto.Converter;
import io.ituknown.crypto.Require;
import lombok.Getter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.spec.OAEPParameterSpec;
import javax.crypto.spec.PSource;
import java.security.*;
import java.security.spec.MGF1ParameterSpec;

/**
 * RSA-OAEP 填充算法枚举，将 JCA transformation 字符串与显式的 {@link OAEPParameterSpec} 绑定，
 * 避免修改哈希算法时出现字符串与 MGF1 摘要参数错配。
 * <p>
 * 枚举本身不绑定密钥长度，但 OAEP 填充会占用约 {@code 2 * hashLen + 2} 字节空间，
 * 因此密钥长度会影响单次可加密明文上限（例如 1024-bit 密钥在 {@link #SHA512} 下基本不可用）；
 * 建议至少使用 2048-bit 及以上密钥，大报文请改用 AES 混合加密。
 */
@Getter
public enum Rsa {
    /**
     * 兼容枚举：主摘要 SHA-256，但 MGF1 为 SHA-1（常见于部分未显式指定参数的 JCE/SunJCE 历史调用）。
     * 仅用于存量迁移过渡，新接入方禁止使用。
     */
    @Deprecated
    SHA256_MGF1_SHA1(
            "RSA/ECB/OAEPWithSHA-256AndMGF1Padding",
            new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    ),
    /**
     * 兼容枚举：主摘要 SHA-512，但 MGF1 为 SHA-1（仅用于历史存量兼容）。
     */
    @Deprecated
    SHA512_MGF1_SHA1(
            "RSA/ECB/OAEPWithSHA-512AndMGF1Padding",
            new OAEPParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA1, PSource.PSpecified.DEFAULT)
    ),

    /**
     * RSA-OAEP with SHA-256（主摘要与 MGF1 均固定为 SHA-256，默认空标签）。
     * 填充开销约 66 字节，常规业务与跨库互通的默认首选。
     */
    SHA256(
            "RSA/ECB/OAEPWithSHA-256AndMGF1Padding",
            new OAEPParameterSpec("SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT)
    ),
    /**
     * RSA-OAEP with SHA-512（主摘要与 MGF1 均固定为 SHA-512，默认空标签）。
     * 填充开销约 130 字节，适合合规要求更高或明文极短（如会话密钥）的场景。
     */
    SHA512(
            "RSA/ECB/OAEPWithSHA-512AndMGF1Padding",
            new OAEPParameterSpec("SHA-512", "MGF1", MGF1ParameterSpec.SHA512, PSource.PSpecified.DEFAULT)
    ),
    ;

    private static final Logger LOGGER = LoggerFactory.getLogger(Rsa.class);

    private final String transformation;
    private final OAEPParameterSpec oaepSpec;

    Rsa(String transformation, OAEPParameterSpec oaepSpec) {
        this.transformation = transformation;
        this.oaepSpec = oaepSpec;
    }

    public Cipher newCipher() throws NoSuchPaddingException, NoSuchAlgorithmException {
        return Cipher.getInstance(transformation);
    }

    /**
     * 按指定安全提供者（Provider）名称创建未初始化的 {@link Cipher} 实例，用于覆盖默认 Provider 优先级。
     * <p>
     * 适用于需要显式指定实现（如 Bouncy Castle 的 {@code "BC"}、HSM/PKCS#11 提供者）或进行跨 Provider 互通测试的场景；
     * 返回的实例非线程安全，应在单次加解密流程内使用且勿缓存复用。
     *
     * @param provider 已注册的安全提供者名称（如 JDK 自带的 {@code "SunJCE"}；使用第三方提供者前需先自行注册）
     * @return 对应当前枚举 {@link #transformation} 的 {@link Cipher} 实例
     * @throws NoSuchProviderException  指定的 {@code provider} 未注册
     * @throws NoSuchAlgorithmException 当前 Provider 不支持该算法
     * @throws NoSuchPaddingException   当前 Provider 不支持该填充方式
     * @throws GeneralSecurityException 其他 JCA/JCE 初始化相关异常
     */
    public Cipher newCipher(String provider) throws GeneralSecurityException {
        return Cipher.getInstance(transformation, provider);
    }

    /**
     * 公钥加密
     *
     * @param pubKey    公钥
     * @param plaintext 明文
     * @return 密文字节
     * @throws IllegalArgumentException  明文为 null
     * @throws NoSuchAlgorithmException  不支持 RSA/OAEP
     * @throws NoSuchPaddingException    不支持 OAEP 填充
     * @throws InvalidKeyException       公钥非法
     * @throws IllegalBlockSizeException 明文超过单块上限
     */
    public byte[] encrypt(PublicKey pubKey, byte[] plaintext)
            throws NoSuchAlgorithmException, NoSuchPaddingException, InvalidKeyException, IllegalBlockSizeException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(pubKey, "pubKey");

        Cipher cipher = newCipher();
        try {
            cipher.init(Cipher.ENCRYPT_MODE, pubKey, oaepSpec);
            return cipher.doFinal(plaintext);
        } catch (InvalidAlgorithmParameterException | BadPaddingException e) {
            // 填充参数为枚举内置的固定配置，二者均不应发生，属实现缺陷而非调用方入参问题
            throw new IllegalStateException("Failed to init/finish RSA OAEP encryption", e);
        }
    }

    public <R> R encrypt(PublicKey pubKey, ByteArraySupplier plaintext, Converter<R> convertor)
            throws GeneralSecurityException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(convertor, "convertor");

        byte[] encrypted = encrypt(pubKey, plaintext.get());
        return convertor.apply(encrypted);
    }

    /**
     * 私钥解密
     *
     * @param priKey     私钥
     * @param ciphertext 密文
     * @return 明文字节
     * @throws IllegalArgumentException  密文为 null
     * @throws NoSuchAlgorithmException  不支持 RSA/OAEP
     * @throws NoSuchPaddingException    不支持 OAEP 填充
     * @throws InvalidKeyException       私钥非法
     * @throws IllegalBlockSizeException 密文块大小非法
     * @throws BadPaddingException       密钥不匹配或密文损坏
     */
    public byte[] decrypt(PrivateKey priKey, byte[] ciphertext)
            throws NoSuchAlgorithmException, NoSuchPaddingException, InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        Require.requireNonNull(ciphertext, "ciphertext");
        Require.requireNonNull(priKey, "priKey");

        Cipher cipher = newCipher();
        try {
            cipher.init(Cipher.DECRYPT_MODE, priKey, oaepSpec);
            return cipher.doFinal(ciphertext);
        } catch (InvalidAlgorithmParameterException e) {
            // 填充参数为枚举内置的固定配置，不应发生，属实现缺陷
            throw new IllegalStateException("Failed to init RSA OAEP cipher", e);
        } catch (BadPaddingException e) {
            // 不在异常消息里泄露任何细节
            LOGGER.error("RSA decryption failed: bad padding (wrong key or tampered ciphertext)");
            throw e;
        }
    }

    public <R> R decrypt(PrivateKey priKey, ByteArraySupplier ciphertext, Converter<R> convertor)
            throws GeneralSecurityException {
        Require.requireNonNull(ciphertext, "ciphertext");
        Require.requireNonNull(convertor, "convertor");

        byte[] decrypted = decrypt(priKey, ciphertext.get());
        return convertor.apply(decrypted);
    }
}
