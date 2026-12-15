package io.ituknown.crypto.rsa;

import io.ituknown.crypto.Require;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.*;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 常见的 HashWithRsa 组合算法，用于数据签名与验签。
 * <p>
 * HashWithRsa = RSA + 哈希函数：用私钥对消息摘要签名、用公钥验签，用于防篡改与身份认证。
 * <b>密钥</b>请通过 {@link RsaKeys} 获取（PEM/DER 文件、PEM/裸 Base64 字符串、或生成密钥对），
 * 再传入本类的 {@link #signature} / {@link #verify} 方法。
 * <p>
 * 加密与签名都是为了安全，但侧重不同：加密（{@link RsaUtils}，公钥加密/私钥解密）用于<b>防泄露</b>；
 * 签名（本类，私钥签名/公钥验签）用于<b>防篡改与身份认证</b>。
 *
 * <h3>加密过程（防泄露）</h3>
 * <ul>
 * <li>A 生成一对密钥（公钥和私钥）。私钥不公开，A 自己保留。公钥为公开的，任何人可以获取。</li>
 * <li>A 传递自己的公钥给 B，B 使用 A 的公钥对消息进行加密。</li>
 * <li>A 接收到 B 加密的消息，利用 A 自己的私钥对消息进行解密。</li>
 * </ul>
 * <p>整个过程中，只用 A 的私钥才能对消息进行解密，防止消息被泄露。</p>
 *
 * <h3>签名过程（防篡改）</h3>
 * <ul>
 * <li>A 生成一对密钥（公钥和私钥）。私钥不公开，A 自己保留。公钥为公开的，任何人可以获取。</li>
 * <li>A 用自己的私钥对消息进行加签，形成签名，并将签名和消息本身一起传递给 B。</li>
 * <li>B 收到消息后，通过 A 的公钥进行验签。如果验签成功，则证明消息是 A 发送的。</li>
 * </ul>
 * <p>整个过程，只有使用 A 私钥签名的消息才能被验签成功。即使知道了消息内容，也无法伪造签名，防止消息被篡改。</p>
 *
 * @see RsaKeys
 * @see RsaUtils
 */
public enum HashWithRsa {
    SHA256("SHA256withRSA"),
    SHA384("SHA384withRSA"),
    SHA512("SHA512withRSA"),
    /**
     * @deprecated MD5 已被密码学攻破，仅保留用于兼容已有数据；新场景请使用 {@link #SHA256} 及以上。
     */
    @Deprecated
    MD5("MD5withRSA"),
    /**
     * @deprecated SHA-1 已被密码学攻破，仅保留用于兼容已有数据；新场景请使用 {@link #SHA256} 及以上。
     */
    @Deprecated
    SHA1("SHA1withRSA"),
    ;

    private final String algorithm;

    HashWithRsa(String algorithm) {
        this.algorithm = algorithm;
    }

    private static final Map<String, HashWithRsa> CACHE;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }

        Map<String, HashWithRsa> map = new HashMap<>();
        for (HashWithRsa e : values()) {
            map.put(e.algorithm.toLowerCase(Locale.ROOT), e);
        }
        CACHE = Collections.unmodifiableMap(map);
    }

    /**
     * 按算法名称解析为对应的 {@link HashWithRsa} 枚举（忽略大小写）。
     * <p>
     * 匹配对象是<b>算法名字段</b>（如 {@code "SHA256withRSA"}、{@code "MD5withRSA"}），而非枚举常量名（如 {@code "SHA256"}）。
     * 例如 {@code HashWithRsa.of("sha256withrsa")} 返回 {@link #SHA256}。
     * <p>
     * 未找到匹配项时返回 {@code null}，<b>不抛出异常</b>；入参为 {@code null} 同样返回 {@code null}。
     *
     * @param algorithm 算法名称（忽略大小写，即算法名字段的取值）
     * @return 匹配的枚举；不存在则返回 {@code null}
     */
    public static HashWithRsa of(String algorithm) {
        if (algorithm == null) {
            return null;
        }
        return CACHE.get(algorithm.toLowerCase(Locale.ROOT));
    }

    /**
     * 私钥签名。
     *
     * @param priKey    私钥
     * @param plaintext 原文字节
     * @return 签名字节
     * @throws IllegalArgumentException priKey 或 plaintext 为 null
     * @throws NoSuchAlgorithmException 当前环境不支持该算法
     * @throws InvalidKeyException      私钥非法
     * @throws SignatureException       签名引擎异常
     */
    public byte[] signature(PrivateKey priKey, byte[] plaintext)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException {
        Require.requireNonNull(priKey, "priKey");
        Require.requireNonNull(plaintext, "plaintext");

        Signature spi = Signature.getInstance(algorithm, BouncyCastleProvider.PROVIDER_NAME);
        spi.initSign(priKey);
        spi.update(plaintext);
        return spi.sign();
    }

    public <R> R signature(PrivateKey priKey, Supplier<byte[]> plaintext, Function<byte[], R> encoder)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(encoder, "encoder");

        byte[] signature = signature(priKey, plaintext.get());
        return encoder.apply(signature);
    }


    /**
     * 公钥验签。
     *
     * @param pubKey    公钥
     * @param plaintext 原文字节
     * @param signature 签名字节
     * @return true 表示验签通过（消息未被篡改且确为对应私钥所签）
     * @throws IllegalArgumentException 任一参数为 null
     * @throws NoSuchAlgorithmException 当前环境不支持该算法
     * @throws InvalidKeyException      公钥非法
     * @throws SignatureException       验签引擎异常
     */
    public boolean verify(PublicKey pubKey, byte[] plaintext, byte[] signature)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException {
        Require.requireNonNull(pubKey, "pubKey");
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(signature, "signature");

        Signature spi = Signature.getInstance(algorithm, BouncyCastleProvider.PROVIDER_NAME);
        spi.initVerify(pubKey);
        spi.update(plaintext);
        return spi.verify(signature);
    }

    public boolean verify(PublicKey pubKey, Supplier<byte[]> plaintext, Supplier<byte[]> signature)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(signature, "signature");

        return verify(pubKey, plaintext.get(), signature.get());
    }
}
