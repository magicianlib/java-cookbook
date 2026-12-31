package io.ituknown.commons.io;

import net.schmizz.sshj.common.Buffer;
import net.schmizz.sshj.common.SecurityUtils;
import net.schmizz.sshj.common.SSHRuntimeException;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;

/**
 * 多条指纹校验器测试：固定指纹的放行与拒绝语义、脏数据过滤与构造期校验，
 * 并内嵌服务端验证真实握手下指纹命中与失配两种结果。
 */
public class MultiFingerprintVerifierTest {

    private static final String USER = "tester";
    private static final String PASSWORD = "test-pass";

    /** 互不相干的两把公钥，模拟不同服务器的主机公钥。 */
    private static PublicKey keyA;
    private static PublicKey keyB;

    private static SshServer server;
    private static int port;

    @BeforeAll
    static void prepare() throws Exception {
        keyA = generateRsaPublicKey();
        keyB = generateRsaPublicKey();

        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        server.setPasswordAuthenticator((username, password, session) ->
                USER.equals(username) && PASSWORD.equals(password));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        server.start();
        port = server.getPort();
    }

    @AfterAll
    static void stopEmbeddedServer() throws IOException {
        if (server != null) {
            server.stop(true);
        }
    }

    /** 命中固定指纹的公钥放行。 */
    @Test
    public void testMatchingFingerprintPasses() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA)));
        Assertions.assertTrue(verifier.verify("sftp.example.com", 22, keyA));
    }

    /** 指纹与公钥格式都正确但不对应时拒绝。 */
    @Test
    public void testForeignKeyRejected() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA)));
        Assertions.assertFalse(verifier.verify("sftp.example.com", 22, keyB));
    }

    /** 多条指纹任一命中即放行，与指纹在集合中的位置无关。 */
    @Test
    public void testAnyMatchAcrossFingerprints() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA), sha256Fingerprint(keyB)));
        Assertions.assertTrue(verifier.verify("sftp.example.com", 22, keyA));
        Assertions.assertTrue(verifier.verify("sftp.example.com", 22, keyB));
    }

    /** 摘要格式不同的指纹（十六进制与 Base64 两种写法）均可识别。 */
    @Test
    public void testSha256FingerprintPasses() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(sha256Fingerprint(keyA)));
        Assertions.assertTrue(verifier.verify("sftp.example.com", 22, keyA));
    }

    /** 固定指纹只认公钥本身，与连接的主机名、端口无关。 */
    @Test
    public void testVerifyIgnoresHostAndPort() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA)));
        Assertions.assertTrue(verifier.verify("another-host", 2222, keyA));
    }

    /** 集合中的空白元素与空串被忽略，不影响有效指纹工作。 */
    @Test
    public void testBlankEntriesAreIgnored() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                Arrays.asList(null, "   ", "", md5Fingerprint(keyA)));
        Assertions.assertTrue(verifier.verify("sftp.example.com", 22, keyA));
    }

    /** 指纹集合为空直接拒绝。 */
    @Test
    public void testEmptyCollectionRejected() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new MultiFingerprintVerifier(List.of()));
    }

    /** 集合只有空白元素时同样拒绝，不允许构造出永远不匹配的校验器。 */
    @Test
    public void testBlankOnlyCollectionRejected() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new MultiFingerprintVerifier(Arrays.asList(null, "  ", "")));
    }

    /** 指纹集合为 null 直接拒绝。 */
    @Test
    public void testNullCollectionRejected() {
        Assertions.assertThrows(NullPointerException.class,
                () -> new MultiFingerprintVerifier(null));
    }

    /** 格式无法解析的指纹在构造时立即失败，避免带着错误配置上线。 */
    @Test
    public void testMalformedFingerprintRejected() {
        Assertions.assertThrows(SSHRuntimeException.class,
                () -> new MultiFingerprintVerifier(List.of("not-a-valid-fingerprint")));
    }

    /** 不向密钥交换阶段提供算法偏好，交由默认协商。 */
    @Test
    public void testFindExistingAlgorithmsIsEmpty() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA)));
        Assertions.assertTrue(verifier.findExistingAlgorithms("sftp.example.com", 22).isEmpty());
    }

    /** 真实握手：命中服务端主机公钥指纹（混入一条无关指纹）即可正常建立连接。 */
    @Test
    public void testRealHandshakePassesWithServerHostKeyFingerprint() throws Exception {
        PublicKey serverHostKey = captureServerHostKey();
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA), md5Fingerprint(serverHostKey)));
        try (SftpHelper sftp = new SftpHelper("127.0.0.1", port, USER, PASSWORD, verifier, 5_000)) {
            Assertions.assertTrue(sftp.exists("/"));
        }
    }

    /** 真实握手：指纹全部失配时连接被拒绝，不落入宽松放行。 */
    @Test
    public void testRealHandshakeRejectedWithForeignFingerprint() {
        MultiFingerprintVerifier verifier = new MultiFingerprintVerifier(
                List.of(md5Fingerprint(keyA), sha256Fingerprint(keyB)));
        Assertions.assertThrows(IOException.class,
                () -> new SftpHelper("127.0.0.1", port, USER, PASSWORD, verifier, 5_000));
    }

    /** 连接一次并记录服务端主机公钥，作为指纹计算来源。 */
    private static PublicKey captureServerHostKey() throws IOException {
        PublicKey[] captured = new PublicKey[1];
        HostKeyVerifier recorder = new HostKeyVerifier() {
            @Override
            public boolean verify(String hostname, int port, PublicKey key) {
                captured[0] = key;
                return true;
            }

            @Override
            public List<String> findExistingAlgorithms(String hostname, int port) {
                return List.of();
            }
        };
        try (SftpHelper ignored = new SftpHelper("127.0.0.1", port, USER, PASSWORD, recorder, 5_000)) {
            // 连接本身即完成握手，公钥已在回调中记录
        }
        Assertions.assertNotNull(captured[0], "未捕获到服务端主机公钥");
        return captured[0];
    }

    private static PublicKey generateRsaPublicKey() throws NoSuchAlgorithmException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair().getPublic();
    }

    /** 十六进制冒号分隔的指纹，与摘要工具的十六进制输出一致。 */
    private static String md5Fingerprint(PublicKey key) {
        return SecurityUtils.getFingerprint(key);
    }

    /** Base64 摘要指纹，与摘要工具的默认输出格式一致。 */
    private static String sha256Fingerprint(PublicKey key) {
        byte[] wireFormat = new Buffer.PlainBuffer().putPublicKey(key).getCompactData();
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(wireFormat);
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("运行环境缺少摘要算法", e);
        }
    }
}
