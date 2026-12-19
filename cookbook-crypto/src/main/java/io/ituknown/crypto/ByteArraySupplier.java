package io.ituknown.crypto;

import java.util.function.Supplier;

/**
 * 提供字节数组（按需生成或读取）
 */
@FunctionalInterface
public interface ByteArraySupplier extends Supplier<byte[]> {
}
