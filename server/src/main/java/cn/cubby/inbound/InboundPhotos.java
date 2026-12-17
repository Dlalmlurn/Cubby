package cn.cubby.inbound;

import cn.cubby.common.BusinessException;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.ErrorCode.*;

@Service
class InboundPhotos {
    private final Path directory;
    private final JdbcTemplate db;

    InboundPhotos(@Value("${cubby.inbound.photo-directory}") Path directory, JdbcTemplate db) {
        this.directory = directory;
        this.db = db;
    }

    String store(MultipartFile file) {
        try {
            Files.createDirectories(directory);
            Path temp = Files.createTempFile(directory, "upload-", ".part");
            try {
                file.transferTo(temp);
                String ref = UUID.randomUUID() + decode(temp);
                Files.move(temp, directory.resolve(ref));
                return ref;
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new BusinessException(500, UPLOAD_FAILED, "照片不可用，请重新上传！");
        }
    }

    private String decode(Path path) {
        try (var stream = Files.newInputStream(path); var input = new MemoryCacheImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                String ext = switch (reader.getFormatName().toUpperCase(java.util.Locale.ROOT)) {
                    case "JPEG" -> ".jpg";
                    case "PNG" -> ".png";
                    default -> throw invalid();
                };
                reader.setInput(input);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > 25_000_000 || reader.read(0) == null)
                    throw invalid();
                return ext;
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException e) {
            throw invalid();
        }
    }

    private BusinessException invalid() {
        return new BusinessException(400, INVALID_PHOTO, "照片不可用，请重新上传！");
    }

    void verify(String ref) {
        if (ref == null || !ref.matches("[0-9a-f-]{36}\\.(jpg|png)") || !ref.endsWith(decode(directory.resolve(ref))))
            throw invalid();
    }

    ResponseEntity<Resource> read(String id, String ref) {
        if (db.queryForList("SELECT photo_id FROM inbound_photo WHERE parcel_id=? AND photo_ref=?", id, ref).isEmpty())
            throw new BusinessException(404, PARCEL_NOT_FOUND, "未找到包裹或关联照片！");
        verify(ref);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(ref.endsWith(".jpg") ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG)
                .body(new FileSystemResource(directory.resolve(ref)));
    }
}
