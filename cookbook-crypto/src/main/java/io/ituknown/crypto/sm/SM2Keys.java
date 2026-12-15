package io.ituknown.crypto.sm;

import io.ituknown.crypto.Base64;
import io.ituknown.crypto.Hex;
import io.ituknown.crypto.Pem;
import io.ituknown.crypto.Require;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.gm.GMObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x9.X962Parameters;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.crypto.params.ECPrivateKeyParameters;
import org.bouncycastle.crypto.params.ECPublicKeyParameters;
import org.bouncycastle.crypto.util.PrivateKeyFactory;
import org.bouncycastle.crypto.util.PublicKeyFactory;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Provider;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

/**
 * SM2 密钥生成、解析与加载工具类。产出标准 JCA 密钥，可直接供 {@link SM2} 加解密或任何 JCA 生态使用。
 * <p>
 * <b>密钥编码</b>：公钥为 X.509 SubjectPublicKeyInfo DER，私钥为 PKCS#8 DER，曲线以国密 SM2 命名曲线标识，
 * 与 {@link io.ituknown.crypto.rsa.RsaKeys} / {@link io.ituknown.crypto.ecdsa.EcdsaKeys} 家族及 openssl 等标准工具的约定一致。
 * 编码形态为 Base64（{@link #generateBase64KeyPair()}）或十六进制（{@link #generateHexKeyPair()}）。
 * <p>
 * <b>密钥来源</b>（与 {@link io.ituknown.crypto.rsa.RsaKeys} 对齐）：
 * <ul>
 *   <li><b>文件</b>（PEM 或 DER，自动识别）：{@link #loadPublicKey(Path)} / {@link #loadPrivateKey(Path)}，
 *       亦有输入流重载（读取后内部关闭流）</li>
 *   <li><b>内存字符串</b>：裸 Base64（无 PEM 头，允许含换行/空白）：{@link #parsePublicKeyBase64(String)} / {@link #parsePrivateKeyBase64(String)}</li>
 *   <li><b>新生成</b>：{@link #generateKeyPair()} / {@link #generateBase64KeyPair()} / {@link #generateHexKeyPair()}</li>
 * </ul>
 * 仅接受以国密 SM2 命名曲线标识的密钥，其他曲线或结构非法时抛出 {@link IllegalArgumentException}。
 * <p>
 * <b>实现说明</b>：JDK 自带 provider 不支持国密曲线，故通过 BouncyCastle provider 完成生成与解析，
 * 以实例方式持有、按调用显式传入，避免全局注册副作用。
 *
 * @see SM2
 */
public final class SM2Keys {

    /**
     * BouncyCastle Provider，统一用于国密密钥的生成与解析（JDK 自带 provider 不支持国密曲线）。
     * 以实例方式持有、按调用显式传入，避免全局注册副作用。
     */
    private static final Provider BC = new BouncyCastleProvider();

    /**
     * 国密命名曲线名（用于密钥生成的曲线参数）。
     */
    private static final String SM2_CURVE = "sm2p256v1";

    /**
     * 椭圆曲线密钥算法名。
     */
    private static final String EC = "EC";

    private SM2Keys() {
    }

    /**
     * 生成国密 SM2 曲线上的密钥对。
     *
     * @return 标准密钥对
     * @throws IllegalStateException 当前环境不支持国密曲线
     */
    public static KeyPair generateKeyPair() {
        KeyPairGenerator generator;
        try {
            generator = KeyPairGenerator.getInstance(EC, BC);
            generator.initialize(new ECGenParameterSpec(SM2_CURVE));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("SM2 key pair generation is not supported", e);
        }
        return generator.generateKeyPair();
    }

    /**
     * 生成 SM2 密钥对并编码为 Base64：私钥为 PKCS#8 DER 的 Base64，公钥为 X.509 DER 的 Base64。
     *
     * @return Base64 编码的密钥对
     */
    public static SM2KeyPair generateBase64KeyPair() {
        KeyPair keyPair = generateKeyPair();
        return new SM2KeyPair(
                Base64.toString(keyPair.getPrivate().getEncoded()),
                Base64.toString(keyPair.getPublic().getEncoded()));
    }

    /**
     * 生成 SM2 密钥对并编码为十六进制：私钥为 PKCS#8 DER 的十六进制，公钥为 X.509 DER 的十六进制。
     *
     * @return 十六进制编码的密钥对
     */
    public static SM2HexKeyPair generateHexKeyPair() {
        KeyPair keyPair = generateKeyPair();
        return new SM2HexKeyPair(
                Hex.toHexString(keyPair.getPrivate().getEncoded()),
                Hex.toHexString(keyPair.getPublic().getEncoded()));
    }

