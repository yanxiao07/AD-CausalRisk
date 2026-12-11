package com.adcausalrisk.backend.research;

import com.adcausalrisk.backend.common.BusinessException;
import com.adcausalrisk.backend.common.ErrorCode;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** Distributes operator-approved output from the Python experiment config exporter. */
@Service
final class ResearchExperimentPackages {
    private static final int MAX_BYTES = 8192;
    private static final Pattern SHA256 = Pattern.compile("[a-f0-9]{64}");
    private static final Set<String> ENVELOPE_FIELDS = Set.of(
            "schemaVersion", "purpose", "executionAuthorized", "clinicalUse", "selection", "features", "units");

    private enum Kind {
        TABLE("table", "research-experiment-config-v1"),
        GRAPH("graph", "research-graph-experiment-config-v1");

        final String key;
        final String schema;

        Kind(String key, String schema) {
            this.key = key;
            this.schema = schema;
        }

        String filename() {
            return key + "-package.json";
        }
    }

    record Descriptor(String kind, String filename, String schemaVersion, boolean available, String sha256) {}
    record Attachment(String filename, String sha256, byte[] bytes) {}

    private final ResearchTableProtocol protocol;
    private final Path directory;
    private final Map<Kind, String> pins;

    ResearchExperimentPackages(ResearchTableProtocol protocol,
            @Value("${research.experiment-config.directory:}") String directory,
            @Value("${research.experiment-config.table-sha256:}") String tablePin,
            @Value("${research.experiment-config.graph-sha256:}") String graphPin) {
        this.protocol = protocol;
        this.directory = directory.isBlank() ? null : Path.of(directory).toAbsolutePath().normalize();
        pins = Map.of(Kind.TABLE, tablePin, Kind.GRAPH, graphPin);
    }

    List<Descriptor> catalog() {
        return Arrays.stream(Kind.values()).map(kind -> {
            String digest = read(kind).map(Attachment::sha256).orElse(null);
            return new Descriptor(kind.key, kind.filename(), kind.schema, digest != null, digest);
        }).toList();
    }

    Attachment download(String key) {
        Kind kind = Arrays.stream(Kind.values()).filter(item -> item.key.equals(key)).findFirst()
                .orElseThrow(() -> new BusinessException(ErrorCode.VALIDATION_ERROR, "未知实验配置类型"));
        return read(kind).orElseThrow(() -> new BusinessException(
                ErrorCode.RESEARCH_UNAVAILABLE, "配置包尚未发布或摘要核验失败，请刷新证据目录"));
    }

    private Optional<Attachment> read(Kind kind) {
        String pin = pins.get(kind);
        if (directory == null || !SHA256.matcher(pin).matches()) return Optional.empty();
        Path path = directory.resolve(kind.filename());
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return Optional.empty();
        try (var stream = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = stream.readNBytes(MAX_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_BYTES || !pin.equals(ResearchTableProtocol.sha256(bytes))) {
                return Optional.empty();
            }
            // The Python verifier validates the full selection before the operator pins the package.
            // The distribution boundary also rejects the wrong package type and permission flags.
            var envelope = protocol.parse(bytes);
            if (envelope == null || !envelope.isObject() || envelope.size() != ENVELOPE_FIELDS.size()
                    || !ENVELOPE_FIELDS.stream().allMatch(envelope::has)
                    || !kind.schema.equals(envelope.path("schemaVersion").textValue())
                    || !"REPRODUCIBILITY_METADATA_ONLY".equals(envelope.path("purpose").textValue())
                    || !BooleanNode.FALSE.equals(envelope.get("executionAuthorized"))
                    || !BooleanNode.FALSE.equals(envelope.get("clinicalUse"))
                    || !envelope.path("selection").isObject() || !envelope.path("features").isArray()
                    || !envelope.path("units").isObject()) {
                return Optional.empty();
            }
            return Optional.of(new Attachment(kind.filename(), pin, bytes));
        } catch (IOException | IllegalArgumentException unavailable) {
            return Optional.empty();
        }
    }
}
