package io.ituknown.crypto.sm;

import io.ituknown.crypto.Converter;
import io.ituknown.crypto.Require;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import javax.crypto.BadPaddingException;
import javax.crypto.Cipher;
import javax.crypto.IllegalBlockSizeException;
import javax.crypto.NoSuchPaddingException;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.InvalidAlgorithmParameterException;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * SM4 对称加解密（CBC 分组模式与 GCM 认证加密模式）。
 * <p>
 * 输出布局为对外兼容契约：随机初始化向量/随机数前置于密文输出，解密方按约定长度切分；
 * 两种模式互不兼容，加密与解密必须使用同一种；同一密钥下 GCM 随机数严禁复用。
 */
public final class Sm4Util {

    private Sm4Util() {
    }

    /**
     * BouncyCastle Provider，统一用于国密对称加解密（JDK 自带 provider 不支持国密算法）。
     * 以实例方式持有、按调用显式传入，避免全局注册副作用。
     */
    private static final Provider BC = new BouncyCastleProvider();
    private static final SecureRandom RANDOM = new SecureRandom();

    /** SM4 分组大小（16 字节 / 128-bit），同时作为 CBC 模式 IV 长度与密钥长度校验基准 */
    private static final int BLOCK_SIZE = 16;
    /** GCM 模式 Nonce 长度（12 字节 / 96-bit），推荐标准长度，同密钥下严禁复用 */
    private static final int GCM_IV_LEN = 12;
    /** GCM 认证标签位长（128 bits），抗篡改强度最高；联调时需确认双方 Tag 长度一致 */
    private static final int GCM_TAG_BITS = 128;

    /** SM4-CBC 分组加密转换描述符（算法/模式/填充），需配合独立随机 IV 使用 */
    private static final String CBC_TRANSFORMATION = "SM4/CBC/PKCS7Padding";
    /** SM4-GCM 认证加密转换描述符（AEAD），支持 AAD 绑定，无需填充且严禁复用 Nonce */
    private static final String GCM_TRANSFORMATION = "SM4/GCM/NoPadding";

    /**
     * SM4-CBC-PKCS7Padding 加密
     *
     * @param key       对称密钥
     * @param plaintext 明文字节
     * @return 返回 iv(16B) || ciphertext
     * @throws IllegalArgumentException 密钥不是 16 字节或明文为 null
     */
    public static byte[] encryptCbc(byte[] key, byte[] plaintext)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        validateKey(key);
        Require.requireNonNull(plaintext, "plaintext");

        byte[] iv = new byte[BLOCK_SIZE];
        RANDOM.nextBytes(iv);