    /**
     * 从文件加载 SM2 公钥（X.509）。自动识别 PEM/DER。
     *
     * @param path 公钥文件路径
     * @return SM2 公钥
     * @throws IOException              读取文件失败
     * @throws IllegalArgumentException path 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PublicKey loadPublicKey(Path path) throws IOException {
        Require.requireNonNull(path, "path");
        return buildPublicKey(Pem.extractPemContent(Files.readAllBytes(path)));
    }

    /**
     * 从输入流加载 SM2 公钥（X.509）。自动识别 PEM/DER。
     * <p>
     * <b>注意：本方法会在读取后关闭传入的流，调用方无需自行 close。</b>
     *
     * @param in 公钥输入流
     * @return SM2 公钥
     * @throws IOException              读取流失败
     * @throws IllegalArgumentException in 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PublicKey loadPublicKey(InputStream in) throws IOException {
        Require.requireNonNull(in, "in");
        return buildPublicKey(Pem.extractPemContent(readAllBytes(in)));
    }

    /**
     * 从文件加载 SM2 私钥（PKCS#8）。自动识别 PEM/DER。
     *
     * @param path 私钥文件路径
     * @return SM2 私钥
     * @throws IOException              读取文件失败
     * @throws IllegalArgumentException path 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PrivateKey loadPrivateKey(Path path) throws IOException {
        Require.requireNonNull(path, "path");
        return buildPrivateKey(Pem.extractPemContent(Files.readAllBytes(path)));
    }

    /**
     * 从输入流加载 SM2 私钥（PKCS#8）。自动识别 PEM/DER。
     * <p>
     * <b>注意：本方法会在读取后关闭传入的流，调用方无需自行 close。</b>
     *
     * @param in 私钥输入流
     * @return SM2 私钥
     * @throws IOException              读取流失败
     * @throws IllegalArgumentException in 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PrivateKey loadPrivateKey(InputStream in) throws IOException {
        Require.requireNonNull(in, "in");
        return buildPrivateKey(Pem.extractPemContent(readAllBytes(in)));
    }

    /**
     * 解析裸 Base64 编码的 SM2 公钥（X.509 DER 的 Base64，无 PEM 头）。
     * <p>
     * 允许含换行/空白（解码前会先去除）。仅接受以国密 SM2 命名曲线标识的公钥。
     *
     * @param base64 裸 Base64 公钥
     * @return SM2 公钥
     * @throws IllegalArgumentException base64 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PublicKey parsePublicKeyBase64(String base64) {
        Require.requireNonNull(base64, "base64");
        return buildPublicKey(Base64.toByte(base64));
    }

    /**
     * 解析裸 Base64 编码的 SM2 私钥（PKCS#8 DER 的 Base64，无 PEM 头）。
     * <p>
     * 允许含换行/空白（解码前会先去除）。仅接受以国密 SM2 命名曲线标识的私钥。
     *
     * @param base64 裸 Base64 私钥
     * @return SM2 私钥
     * @throws IllegalArgumentException base64 为 null、内容非法、结构不匹配或曲线不是国密 SM2
     */
    public static PrivateKey parsePrivateKeyBase64(String base64) {
        Require.requireNonNull(base64, "base64");
        return buildPrivateKey(Base64.toByte(base64));
    }

    /**
     * Base64 编码的 SM2 公私钥对。
     *
     * @param privateKeyBase64 PKCS#8 私钥的 Base64
     * @param publicKeyBase64  X.509 公钥的 Base64
     */
    public record SM2KeyPair(String privateKeyBase64, String publicKeyBase64) {
    }

    /**
     * 十六进制编码的 SM2 公私钥对。
     *
     * @param privateKeyHex PKCS#8 私钥的十六进制
     * @param publicKeyHex  X.509 公钥的十六进制
     */
    public record SM2HexKeyPair(String privateKeyHex, String publicKeyHex) {
    }

    /**
     * 把标准公钥转换为引擎参数形态，并校验曲线为国密 SM2。
     *
     * @param pubKey 标准公钥
     * @return 引擎参数形态的公钥
     * @throws IllegalArgumentException pubKey 为 null、不支持标准编码或曲线不是国密 SM2
     */
    static ECPublicKeyParameters toPublicKeyParameters(PublicKey pubKey) {
        Require.requireNonNull(pubKey, "pubKey");

        SubjectPublicKeyInfo spki = parseSpki(toDer(pubKey, "public key"));
        requireSm2Curve(spki.getAlgorithm(), "public key");

        try {
            return (ECPublicKeyParameters) PublicKeyFactory.createKey(spki);
        } catch (IOException e) {
            throw new IllegalArgumentException("not a valid EC public key", e);
        }
    }

