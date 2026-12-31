package io.ituknown.commons.io;

import net.schmizz.sshj.SSHClient;
import net.schmizz.sshj.sftp.*;
import net.schmizz.sshj.transport.verification.FingerprintVerifier;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;
import net.schmizz.sshj.transport.verification.OpenSSHKnownHosts;
import net.schmizz.sshj.transport.verification.PromiscuousVerifier;
import net.schmizz.sshj.xfer.FileSystemFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.EnumSet;
import java.util.Objects;
import java.util.UUID;

/**
 * 基于 SSHJ 的 SFTP 客户端封装，提供上传、下载、流式读写、重命名、删除及原子上传能力。
 *
 * <h2>主机公钥校验</h2>
 * 主机公钥校验器用于确认远端服务器身份、防范中间人攻击，生产环境推荐使用
 * {@link OpenSSHKnownHosts} 或 {@link FingerprintVerifier}（服务器提供多条 Host Key 时配合
 * {@link MultiFingerprintVerifier}）；未传入校验器的构造器使用宽松校验，仅限开发/测试环境。
 *
 * <h3>OpenSSHKnownHosts：known_hosts 文件校验</h3>
 * 把服务器公钥保存为 OpenSSH known_hosts 格式文件，连接时按主机名逐条比对，
 * 适合公钥由运维统一落盘维护的场景（也支持从 {@code Reader} 加载文件内容）。
 * 公钥用 {@code ssh-keyscan} 采集，输出本身即 known_hosts 行格式：
 * <pre>{@code
 * ssh-keyscan -p 22 sftp.example.com
 * }</pre>
 * 若得到多条 Host Key，通常是目标服务器支持多种签名算法（如 ssh-rsa、ecdsa-sha2-nistp256、ssh-ed25519），
 * 建议都保留（去掉以 # 开头的注释行），这样无论连接时协商到哪种算法都能匹配。标准用法：
 * <pre>{@code
 * HostKeyVerifier verifier = new OpenSSHKnownHosts(new File("known_hosts"));
 * try (SftpHelper sftp = new SftpHelper("sftp.example.com", 22, "user", "password", verifier)) {
 *     sftp.upload(Path.of("local.txt"), "/data/inbox/local.txt");
 * }
 * }</pre>
 *
 * <h3>FingerprintVerifier / MultiFingerprintVerifier：固定指纹校验</h3>
 * 不落 known_hosts 文件，直接在代码或配置中固定指纹，适合指纹随应用配置一起发布的场景。
 * 指纹同样来自 {@code ssh-keyscan} 采集的 Host Key，经 {@code ssh-keygen} 换算，输出第二列即指纹：
 * <pre>{@code
 * // 默认指纹算法
 * ssh-keyscan -p 22 sftp.example.com | ssh-keygen -lf -
 * // 低版本 OpenSSH 可能默认采用 MD5，不推荐直接在产线使用。
 * // 建议显示指定 SHA-256：
 * ssh-keyscan -p 22 sftp.example.com | ssh-keygen -lf - -E sha256
 * }</pre>
 * <p>
 * 服务器支持多种签名算法时会得到多条 Host Key、对应多个指纹，建议都保留，
 * 并使用 {@link MultiFingerprintVerifier} 一次传入，任一指纹匹配即通过。标准用法：
 * <pre>{@code
 * HostKeyVerifier verifier = new MultiFingerprintVerifier(List.of(
 *         "SHA256:l/SjyCoKP8jAx3d8k8MWH+UZG0gcuIR7TQRE/A3faQo",   // ssh-ed25519
 *         "SHA256:1vGBYiVIT+oP7XWCT3Sci0WywKwlxXrHBN4jdfxLi4I")); // ecdsa-sha2-nistp256
 * try (SftpHelper sftp = new SftpHelper("sftp.example.com", 22, "user", "password", verifier)) {
 *     sftp.download("/data/export/data.csv", Path.of("data.csv"));
 * }
 * }</pre>
 * 只有一条指纹时直接使用 {@link FingerprintVerifier}：
 * <pre>{@code
 * HostKeyVerifier verifier = FingerprintVerifier.getInstance("SHA256:l/SjyCoKP8jAx3d8k8MWH+UZG0gcuIR7TQRE/A3faQo");
 * }</pre>
 * 指纹格式支持 SHA256:、SHA1: 前缀的 Base64 与十六进制冒号分隔的 MD5；
 * {@code ssh-keygen -lf} 默认输出 SHA256，可用 {@code -E sha1} 或 {@code -E md5} 切换格式。
 *
 * <h2>连接复用与线程安全</h2>
 * <ul>
 *   <li>非线程安全：单个 {@code SftpHelper} 实例底层绑定一条 {@link SSHClient} 与 {@link SFTPClient}，
 *       禁止在多个线程间直接共享同一个实例并发调用操作。</li>
 *   <li>复用边界：可在同一线程内顺序复用（例如单次批处理任务中连续上传多个文件），
 *       但不要存入 {@code static} 字段或跨请求长期持有。</li>
 *   <li>并发与高吞吐：多线程并发传输请为每个线程创建独立实例，或在业务层接入连接池
 *       （如 Apache Commons Pool2 / Spring Integration SFTP）。</li>
 *   <li>生命周期：实现 {@link AutoCloseable}，必须配合 {@code try-with-resources} 使用。
 *       {@link #openInputStream(String)} / {@link #openOutputStream(String)} 返回的流必须在
 *       本实例关闭前关闭。</li>
 * </ul>
 */
