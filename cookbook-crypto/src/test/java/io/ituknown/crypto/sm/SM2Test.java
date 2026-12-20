package io.ituknown.crypto.sm;

import io.ituknown.crypto.Base64;

import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;

public class SM2Test {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 默认身份标识：双参签名与验签往返一致。 */
    @Test
    public void testSignatureRoundTripWithDefaultUserId() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] plaintext = bytes("hello,world");

        byte[] signature = Sm2Util.signature(kp.getPrivate(), plaintext);
        Assertions.assertTrue(Sm2Util.verifySignature(kp.getPublic(), plaintext, signature));
    }

    /** 被签内容是明文本身而非身份标识常量：篡改明文后验签必须失败。 */
    @Test
    public void testVerifyRejectsTamperedPlaintext() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] signature = Sm2Util.signature(kp.getPrivate(), bytes("hello,world"));

        Assertions.assertFalse(Sm2Util.verifySignature(kp.getPublic(), bytes("hello,world!"), signature));
    }

    /** 协议约定的身份标识：签名与验签双方一致时通过，不一致时失败。 */
    @Test
    public void testSignatureRoundTripWithCustomUserId() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] plaintext = bytes("hello,world");
        byte[] userIdA = bytes("user-a");
        byte[] userIdB = bytes("user-b");

        byte[] signature = Sm2Util.signature(kp.getPrivate(), userIdA, plaintext);
        Assertions.assertTrue(Sm2Util.verifySignature(kp.getPublic(), userIdA, plaintext, signature));
        Assertions.assertFalse(Sm2Util.verifySignature(kp.getPublic(), userIdB, plaintext, signature));
    }

    /** 延迟取字节并转换结果编码的形态：与直接字节数组签名等价。 */
    @Test
    public void testSignatureWithConverter() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] plaintext = bytes("hello,world");

        String signatureBase64 = Sm2Util.signature(kp.getPrivate(), () -> plaintext, Base64::toString);
        Assertions.assertTrue(Sm2Util.verifySignature(kp.getPublic(), plaintext, Base64.toByte(signatureBase64)));
    }

    /** 定长拼接签名与 DER 签名可互相转换，转换后验签仍通过。 */
    @Test
    public void testDerAndRsSignatureConversion() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] plaintext = bytes("hello,world");

        byte[] der = Sm2Util.signature(kp.getPrivate(), plaintext);
        byte[] rs = Sm2Util.derSignatureToRs(der);
        Assertions.assertEquals(64, rs.length);

        byte[] derAgain = Sm2Util.rsSignatureToDer(rs);
        Assertions.assertArrayEquals(der, derAgain);
        Assertions.assertTrue(Sm2Util.verifySignature(kp.getPublic(), plaintext, derAgain));
    }

    /** 签名格式推断：DER、定长拼接、未知。 */
    @Test
    public void testDetectSignatureFormat() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] der = Sm2Util.signature(kp.getPrivate(), bytes("hello,world"));

        Assertions.assertEquals(Sm2Util.SignatureFormat.DER, Sm2Util.detectSignatureFormat(der));
        Assertions.assertEquals(Sm2Util.SignatureFormat.RAW_RS, Sm2Util.detectSignatureFormat(Sm2Util.derSignatureToRs(der)));
        Assertions.assertEquals(Sm2Util.SignatureFormat.UNKNOWN, Sm2Util.detectSignatureFormat(new byte[]{0x01, 0x02}));
        Assertions.assertEquals(Sm2Util.SignatureFormat.UNKNOWN, Sm2Util.detectSignatureFormat(null));
    }

    /** 结构校验：签名结构分量数量不等于 2、入参为 null 或长度不符时按约定拒绝。 */
    @Test
    public void testRejectsMalformedSignatureInput() {
        // 仅含单个整数分量的序列
        byte[] singleComponent = new byte[]{0x30, 0x03, 0x02, 0x01, 0x01};
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.derSignatureToRs(singleComponent));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.derSignatureToRs(null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.rsSignatureToDer(null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.rsSignatureToDer(new byte[63]));
        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.signature(null, bytes("hello,world")));
    }

    /** 加解密的延迟字节与转换形态：与直接字节数组形态等价。 */
    @Test
    public void testEncryptDecryptWithConverter() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] plaintext = bytes("hello,world");

        String cipherBase64 = Sm2Util.encrypt(kp.getPublic(), SM2Engine.Mode.C1C3C2, () -> plaintext, Base64::toString);
        byte[] decrypted = Sm2Util.decrypt(kp.getPrivate(), SM2Engine.Mode.C1C3C2, () -> Base64.toByte(cipherBase64), cipher -> cipher);
        Assertions.assertArrayEquals(plaintext, decrypted);
    }

    /** 分量超出 256 位曲线取值范围的畸形签名必须拒绝，不得静默截断高位。 */
    @Test
    public void testDerSignatureRejectsOutOfRangeComponent() throws Exception {
        // 第一分量取远超曲线范围的整数，编码为结构合法的双整数序列
        ASN1EncodableVector v = new ASN1EncodableVector();
        v.add(new ASN1Integer(BigInteger.TWO.pow(300)));
        v.add(new ASN1Integer(BigInteger.ONE));
        byte[] der = new DERSequence(v).getEncoded(ASN1Encoding.DER);

        Assertions.assertThrows(IllegalArgumentException.class, () -> Sm2Util.derSignatureToRs(der));
    }
}