    /**
     * 把标准私钥转换为引擎参数形态，并校验曲线为国密 SM2。
     *
     * @param priKey 标准私钥
     * @return 引擎参数形态的私钥
     * @throws IllegalArgumentException priKey 为 null、不支持标准编码或曲线不是国密 SM2
     */
    static ECPrivateKeyParameters toPrivateKeyParameters(PrivateKey priKey) {
        Require.requireNonNull(priKey, "priKey");

        PrivateKeyInfo pki = parsePki(toDer(priKey, "private key"));
        requireSm2Curve(pki.getPrivateKeyAlgorithm(), "private key");

        try {
            return (ECPrivateKeyParameters) PrivateKeyFactory.createKey(pki);
        } catch (IOException e) {
            throw new IllegalArgumentException("not a valid EC private key", e);
        }
    }

    /**
     * 用 X.509 DER 字节构建 SM2 公钥。
     *
     * @param derKey X.509 编码的公钥字节
     * @return SM2 公钥
     * @throws IllegalArgumentException 内容非法、结构不匹配或曲线不是国密 SM2
     */
    static PublicKey buildPublicKey(byte[] derKey) {
        SubjectPublicKeyInfo spki = parseSpki(derKey);
        requireSm2Curve(spki.getAlgorithm(), "public key");

        try {
            return KeyFactory.getInstance(EC, BC).generatePublic(new X509EncodedKeySpec(derKey));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("not a valid EC public key", e);
        }
    }

    /**
     * 用 PKCS#8 DER 字节构建 SM2 私钥。
     *
     * @param derKey PKCS#8 编码的私钥字节
     * @return SM2 私钥
     * @throws IllegalArgumentException 内容非法、结构不匹配或曲线不是国密 SM2
     */
    static PrivateKey buildPrivateKey(byte[] derKey) {
        PrivateKeyInfo pki = parsePki(derKey);
        requireSm2Curve(pki.getPrivateKeyAlgorithm(), "private key");

        try {
            return KeyFactory.getInstance(EC, BC).generatePrivate(new PKCS8EncodedKeySpec(derKey));
        } catch (GeneralSecurityException e) {
            throw new IllegalArgumentException("not a valid EC private key", e);
        }
    }

    /**
     * 校验密钥的算法为 EC 且曲线以国密 SM2 命名曲线标识。
     */
    private static void requireSm2Curve(AlgorithmIdentifier algorithm, String keyKind) {
        if (!X9ObjectIdentifiers.id_ecPublicKey.equals(algorithm.getAlgorithm())) {
            throw new IllegalArgumentException("not an EC " + keyKind + ": " + algorithm.getAlgorithm().getId());
        }

        ASN1Encodable curve = algorithm.getParameters();
        if (curve == null) {
            throw new IllegalArgumentException("not an SM2 " + keyKind + ": curve is unspecified");
        }

        X962Parameters curveParams = X962Parameters.getInstance(curve);
        boolean sm2Curve = curveParams.isNamedCurve() && GMObjectIdentifiers.sm2p256v1.equals(curveParams.getParameters());
        if (!sm2Curve) {
            throw new IllegalArgumentException("not an SM2 " + keyKind + ": curve is not sm2p256v1");
        }
    }

    /**
     * 解析 X.509 SubjectPublicKeyInfo 结构，结构非法时拒绝。
     */
    private static SubjectPublicKeyInfo parseSpki(byte[] derKey) {
        try {
            return SubjectPublicKeyInfo.getInstance(derKey);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not a valid X.509 public key DER", e);
        }
    }

    /**
     * 解析 PKCS#8 PrivateKeyInfo 结构，结构非法时拒绝。
     */
    private static PrivateKeyInfo parsePki(byte[] derKey) {
        try {
            return PrivateKeyInfo.getInstance(derKey);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not a valid PKCS#8 private key DER", e);
        }
    }

    /**
     * 取密钥的标准 DER 编码，不支持标准编码时拒绝。
     */
    private static byte[] toDer(java.security.Key key, String keyKind) {
        byte[] der = key.getEncoded();
        if (der == null) {
            throw new IllegalArgumentException("the " + keyKind + " has no standard encoding");
        }
        return der;
    }

    /**
     * 把输入流排空为字节数组，并在读取后关闭流。
     */
    private static byte[] readAllBytes(InputStream in) throws IOException {
        try (in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }
}
