package io.ituknown.crypto.sm;

import org.bouncycastle.asn1.gm.GMNamedCurves;
import org.bouncycastle.asn1.x9.X9ECParameters;
import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.crypto.params.ParametersWithRandom;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * SM2 公钥加密与私钥解密（国密椭圆曲线算法）。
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
 *
 * @see SM2Keys
 */
public final class SM2 {

    private SM2() {
    }

    private static final X9ECParameters SM2_PARAMS = GMNamedCurves.getByName("sm2p256v1");

    /**
     * 公钥加密。
     *
     * @param pubKey    公钥
     * @param mode      密文顺序
     * @param plaintext 明文
     * @return 加密后的字节流
     * @throws IllegalArgumentException   pubKey 或 plaintext 为 null，或公钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 加密引擎异常
     */
    public static byte[] encrypt(PublicKey pubKey, SM2Engine.Mode mode, byte[] plaintext) throws InvalidCipherTextException {
        SM2Engine engine = new SM2Engine(mode);
        engine.init(true, new ParametersWithRandom(SM2Keys.toPublicKeyParameters(pubKey), new SecureRandom()));
        return engine.processBlock(plaintext, 0, plaintext.length);
    }

    /**
     * 公钥加密，密文经编码函数返回调用方想要的形态。
     *
     * @param pubKey    公钥
     * @param mode      密文顺序
     * @param plaintext 原文延迟来源
     * @param encoder   密文编码函数
     * @return 编码后的密文
     * @throws IllegalArgumentException   pubKey 或 plaintext 为 null，或公钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 加密引擎异常
     */
    public static <R> R encrypt(PublicKey pubKey, SM2Engine.Mode mode, Supplier<byte[]> plaintext, Function<byte[], R> encoder) throws InvalidCipherTextException {
        byte[] encrypted = encrypt(pubKey, mode, plaintext.get());
        return encoder.apply(encrypted);
    }

    /**
     * 私钥解密。
     *
     * @param priKey     私钥
     * @param mode       密文顺序
     * @param ciphertext 密文
     * @return 解密后的字节流
     * @throws IllegalArgumentException   priKey 或 ciphertext 为 null，或私钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 密文非法或密文顺序与加密时不一致
     */
    public static byte[] decrypt(PrivateKey priKey, SM2Engine.Mode mode, byte[] ciphertext) throws InvalidCipherTextException {
        SM2Engine engine = new SM2Engine(mode);
        engine.init(false, SM2Keys.toPrivateKeyParameters(priKey));
        return engine.processBlock(ciphertext, 0, ciphertext.length);
    }

    /**
     * 私钥解密，密文延迟来源取值后解密，明文经编码函数返回调用方想要的形态。
     *
     * @param priKey     私钥
     * @param mode       密文顺序
     * @param ciphertext 密文延迟来源
     * @param encoder    明文编码函数
     * @return 编码后的明文
     * @throws IllegalArgumentException   priKey 或 ciphertext 为 null，或私钥曲线不是国密 SM2
     * @throws InvalidCipherTextException 密文非法或密文顺序与加密时不一致
     */
    public static <R> R decrypt(PrivateKey priKey, SM2Engine.Mode mode, Supplier<byte[]> ciphertext, Function<byte[], R> encoder) throws InvalidCipherTextException {
        byte[] decrypted = decrypt(priKey, mode, ciphertext.get());
        return encoder.apply(decrypted);
    }
}
