package io.ituknown.commons.io;

import lombok.Getter;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;

/**
 * 临时工作区目录：在临时目录下自动创建唯一目录，配合 try-with-resources 使用，
 * 关闭时递归清理整棵目录树。适合测试夹具、业务流程中的暂存目录
 * （下载、加工、再上传）等用完即弃的场景。
 *
 * <h2>用法示例</h2>
 * <pre>{@code
 * try (TempDirectory dir = TempDirectory.create("order-export-")) {
 *     dir.writeString("order.csv", "id,amount\n1,100");
 *     dir.copyIn(receiptFile, "files/receipt.pdf");
 *     uploadAll(dir.getDir());   // 把整个工作区交给后续流程
 * }   // 此处整棵工作区被递归清理
 * }</pre>
 *
 * <h2>生命周期</h2>
 * <ul>
 *   <li>创建即存在：工厂方法建好目录后返回实例，无需额外初始化。</li>
 *   <li>关闭即清理：深度优先删除工作区内全部内容后删除根目录；重复关闭安全；
 *       清理失败抛出非受检的 IO 异常，不静默吞掉。</li>
 *   <li>非线程安全：实例未做并发保护，请在单线程内使用。</li>
 * </ul>
 *
 * <h2>路径边界</h2>
 * 所有接受相对路径的方法共用同一条边界校验：路径规范化后必须落在工作区内，
 * 上级跳转与绝对路径一律拒绝，防止工作区外的文件被误建或误删。
 */
@Getter
public class TempDirectory implements AutoCloseable {

    private final Path dir;

    private TempDirectory(Path dir) {
        this.dir = dir;
    }

    /**
     * 在临时目录下创建唯一的工作区目录，目录名不带业务前缀。
     * 父目录读取的是当前生效的临时目录配置（可被测试框架运行期重定向），
     * 不依赖虚拟机启动期的快照值。
     *
     * <p>示例：
     * <pre>{@code
     * try (TempDirectory dir = TempDirectory.create()) {
     *     dir.writeString("a.txt", "hello");
     * }
     * }</pre>
     *
     * @return 工作区实例，根目录已创建
     * @throws IOException 目录创建失败
     */
    public static TempDirectory create() throws IOException {
        return create(null);
    }

    /**
     * 在临时目录下创建唯一的工作区目录，目录名以指定前缀开头，便于按业务识别归属。
     * 父目录读取的是当前生效的临时目录配置（可被测试框架运行期重定向），
     * 不依赖虚拟机启动期的快照值。
     *
     * <p>示例：{@code TempDirectory dir = TempDirectory.create("report-");}
     * 之后按常规方式配合 try-with-resources 使用。
     *
     * @param prefix 目录名前缀，传空表示不带前缀
     * @return 工作区实例，根目录已创建
     * @throws IOException 目录创建失败
     */
    public static TempDirectory create(String prefix) throws IOException {
        Path tmp = Paths.get(System.getProperty("java.io.tmpdir"));
        return new TempDirectory(Files.createTempDirectory(tmp, prefix));
    }

    /**
     * 在工作区内创建空文件，缺失的父目录自动创建；同名文件已存在时不覆盖，直接失败。
     *
     * <p>示例：{@code Path file = dir.newFile("a/b/data.txt");}
     * 创建后可自行向该文件写入内容。
     *
     * @param relativePath 工作区内相对路径
     * @return 创建后的文件路径
     * @throws IOException 文件或父目录创建失败
     */
    public Path newFile(String relativePath) throws IOException {
        Path file = resolveInside(relativePath);
        Files.createDirectories(file.getParent());
        Files.createFile(file);
        return file;
    }

    /**
     * 在工作区内创建子目录（含多级），已存在时不报错。
     *
     * <p>示例：{@code Path sub = dir.newDirectory("out/stage");}
     * 后续写入的文件可以落在该目录下。
     *
     * @param relativePath 工作区内相对路径
     * @return 创建后的目录路径
     * @throws IOException 目录创建失败
     */
    public Path newDirectory(String relativePath) throws IOException {
        Path directory = resolveInside(relativePath);
        Files.createDirectories(directory);
        return directory;
    }

    /**
     * 计算工作区内相对路径对应的完整路径，纯计算，不创建任何文件或目录；
     * 路径边界校验同样生效。
     *
     * <p>示例：{@code Path target = dir.resolve("out/stage/result.csv");}
     * 适合先算好路径、稍后再由外部组件落盘的场景。
     *
     * @param relativePath 工作区内相对路径
     * @return 对应的完整路径
     */
    public Path resolve(String relativePath) {
        return resolveInside(relativePath);
    }

