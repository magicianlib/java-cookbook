package io.ituknown.crypto.sm;

import io.ituknown.crypto.Base64;
import io.ituknown.crypto.Hex;

import org.bouncycastle.asn1.gm.GMObjectIdentifiers;
import org.bouncycastle.asn1.pkcs.PrivateKeyInfo;
import org.bouncycastle.asn1.x9.X962Parameters;
import org.bouncycastle.asn1.x9.X9ObjectIdentifiers;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.crypto.InvalidCipherTextException;
import org.bouncycastle.crypto.engines.SM2Engine;
import org.bouncycastle.jce.provider.BouncyCastleProvider;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.spec.ECGenParameterSpec;

public class SM2KeysTest {

    private static byte[] bytes(String s) {
        return s.getBytes(StandardCharsets.UTF_8);
    }

    /** 生成的密钥对是标准密钥，可直接完成 SM2 加解密往返。 */
    @Test
    public void testGenerateKeyPairRoundTrip() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        roundTrip(kp.getPublic(), kp.getPrivate());
    }

    /** 生成的 Base64 密钥对可还原为标准密钥并完成 SM2 加解密往返。 */
    @Test
    public void testGenerateBase64KeyPairRoundTrip() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();

        PublicKey pub = SM2Keys.parsePublicKeyBase64(kp.publicKeyBase64());
        PrivateKey pri = SM2Keys.parsePrivateKeyBase64(kp.privateKeyBase64());
        roundTrip(pub, pri);
    }

    /** 生成的 hex 密钥对与 Base64 同源：解码后可还原为标准密钥并完成 SM2 加解密往返。 */
    @Test
    public void testGenerateHexKeyPairRoundTrip() throws Exception {
        SM2Keys.SM2HexKeyPair kp = SM2Keys.generateHexKeyPair();

        PublicKey pub = SM2Keys.parsePublicKeyBase64(Base64.toString(Hex.toByteArray(kp.publicKeyHex())));
        PrivateKey pri = SM2Keys.parsePrivateKeyBase64(Base64.toString(Hex.toByteArray(kp.privateKeyHex())));
        roundTrip(pub, pri);
    }

    /** 公钥编码为 X.509 结构，曲线以国密 SM2 命名曲线 OID 标识（而非展开显式参数），标准工具可识别。 */
    @Test
    public void testPublicKeyDerUsesSm2NamedCurveOid() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();

        SubjectPublicKeyInfo spki = SubjectPublicKeyInfo.getInstance(Base64.toByte(kp.publicKeyBase64()));
        Assertions.assertEquals(X9ObjectIdentifiers.id_ecPublicKey, spki.getAlgorithm().getAlgorithm());

        X962Parameters curveParams = X962Parameters.getInstance(spki.getAlgorithm().getParameters());
        Assertions.assertTrue(curveParams.isNamedCurve());
        Assertions.assertEquals(GMObjectIdentifiers.sm2p256v1, curveParams.getParameters());
    }

    /** 私钥编码为 PKCS#8 结构，曲线以国密 SM2 命名曲线 OID 标识。 */
    @Test
    public void testPrivateKeyDerUsesSm2NamedCurveOid() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();

        PrivateKeyInfo pki = PrivateKeyInfo.getInstance(Base64.toByte(kp.privateKeyBase64()));
        Assertions.assertEquals(X9ObjectIdentifiers.id_ecPublicKey, pki.getPrivateKeyAlgorithm().getAlgorithm());

        X962Parameters curveParams = X962Parameters.getInstance(pki.getPrivateKeyAlgorithm().getParameters());
        Assertions.assertTrue(curveParams.isNamedCurve());
        Assertions.assertEquals(GMObjectIdentifiers.sm2p256v1, curveParams.getParameters());
    }

    /** Base64 允许含换行/空白（直接复制带换行的密钥同样可解析）。 */
    @Test
    public void testParseBase64AcceptsNewlines() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();

        PublicKey pub = SM2Keys.parsePublicKeyBase64(wrap(kp.publicKeyBase64()));
        PrivateKey pri = SM2Keys.parsePrivateKeyBase64(wrap(kp.privateKeyBase64()));
        roundTrip(pub, pri);
    }

    /** 与 JCA 生态互操作：按 JCA 生成的 SM2 密钥（标准 X.509 / PKCS#8 编码）解析后与原密钥等值。 */
    @Test
    public void testParseJcaGeneratedKeyPair() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC", new BouncyCastleProvider());
        gen.initialize(new ECGenParameterSpec("sm2p256v1"));
        KeyPair kp = gen.generateKeyPair();

        PublicKey pub = SM2Keys.parsePublicKeyBase64(Base64.toString(kp.getPublic().getEncoded()));
        PrivateKey pri = SM2Keys.parsePrivateKeyBase64(Base64.toString(kp.getPrivate().getEncoded()));
        Assertions.assertEquals(kp.getPublic(), pub);
        Assertions.assertEquals(kp.getPrivate(), pri);
        roundTrip(pub, pri);
    }

    /** 曲线不是国密 SM2 的密钥拒绝解析（如 P-256）。 */
    @Test
    public void testParseRejectsNonSm2Curve() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC", new BouncyCastleProvider());
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = gen.generateKeyPair();

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePublicKeyBase64(Base64.toString(kp.getPublic().getEncoded())));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePrivateKeyBase64(Base64.toString(kp.getPrivate().getEncoded())));
    }

    /** 非 SM2 曲线的公钥不能用于加密。 */
    @Test
    public void testEncryptRejectsNonSm2Key() throws Exception {
        KeyPairGenerator gen = KeyPairGenerator.getInstance("EC", new BouncyCastleProvider());
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        KeyPair kp = gen.generateKeyPair();

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> Sm2Util.encrypt(kp.getPublic(), SM2Engine.Mode.C1C3C2, bytes("hello,world")));
    }

    /** 两种密文顺序各自可用，且互不兼容：用错顺序解密必须失败。 */
    @Test
    public void testCipherModeOrdering() throws Exception {
        KeyPair kp = SM2Keys.generateKeyPair();
        byte[] data = bytes("hello,world");

        byte[] cipher = Sm2Util.encrypt(kp.getPublic(), SM2Engine.Mode.C1C2C3, data);
        Assertions.assertArrayEquals(data, Sm2Util.decrypt(kp.getPrivate(), SM2Engine.Mode.C1C2C3, cipher));

        Assertions.assertThrows(InvalidCipherTextException.class,
                () -> Sm2Util.decrypt(kp.getPrivate(), SM2Engine.Mode.C1C3C2, cipher));
    }

    /** 公私钥编码不能互换解析：结构不匹配即拒绝。 */
    @Test
    public void testParseRejectsSwappedKeyTypes() {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePublicKeyBase64(kp.privateKeyBase64()));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePrivateKeyBase64(kp.publicKeyBase64()));
    }

    /** 非法内容与 null 入参均拒绝。 */
    @Test
    public void testParseRejectsGarbageAndNull() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePublicKeyBase64("not base64!!!"));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePublicKeyBase64(Base64.toString(new byte[]{0x01, 0x02, 0x03})));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePublicKeyBase64(null));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> SM2Keys.parsePrivateKeyBase64(null));
    }

    /** PEM 文件（PKCS#8 私钥 / X.509 公钥）加载后与 Base64 解析结果等值。 */
    @Test
    public void testLoadPemFromPath() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();
        Path privFile = Files.createTempFile("sm2-priv", ".pem");
        Files.writeString(privFile, toPem("PRIVATE KEY", Base64.toByte(kp.privateKeyBase64())));
        Path pubFile = Files.createTempFile("sm2-pub", ".pem");
        Files.writeString(pubFile, toPem("PUBLIC KEY", Base64.toByte(kp.publicKeyBase64())));

        PublicKey pub = SM2Keys.loadPublicKey(pubFile);
        PrivateKey pri = SM2Keys.loadPrivateKey(privFile);
        Assertions.assertEquals(SM2Keys.parsePublicKeyBase64(kp.publicKeyBase64()), pub);
        Assertions.assertEquals(SM2Keys.parsePrivateKeyBase64(kp.privateKeyBase64()), pri);
        roundTrip(pub, pri);
    }

    /** DER 文件（裸二进制）加载后与 Base64 解析结果等值。 */
    @Test
    public void testLoadDerFromPath() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();
        Path privFile = Files.createTempFile("sm2-priv", ".der");
        Files.write(privFile, Base64.toByte(kp.privateKeyBase64()));
        Path pubFile = Files.createTempFile("sm2-pub", ".der");
        Files.write(pubFile, Base64.toByte(kp.publicKeyBase64()));

        PublicKey pub = SM2Keys.loadPublicKey(pubFile);
        PrivateKey pri = SM2Keys.loadPrivateKey(privFile);
        Assertions.assertEquals(SM2Keys.parsePublicKeyBase64(kp.publicKeyBase64()), pub);
        Assertions.assertEquals(SM2Keys.parsePrivateKeyBase64(kp.privateKeyBase64()), pri);
        roundTrip(pub, pri);
    }

    /** 输入流形态：PEM 与 DER 均可加载。 */
    @Test
    public void testLoadFromStream() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();
        byte[] pem = toPem("PUBLIC KEY", Base64.toByte(kp.publicKeyBase64())).getBytes(StandardCharsets.US_ASCII);
        byte[] der = Base64.toByte(kp.privateKeyBase64());

        PublicKey pub = SM2Keys.loadPublicKey(new ByteArrayInputStream(pem));
        PrivateKey pri = SM2Keys.loadPrivateKey(new ByteArrayInputStream(der));
        roundTrip(pub, pri);
    }

    /** 输入流重载应在读取后关闭流，调用方无需自行 close。 */
    @Test
    public void testLoadClosesInputStream() throws Exception {
        SM2Keys.SM2KeyPair kp = SM2Keys.generateBase64KeyPair();
        byte[] pubDer = Base64.toByte(kp.publicKeyBase64());
        byte[] privDer = Base64.toByte(kp.privateKeyBase64());

        boolean[] pubClosed = {false};
        SM2Keys.loadPublicKey(trackingStream(pubDer, pubClosed));
        Assertions.assertTrue(pubClosed[0], "loadPublicKey should close the input stream");

        boolean[] privClosed = {false};
        SM2Keys.loadPrivateKey(trackingStream(privDer, privClosed));
        Assertions.assertTrue(privClosed[0], "loadPrivateKey should close the input stream");
    }

    /** 文件不存在抛 IOException；入参为 null 抛 IllegalArgumentException。 */
    @Test
    public void testLoadRejectsMissingFileAndNull() throws Exception {
        Path missing = Files.createTempDirectory("sm2").resolve("missing.pub");

        Assertions.assertThrows(IOException.class, () -> SM2Keys.loadPublicKey(missing));
        Assertions.assertThrows(IOException.class, () -> SM2Keys.loadPrivateKey(missing));

        Assertions.assertThrows(IllegalArgumentException.class, () -> SM2Keys.loadPublicKey((Path) null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SM2Keys.loadPrivateKey((Path) null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SM2Keys.loadPublicKey((InputStream) null));
        Assertions.assertThrows(IllegalArgumentException.class, () -> SM2Keys.loadPrivateKey((InputStream) null));
    }

    private static void roundTrip(PublicKey pub, PrivateKey pri) throws Exception {
        byte[] data = bytes("hello,world");
        byte[] cipher = Sm2Util.encrypt(pub, SM2Engine.Mode.C1C3C2, data);
        Assertions.assertArrayEquals(data, Sm2Util.decrypt(pri, SM2Engine.Mode.C1C3C2, cipher));
    }

    private static InputStream trackingStream(byte[] data, boolean[] closed) {
        return new FilterInputStream(new ByteArrayInputStream(data)) {
            @Override
            public void close() throws IOException {
                closed[0] = true;
                super.close();
            }
        };
    }

    private static String toPem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n"
                + wrap(Base64.toString(der))
                + "-----END " + type + "-----\n";
    }

    private static String wrap(String singleLine) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < singleLine.length(); i += 64) {
            sb.append(singleLine, i, Math.min(i + 64, singleLine.length())).append('\n');
        }
        return sb.toString();
    }
}