public class SftpHelper implements AutoCloseable {

    /** 缺省网络超时：10 秒。 */
    private static final int DEFAULT_TIMEOUT_MILLIS = 10_000;

    private final SSHClient ssh;
    private final SFTPClient sftp;

    /**
     * 使用默认宽松主机校验（仅建议开发/测试环境）创建 SFTP 客户端并完成登录。
     * <p>
     * 宽松校验不验证服务器身份，存在中间人攻击风险；生产环境请改用
     * {@link OpenSSHKnownHosts} 或 {@link FingerprintVerifier}，用法见类说明的主机公钥校验章节。
     *
     * @param host     主机名或地址
     * @param port     端口
     * @param username 登录用户名
     * @param password 登录密码
     */
    public SftpHelper(String host, int port, String username, String password) throws IOException {
        // 生产环境建议替换为 known_hosts 或固定公钥指纹校验，避免中间人攻击
        this(host, port, username, password, new PromiscuousVerifier());
    }

    /**
     * 使用指定主机公钥校验器创建 SFTP 客户端并完成密码认证，网络超时取默认值（10 秒）。
     *
     * @param host     主机名或地址
     * @param port     端口
     * @param username 登录用户名
     * @param password 登录密码
     * @param verifier 主机公钥校验器
     */
    public SftpHelper(
            String host, int port,
            String username, String password,
            HostKeyVerifier verifier
    ) throws IOException {
        this(host, port, username, password, verifier, DEFAULT_TIMEOUT_MILLIS);
    }

    /**
     * 使用指定主机公钥校验器与网络超时创建 SFTP 客户端并完成密码认证。
     *
     * @param host          主机名或地址
     * @param port          端口
     * @param username      登录用户名
     * @param password      登录密码
     * @param verifier      主机公钥校验器
     * @param timeoutMillis 建立连接与等待网络响应的超时（毫秒），超过即失败
     */
    public SftpHelper(
            String host, int port,
            String username, String password,
            HostKeyVerifier verifier, int timeoutMillis
    ) throws IOException {
        this(host, port, verifier, timeoutMillis, client -> client.authPassword(username, password));
    }

