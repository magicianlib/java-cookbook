package io.ituknown.crypto.sm;

import io.ituknown.crypto.Hex;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

public class Sm3UtilTest {

    /** 国标 SM3 杂凑标准测试向量：输入 "abc" 的公布摘要值（本模块十六进制输出为大写） */
    private static final String ABC_DIGEST_HEX =
            "66C7F0F462EEEDD9D1F2D46BDC10E4E24167C4875CF2F7A2297DA02B8F4BA8E0";

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 国标标准向量：摘要结果与公布值一致，证明算法实现正确。 */
    @Test
    public void testDigestKnownVector() throws Exception {
        Assertions.assertEquals(ABC_DIGEST_HEX, Hex.toHexString(Sm3Util.digest(bytes("abc"))));
    }

    /** 摘要长度固定 32 字节（256 位）。 */
    @Test
    public void testDigestLength() throws Exception {
        Assertions.assertEquals(32, Sm3Util.digest(bytes("hello,world")).length);
    }

    /** 相同输入摘要一致，不同输入摘要不同。 */
    @Test
    public void testDigestDeterministic() throws Exception {
        Assertions.assertArrayEquals(Sm3Util.digest(bytes("hello,world")), Sm3Util.digest(bytes("hello,world")));
        Assertions.assertFalse(java.util.Arrays.equals(Sm3Util.digest(bytes("hello,world")), Sm3Util.digest(bytes("hello,world!"))));
    }

    /** 转换器形态：摘要结果直接以指定编码给出。 */
    @Test
    public void testDigestWithConvertor() throws Exception {
        Assertions.assertEquals(ABC_DIGEST_HEX, Sm3Util.digest(bytes("abc"), Hex::toHexString));
    }

    /** null 入参统一抛参数非法（与模块其他工具约定一致）。 */
    @Test
    public void testNullRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm3Util.digest(null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm3Util.digest(bytes("abc"), null));
    }
}
