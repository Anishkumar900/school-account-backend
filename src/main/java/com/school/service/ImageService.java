package com.school.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Map;

/** Signed upload (and delete) on Cloudinary. Only real JPG/PNG up to 2 MB. */
@Service
public class ImageService {
    private static final Logger log = LoggerFactory.getLogger(ImageService.class);
    private static final String HOST = "https://res.cloudinary.com/";
    @Value("${app.cloudinary.cloud}") private String cloud;
    @Value("${app.cloudinary.key}") private String apiKey;
    @Value("${app.cloudinary.secret}") private String secret;

    public String upload(MultipartFile file, String folder) {
        if (cloud.isBlank() || apiKey.isBlank() || secret.isBlank())
            throw ApiException.bad("Image upload is not set up. Add CLOUDINARY_* values in .env");
        try {
            byte[] data = file.getBytes();
            boolean png = data.length > 4 && (data[0] & 0xff) == 0x89 && data[1] == 'P' && data[2] == 'N' && data[3] == 'G';
            boolean jpg = data.length > 3 && (data[0] & 0xff) == 0xff && (data[1] & 0xff) == 0xd8;
            if (!png && !jpg) throw ApiException.bad("Only JPG or PNG images are allowed");
            if (data.length > 2 * 1024 * 1024) throw ApiException.bad("Image must be 2 MB or smaller");

            String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
            String signature = sign("folder=" + folder + "&timestamp=" + timestamp);

            LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("file", new ByteArrayResource(data) {
                @Override public String getFilename() { return png ? "image.png" : "image.jpg"; }
            });
            form.add("api_key", apiKey);
            form.add("timestamp", timestamp);
            form.add("folder", folder);
            form.add("signature", signature);

            Map<?, ?> res = RestClient.create().post()
                    .uri("https://api.cloudinary.com/v1_1/" + cloud + "/image/upload")
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(form)
                    .retrieve().body(Map.class);
            return String.valueOf(res.get("secure_url"));
        } catch (ApiException e) {
            throw e;
        } catch (Exception e) {
            log.error("Cloudinary upload failed", e);
            throw new ApiException(HttpStatus.BAD_GATEWAY, "Image upload failed. Check Cloudinary settings");
        }
    }

    /** Removes the old picture from Cloudinary (only if it is ours). Never throws. */
    public void delete(String url) {
        try {
            if (url == null || !url.startsWith(HOST) || cloud.isBlank() || apiKey.isBlank() || secret.isBlank()) return;
            int i = url.indexOf("/upload/");
            if (i < 0) return;
            String id = url.substring(i + 8).replaceFirst("^v\\d+/", "");   // drop version
            int dot = id.lastIndexOf('.');
            if (dot > 0) id = id.substring(0, dot);                            // drop extension
            String timestamp = String.valueOf(System.currentTimeMillis() / 1000);
            LinkedMultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
            form.add("public_id", id);
            form.add("api_key", apiKey);
            form.add("timestamp", timestamp);
            form.add("signature", sign("public_id=" + id + "&timestamp=" + timestamp));
            RestClient.create().post().uri("https://api.cloudinary.com/v1_1/" + cloud + "/image/destroy")
                    .contentType(MediaType.MULTIPART_FORM_DATA).body(form).retrieve().toBodilessEntity();
        } catch (Exception e) {
            log.warn("Could not delete old image {}", url, e);
        }
    }

    /** PDFs load the logo straight from its https address, so there are no bytes to read here. */
    public byte[] read(String url) { return null; }

    private String sign(String params) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-1")
                .digest((params + secret).getBytes(StandardCharsets.UTF_8)));
    }
}
