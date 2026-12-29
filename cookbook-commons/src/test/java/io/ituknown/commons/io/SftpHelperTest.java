package io.ituknown.commons.io;

import net.schmizz.sshj.sftp.FileAttributes;
import net.schmizz.sshj.sftp.FileMode;
import net.schmizz.sshj.transport.verification.PromiscuousVerifier;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.apache.sshd.server.SshServer;
import org.apache.sshd.server.keyprovider.SimpleGeneratorHostKeyProvider;
import org.apache.sshd.sftp.server.SftpSubsystemFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Arrays;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import javax.crypto.Cipher;
import javax.crypto.EncryptedPrivateKeyInfo;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * SFTP 工具类集成测试：内嵌本地 SFTP 服务端，远端根目录映射到临时目录，
 * 覆盖上传、下载、流式读写、属性查询、重命名与原子上传。
 */
public class SftpHelperTest {

    private static final String USER = "tester";
    private static final String PASSWORD = "test-pass";
    private static final String KEY_PASSPHRASE = "top-secret";

    private static SshServer server;
    private static int port;

    /** 服务端公钥认证白名单，密钥认证用例各自设置。 */
    private static PublicKey acceptedLoginKey;

    /** 远端测试根目录（内嵌服务端直接映射到真实文件系统）。 */
    static Path remoteRoot;

    /** 本地测试目录（模拟调用方一侧的本地文件）。 */
    @TempDir
    Path localDir;

    @BeforeAll
    static void startEmbeddedServer() throws IOException {
        // 手动落在构建目录下，避开系统临时目录的符号链接，删除类操作的服务端校验不误报
        remoteRoot = Files.createTempDirectory(Path.of(System.getProperty("java.io.tmpdir")), "junit");
        server = SshServer.setUpDefaultServer();
        server.setHost("127.0.0.1");
        server.setPort(0);
        server.setKeyPairProvider(new SimpleGeneratorHostKeyProvider());
        server.setPasswordAuthenticator((username, password, session) -> USER.equals(username) && PASSWORD.equals(password));
        server.setPublickeyAuthenticator((username, key, session) ->
                USER.equals(username) && KeyUtils.compareKeys(key, acceptedLoginKey));
        server.setSubsystemFactories(List.of(new SftpSubsystemFactory()));
        server.start();
        port = server.getPort();
    }

    @AfterAll
    static void stopEmbeddedServer() throws IOException {
        if (server != null) {
            server.stop(true);
        }
        deleteLocalTree(remoteRoot);
    }

    /** 上传：内容一致，缺失的多级父目录自动创建。 */
    @Test
    public void testUploadWritesContentAndCreatesParentDirs() throws IOException {
        Path local = writeLocalFile("up.bin", pattern(2048));
        try (SftpHelper sftp = newHelper()) {
            sftp.upload(local, remote("data/in/2024/up.bin"));
        }
        Assertions.assertArrayEquals(pattern(2048), Files.readAllBytes(remoteRoot.resolve("data/in/2024/up.bin")));
    }

    /** 上传覆盖：同名旧文件被整体截断重写，不残留尾部旧字节。 */
    @Test
    public void testUploadOverwritesExistingRemoteFile() throws IOException {
        Path existing = remoteRoot.resolve("ovw.bin");
        Files.write(existing, pattern(4096));
        Path local = writeLocalFile("short.bin", fill(100, (byte) 's'));
        try (SftpHelper sftp = newHelper()) {
            sftp.upload(local, remote("ovw.bin"));
        }
        Assertions.assertArrayEquals(fill(100, (byte) 's'), Files.readAllBytes(existing));
    }

    /** 下载：内容一致，缺失的本地父目录自动创建。 */
    @Test
    public void testDownloadWritesContentAndCreatesLocalParentDirs() throws IOException {
        Files.write(remoteRoot.resolve("down.bin"), pattern(777));
        Path local = localDir.resolve("nested/out/down.bin");
        try (SftpHelper sftp = newHelper()) {
            sftp.download(remote("down.bin"), local);
        }
        Assertions.assertArrayEquals(pattern(777), Files.readAllBytes(local));
    }

    /** 下载覆盖：本地同名旧文件被整体覆盖，不追加、不残留旧内容。 */
    @Test
    public void testDownloadOverwritesExistingLocalFile() throws IOException {
        Files.write(remoteRoot.resolve("down-ovw.bin"), pattern(120));
        Path local = localDir.resolve("down-ovw.bin");
        Files.write(local, pattern(500));
        try (SftpHelper sftp = newHelper()) {
            sftp.download(remote("down-ovw.bin"), local);
        }
        Assertions.assertArrayEquals(pattern(120), Files.readAllBytes(local));
    }

