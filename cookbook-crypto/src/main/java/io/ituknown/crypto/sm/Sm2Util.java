package io.ituknown.crypto.sm;

import io.ituknown.crypto.ByteArraySupplier;
import io.ituknown.crypto.Converter;
import io.ituknown.crypto.Require;
import org.bouncycastle.asn1.*;
import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ParametersWithRandom;
import org.bouncycastle.jcajce.spec.SM2ParameterSpec;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.IOException;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.Arrays;

/**
 * SM2 非对称加密
 * <p>
 * <b>密钥</b>为标准 JCA 类型，请通过 {@link SM2Keys} 生成、加载或解析（PEM/DER 文件、裸 Base64、或新生成），
 * 再传入本类的加密 / 解密方法。
 * <p>
 * <b>密文顺序</b>（{@link SM2Engine.Mode}）：
 * <ul>
 *   <li>{@link SM2Engine.Mode#C1C3C2 C1C3C2}：国标 GB/T 32918 推荐顺序（先摘要后密文），<b>与外部国密系统互操作时优先使用</b>；</li>
 *   <li>{@link SM2Engine.Mode#C1C2C3 C1C2C3}：BouncyCastle 旧序（先密文后摘要），仅用于兼容既有数据。</li>
 * </ul>
 * 两种顺序互不兼容，加密与解密必须使用同一种，否则解密失败。
 * <p>
 * <b>实现说明</b>：JCA 层未注册国标密文顺序（仅有旧序），故引擎内部走轻量实现以完整支持两种顺序；
 * 公开签名保持标准 JCA 密钥类型，密钥在内部转换为引擎参数，转换时会校验曲线为国密 SM2。
 * <p>
 * SM2 签名与验签的核心在于带用户身份杂凑（Z 值）的预处理 + sm2p256v1 曲线上的 ECDSA 变体运算。工程上通常不手写底层椭圆曲线算子，而是通过
 * 成熟密码库（如 Bouncy Castle、GmSSL、OpenSSL 3.x）调用 SM3withSM2</p>
 *
 * @see SM2Keys
 */
public final class Sm2Util {

    private Sm2Util() {
    }

    /** SM2国密算法命名曲线名（用于密钥生成的曲线参数） */
    static final String SM2_CURVE = "sm2p256v1";
    /** SM2 签名算法 */
    static final String SM2_SIGNATURE = "SM3withSM2";
    /** SM2 常用默认身份标识（用于签名与验签 Z 值计算，双方须一致） */
    static final byte[] DEFAULT_USER_ID = "1234567812345678".getBytes(StandardCharsets.UTF_8);

    /**
     * BouncyCastle Provider，统一用于国密密钥的生成与解析（JDK 自带 provider 不支持国密曲线）。
     * 以实例方式持有、按调用显式传入，避免全局注册副作用。
     */
    static final Provider BC = new BouncyCastleProvider();

    /**
     * SM2公钥加密
     *
     * @param pubKey    公钥
     * @param mode      密文顺序
     * @param plaintext 明文
     * @return 加密后的字节流
     * @throws IllegalArgumentException   pubKey 或 plaintext 为 null，或公钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 加密引擎异常
     */
    public static byte[] encrypt(PublicKey pubKey, SM2Engine.Mode mode, byte[] plaintext) throws InvalidCipherTextException {
        Require.requireNonNull(plaintext, "plaintext");
        SM2Engine engine = new SM2Engine(mode);
        engine.init(true, new ParametersWithRandom(SM2Keys.toPublicKeyParameters(pubKey), new SecureRandom()));
        return engine.processBlock(plaintext, 0, plaintext.length);
    }

