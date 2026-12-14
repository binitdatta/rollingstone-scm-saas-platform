package com.rollingstone.scm.audit.export;

import java.net.URI;
import java.util.List;

import jakarta.validation.Valid;

import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.rollingstone.scm.audit.export.ExportDtos.CreateExport;
import com.rollingstone.scm.audit.export.ExportDtos.ExportView;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

@RestController
@RequestMapping("/api/v1/exports")
@Tag(name = "Evidence exports")
public class ExportController {

    private final ExportService exports;

    public ExportController(ExportService exports) {
        this.exports = exports;
    }

    @PostMapping
    @Operation(summary = "Request an evidence export (202; poll the Location until COMPLETED)")
    public ResponseEntity<ExportView> request(@Valid @RequestBody CreateExport body) {
        ExportView job = exports.request(body);
        return ResponseEntity.accepted().location(URI.create("/api/v1/exports/" + job.exportId())).body(job);
    }

    @GetMapping
    @Operation(summary = "Recent exports visible to the caller")
    public List<ExportView> list() {
        return exports.list();
    }

    @GetMapping("/{exportId}")
    public ExportView get(@PathVariable String exportId) {
        return exports.get(exportId);
    }

    @GetMapping("/{exportId}/download")
    @Operation(summary = "Download the gzip JSON Lines file; header X-Content-SHA256 carries the file hash")
    public ResponseEntity<Resource> download(@PathVariable String exportId) {
        ExportService.Download d = exports.download(exportId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/gzip"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(d.fileName()).build().toString())
                .header("X-Content-SHA256", d.sha256())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(new FileSystemResource(d.file()));
    }
}
