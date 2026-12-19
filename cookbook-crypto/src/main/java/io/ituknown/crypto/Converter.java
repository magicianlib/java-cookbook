package io.ituknown.crypto;

import java.util.function.Function;

/**
 * 将字节转换为目标类型 R
 */
@FunctionalInterface
public interface Converter<R> extends Function<byte[], R> {
}
