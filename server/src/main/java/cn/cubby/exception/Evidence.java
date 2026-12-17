package cn.cubby.exception;

import cn.cubby.common.BusinessException;
import cn.cubby.inbound.InboundController;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import static cn.cubby.common.ErrorCode.*;

@Service
class Evidence {
    private final Path directory;
    private final JdbcTemplate db;
    private final InboundController inbound;
    private final Optional<ParcelFlow.Pickup> pickup;

    Evidence(@Value("${cubby.exception.photo-directory:${user.home}/.cubby/feedback}") Path directory,
             JdbcTemplate db, InboundController inbound, Optional<ParcelFlow.Pickup> pickup) {
        this.directory = directory;
        this.db = db;
        this.inbound = inbound;
        this.pickup = pickup;
    }

    static BusinessException missing(boolean student) {
        return student ? new BusinessException(404,FEEDBACK_NOT_OWNED,"该包裹不存在或不归您所有，请核对后重试")
                : new BusinessException(404,CASE_NOT_FOUND,"未找到记录，请核对包裹编号！");
    }

    private BusinessException invalid() {
        return new BusinessException(400,EVIDENCE_INVALID,"照片不可用，请重新上传！");
    }

    // 上传者和包裹共同限定目录，客户端只持有随机文件名。
    private Path folder(String id, String actor, boolean student) {
        var encode = Base64.getUrlEncoder().withoutPadding();
        return directory.resolve(encode.encodeToString(id.getBytes(StandardCharsets.UTF_8)))
                .resolve((student ? "user-" : "staff-") + encode.encodeToString(actor.getBytes(StandardCharsets.UTF_8)));
    }

    String upload(String id, String actor, boolean student, MultipartFile file) {
        if (db.queryForList("SELECT 1 FROM parcel WHERE parcel_id=? AND (? OR recipient_id=?)",id,!student,actor)
                .isEmpty()) throw missing(student);
        if (file == null || file.isEmpty() || file.getSize() > 10485760) throw invalid();
        var target = folder(id,actor,student);
        try {
            var bytes = file.getBytes();
            var ref = UUID.randomUUID() + decode(bytes);
            Files.createDirectories(target);
            Files.write(target.resolve(ref),bytes,StandardOpenOption.CREATE_NEW);
            return ref;
        } catch (IOException e) {
            throw new BusinessException(500,SAVE_FAILED,"提交失败，请重试！");
        }
    }

    private String decode(byte[] bytes) {
        try (var stream = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) throw invalid();
            var reader = readers.next();
            try {
                String ext = switch (reader.getFormatName().toUpperCase(Locale.ROOT)) {
                    case "JPEG" -> ".jpg";
                    case "PNG" -> ".png";
                    default -> throw invalid();
                };
                reader.setInput(stream);
                if ((long)reader.getWidth(0)*reader.getHeight(0)>25000000 || reader.read(0)==null) throw invalid();
                return ext;
            } finally { reader.dispose(); }
        } catch (IOException | IllegalArgumentException e) { throw invalid(); }
    }

    byte[] verify(String id, String actor, boolean student, String ref) {
        if (ref==null || !ref.matches("[a-f0-9-]{36}[.](jpg|png)")) throw invalid();
        try {
            var bytes = Files.readAllBytes(folder(id,actor,student).resolve(ref));
            if (!ref.endsWith(decode(bytes))) throw invalid();
            return bytes;
        } catch (IOException e) { throw invalid(); }
    }

    ResponseEntity<Resource> read(String id, String ref) {
        var owners = db.queryForList("""
                SELECT user_id,oper_id FROM exception_event WHERE parcel_id=? AND ?=ANY(evidence_refs) LIMIT 1
                """,id,ref);
        try {
            if (!owners.isEmpty()) {
                var owner = owners.getFirst();
                boolean student = owner.get("user_id") != null;
                var bytes = verify(id,(String)owner.get(student ? "user_id":"oper_id"),student,ref);
                return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                        .contentType(ref.endsWith(".png") ? MediaType.IMAGE_PNG : MediaType.IMAGE_JPEG)
                        .body(new ByteArrayResource(bytes));
            }
            if (!db.queryForList("SELECT 1 FROM inbound_photo WHERE parcel_id=? AND photo_ref=?",id,ref).isEmpty())
                return inbound.parcelsParcelIdInboundPhotosPhotoRefGet(id,ref);
            if (!db.queryForList("SELECT 1 FROM pickup_record WHERE parcel_id=? AND photo_ref=?",id,ref).isEmpty())
                return pickup.orElseThrow().photo(id,ref);
        } catch (BusinessException | NoSuchElementException e) {
            throw new BusinessException(500,PHOTO_UNREADABLE,"原照片读取失败，请复核！");
        }
        throw missing(false);
    }
}
