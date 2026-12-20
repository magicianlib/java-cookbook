package io.ituknown.crypto.sm;

import io.ituknown.crypto.Converter;
import io.ituknown.crypto.Require;
import org.bouncycastle.jce.provider.BouncyCastleProvider;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.Provider;

/**
 * SM3 Hash 摘要
 */
public final class Sm3Util {

    private Sm3Util() {
    }

    /**
     * BouncyCastle Provider，统一用于国密摘要计算（JDK 自带 provider 不支持国密算法）。
     * 以实例方式持有、按调用显式传入，避免全局注册副作用。
     */
    private static final Provider BC = new BouncyCastleProvider();

    /**
     * hash 摘要
     *
     * @param data 原始字节
     * @return 32 字节摘要
     * @throws IllegalArgumentException data 为 null
     * @throws NoSuchAlgorithmException 当前 Provider 不支持该算法（正常不会发生）
     */
    public static byte[] digest(byte[] data) throws NoSuchAlgorithmException {
        Require.requireNonNull(data, "data");
        MessageDigest md = MessageDigest.getInstance("SM3", BC);
        return md.digest(data);
    }

    /**
     * hash 摘要并按给定方式转换结果
     *
     * @throws IllegalArgumentException data 或 convertor 为 null
     */
    public static <R> R digest(byte[] data, Converter<R> convertor) throws NoSuchAlgorithmException {
        Require.requireNonNull(convertor, "convertor");
        return convertor.apply(digest(data));
    }
}
