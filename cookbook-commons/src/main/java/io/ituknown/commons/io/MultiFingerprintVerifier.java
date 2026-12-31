package io.ituknown.commons.io;

import net.schmizz.sshj.common.SSHRuntimeException;
import net.schmizz.sshj.transport.verification.FingerprintVerifier;
import net.schmizz.sshj.transport.verification.HostKeyVerifier;

import java.security.PublicKey;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 支持多条主机公钥指纹的校验器：任一指纹与服务器实际公钥匹配即通过校验。
 * <p>
 * 服务器支持多种签名算法（如 ssh-rsa、ecdsa-sha2-nistp256、ssh-ed25519）时，
 * 连接实际使用哪种算法由客户端与服务端协商决定，只固定单条指纹可能在协商到
 * 其他算法时校验失败，因此建议把采集到的各算法指纹全部传入。
 * 指纹的采集命令与格式说明见 {@link SftpHelper} 类说明的主机公钥校验章节。
 * <pre>{@code
 * HostKeyVerifier verifier = new MultiFingerprintVerifier(List.of(
 *         "SHA256:l/SjyCoKP8jAx3d8k8MWH+UZG0gcuIR7TQRE/A3faQo",   // ssh-ed25519
 *         "SHA256:1vGBYiVIT+oP7XWCT3Sci0WywKwlxXrHBN4jdfxLi4I")); // ecdsa-sha2-nistp256
 * }</pre>
 */
public class MultiFingerprintVerifier implements HostKeyVerifier {

    private final List<HostKeyVerifier> verifiers;

    /**
     * 按固定指纹集合创建校验器。
     *
     * @param fingerprints 主机公钥指纹集合，支持 SHA256:/SHA1: 前缀 Base64 与 MD5 十六进制冒号分隔格式，
     *                     null 与空白元素自动忽略
     * @throws IllegalArgumentException 集合为空，或不含任何有效指纹
     * @throws SSHRuntimeException 存在格式无法解析的指纹，构造时立即失败
     */
    public MultiFingerprintVerifier(Collection<String> fingerprints) {
        Objects.requireNonNull(fingerprints, "fingerprints must not be null");

        if (fingerprints.isEmpty()) {
            throw new IllegalArgumentException("fingerprints must not be empty");
        }

        this.verifiers = fingerprints.stream()
                .filter(Objects::nonNull)
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .map(FingerprintVerifier::getInstance)
                .toList();

        if (verifiers.isEmpty()) {
            throw new IllegalArgumentException("No valid fingerprints configured");
        }
    }

    @Override
    public boolean verify(String hostname, int port, PublicKey key) {
        return verifiers.stream()
                .anyMatch(verifier -> verifier.verify(hostname, port, key));
    }

    @Override
    public List<String> findExistingAlgorithms(String hostname, int port) {
        return Collections.emptyList();
    }
}