    /** 下载不把远端只读权限套到本地文件：同一本地目标可重复下载覆盖。 */
    @Test
    public void testDownloadTwiceWhenRemoteFileReadOnly() throws IOException {
        Path remoteFile = remoteRoot.resolve("ro.bin");
        Files.write(remoteFile, pattern(64));
        // 服务端视角把远端文件置为只读，模拟企业传输暂存常见形态
        Files.setPosixFilePermissions(remoteFile, PosixFilePermissions.fromString("r--r--r--"));
        Path local = localDir.resolve("ro.bin");
        try (SftpHelper sftp = newHelper()) {
            sftp.download(remote("ro.bin"), local);
            sftp.download(remote("ro.bin"), local);
        }
        Assertions.assertArrayEquals(pattern(64), Files.readAllBytes(local));
    }

    /** 上传前校验：本地文件不存在时失败。 */
    @Test
    public void testUploadMissingLocalFileFails() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertThrows(IOException.class,
                    () -> sftp.upload(localDir.resolve("no-such.bin"), remote("any/out.bin")));
        }
    }

    /** 上传前校验：本地路径是目录时失败。 */
    @Test
    public void testUploadLocalDirectoryFails() throws IOException {
        Path dir = Files.createDirectories(localDir.resolve("a-dir"));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertThrows(IOException.class, () -> sftp.upload(dir, remote("any/dir.bin")));
        }
    }

    /** 输入流读取内容正确；关闭流后远端句柄被释放，可再次打开读取。 */
    @Test
    public void testOpenInputStreamReadsContentAndReleasesHandle() throws IOException {
        byte[] content = pattern(8192);
        Files.write(remoteRoot.resolve("read.bin"), content);
        try (SftpHelper sftp = newHelper()) {
            try (InputStream in = sftp.openInputStream(remote("read.bin"))) {
                Assertions.assertArrayEquals(content, in.readAllBytes());
            }
            try (InputStream in = sftp.openInputStream(remote("read.bin"))) {
                Assertions.assertArrayEquals(content, in.readAllBytes());
            }
        }
    }

    /** 输入流：远端文件不存在时失败。 */
    @Test
    public void testOpenInputStreamMissingFileFails() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertThrows(IOException.class, () -> sftp.openInputStream(remote("no-such-read.bin")));
        }
    }

    /** 输出流可新建远端文件并自动创建父目录。 */
    @Test
    public void testOpenOutputStreamCreatesNewFile() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            try (OutputStream out = sftp.openOutputStream(remote("stream/out/new.txt"))) {
                out.write("hello".getBytes(StandardCharsets.UTF_8));
            }
        }
        Assertions.assertArrayEquals("hello".getBytes(StandardCharsets.UTF_8),
                Files.readAllBytes(remoteRoot.resolve("stream/out/new.txt")));
    }

    /** 输出流整体覆盖已有文件：旧内容被清空，不残留尾部旧字节。 */
    @Test
    public void testOpenOutputStreamOverwritesEntirely() throws IOException {
        Path existing = remoteRoot.resolve("stream/ovw.bin");
        Files.createDirectories(existing.getParent());
        Files.write(existing, pattern(4096));
        try (SftpHelper sftp = newHelper()) {
            try (OutputStream out = sftp.openOutputStream(remote("stream/ovw.bin"))) {
                out.write(fill(32, (byte) 'z'));
            }
        }
        Assertions.assertArrayEquals(fill(32, (byte) 'z'), Files.readAllBytes(existing));
    }

    /** 普通文件属性：类型与大小正确。 */
    @Test
    public void testGetAttributesOfRegularFile() throws IOException {
        Files.write(remoteRoot.resolve("attr.bin"), pattern(123));
        try (SftpHelper sftp = newHelper()) {
            FileAttributes attrs = sftp.getAttributes(remote("attr.bin"));
            Assertions.assertNotNull(attrs);
            Assertions.assertEquals(FileMode.Type.REGULAR, attrs.getType());
            Assertions.assertEquals(123, attrs.getSize());
        }
    }

    /** 路径不存在时属性查询返回空。 */
    @Test
    public void testGetAttributesOfMissingPathReturnsNull() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertNull(sftp.getAttributes(remote("missing/attr.bin")));
            Assertions.assertNull(sftp.getLinkAttributes(remote("missing/attr.bin")));
        }
    }

    /** 目录属性：类型为目录。 */
    @Test
    public void testGetAttributesOfDirectory() throws IOException {
        Files.createDirectories(remoteRoot.resolve("attr-dir/sub"));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertEquals(FileMode.Type.DIRECTORY,
                    sftp.getAttributes(remote("attr-dir/sub")).getType());
        }
    }

    /** 符号链接：链接本身的属性类型为链接，普通属性查询跟随链接。 */
    @Test
    public void testGetLinkAttributesOfSymbolicLink() throws IOException {
        Path target = remoteRoot.resolve("link-target.txt");
        Files.write(target, fill(32, (byte) 't'));
        Path link = remoteRoot.resolve("link.lnk");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "当前环境不支持创建符号链接: " + e.getMessage());
            return;
        }
        try (SftpHelper sftp = newHelper()) {
            FileAttributes linkAttrs = sftp.getLinkAttributes(remote("link.lnk"));
            Assertions.assertNotNull(linkAttrs);
            Assertions.assertEquals(FileMode.Type.SYMLINK, linkAttrs.getType());
            Assertions.assertEquals(FileMode.Type.REGULAR, sftp.getAttributes(remote("link.lnk")).getType());
        }
    }

    /** 存在性判断。 */
    @Test
    public void testExists() throws IOException {
        Files.write(remoteRoot.resolve("exists.txt"), fill(4, (byte) 'e'));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.exists(remote("exists.txt")));
            Assertions.assertFalse(sftp.exists(remote("no-such-file.txt")));
        }
    }

    /** 普通文件判断：目录与缺失路径均不是普通文件。 */
    @Test
    public void testIsRegularFile() throws IOException {
        Files.write(remoteRoot.resolve("reg.bin"), fill(4, (byte) 'r'));
        Files.createDirectories(remoteRoot.resolve("reg-dir"));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.isRegularFile(remote("reg.bin")));
            Assertions.assertFalse(sftp.isRegularFile(remote("reg-dir")));
            Assertions.assertFalse(sftp.isRegularFile(remote("no-such-file.bin")));
        }
    }

    /** 重命名移动文件：目标侧缺失的父目录自动创建，原路径消失。 */
    @Test
    public void testRenameMovesFileAndCreatesTargetParent() throws IOException {
        Path source = remoteRoot.resolve("mv-a.txt");
        Files.write(source, pattern(64));
        try (SftpHelper sftp = newHelper()) {
            sftp.rename(remote("mv-a.txt"), remote("moved/deep/mv-b.txt"));
        }
        Assertions.assertFalse(Files.exists(source));
        Assertions.assertArrayEquals(pattern(64), Files.readAllBytes(remoteRoot.resolve("moved/deep/mv-b.txt")));
    }

    /** 覆盖式重命名：目标已有内容时被源文件整体替换，源路径消失。 */
    @Test
    public void testRenameWithOverwriteReplacesExistingTarget() throws IOException {
        Files.write(remoteRoot.resolve("rw-src.bin"), fill(48, (byte) 'n'));
        Files.write(remoteRoot.resolve("rw-dst.bin"), fill(48, (byte) 'o'));
        try (SftpHelper sftp = newHelper()) {
            sftp.renameWithOverwrite(remote("rw-src.bin"), remote("rw-dst.bin"));
        }
        Assertions.assertFalse(Files.exists(remoteRoot.resolve("rw-src.bin")));
        Assertions.assertArrayEquals(fill(48, (byte) 'n'), Files.readAllBytes(remoteRoot.resolve("rw-dst.bin")));
    }

    /** 删除文件：返回真且远端不复存在。 */
    @Test
    public void testDeleteRemovesFile() throws IOException {
        Files.write(remoteRoot.resolve("del-file.bin"), fill(8, (byte) 'd'));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.delete(remote("del-file.bin")));
            Assertions.assertFalse(sftp.exists(remote("del-file.bin")));
        }
    }

    /** 删除空目录：返回真且目录不复存在。 */
    @Test
    public void testDeleteRemovesEmptyDirectory() throws IOException {
        Files.createDirectories(remoteRoot.resolve("del-dir"));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.delete(remote("del-dir")));
            Assertions.assertFalse(sftp.exists(remote("del-dir")));
        }
    }

    /** 删除幂等：目标不存在时返回假且不抛异常。 */
    @Test
    public void testDeleteMissingPathReturnsFalse() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertFalse(sftp.delete(remote("no-such-del.bin")));
        }
    }

    /** 非空目录拒绝删除，目录内容保持原样。 */
    @Test
    public void testDeleteRejectsNonEmptyDirectory() throws IOException {
        Path dir = remoteRoot.resolve("del-nonempty");
        Files.createDirectories(dir);
        Files.write(dir.resolve("inside.bin"), fill(4, (byte) 'i'));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertThrows(IOException.class, () -> sftp.delete(remote("del-nonempty")));
        }
        Assertions.assertTrue(Files.exists(dir.resolve("inside.bin")));
    }

    /** 删除符号链接只删链接本身，指向的目标文件不受影响。 */
    @Test
    public void testDeleteSymbolicLinkRemovesLinkOnly() throws IOException {
        Path target = remoteRoot.resolve("del-link-target.txt");
        Files.write(target, fill(4, (byte) 't'));
        Path link = remoteRoot.resolve("del-link.lnk");
        try {
            Files.createSymbolicLink(link, target);
        } catch (IOException | UnsupportedOperationException e) {
            Assumptions.assumeTrue(false, "当前环境不支持创建符号链接: " + e.getMessage());
            return;
        }
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.delete(remote("del-link.lnk")));
        }
        Assertions.assertFalse(Files.exists(link));
        Assertions.assertTrue(Files.exists(target));
    }

    /** 递归删除目录树：多层子目录与文件一并清除。 */
    @Test
    public void testDeleteRecursivelyRemovesTree() throws IOException {
        Path tree = remoteRoot.resolve("del-tree");
        Files.createDirectories(tree.resolve("a/b"));
        Files.write(tree.resolve("a/b/leaf.bin"), fill(16, (byte) 'l'));
        Files.write(tree.resolve("root.bin"), fill(16, (byte) 'r'));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.deleteRecursively(remote("del-tree")));
        }
        Assertions.assertFalse(Files.exists(tree));
    }

    /** 递归删除作用于单个文件同样可用。 */
    @Test
    public void testDeleteRecursivelyRemovesSingleFile() throws IOException {
        Files.write(remoteRoot.resolve("del-rf-single.bin"), fill(8, (byte) 'f'));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertTrue(sftp.deleteRecursively(remote("del-rf-single.bin")));
            Assertions.assertFalse(sftp.exists(remote("del-rf-single.bin")));
        }
    }

    /** 递归删除幂等：目标不存在返回假。 */
    @Test
    public void testDeleteRecursivelyMissingPathReturnsFalse() throws IOException {
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertFalse(sftp.deleteRecursively(remote("no-such-tree")));
        }
    }

    /** 原子上传：内容落位成功且无临时文件残留。 */
    @Test
    public void testUploadAtomicallyWritesWithoutTempResidue() throws IOException {
        Path local = writeLocalFile("atomic.bin", pattern(999));
        try (SftpHelper sftp = newHelper()) {
            sftp.uploadAtomically(local, remote("atomic/data/file.csv"));
        }
        Assertions.assertArrayEquals(pattern(999), Files.readAllBytes(remoteRoot.resolve("atomic/data/file.csv")));
        assertNoTempResidue();
    }

    /** 原子上传替换既有目标文件：旧内容整体被替换且无临时残留。 */
    @Test
    public void testUploadAtomicallyReplacesExistingTarget() throws IOException {
        Files.createDirectories(remoteRoot.resolve("atomic-rp"));
        Files.write(remoteRoot.resolve("atomic-rp/target.csv"), fill(200, (byte) 'o'));
        Path local = writeLocalFile("atomic2.bin", pattern(80));
        try (SftpHelper sftp = newHelper()) {
            sftp.uploadAtomically(local, remote("atomic-rp/target.csv"));
        }
        Assertions.assertArrayEquals(pattern(80), Files.readAllBytes(remoteRoot.resolve("atomic-rp/target.csv")));
        assertNoTempResidue();
    }

    /** 原子上传失败时不留下临时文件，原异常继续抛出。 */
    @Test
    public void testUploadAtomicallyLeavesNoResidueOnFailure() throws IOException {
        // 用同名普通文件占住父路径，使上传必然失败
        Files.write(remoteRoot.resolve("atomic-blocker"), fill(8, (byte) 'x'));
        Path local = writeLocalFile("atomic3.bin", pattern(64));
        try (SftpHelper sftp = newHelper()) {
            Assertions.assertThrows(IOException.class,
                    () -> sftp.uploadAtomically(local, remote("atomic-blocker/target.csv")));
        }
        assertNoTempResidue();
    }

    /** 远端路径中的重复斜杠与反斜杠分隔符会被归一化。 */
    @Test
    public void testUploadNormalizesRemotePathSeparators() throws IOException {
        Path localA = writeLocalFile("norm-a.bin", fill(16, (byte) 'a'));
        Path localB = writeLocalFile("norm-b.bin", fill(16, (byte) 'b'));
        String doubled = remoteRoot.resolve("norm").toString() + "//a.bin";
        String backslashed = remoteRoot.resolve("norm").toString() + "\\b.bin";
        try (SftpHelper sftp = newHelper()) {
            sftp.upload(localA, doubled);
            sftp.upload(localB, backslashed);
            Assertions.assertTrue(sftp.exists(remoteRoot.resolve("norm/a.bin").toString()));
            Assertions.assertTrue(sftp.exists(remoteRoot.resolve("norm/b.bin").toString()));
        }
    }

    /** 密码错误时连接快速失败。 */
    @Test
    public void testWrongPasswordRejected() {
        Assertions.assertThrows(IOException.class,
                () -> new SftpHelper("127.0.0.1", port, USER, "wrong-pass"));
    }

    /** 私钥认证成功登录并可正常收发。 */
    @Test
    public void testKeyAuthConnectsAndOperates() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        acceptedLoginKey = keyPair.getPublic();
        Path keyFile = localDir.resolve("login-key.pem");
        writePkcs8PrivateKey(keyFile, keyPair.getPrivate());

        Path local = writeLocalFile("key-up.bin", pattern(256));
        try (SftpHelper sftp = new SftpHelper("127.0.0.1", port, USER, keyFile.toString(),
                null, new PromiscuousVerifier(), 5_000)) {
            sftp.upload(local, remote("keyauth/data.bin"));
        }
        Assertions.assertArrayEquals(pattern(256), Files.readAllBytes(remoteRoot.resolve("keyauth/data.bin")));
    }

    /** 服务端不认识的私钥登录被拒绝。 */
    @Test
    public void testKeyAuthWrongKeyRejected() throws Exception {
        acceptedLoginKey = generateRsaKeyPair().getPublic();
        Path wrongKeyFile = localDir.resolve("wrong-key.pem");
        writePkcs8PrivateKey(wrongKeyFile, generateRsaKeyPair().getPrivate());

        Assertions.assertThrows(IOException.class, () -> new SftpHelper("127.0.0.1", port, USER,
                wrongKeyFile.toString(), null, new PromiscuousVerifier(), 5_000));
    }

    /** 口令加密私钥认证成功：正确口令解密登录并可正常收发。 */
    @Test
    public void testKeyAuthEncryptedKeyWithPassphrase() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        acceptedLoginKey = keyPair.getPublic();
        Path keyFile = localDir.resolve("encrypted-key.pem");
        writeEncryptedPkcs8Key(keyFile, keyPair.getPrivate(), KEY_PASSPHRASE);

        Path local = writeLocalFile("enc-up.bin", pattern(128));
        try (SftpHelper sftp = new SftpHelper("127.0.0.1", port, USER, keyFile.toString(),
                KEY_PASSPHRASE.toCharArray(), new PromiscuousVerifier(), 5_000)) {
            sftp.upload(local, remote("keyauth/enc.bin"));
        }
        Assertions.assertArrayEquals(pattern(128), Files.readAllBytes(remoteRoot.resolve("keyauth/enc.bin")));
    }

    /** 错误口令无法解密私钥，登录失败。 */
    @Test
    public void testKeyAuthEncryptedKeyWrongPassphraseRejected() throws Exception {
        KeyPair keyPair = generateRsaKeyPair();
        acceptedLoginKey = keyPair.getPublic();
        Path keyFile = localDir.resolve("encrypted-key-wrong.pem");
        writeEncryptedPkcs8Key(keyFile, keyPair.getPrivate(), KEY_PASSPHRASE);

        Assertions.assertThrows(IOException.class, () -> new SftpHelper("127.0.0.1", port, USER,
                keyFile.toString(), "wrong-passphrase".toCharArray(), new PromiscuousVerifier(), 5_000));
    }

    /** 私钥路径为空直接拒绝，不发起连接。 */
    @Test
    public void testKeyAuthNullPathRejected() {
        Assertions.assertThrows(NullPointerException.class, () -> new SftpHelper("127.0.0.1", port, USER,
                null, null, new PromiscuousVerifier(), 5_000));
    }

    /** 网络超时生效：对只接受连接但不回应握手的服务端，超时后及时失败而不是无限等待。 */
    @Test
    @Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
    public void testTimeoutFiresAgainstSilentServer() throws Exception {
        try (ServerSocket silentServer = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            long start = System.currentTimeMillis();
            Assertions.assertThrows(IOException.class, () -> new SftpHelper("127.0.0.1",
                    silentServer.getLocalPort(), USER, PASSWORD, new PromiscuousVerifier(), 800));
            long elapsed = System.currentTimeMillis() - start;
            Assertions.assertTrue(elapsed < 5000, "超时应及时触发，实际耗时 " + elapsed + " ms");
        }
    }

    /** 超时参数校验：非正数直接拒绝且不发起连接。 */
    @Test
    public void testInvalidTimeoutRejected() {
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new SftpHelper("127.0.0.1", 1, USER, PASSWORD, new PromiscuousVerifier(), 0));
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> new SftpHelper("127.0.0.1", 1, USER, PASSWORD, new PromiscuousVerifier(), -1));
    }

    /** 实例关闭后的操作会失败（连接已断开）。 */
    @Test
    public void testOperationsFailAfterClose() throws IOException {
        SftpHelper sftp = newHelper();
        sftp.close();
        Assertions.assertThrows(IOException.class, () -> sftp.exists(remote("whatever.txt")));
    }

    private static SftpHelper newHelper() throws IOException {
        return new SftpHelper("127.0.0.1", port, USER, PASSWORD);
    }

    private static KeyPair generateRsaKeyPair() throws NoSuchAlgorithmException {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    /** 以 PKCS8 PEM 格式落盘私钥，模拟登录私钥文件。 */
    private static void writePkcs8PrivateKey(Path keyFile, PrivateKey privateKey) throws IOException {
        String base64 = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(privateKey.getEncoded());
        Files.writeString(keyFile, "-----BEGIN PRIVATE KEY-----\n" + base64 + "\n-----END PRIVATE KEY-----\n");
    }

    /** 以口令加密的 PKCS8 PEM 格式落盘私钥，模拟口令保护的登录私钥文件。 */
    private static void writeEncryptedPkcs8Key(Path keyFile, PrivateKey privateKey, String passphrase)
            throws Exception {
        SecretKeyFactory factory = SecretKeyFactory.getInstance("PBEWithMD5AndDES");
        SecretKey key = factory.generateSecret(new PBEKeySpec(passphrase.toCharArray(), new byte[8], 2048));
        Cipher cipher = Cipher.getInstance("PBEWithMD5AndDES");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] encrypted = cipher.doFinal(privateKey.getEncoded());
        EncryptedPrivateKeyInfo info = new EncryptedPrivateKeyInfo(cipher.getParameters(), encrypted);
        String base64 = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(info.getEncoded());
        Files.writeString(keyFile, "-----BEGIN ENCRYPTED PRIVATE KEY-----\n" + base64 + "\n-----END ENCRYPTED PRIVATE KEY-----\n");
    }

    /** 远端路径统一落在测试根目录下，与服务端真实文件系统等价。 */
    private static String remote(String relative) {
        return remoteRoot.resolve(relative).toString();
    }

    private Path writeLocalFile(String name, byte[] data) throws IOException {
        Path file = localDir.resolve(name);
        Files.write(file, data);
        return file;
    }

    /** 生成分辨率较高的周期性内容，便于发现覆盖或截断不完整。 */
    private static byte[] pattern(int len) {
        byte[] data = new byte[len];
        for (int i = 0; i < len; i++) {
            data[i] = (byte) (i * 31 + 7);
        }
        return data;
    }

    private static byte[] fill(int len, byte value) {
        byte[] data = new byte[len];
        Arrays.fill(data, value);
        return data;
    }

    /** 断言远端目录树中不存在未清理的临时文件。 */
    private static void assertNoTempResidue() throws IOException {
        try (Stream<Path> paths = Files.walk(remoteRoot)) {
            Assertions.assertTrue(paths.noneMatch(p -> p.getFileName().toString().contains(".tmp.")),
                    "远端目录存在未清理的临时文件");
        }
    }

    /** 清理本地测试目录树。 */
    private static void deleteLocalTree(Path dir) throws IOException {
        if (dir == null || !Files.exists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            paths.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.delete(p);
                } catch (IOException e) {
                    // 清理失败不影响测试结果
                }
            });
        }
    }
}
