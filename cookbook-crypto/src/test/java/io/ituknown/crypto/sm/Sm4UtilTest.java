package io.ituknown.crypto.sm;

import io.ituknown.crypto.Hex;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import javax.crypto.AEADBadTagException;
import javax.crypto.BadPaddingException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public class Sm4UtilTest {

    /** 国标 SM4 标准测试向量密钥（16 字节） */
    private static final byte[] KEY = Hex.toByteArray("0123456789abcdeffedcba9876543210");

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 与加密密钥仅差一位的对照密钥 */
    private static byte[] wrongKey() {
        byte[] key = Arrays.copyOf(KEY, KEY.length);
        key[0] ^= 0x01;
        return key;
    }

    /** CBC 往返：密文前缀随机初始化向量，解密还原明文。 */
    @Test
    public void testCbcRoundTrip() throws Exception {
        byte[] plaintext = bytes("hello,world");
        byte[] combined = Sm4Util.encryptCbc(KEY, plaintext);
        Assertions.assertArrayEquals(plaintext, Sm4Util.decryptCbc(KEY, combined));
    }

    /** 初始化向量随机：同一明文两次加密的密文不同。 */
    @Test
    public void testCbcRandomIv() throws Exception {
        byte[] plaintext = bytes("hello,world");
        Assertions.assertFalse(Arrays.equals(Sm4Util.encryptCbc(KEY, plaintext), Sm4Util.encryptCbc(KEY, plaintext)));
    }

    /** 空明文也会产生整块填充，往返仍成立。 */
    @Test
    public void testCbcEmptyPlaintextRoundTrip() throws Exception {
        byte[] combined = Sm4Util.encryptCbc(KEY, new byte[0]);
        Assertions.assertArrayEquals(new byte[0], Sm4Util.decryptCbc(KEY, combined));
    }

    /** 错误密钥解密必须失败（填充校验不通过），或得到非原文的乱码，绝不还原出原文。 */
    @Test
    public void testCbcWrongKeyRejected() throws Exception {
        byte[] plaintext = bytes("hello,world");
        byte[] combined = Sm4Util.encryptCbc(KEY, plaintext);
        try {
            byte[] decrypted = Sm4Util.decryptCbc(wrongKey(), combined);
            Assertions.assertFalse(Arrays.equals(plaintext, decrypted));
        } catch (BadPaddingException expected) {
            // 填充校验失败即预期行为
        }
    }

    /** GCM 往返（含附加认证数据）：输出布局为随机数 + 密文 + 16 字节认证标签。 */
    @Test
    public void testGcmRoundTripWithAad() throws Exception {
        byte[] plaintext = bytes("hello,world");
        byte[] aad = bytes("order-service");
        byte[] combined = Sm4Util.encryptGcm(KEY, plaintext, aad);
        Assertions.assertEquals(12 + plaintext.length + 16, combined.length);
        Assertions.assertArrayEquals(plaintext, Sm4Util.decryptGcm(KEY, combined, aad));
    }

    /** GCM 往返（不带附加认证数据）。 */
    @Test
    public void testGcmRoundTripWithoutAad() throws Exception {
        byte[] plaintext = bytes("hello,world");
        byte[] combined = Sm4Util.encryptGcm(KEY, plaintext, null);
        Assertions.assertArrayEquals(plaintext, Sm4Util.decryptGcm(KEY, combined, null));
    }

    /** 附加认证数据不一致时 GCM 解密必须失败（认证标签校验不通过）。 */
    @Test
    public void testGcmAadMismatchRejected() throws Exception {
        byte[] combined = Sm4Util.encryptGcm(KEY, bytes("hello,world"), bytes("client-a"));
        Assertions.assertThrows(AEADBadTagException.class, () -> Sm4Util.decryptGcm(KEY, combined, bytes("client-b")));
    }

    /** 错误密钥解密 GCM 密文必须失败（认证标签校验不通过）。 */
    @Test
    public void testGcmWrongKeyRejected() throws Exception {
        byte[] combined = Sm4Util.encryptGcm(KEY, bytes("hello,world"), null);
        Assertions.assertThrows(AEADBadTagException.class, () -> Sm4Util.decryptGcm(wrongKey(), combined, null));
    }

    /** 密文长度不足（连初始化向量/随机数都不完整）必须直接拒绝。 */
    @Test
    public void testTruncatedPayloadRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.decryptCbc(KEY, new byte[16]));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.decryptGcm(KEY, new byte[12], null));
    }

    /** 密钥必须为 16 字节：长度不符与 null 均拒绝。 */
    @Test
    public void testInvalidKeyRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptCbc(new byte[15], bytes("x")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptCbc(null, bytes("x")));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptGcm(new byte[17], bytes("x"), null));
    }

    /** null 入参统一抛参数非法（与模块其他工具约定一致）。 */
    @Test
    public void testNullArgsRejected() {
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptCbc(KEY, null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.decryptCbc(KEY, null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptGcm(KEY, null, null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.decryptGcm(KEY, null, null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm4Util.encryptCbc(KEY, bytes("x"), null));
    }

    /** 转换器形态：加密结果直接以十六进制字符串给出，解密仍可还原。 */
    @Test
    public void testConverterRoundTrip() throws Exception {
        String hex = Sm4Util.encryptCbc(KEY, bytes("hello,world"), Hex::toHexString);
        Assertions.assertArrayEquals(bytes("hello,world"), Sm4Util.decryptCbc(KEY, Hex.toByteArray(hex)));
    }
}