    public static <R> R encrypt(PublicKey pubKey, SM2Engine.Mode mode, ByteArraySupplier plaintext, Converter<R> convertor) throws InvalidCipherTextException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(convertor, "convertor");
        byte[] encrypted = encrypt(pubKey, mode, plaintext.get());
        return convertor.apply(encrypted);
    }

    /**
     * SM2私钥解密
     *
     * @param priKey     私钥
     * @param mode       密文顺序
     * @param ciphertext 密文
     * @return 解密后的字节流
     * @throws IllegalArgumentException   priKey 或 ciphertext 为 null，或私钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 密文非法或密文顺序与加密时不一致
     */
    public static byte[] decrypt(PrivateKey priKey, SM2Engine.Mode mode, byte[] ciphertext) throws InvalidCipherTextException {
        Require.requireNonNull(ciphertext, "ciphertext");
        SM2Engine engine = new SM2Engine(mode);
        engine.init(false, SM2Keys.toPrivateKeyParameters(priKey));
        return engine.processBlock(ciphertext, 0, ciphertext.length);
    }

    public static <R> R decrypt(PrivateKey priKey, SM2Engine.Mode mode, ByteArraySupplier ciphertext, Converter<R> convertor) throws InvalidCipherTextException {
        Require.requireNonNull(ciphertext, "ciphertext");
        Require.requireNonNull(convertor, "convertor");
        byte[] decrypted = decrypt(priKey, mode, ciphertext.get());
        return convertor.apply(decrypted);
    }

    /**
     * 私钥签名
     *
     * @param priKey    SM2私钥
     * @param userId    签名方身份标识，以协议约定为准
     * @param plaintext 待签名明文字节
     * @return ASN.1 DER 编码字节数组。如需要定长拼接签名，需要使用{@link #derSignatureToRs} 转换
     * @throws IllegalArgumentException           priKey、userId 或 plaintext 为 null
     * @throws NoSuchAlgorithmException           当前环境不支持该算法
     * @throws InvalidAlgorithmParameterException 身份标识参数非法
     * @throws InvalidKeyException                私钥非法
     * @throws SignatureException                 签名引擎异常
     */
    public static byte[] signature(PrivateKey priKey, byte[] userId, byte[] plaintext)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        Require.requireNonNull(priKey, "priKey");
        Require.requireNonNull(userId, "userId");
        Require.requireNonNull(plaintext, "plaintext");

        Signature sig = Signature.getInstance(SM2_SIGNATURE, BC);
        sig.setParameter(new SM2ParameterSpec(userId));
        sig.initSign(priKey);
        sig.update(plaintext);
        return sig.sign();
    }

    public static byte[] signature(PrivateKey priKey, byte[] plaintext)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        return signature(priKey, DEFAULT_USER_ID, plaintext);
    }

    public static <R> R signature(PrivateKey priKey, byte[] userId, ByteArraySupplier plaintext, Converter<R> convertor)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(convertor, "convertor");
        byte[] signature = signature(priKey, userId, plaintext.get());
        return convertor.apply(signature);
    }

    public static <R> R signature(PrivateKey priKey, ByteArraySupplier plaintext, Converter<R> convertor)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(convertor, "convertor");
        byte[] signature = signature(priKey, DEFAULT_USER_ID, plaintext.get());
        return convertor.apply(signature);
    }

    /**
     * 公钥验签（校验 ASN.1 DER 编码签名）
     *
     * @param pubKey       SM2公钥
     * @param userId       签名方身份标识，以协议约定为准
     * @param plaintext    明文字节
     * @param derSignature ASN.1 DER 编码字节数组。如是定长拼接签名，需要先用 {@link #rsSignatureToDer} 转换。
     *                     如果不知道签名格式，可使用 {@link #detectSignatureFormat} 推断
     * @throws IllegalArgumentException           任一入参为 null
     * @throws NoSuchAlgorithmException           当前环境不支持该算法
     * @throws InvalidAlgorithmParameterException 身份标识参数非法
     * @throws InvalidKeyException                公钥非法
     * @throws SignatureException                 验签引擎异常
     */
    public static boolean verifySignature(PublicKey pubKey, byte[] userId, byte[] plaintext, byte[] derSignature)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        Require.requireNonNull(pubKey, "pubKey");
        Require.requireNonNull(userId, "userId");
        Require.requireNonNull(plaintext, "plaintext");
        Require.requireNonNull(derSignature, "derSignature");

        Signature sig = Signature.getInstance(SM2_SIGNATURE, BC);
        sig.setParameter(new SM2ParameterSpec(userId));
        sig.initVerify(pubKey);
        sig.update(plaintext);
        return sig.verify(derSignature);
    }

    public static boolean verifySignature(PublicKey pubKey, byte[] plaintext, byte[] signature)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        return verifySignature(pubKey, DEFAULT_USER_ID, plaintext, signature);
    }

    public static boolean verifySignature(PublicKey pubKey, ByteArraySupplier plaintext, byte[] signature)
            throws NoSuchAlgorithmException, InvalidAlgorithmParameterException, InvalidKeyException, SignatureException {
        Require.requireNonNull(plaintext, "plaintext");
        return verifySignature(pubKey, DEFAULT_USER_ID, plaintext.get(), signature);
    }

    /**
     * 将定长 64 字节拼接签名（前后两个分量各 32 字节，无符号大端）编码为 ASN.1 DER 格式。
     *
     * <p>适用于对接只返回/接收原始 64 字节签名，但上层接口要求 DER 编码的场景。</p>
     *
     * @param rs 64 字节签名数组（前 32 字节为第一分量，后 32 字节为第二分量）
     * @return ASN.1 DER 编码的双整数序列签名（SEQUENCE 内含两个 INTEGER 分量）
     * @throws IllegalArgumentException 当入参为 null 或长度不等于 64 时抛出
     */
    public static byte[] rsSignatureToDer(byte[] rs) {
        Require.requireNonNull(rs, "rs");
        if (rs.length != 64) {
            throw new IllegalArgumentException("Expected 64-byte r||s, got " + rs.length);
        }
        BigInteger r = new BigInteger(1, Arrays.copyOfRange(rs, 0, 32));
        BigInteger s = new BigInteger(1, Arrays.copyOfRange(rs, 32, 64));
        ASN1EncodableVector v = new ASN1EncodableVector();
        v.add(new ASN1Integer(r));
        v.add(new ASN1Integer(s));

        try {
            return new DERSequence(v).getEncoded(ASN1Encoding.DER);
        } catch (IOException e) {
            throw new IllegalStateException("Failed to encode SM2 signature to DER", e);
        }
    }

    /**
     * 将 ASN.1 DER 编码的 SM2 签名解码为定长 64 字节拼接格式。
     *
     * <p>适用于验签或网关协议要求固定 64 字节裸签名的场景；解码时会按 32 字节对齐两个分量
     * （数值偏小时高位补零，最高位为 1 时剥离符号位前导 0x00）。</p>
     *
     * @param der ASN.1 DER 编码的签名（SEQUENCE 内含两个 INTEGER 分量）
     * @return 64 字节定长签名数组（前后两个分量各 32 字节）
     * @throws IllegalArgumentException 当入参为 null、DER 结构非法、分量数量不等于 2 或分量超出 256 位曲线范围时抛出
     */
    public static byte[] derSignatureToRs(byte[] der) {
        Require.requireNonNull(der, "der");
        ASN1Sequence seq = ASN1Sequence.getInstance(der);
        if (seq.size() != 2
                || !(seq.getObjectAt(0) instanceof ASN1Integer)
                || !(seq.getObjectAt(1) instanceof ASN1Integer)) {
            throw new IllegalArgumentException("not a valid SM2 signature DER: expected exactly 2 integer components");
        }
        byte[] rBytes = toFixed32(ASN1Integer.getInstance(seq.getObjectAt(0)).getValue());
        byte[] sBytes = toFixed32(ASN1Integer.getInstance(seq.getObjectAt(1)).getValue());
        byte[] out = new byte[64];
        System.arraycopy(rBytes, 0, out, 0, 32);
        System.arraycopy(sBytes, 0, out, 32, 32);
        return out;
    }

    /**
     * 将非负大整数规范化为严格 32 字节大端数组（适配 SM2 256 位分量）。
     *
     * <p>大整数取原始字节形式时带符号位且长度可变：数值偏小时会省略前导零，
     * 最高位为 1 时会额外带符号位前导 0x00（长度恰为 33）。本方法统一做补零或剥符号位对齐；
     * 超出 256 位曲线取值范围的分量属于非法签名，直接拒绝而非截断高位。</p>
     *
     * @param val 非负整数分量（签名的第一或第二分量）
     * @return 严格 32 字节大端数组
     * @throws IllegalArgumentException 分量为负或超出 256 位曲线取值范围
     */
    private static byte[] toFixed32(BigInteger val) {
        if (val.signum() < 0 || val.bitLength() > 256) {
            throw new IllegalArgumentException("signature component out of 256-bit curve range");
        }
        byte[] raw = val.toByteArray();
        byte[] out = new byte[32];
        if (raw.length == 32) {
            return raw;
        } else if (raw.length == 33) {
            // 去掉符号位前导 0x00（最高位为 1 时补的符号位）
            System.arraycopy(raw, 1, out, 0, 32);
            return out;
        } else {
            System.arraycopy(raw, 0, out, 32 - raw.length, raw.length);
            return out;
        }
    }

    public enum SignatureFormat {
        DER,
        RAW_RS,
        UNKNOWN
    }

    public static SignatureFormat detectSignatureFormat(byte[] sig) {
        if (sig == null || sig.length == 0) {
            return SignatureFormat.UNKNOWN;
        }

        // 校验是否为严格的 DER SEQUENCE { INTEGER r, INTEGER s }
        if (sig[0] == 0x30 && isValidDerRs(sig)) {
            return SignatureFormat.DER;
        }

        // 判断是否符合 SM2 定长 r||s (64 bytes)
        if (sig.length == 64) {
            return SignatureFormat.RAW_RS;
        }

        return SignatureFormat.UNKNOWN;
    }

    private static boolean isValidDerRs(byte[] sig) {
        try {
            ASN1Sequence seq = ASN1Sequence.getInstance(sig);
            // 必须严格消费完整个字节数组，拒绝尾部垃圾字节
            byte[] reEncoded = seq.getEncoded("DER");
            if (reEncoded.length != sig.length || seq.size() != 2) {
                return false;
            }
            ASN1Encodable rObj = seq.getObjectAt(0);
            ASN1Encodable sObj = seq.getObjectAt(1);
            if (!(rObj instanceof ASN1Integer) || !(sObj instanceof ASN1Integer)) {
                return false;
            }
            BigInteger r = ((ASN1Integer) rObj).getValue();
            BigInteger s = ((ASN1Integer) sObj).getValue();
            return r.signum() > 0 && s.signum() > 0;
        } catch (Exception e) {
            return false;
        }
    }
}
