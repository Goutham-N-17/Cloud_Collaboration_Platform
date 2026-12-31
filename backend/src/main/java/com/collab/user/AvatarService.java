package com.collab.user;

import com.collab.common.ApiException;
import com.collab.storage.ObjectStorage;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;

/** Profile pictures. The browser sends a small one; only its pixels are kept, in a new PNG file. */
@Service
public class AvatarService {
    static final int MAX_BYTES = 512 * 1024;
    private static final int MAX_EDGE = 1024;
    private static final int EDGE = 256;

    private final ObjectStorage storage;
    private final JdbcClient jdbc;

    public AvatarService(ObjectStorage storage, JdbcClient jdbc) {
        this.storage = storage;
        this.jdbc = jdbc;
    }

    public void set(UUID user, InputStream body) throws IOException {
        byte[] bytes = body.readNBytes(MAX_BYTES + 1);
        if (bytes.length > MAX_BYTES) {
            throw ApiException.badRequest("IMAGE_TOO_LARGE", "The picture may have at most 512 KB");
        }
        BufferedImage picture = square(bytes);
        UUID key = UUID.randomUUID();
        Path file = Files.createTempFile("collab-avatar-", ".png");
        try {
            ImageIO.write(picture, "png", file.toFile());
            storage.put(path(key), file, "image/png");
        } finally {
            Files.deleteIfExists(file);
        }
        replace(user, key);
    }

    public void remove(UUID user) {
        replace(user, null);
    }

    public Optional<byte[]> read(UUID user) throws IOException {
        Optional<UUID> key = key(user);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        OptionalLong size = storage.size(path(key.get()));
        if (size.isEmpty()) {
            return Optional.empty();
        }
        try (InputStream in = storage.open(path(key.get()), 0, size.getAsLong())) {
            return Optional.of(in.readAllBytes());
        }
    }

    /** One statement returns the key it replaced, so two changes at once both clean up after themselves. */
    private void replace(UUID user, UUID key) {
        jdbc.sql("""
                UPDATE user_profiles p SET avatar_key = :key
                FROM (SELECT user_id, avatar_key FROM user_profiles WHERE user_id = :user FOR UPDATE) old
                WHERE p.user_id = old.user_id RETURNING old.avatar_key""")
                .param("key", key, java.sql.Types.OTHER).param("user", user)
                .query((row, n) -> Optional.ofNullable(row.getObject(1, UUID.class))).single()
                .ifPresent(old -> storage.delete(path(old)));
    }

    private Optional<UUID> key(UUID user) {
        return jdbc.sql("SELECT avatar_key FROM user_profiles WHERE user_id = ? AND avatar_key IS NOT NULL").param(user).query(UUID.class).optional();
    }

    private static String path(UUID key) {
        return "avatars/" + key + ".png";
    }

    private static BufferedImage square(byte[] bytes) {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                throw invalid();
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                // The size is checked before the pixels are unpacked.
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width > MAX_EDGE || height > MAX_EDGE) {
                    throw ApiException.badRequest("IMAGE_TOO_LARGE", "The picture may be at most 1024 pixels wide and high");
                }
                BufferedImage source = reader.read(0);
                int edge = Math.min(width, height);
                BufferedImage target = new BufferedImage(EDGE, EDGE, BufferedImage.TYPE_INT_RGB);
                Graphics2D graphics = target.createGraphics();
                graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
                graphics.fillRect(0, 0, EDGE, EDGE);
                int x = (width - edge) / 2;
                int y = (height - edge) / 2;
                graphics.drawImage(source, 0, 0, EDGE, EDGE, x, y, x + edge, y + edge, null);
                graphics.dispose();
                return target;
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException | NegativeArraySizeException e) {
            throw invalid();
        }
    }

    private static ApiException invalid() {
        return ApiException.badRequest("INVALID_IMAGE", "This file is not a picture that can be used");
    }
}
