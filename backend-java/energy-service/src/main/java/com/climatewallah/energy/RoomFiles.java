package com.climatewallah.energy;

import com.mongodb.client.*;
import com.mongodb.client.gridfs.*;
import com.mongodb.client.gridfs.model.GridFSUploadOptions;
import java.io.*;
import java.util.*;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;

@Component
@Profile("energy-preview")
final class RoomFiles {
    private final GridFSBucket bucket;
    static final int MAX=10*1024*1024;

    RoomFiles(MongoDatabase db) { bucket=GridFSBuckets.create(db,"energy_files"); }

    static Document render(byte[] data,String name,int page) {
        if (page<1) throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        return com.climatewallah.platform.web.PagePreview.render(data,name,page);
    }

    void upload(Document row,MultipartFile file) throws IOException {
        String name=Objects.toString(file.getOriginalFilename(),"").replace('\\','/');
        name=name.substring(name.lastIndexOf('/')+1);
        String ext=name.substring(name.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);
        if (file.isEmpty() || file.getSize()>MAX || name.length()>180 || name.chars().anyMatch(Character::isISOControl)
                || !name.contains(".") || !Set.of("pdf","jpg","jpeg","png","webp","docx","xlsx","csv").contains(ext))
            throw new ResponseStatusException(UNPROCESSABLE_ENTITY);
        byte[] data=file.getBytes();
        if (!Set.of("docx","xlsx","csv").contains(ext)) render(data,name,1);
        var metadata=new Document("audit_id",row.get("audit_id")).append("kind","message");
        if (row.containsKey("is_demo")) metadata.append("is_demo",true).append("demo_batch_id",row.get("demo_batch_id"));
        var fid=bucket.uploadFromStream(row.getString("id"),new ByteArrayInputStream(data),new GridFSUploadOptions().metadata(metadata));
        row.append("filename",name).append("file_id",fid.toHexString());
    }

    void discard(Document row) { bucket.delete(new ObjectId(row.getString("file_id"))); }

    byte[] read(Document row) {
        if (row==null || !(row.get("file_id") instanceof String value) || !ObjectId.isValid(value))
            throw new ResponseStatusException(NOT_FOUND);
        var id=new ObjectId(value);
        var file=bucket.find(com.mongodb.client.model.Filters.eq("_id",id)).first();
        if (file==null || file.getLength()>MAX || !row.get("id").equals(file.getFilename()) || file.getMetadata()==null
                || !row.get("audit_id").equals(file.getMetadata().get("audit_id"))) throw new ResponseStatusException(NOT_FOUND);
        var out=new ByteArrayOutputStream();
        bucket.downloadToStream(id,out);
        return out.toByteArray();
    }
}