    /**
     * 使用私钥文件完成公钥认证并创建 SFTP 客户端。
     * <p>
     * 私钥通常位于用户主目录的 {@code .ssh} 子目录下，常见私钥文件名有
     * {@code id_rsa}、{@code id_dsa}、{@code id_ed25519}、{@code id_ecdsa}。
     * 私钥在用户主目录下时，可按如下方式拼接路径：
     * <pre>{@code
     * String privateKeyPath = System.getProperty("user.home")
     *         + File.separator + ".ssh" + File.separator + "id_rsa";
     * }</pre>
     *
     * @param host           主机名或地址
     * @param port           端口
     * @param username       登录用户名
     * @param privateKeyPath 本地私钥文件路径，支持 OpenSSH、PKCS8、PuTTY 等常见私钥格式
     * @param keyPassphrase  私钥解密口令，私钥未加密时传 null
     * @param verifier       主机公钥校验器
     * @param timeoutMillis  建立连接与等待网络响应的超时（毫秒），超过即失败
     */
    public SftpHelper(
            String host, int port,
            String username, String privateKeyPath,
            char[] keyPassphrase, HostKeyVerifier verifier, int timeoutMillis
    ) throws IOException {
        this(host, port, verifier, timeoutMillis, keyLogin(username,
                Objects.requireNonNull(privateKeyPath, "privateKeyPath must not be null"), keyPassphrase));
    }

    /** 组装私钥登录动作：加载私钥文件后发起公钥认证。 */
    private static LoginAction keyLogin(String username, String privateKeyPath, char[] keyPassphrase) {
        return client -> client.authPublickey(username, client.loadKeys(privateKeyPath, keyPassphrase));
    }

    /** 连接与认证的公共骨架：超时、主机公钥校验、会话初始化一致，仅登录方式由入参决定。 */
    private SftpHelper(
            String host, int port,
            HostKeyVerifier verifier,
            int timeoutMillis, LoginAction login
    ) throws IOException {
        Objects.requireNonNull(verifier, "verifier must not be null");
        if (timeoutMillis <= 0) {
            throw new IllegalArgumentException("timeoutMillis must be positive: " + timeoutMillis);
        }
        SSHClient client = new SSHClient();
        try {
            client.setConnectTimeout(timeoutMillis);
            client.setTimeout(timeoutMillis);
            client.addHostKeyVerifier(verifier);
            client.connect(host, port);
            login.login(client);
            SFTPClient sftpClient = client.newSFTPClient();
            // 传输不复制两端文件权限位，远端只读文件下载后不应把本地目标也锁成只读
            sftpClient.getFileTransfer().setPreserveAttributes(false);
            this.ssh = client;
            this.sftp = sftpClient;
        } catch (IOException | RuntimeException e) {
            try {
                client.close();
            } catch (IOException closeEx) {
                e.addSuppressed(closeEx);
            }
            throw e;
        }
    }

    /** 连接建立后的登录动作，由各公开构造器按认证方式提供。 */
    @FunctionalInterface
    private interface LoginAction {
        void login(SSHClient client) throws IOException;
    }

    /**
     * 上传本地文件到远端路径。远端同名文件会被整体截断重写；缺失的远端父目录自动创建；
     * 若远端路径本身是已存在的目录，文件会被放入该目录内部。
     */
    public void upload(Path localFile, String remotePath) throws IOException {
        validateLocalFileForUpload(localFile);
        String normalizedRemote = normalizeRemotePath(remotePath);
        ensureParentDir(normalizedRemote);
        sftp.put(new FileSystemFile(localFile.toFile()), normalizedRemote);
    }

    /**
     * 下载远端文件到本地路径。本地同名文件会被整体覆盖，缺失的本地父目录自动创建；
     * 两端文件权限位不做同步，本地文件按默认权限落盘（远端只读属性不影响重复下载）。
     */
    public void download(String remotePath, Path localFile) throws IOException {
        Objects.requireNonNull(localFile, "localFile must not be null");
        String normalizedRemote = normalizeRemotePath(remotePath);
        Path parent = localFile.toAbsolutePath().getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        sftp.get(normalizedRemote, new FileSystemFile(localFile.toFile()));
    }

