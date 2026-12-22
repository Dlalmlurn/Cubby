package cn.cubby.pickup;

import cn.cubby.common.BusinessException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.ErrorCode.*;

/**
 * 出库照片保存与签名引用。引用由文件标识、包裹编号、终端标识和上传时间拼接后签名，
 * 提交时按包裹和当前终端复核。
 */
@Service
class PickupPhotos {
    private static final int TAG_BYTES = 16;
    private static final long MAX_BYTES = 10_485_760;

    private final Path directory;
    private final SecretKey key;
    private final Clock clock;

    PickupPhotos(@Value("${cubby.pickup.photo-directory:${user.home}/.cubby/outbound}") Path directory,
                 SecretKey key, Clock clock) {
        this.directory = directory;
        this.key = key;
        this.clock = clock;
    }

    static BusinessException invalid() {
        return new BusinessException(400, INVALID_PHOTO, "出库照片未保存，请重新拍摄并上传！");
    }

    String store(String parcelId, String terminal, MultipartFile file) {
        if (file == null || file.isEmpty() || file.getSize() > MAX_BYTES) throw invalid();
        try {
            Files.createDirectories(directory);
            Path temp = Files.createTempFile(directory, "upload-", ".part");
            try {
                file.transferTo(temp);
                String ext = decode(temp);
                String name = UUID.randomUUID() + ext;
                Files.move(temp, directory.resolve(name), StandardCopyOption.REPLACE_EXISTING);
                return sign(name, parcelId, terminal, java.time.LocalDateTime.now(clock)
                        .truncatedTo(ChronoUnit.SECONDS).atZone(clock.getZone()).toEpochSecond());
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new BusinessException(500, INVALID_PHOTO, "出库照片未保存，请重新拍摄并上传！");
        }
    }

    private String sign(String file, String parcelId, String terminal, long epoch) {
        byte[] payload = (file + "|" + parcelId + "|" + terminal + "|" + epoch).getBytes(StandardCharsets.UTF_8);
        byte[] tag = tag(payload);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload) + "."
                + Base64.getUrlEncoder().withoutPadding().encodeToString(tag);
    }

    private byte[] tag(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update("Cubby:OUTBOUNDPHOTO:v1:".getBytes(StandardCharsets.US_ASCII));
            return Arrays.copyOf(mac.doFinal(data), TAG_BYTES);
        } catch (GeneralSecurityException e) {
            throw new BusinessException(500, INVALID_PHOTO, "出库照片未保存，请重新拍摄并上传！");
        }
    }

    /** 校验签名、归属和文件可用性；expectedTerminal 为 null 时只校验包裹归属。 */
    Path verify(String parcelId, String expectedTerminal, String ref) {
        if (ref == null || ref.length() > 500) throw invalid();
        byte[] payload;
        byte[] tag;
        try {
            String[] parts = ref.split("\\.", -1);
            if (parts.length != 2) throw invalid();
            payload = Base64.getUrlDecoder().decode(parts[0]);
            tag = Base64.getUrlDecoder().decode(parts[1]);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(payload).equals(parts[0])
                    || !Base64.getUrlEncoder().withoutPadding().encodeToString(tag).equals(parts[1])) throw invalid();
        } catch (IllegalArgumentException e) {
            throw invalid();
        }
        if (payload.length > 400 || tag.length != TAG_BYTES || !MessageDigest.isEqual(tag(payload), tag)) throw invalid();
        String[] fields = new String(payload, StandardCharsets.UTF_8).split("\\|", -1);
        if (fields.length != 4) throw invalid();
        if (!fields[1].equals(parcelId)) throw invalid();
        if (expectedTerminal != null && !fields[2].equals(expectedTerminal)) throw invalid();
        if (!fields[0].matches("[0-9a-f-]{36}\\.(jpg|png)")) throw invalid();
        Path path = directory.resolve(fields[0]).normalize();
        if (!path.startsWith(directory.normalize()) || !Files.isRegularFile(path)) throw invalid();
        String ext = decode(path);
        if (!fields[0].endsWith(ext)) throw invalid();
        return path;
    }

    private String decode(Path path) {
        try (var stream = Files.newInputStream(path); var input = new MemoryCacheImageInputStream(stream)) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                String ext = switch (reader.getFormatName().toUpperCase(Locale.ROOT)) {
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

    ResponseEntity<Resource> read(Path path) {
        String name = path.getFileName().toString();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(name.endsWith(".jpg") ? MediaType.IMAGE_JPEG : MediaType.IMAGE_PNG)
                .body(new FileSystemResource(path));
    }
}