    /**
     * 在工作区内写入文本内容，缺失的父目录自动创建；目标文件已存在时覆盖重写。
     *
     * <p>示例：{@code Path file = dir.writeString("greeting.txt", "hello");}
     *
     * @param relativePath 工作区内相对路径
     * @param content      文本内容
     * @return 写入后的文件路径
     * @throws IOException 写入失败
     */
    public Path writeString(String relativePath, CharSequence content) throws IOException {
        Path file = resolveInside(relativePath);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
        return file;
    }

    /**
     * 在工作区内写入字节内容，缺失的父目录自动创建；目标文件已存在时覆盖重写。
     *
     * <p>示例：{@code Path file = dir.writeBytes("cover.bin", bytes);}
     *
     * @param relativePath 工作区内相对路径
     * @param content      字节内容
     * @return 写入后的文件路径
     * @throws IOException 写入失败
     */
    public Path writeBytes(String relativePath, byte[] content) throws IOException {
        Path file = resolveInside(relativePath);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
        return file;
    }

    /**
     * 把输入流的内容写入工作区文件，缺失的父目录自动创建；目标文件已存在时覆盖重写。
     * 流由调用方持有，本方法不负责关闭。
     *
     * <p>示例：
     * <pre>{@code
     * try (InputStream in = sourceStream()) {
     *     dir.writeStream("payload.bin", in);
     * }
     * }</pre>
     *
     * @param relativePath 工作区内相对路径
     * @param content      输入流
     * @return 写入后的文件路径
     * @throws IOException 读取流或写入文件失败
     */
    public Path writeStream(String relativePath, InputStream content) throws IOException {
        Path file = resolveInside(relativePath);
        Files.createDirectories(file.getParent());
        Files.copy(content, file, StandardCopyOption.REPLACE_EXISTING);
        return file;
    }

    /**
     * 把外部文件或整棵目录树拷入工作区指定位置，缺失的父目录自动创建；
     * 目标已存在时不覆盖，直接失败。来源为目录时，该目录整体作为目标位置的根。
     *
     * <p>示例：
     * <pre>{@code
     * dir.copyIn(singleFile, "in/e.txt");    // 单文件，落到工作区 in/e.txt
     * dir.copyIn(sourceDir, "incoming");     // 整棵目录树，落到工作区 incoming 下
     * }</pre>
     *
     * @param source       外部文件或目录
     * @param relativePath 工作区内相对路径
     * @return 拷贝后的目标路径
     * @throws IOException 拷贝失败
     */
    public Path copyIn(Path source, String relativePath) throws IOException {
        Path target = resolveInside(relativePath);
        if (Files.isDirectory(source)) {
            copyTree(source, target);
            return target;
        }
        Files.createDirectories(target.getParent());
        Files.copy(source, target);
        return target;
    }

    /**
     * 递归清理整个工作区，深度优先删除全部子项后删除根目录；
     * 重复关闭安全；清理失败抛出非受检的 IO 异常。
     * 通常不直接调用，交给 try-with-resources 在块结束时自动执行。
     */
    @Override
    public void close() {
        // 已清理过则直接返回，保证重复关闭安全
        if (Files.notExists(dir)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(dir)) {
            // 深度优先清理：子项排在父目录之前，保证目录删除时已为空
            paths.sorted(Comparator.reverseOrder())
                    .forEach(this::delete);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void delete(Path path) {
        try {
            Files.deleteIfExists(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private void copyTree(Path source, Path target) throws IOException {
        List<Path> entries;
        try (Stream<Path> paths = Files.walk(source)) {
            entries = paths.toList();
        }
        for (Path from : entries) {
            Path to = target.resolve(source.relativize(from));
            if (Files.isDirectory(from)) {
                Files.createDirectories(to);
            } else {
                Files.createDirectories(to.getParent());
                Files.copy(from, to);
            }
        }
    }

    private Path resolveInside(String relativePath) {
        Path resolved = dir.resolve(relativePath).normalize();
        // 越界路径一律拒绝，防止工作区外的文件被误建或误删
        if (!resolved.startsWith(dir)) {
            throw new IllegalArgumentException("路径越界: " + relativePath);
        }
        return resolved;
    }
}