    /**
     * 打开远端文件输入流。调用方需负责关闭返回的流，且不得晚于本实例关闭。
     */
    public InputStream openInputStream(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        RemoteFile file = sftp.open(normalizedRemote);
        try {
            return file.new RemoteFileInputStream() {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        file.close();
                    }
                }
            };
        } catch (RuntimeException e) {
            try {
                file.close();
            } catch (IOException closeEx) {
                e.addSuppressed(closeEx);
            }
            throw e;
        }
    }

    /**
     * 打开远端文件输出流，覆盖语义：文件不存在则创建，已存在则先清空，从文件头开始写。
     * 调用方需负责关闭返回的流，且不得晚于本实例关闭。
     */
    public OutputStream openOutputStream(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        ensureParentDir(normalizedRemote);
        // 覆盖语义：文件不存在则创建，已存在则清空，与本地文件输出流一致
        RemoteFile file = sftp.open(normalizedRemote, EnumSet.of(OpenMode.WRITE, OpenMode.CREAT, OpenMode.TRUNC));
        try {
            return file.new RemoteFileOutputStream() {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        file.close();
                    }
                }
            };
        } catch (RuntimeException e) {
            try {
                file.close();
            } catch (IOException closeEx) {
                e.addSuppressed(closeEx);
            }
            throw e;
        }
    }

    /**
     * 获取远端路径的文件属性（会跟随符号链接）。若路径不存在则返回 {@code null}。
     *
     * @param remotePath 远端路径
     * @return 文件属性（包含大小、类型、修改时间、权限等）
     */
    public FileAttributes getAttributes(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        try {
            return sftp.stat(normalizedRemote);
        } catch (SFTPException e) {
            if (e.getStatusCode() == Response.StatusCode.NO_SUCH_FILE) {
                return null;
            }
            throw e;
        }
    }

    /**
     * 获取远端路径本身的属性（不跟随符号链接）。若不存在则返回 {@code null}。
     */
    public FileAttributes getLinkAttributes(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        try {
            return sftp.lstat(normalizedRemote);
        } catch (SFTPException e) {
            if (e.getStatusCode() == Response.StatusCode.NO_SUCH_FILE) {
                return null;
            }
            throw e;
        }
    }

    /**
     * 判断远端路径是否存在。会跟随符号链接：指向不存在目标的符号链接视为不存在。
     */
    public boolean exists(String remotePath) throws IOException {
        return getAttributes(remotePath) != null;
    }

    /**
     * 判断远端路径是否为普通文件。目录、符号链接或缺失路径均返回 false。
     */
    public boolean isRegularFile(String remotePath) throws IOException {
        FileAttributes attrs = getAttributes(remotePath);
        return attrs != null && attrs.getType() == FileMode.Type.REGULAR;
    }

    /**
     * 重命名或移动远端文件/目录（自动确保目标父目录存在）。
     * 多数服务端不允许目标路径已存在，此时会失败；需要替换旧目标请使用带覆盖语义的重命名。
     */
    public void rename(String oldPath, String newPath) throws IOException {
        String normalizedOld = normalizeRemotePath(oldPath);
        String normalizedNew = normalizeRemotePath(newPath);
        ensureParentDir(normalizedNew);
        sftp.rename(normalizedOld, normalizedNew);
    }

    /**
     * 原子上传：先写入带随机后缀的临时文件，再改名为目标路径，避免下游读到半包文件。
     * 目标已存在时按覆盖语义替换；若服务端不支持覆盖式改名，则退化为先删旧目标再改名，
     * 窗口期内目标文件短暂缺失。
     * 上传或改名失败时会尽力清理残留临时文件，清理过程中的异常随主异常一并抛出。
     */
    public void uploadAtomically(Path localFile, String targetRemotePath) throws IOException {
        validateLocalFileForUpload(localFile);
        String normalizedTarget = normalizeRemotePath(targetRemotePath);
        String tempRemotePath = normalizedTarget + ".tmp." + UUID.randomUUID();

        ensureParentDir(tempRemotePath);

        try {
            sftp.put(new FileSystemFile(localFile.toFile()), tempRemotePath);
            renameWithOverwrite(tempRemotePath, normalizedTarget);
        } catch (IOException | RuntimeException e) {
            safeRemove(tempRemotePath, e);
            throw e;
        }
    }

    /**
     * 带覆盖兼容的重命名：优先使用服务端的原子覆盖能力一步完成；
     * 不支持时退回为先删除已存在目标、再改名，该窗口期内旧文件短暂缺失。
     */
    public void renameWithOverwrite(String oldPath, String newPath) throws IOException {
        String normalizedOld = normalizeRemotePath(oldPath);
        String normalizedNew = normalizeRemotePath(newPath);

        ensureParentDir(normalizedNew);

        // 优先原子覆盖：服务端支持覆盖式重命名时一步完成，无中间空窗
        if (renameAtomically(normalizedOld, normalizedNew)) {
            return;
        }
        // 回退方案：服务端不支持覆盖式重命名时，先删除已存在的旧目标再改名
        try {
            sftp.rename(normalizedOld, normalizedNew);
        } catch (IOException firstEx) {
            if (sftp.statExistence(normalizedNew) != null) {
                sftp.rm(normalizedNew);
                sftp.rename(normalizedOld, normalizedNew);
            } else {
                throw firstEx;
            }
        }
    }

    /** 尝试原子覆盖式重命名；服务端不支持该语义时返回 false 交由调用方回退。 */
    private boolean renameAtomically(String oldPath, String newPath) throws IOException {
        try {
            sftp.rename(oldPath, newPath, EnumSet.of(RenameFlags.OVERWRITE));
            return true;
        } catch (SFTPException e) {
            return false;
        }
    }

    /**
     * 删除远端文件或空目录，幂等：目标原本不存在时返回 false 且不报错。
     * 符号链接只删除链接本身，不影响其指向的目标；非空目录会删除失败，
     * 需要整树清理时请使用递归删除。
     *
     * @param remotePath 远端路径
     * @return 实际删除了目标返回 true；目标原本不存在返回 false
     */
    public boolean delete(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        FileAttributes attrs = getLinkAttributes(normalizedRemote);
        if (attrs == null) {
            return false;
        }
        if (attrs.getType() == FileMode.Type.DIRECTORY) {
            sftp.rmdir(normalizedRemote);
        } else {
            sftp.rm(normalizedRemote);
        }
        return true;
    }

    /**
     * 递归删除远端目录树，连同目录下所有文件与子目录，幂等。
     * 作用于单个文件或符号链接时等同普通删除，链接只删本身、不跟随。
     *
     * @param remotePath 远端路径
     * @return 实际删除了目标返回 true；目标原本不存在返回 false
     */
    public boolean deleteRecursively(String remotePath) throws IOException {
        String normalizedRemote = normalizeRemotePath(remotePath);
        if (getLinkAttributes(normalizedRemote) == null) {
            return false;
        }
        sftp.rmdirs(normalizedRemote);
        return true;
    }

    private void validateLocalFileForUpload(Path localFile) throws IOException {
        Objects.requireNonNull(localFile, "localFile must not be null");
        if (!Files.isRegularFile(localFile)) {
            throw new IOException("Local file does not exist or is not a regular file: " + localFile);
        }
    }

    private void ensureParentDir(String remoteFilePath) throws IOException {
        int lastSlash = remoteFilePath.lastIndexOf('/');
        if (lastSlash <= 0) {
            return;
        }
        String parentDir = remoteFilePath.substring(0, lastSlash);
        if (sftp.statExistence(parentDir) == null) {
            sftp.mkdirs(parentDir);
        }
    }

    private void safeRemove(String remotePath, Throwable primaryError) {
        try {
            if (sftp.statExistence(remotePath) != null) {
                sftp.rm(remotePath);
            }
        } catch (IOException cleanupEx) {
            primaryError.addSuppressed(cleanupEx);
        }
    }

    private String normalizeRemotePath(String path) {
        Objects.requireNonNull(path, "remote path must not be null");
        String normalized = path.replace('\\', '/');
        while (normalized.contains("//")) {
            normalized = normalized.replace("//", "/");
        }
        return normalized;
    }

    @Override
    public void close() throws IOException {
        IOException firstEx = null;
        try {
            sftp.close();
        } catch (IOException e) {
            firstEx = e;
        }
        try {
            ssh.close();
        } catch (IOException e) {
            if (firstEx != null) {
                firstEx.addSuppressed(e);
                throw firstEx;
            }
            throw e;
        }
        if (firstEx != null) {
            throw firstEx;
        }
    }
}
