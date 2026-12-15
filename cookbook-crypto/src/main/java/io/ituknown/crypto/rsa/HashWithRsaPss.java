package io.ituknown.crypto.rsa;

import io.ituknown.crypto.Require;
import lombok.Getter;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.MGF1ParameterSpec;
import java.security.spec.PSSParameterSpec;
import java.util.Collections;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 常见的 HashWithRsaPss 组合算法，用于数据签名与验签。
 * <p>
 * HashWithRsaPss = RSA + 哈希函数 + PSS 填充：用私钥对消息摘要签名、用公钥验签，用于防篡改与身份认证。
 * <b>密钥</b>与 {@link HashWithRsa} 完全通用，请通过 {@link RsaKeys} 获取（PEM/DER 文件、PEM/裸 Base64 字符串、或生成密钥对），
 * 再传入本类的 {@link #signature} / {@link #verify} 方法。
 * <p>
 * 与 {@link HashWithRsa}（同样 RSA + 哈希函数，但采用 PKCS#1 v1.5 经典填充）相比，本类采用 PSS
 * （Probabilistic Signature Scheme，PKCS#1 v2.1 起推荐的填充方案），差异：
 * <ul>
 *   <li><b>引入随机盐</b>：每次签名都不同，同一私钥对同一消息的两次签名结果不一致，签名值不能当作去重或幂等依据；
 *       本类盐长取摘要长度（如 SHA-256 为 32 字节）。</li>
 *   <li><b>参数严格一致</b>：验签方必须使用与签名方相同的摘要算法、掩码生成函数与盐长，任一不匹配验签一律失败；
 *       跨系统互操作时请通过 {@link #toPssParameterSpec()} 把参数告知对方。</li>
 *   <li><b>更现代的安全强度</b>：PSS 具备可证明安全性，新协议与新系统优先采用。</li>
 * </ul>
 *
 * <h3>实现说明</h3>
 * 算法名（如 {@code "SHA256withRSA/PSS"}）是 BouncyCastle 的扩展写法，已隐含摘要与掩码参数；
 * JDK 原生对应的是通用名 {@code "RSASSA-PSS"}，验签时需显式传入参数规范（可由 {@link #toPssParameterSpec()} 提供），
 * 两者编码兼容，本类签出的签名可被 JDK 原生验签直接验证。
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
 * @see HashWithRsa
 */
@Getter
public enum HashWithRsaPss {
    Sha224("SHA224withRSA/PSS", "SHA-224", "MGF1", MGF1ParameterSpec.SHA224, 28, 1),
    Sha256("SHA256withRSA/PSS", "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, 32, 1),
    Sha384("SHA384withRSA/PSS", "SHA-384", "MGF1", MGF1ParameterSpec.SHA384, 48, 1),
    Sha512("SHA512withRSA/PSS", "SHA-512", "MGF1", MGF1ParameterSpec.SHA512, 64, 1);;

    /**
     * 算法名称
     */
    private final String algorithm;
    /**
     * 主哈希/摘要算法，用于对原始消息计算摘要
     */
    private final String mdName;
    /**
     * 掩码生成函数名称，用于扩展/生成 PSS 填充所需的掩码
     */
    private final String mgfName;
    /**
     * MGF1 参数规范，指定内部使用的哈希算法
     */
    private final AlgorithmParameterSpec mgfSpec;
    /**
     * 盐值长度（字节），签名时随机生成的 salt 字节数
     */
    private final int saltLength;
    /**
     * 尾随字段，PSS 编码末尾的标识字节值
     */
    private final int trailerField;

    HashWithRsaPss(String algorithm, String mdName, String mgfName, AlgorithmParameterSpec spec, int saltLength, int trailerField) {
        this.algorithm = algorithm;
        this.mdName = mdName;
        this.mgfName = mgfName;
        this.mgfSpec = spec;
        this.saltLength = saltLength;
        this.trailerField = trailerField;
    }

    public PSSParameterSpec toPssParameterSpec() {
        return new PSSParameterSpec(mdName, mgfName, mgfSpec, saltLength, trailerField);
    }

    private static final Map<String, HashWithRsaPss> CACHE;

    static {
        if (Security.getProvider(BouncyCastleProvider.PROVIDER_NAME) == null) {
            Security.addProvider(new BouncyCastleProvider());
        }

        Map<String, HashWithRsaPss> map = new HashMap<>();
        for (HashWithRsaPss e : values()) {
            map.put(e.algorithm.toLowerCase(Locale.ROOT), e);
        }
        CACHE = Collections.unmodifiableMap(map);
    }

    public static HashWithRsaPss of(String algorithm) {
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
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException, InvalidAlgorithmParameterException {
        Require.requireNonNull(priKey, "priKey");
        Require.requireNonNull(plaintext, "plaintext");

        Signature spi = Signature.getInstance(algorithm, BouncyCastleProvider.PROVIDER_NAME);
        spi.setParameter(toPssParameterSpec());
        spi.initSign(priKey);
        spi.update(plaintext);
        return spi.sign();
    }

    public byte[] signature(PrivateKey priKey, String plaintext) throws InvalidAlgorithmParameterException, NoSuchAlgorithmException, SignatureException, InvalidKeyException, NoSuchProviderException {
        Require.requireNonNull(plaintext, "plaintext");

        return signature(priKey, plaintext.getBytes(StandardCharsets.UTF_8));
    }

    public <R> R signature(PrivateKey priKey, Supplier<byte[]> plaintext, Function<byte[], R> encoder)
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException, InvalidAlgorithmParameterException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(encoder, "encoder");

        byte[] data = plaintext.get();
        byte[] signature = signature(priKey, data);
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
            throws NoSuchAlgorithmException, InvalidKeyException, SignatureException, NoSuchProviderException, InvalidAlgorithmParameterException {
        Require.requireNonNull(pubKey, "pubKey");
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(signature, "signature");

        Signature spi = Signature.getInstance(algorithm, BouncyCastleProvider.PROVIDER_NAME);
        spi.setParameter(toPssParameterSpec());
        spi.initVerify(pubKey);
        spi.update(plaintext);
        return spi.verify(signature);
    }

    public boolean verify(PublicKey pubKey, Supplier<byte[]> plaintext, Supplier<byte[]> signature) throws InvalidAlgorithmParameterException, NoSuchAlgorithmException, SignatureException, InvalidKeyException, NoSuchProviderException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(signature, "signature");

        return verify(pubKey, plaintext.get(), signature.get());
    }
}
