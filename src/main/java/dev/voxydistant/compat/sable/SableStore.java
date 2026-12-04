package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
import dev.voxydistant.data.ColumnCodec;
import dev.voxydistant.objects.SubLevelPackets;
import dev.voxydistant.objects.sable.SubLevelData;
import io.netty.buffer.Unpooled;
import net.minecraft.network.FriendlyByteBuf;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.CRC32C;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;

/** Dedicated object cache. All disk access is serialized on the shape worker. */
public final class SableStore {
    private static final int MAGIC = 0x56534c31, HEADER_LIMIT = 1024, ENTRY_LIMIT = 1024;
    private final Path root;

    public SableStore(Path root) { this.root = root; }

    public record Header(SubLevelData.Pose pose, boolean compressed, int rawBytes, int encodedBytes, int blocks, int checksum) {}
    public record Body(ColumnCodec.Encoded encoded, int blocks) {}

    /** Guards publication and deletion against a replacement of the same dimension and UUID. */
    public static final class Generation {
        private volatile long current;
        private long published;
        public Generation() {}
        public Generation(int storedVersion) { current = published = storedVersion; }
        public long current() { return current; }
        public synchronized long advance() { return ++current; }
    }

    public Path path(SubLevelData.Key key) {
        try {
            String dim = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.dimension().getBytes(StandardCharsets.UTF_8)));
            return root.resolve(dim).resolve(key.id() + ".bin");
        } catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    public List<Header> scan() throws IOException {
        if (!Files.isDirectory(root)) return List.of();
        var result = new ArrayList<Header>();
        try (var paths = Files.find(root, 2, (path, attributes) -> attributes.isRegularFile() && path.toString().endsWith(".bin"))) {
            for (var it = paths.iterator(); it.hasNext() && result.size() < ENTRY_LIMIT;) {
                Path path = it.next();
                try (var stream = input(path)) { result.add(readHeader(stream, path)); }
                catch (IOException | RuntimeException e) { LogUtils.getLogger().warn("Skipping damaged Sable LOD file {}", path, e); }
            }
        }
        return List.copyOf(result);
    }

    public Body read(SubLevelData.Key key, int version) throws IOException {
        Path path = path(key);
        if (!Files.exists(path)) return null;
        try (var in = input(path)) {
            var header = readHeader(in, path);
            if (header.pose().shapeVersion() != version) return null;
            byte[] data = in.readNBytes(header.encodedBytes());
            if (data.length != header.encodedBytes() || in.read() != -1 || checksum(data) != header.checksum())
                throw new IOException("Invalid Sable LOD payload");
            return new Body(new ColumnCodec.Encoded(header.compressed(), header.rawBytes(), data), header.blocks());
        }
    }

    public boolean write(SubLevelData.Pose pose, Body body, Generation guard, long generation) throws IOException {
        if (generation != guard.current()) return false;
        Path target = path(pose.key()), tmp = target.resolveSibling(target.getFileName() + ".tmp");
        Files.createDirectories(target.getParent());
        var encoded = body.encoded();
        SubLevelPackets.validateShapeMetadata(encoded.compressed(), encoded.rawLength(), encoded.bytes().length, body.blocks());
        var b = new FriendlyByteBuf(Unpooled.buffer(128, HEADER_LIMIT));
        try {
            SubLevelPackets.writePose(b, pose);
            b.writeBoolean(encoded.compressed()); b.writeInt(encoded.rawLength()); b.writeInt(encoded.bytes().length); b.writeInt(body.blocks());
            b.writeInt(checksum(encoded.bytes()));
            byte[] header = new byte[b.readableBytes()]; b.readBytes(header);
            try (var out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(tmp)))) {
                out.writeInt(MAGIC); out.writeInt(header.length); out.write(header); out.write(encoded.bytes());
            }
            synchronized (guard) {
                if (generation != guard.current() || Thread.currentThread().isInterrupted()) return false;
                try { Files.move(tmp, target, ATOMIC_MOVE, REPLACE_EXISTING); }
                catch (java.nio.file.AtomicMoveNotSupportedException e) { Files.move(tmp, target, REPLACE_EXISTING); }
                guard.published = generation;
            }
            return true;
        } finally {
            b.release();
            Files.deleteIfExists(tmp);
        }
    }

    public void delete(SubLevelData.Key key, Generation guard, long generation) throws IOException {
        var target = path(key);
        synchronized (guard) {
            // A new live generation with no published file still needs the old file removed.
            if (generation <= guard.current() && generation >= guard.published) Files.deleteIfExists(target);
        }
    }

    public void deleteIfCurrent(SubLevelData.Key key, Generation guard, long generation) throws IOException {
        synchronized (guard) {
            if (generation == guard.current()) Files.deleteIfExists(path(key));
        }
    }

    private static DataInputStream input(Path path) throws IOException {
        return new DataInputStream(new BufferedInputStream(Files.newInputStream(path), HEADER_LIMIT));
    }

    private Header readHeader(DataInputStream in, Path file) throws IOException {
        if (in.readInt() != MAGIC) throw new IOException("Unknown Sable LOD file schema");
        int bytes = in.readInt();
        if (bytes <= 0 || bytes > HEADER_LIMIT) throw new IOException("Invalid Sable LOD header size");
        byte[] header = in.readNBytes(bytes);
        if (header.length != bytes) throw new EOFException("Truncated Sable LOD header");
        var b = new FriendlyByteBuf(Unpooled.wrappedBuffer(header));
        try {
            var pose = SubLevelPackets.readPose(b);
            boolean compressed = b.readBoolean(); int raw = b.readInt(), encoded = b.readInt(), blocks = b.readInt(), checksum = b.readInt();
            SubLevelPackets.validateShapeMetadata(compressed, raw, encoded, blocks);
            if (b.isReadable() || !pose.dormant() || pose.shapeVersion() == 0 || !path(pose.key()).equals(file)
                    || Files.size(file) != 8L + bytes + encoded) throw new IOException("Invalid Sable LOD file metadata");
            return new Header(pose, compressed, raw, encoded, blocks, checksum);
        } finally { b.release(); }
    }

    private static int checksum(byte[] data) { var crc = new CRC32C(); crc.update(data, 0, data.length); return (int) crc.getValue(); }
}
