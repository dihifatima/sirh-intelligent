package ma.sirh.backend.controller;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.RejectedExecutionException;
import ma.sirh.backend.dto.CvJobResponse;
import ma.sirh.backend.service.CvJobService;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api")
public class CvJobController {
    private static final int MAX_PDF_BYTES = 10 * 1024 * 1024;
    private final CvJobService service;

    public CvJobController(CvJobService service) {
        this.service = service;
    }

    private final PublicUploadLimit uploadLimit = new PublicUploadLimit(java.time.Clock.systemUTC());

    @PostMapping(path = "/cv/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> submit(@RequestParam("file") MultipartFile file) throws IOException {
        return submit(file, false);
    }

    @PostMapping(path = "/public/cv/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> submitPublic(@RequestParam("file") MultipartFile file,
            jakarta.servlet.http.HttpServletRequest request) throws IOException {
        if (!uploadLimit.allow(request.getRemoteAddr())) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).build();
        }
        return submit(file, true);
    }

    private ResponseEntity<?> submit(MultipartFile file, boolean publicSubmission) throws IOException {
        if (file.getSize() > MAX_PDF_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "PDF supérieur à 10 Mo"));
        }
        if (!MediaType.APPLICATION_PDF_VALUE.equals(file.getContentType())) {
            return ResponseEntity.status(HttpStatus.UNSUPPORTED_MEDIA_TYPE).body(Map.of("error", "Fichier PDF requis"));
        }
        byte[] bytes = file.getBytes();
        if (bytes.length > MAX_PDF_BYTES) {
            return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "PDF supérieur à 10 Mo"));
        }
        if (bytes.length < 5 || bytes[0] != '%' || bytes[1] != 'P' || bytes[2] != 'D'
                || bytes[3] != 'F' || bytes[4] != '-') {
            return ResponseEntity.badRequest().body(Map.of("error", "Signature PDF invalide"));
        }
        try {
            UUID id = service.submit(bytes, publicSubmission);
            return ResponseEntity.accepted().body(Map.of("jobId", id));
        } catch (RejectedExecutionException exception) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", exception.getMessage()));
        }
    }

    @GetMapping("/public/cv/jobs/{id}")
    public ResponseEntity<?> publicStatus(@PathVariable UUID id) {
        String status = service.publicStatus(id);
        if (status == null) return ResponseEntity.notFound().build();
        return ResponseEntity.ok().cacheControl(org.springframework.http.CacheControl.noStore())
                .body(Map.of("status", status));
    }

    @GetMapping("/cv/jobs/{id}")
    public ResponseEntity<?> get(@PathVariable UUID id) {
        CvJobResponse job = service.get(id);
        return job == null ? ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of("error", "Job introuvable"))
                : ResponseEntity.ok(job);
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<?> tooLarge() {
        return ResponseEntity.status(HttpStatus.PAYLOAD_TOO_LARGE).body(Map.of("error", "PDF supérieur à 10 Mo"));
    }
}