        Cipher cipher = Cipher.getInstance(CBC_TRANSFORMATION, BC);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "SM4"), new IvParameterSpec(iv));
        byte[] ct = cipher.doFinal(plaintext);

        byte[] out = new byte[iv.length + ct.length];
        System.arraycopy(iv, 0, out, 0, iv.length);
        System.arraycopy(ct, 0, out, iv.length, ct.length);
        return out;
    }

    /**
     * @throws IllegalArgumentException convertor 为 null
     */
    public static <R> R encryptCbc(byte[] key, byte[] plaintext, Converter<R> convertor)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        Require.requireNonNull(convertor, "convertor");
        byte[] encrypted = encryptCbc(key, plaintext);
        return convertor.apply(encrypted);
    }

    /**
     * SM4-CBC-PKCS7Padding 解密
     *
     * @param key             对称密钥
     * @param ivAndCiphertext 密文字节
     * @return 解密后明文字节
     * @throws IllegalArgumentException 密钥不是 16 字节、密文为 null 或长度不足（连初始化向量都不完整）
     * @throws BadPaddingException      密文非法或密钥与加密时不一致（填充校验失败）
     */
    public static byte[] decryptCbc(byte[] key, byte[] ivAndCiphertext)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        validateKey(key);
        Require.requireNonNull(ivAndCiphertext, "ivAndCiphertext");
        if (ivAndCiphertext.length <= BLOCK_SIZE) {
            throw new IllegalArgumentException("Invalid SM4-CBC payload length");
        }

        byte[] iv = Arrays.copyOfRange(ivAndCiphertext, 0, BLOCK_SIZE);
        byte[] ct = Arrays.copyOfRange(ivAndCiphertext, BLOCK_SIZE, ivAndCiphertext.length);

        Cipher cipher = Cipher.getInstance(CBC_TRANSFORMATION, BC);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "SM4"), new IvParameterSpec(iv));
        return cipher.doFinal(ct);
    }

    /**
     * @throws IllegalArgumentException convertor 为 null
     */
    public static <R> R decryptCbc(byte[] key, byte[] ivAndCiphertext, Converter<R> convertor)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        Require.requireNonNull(convertor, "convertor");
        byte[] decrypted = decryptCbc(key, ivAndCiphertext);
        return convertor.apply(decrypted);
    }

    /**
     * SM4-GCM-NoPadding 加密
     *
     * @param key       对称密钥
     * @param plaintext 明文字节
     * @param aad       附加认证数据
     * @return 返回 nonce(12B) || (ciphertext + tag)
     * @throws IllegalArgumentException 密钥不是 16 字节或明文为 null
     */
    public static byte[] encryptGcm(byte[] key, byte[] plaintext, byte[] aad)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        validateKey(key);
        Require.requireNonNull(plaintext, "plaintext");

        byte[] nonce = new byte[GCM_IV_LEN];
        RANDOM.nextBytes(nonce);

        Cipher cipher = Cipher.getInstance(GCM_TRANSFORMATION, BC);
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "SM4"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        byte[] ctWithTag = cipher.doFinal(plaintext);

        byte[] out = new byte[nonce.length + ctWithTag.length];
        System.arraycopy(nonce, 0, out, 0, nonce.length);
        System.arraycopy(ctWithTag, 0, out, nonce.length, ctWithTag.length);
        return out;
    }

    /**
     * @throws IllegalArgumentException convertor 为 null
     */
    public static <R> R encryptGcm(byte[] key, byte[] plaintext, byte[] aad, Converter<R> convertor)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        Require.requireNonNull(convertor, "convertor");
        byte[] encrypted = encryptGcm(key, plaintext, aad);
        return convertor.apply(encrypted);
    }

    /**
     * SM4-GCM-NoPadding 解密
     *
     * @param key             对称密钥
     * @param nonceAndPayload 密文字节包 nonce (12B) || (ciphertext + tag)
     * @param aad             附加认证数据
     * @return 明文字节
     * @throws IllegalArgumentException 密钥不是 16 字节、密文为 null 或长度不足（连随机数都不完整）
     * @throws BadPaddingException      密文被篡改、密钥或附加认证数据与加密时不一致（认证标签校验失败）
     */
    public static byte[] decryptGcm(byte[] key, byte[] nonceAndPayload, byte[] aad)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        validateKey(key);
        Require.requireNonNull(nonceAndPayload, "nonceAndPayload");
        if (nonceAndPayload.length <= GCM_IV_LEN) {
            throw new IllegalArgumentException("Invalid SM4-GCM payload length");
        }

        byte[] nonce = Arrays.copyOfRange(nonceAndPayload, 0, GCM_IV_LEN);
        byte[] ctWithTag = Arrays.copyOfRange(nonceAndPayload, GCM_IV_LEN, nonceAndPayload.length);

        Cipher cipher = Cipher.getInstance(GCM_TRANSFORMATION, BC);
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "SM4"), new GCMParameterSpec(GCM_TAG_BITS, nonce));
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        return cipher.doFinal(ctWithTag);
    }

    /**
     * @throws IllegalArgumentException convertor 为 null
     */
    public static <R> R decryptGcm(byte[] key, byte[] nonceAndPayload, byte[] aad, Converter<R> convertor)
            throws NoSuchPaddingException, NoSuchAlgorithmException, InvalidAlgorithmParameterException,
            InvalidKeyException, IllegalBlockSizeException, BadPaddingException {
        Require.requireNonNull(convertor, "convertor");
        byte[] decrypted = decryptGcm(key, nonceAndPayload, aad);
        return convertor.apply(decrypted);
    }

    private static void validateKey(byte[] key) {
        if (key == null || key.length != BLOCK_SIZE) {
            throw new IllegalArgumentException("SM4 key must be 16 bytes");
        }
    }
}
